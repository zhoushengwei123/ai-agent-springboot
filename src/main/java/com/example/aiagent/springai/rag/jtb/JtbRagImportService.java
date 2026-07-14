package com.example.aiagent.springai.rag.jtb;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.pgmapper.RagChunkEmbeddingMapper;
import com.example.aiagent.pgmapper.RagChunkMapper;
import com.example.aiagent.pgmapper.RagDocumentMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.pgmapper.entity.RagChunkEntity;
import com.example.aiagent.pgmapper.entity.RagDocumentEntity;
import com.example.aiagent.service.EmbeddingService;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagImportRequest;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagImportResponse;
import com.example.aiagent.springai.rag.jtb.model.OcrPage;
import com.example.aiagent.springai.rag.jtb.model.RagChunkDraft;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * JTB OCR JSON 入库服务。
 *
 * <p>完整职责：</p>
 * <ol>
 *   <li>读取 PaddleOCR-VL JSON。</li>
 *   <li>转换成版面感知 chunk。</li>
 *   <li>写入 {@code rag_document/rag_chunk}。</li>
 *   <li>调用 Embedding 服务生成向量。</li>
 *   <li>写入 {@code rag_chunk_embedding}。</li>
 * </ol>
 *
 * <p>这个服务故意没有复用旧的 {@code KnowledgeUploadService}。旧服务处理的是通用文件上传，
 * 以纯文本切分为主；本服务处理的是 OCR 结构化 JSON，需要保留标题、表格、接口代码、
 * 表号和页码等元数据，两者的切片语义不同。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JtbRagImportService {

    /**
     * 单个 chunk 送入 embedding 模型的最大字符数。
     *
     * <p>数据库里的 {@code content_text} 会保留完整内容；这里截断的只是“用于生成向量的文本”。
     * 接口协议表格可能包含很长的 HTML/字段描述，本地 OpenAI 兼容 embedding 服务对长输入
     * 不一定稳定，过长时会导致部分 chunk 向量化失败。生产环境更好的做法是：
     * 对超长表格按字段组拆成多个 table_schema chunk。本阶段先用硬截断保证导入链路可跑通。</p>
     */
    private static final int EMBEDDING_TEXT_MAX_CHARS = 180;

    private final PaddleOcrJsonReader reader;
    private final LayoutAwareChunkTransformer transformer;
    private final RagDocumentMapper documentMapper;
    private final RagChunkMapper chunkMapper;
    private final RagChunkEmbeddingMapper embeddingMapper;
    private final EmbeddingService embeddingService;
    private final EmbeddingModelProperties embeddingProperties;
    private final ObjectMapper objectMapper;

    /**
     * 导入 OCR JSON。
     *
     * <p>当前实现同步完成 embedding，便于学习阶段打断点看完整链路。生产环境应把
     * “写 chunk”和“生成 embedding”拆成异步任务，否则大文档会长时间占用数据库连接。</p>
     *
     * @param request 导入参数
     * @return 导入统计结果
     * @throws Exception 文件读取、JSON 解析、数据库写入或 embedding 调用失败时抛出
     */
    @Transactional
    public JtbRagImportResponse importJson(JtbRagImportRequest request) throws Exception {
        // 第 1 步：读取源文件并计算 hash。hash 是幂等依据，能判断“同一个 docKey 下内容是否变化”。
        Path source = Path.of(request.getSourcePath());
        byte[] bytes = Files.readAllBytes(source);
        String contentHash = sha256(bytes);

        // 第 2 步：如果同一个 docKey 已存在，先删除旧 chunk/embedding，再重建。
        // 学习阶段采用“覆盖式重建”，让反复调试切片策略更简单。
        // 生产环境可以改成版本化：保留旧版本，等评测通过后再切换 active_version。
        RagDocumentEntity existing = findByDocKey(request.getDocKey());
        if (existing != null) {
            deleteExistingDocument(existing.getId());
        }

        // 第 3 步：Reader 只负责把 PaddleOCR JSON 转成内部 OcrPage/OcrBlock，不做业务切片。
        List<OcrPage> pages = reader.read(request.getSourcePath());
        int blockCount = pages.stream().mapToInt(page -> page.blocks().size()).sum();

        // 第 4 步：Transformer 根据标题、表题、表格和接口章节生成结构化 chunk。
        JtbRagImportRequest.ChunkOptions options = request.getChunkOptions();
        List<RagChunkDraft> drafts = transformer.transform(
                pages,
                options.isEnableInterfaceAggregation(),
                options.isEnableTableSchemaChunk(),
                options.isIgnoreDirectoryPages(),
                options.getMaxSectionTextChars()
        );

        // 第 5 步：写文档主记录。docKey 保持业务稳定，数据库 id 只做内部关联。
        RagDocumentEntity document = new RagDocumentEntity();
        document.setDocKey(request.getDocKey());
        document.setTitle(request.getTitle());
        document.setSourceType(request.getSourceType());
        document.setSourcePath(request.getSourcePath());
        document.setParserName(request.getParserName());
        document.setParserVersion(request.getParserVersion());
        document.setContentHash(contentHash);
        document.setCreatedAt(LocalDateTime.now());
        document.setUpdatedAt(LocalDateTime.now());
        documentMapper.insert(document);

        String embeddingModel = normalizeEmbeddingModel(request.getEmbeddingModel());
        int embeddingCount = 0;
        int embeddingFailedCount = 0;

        // 第 6 步：逐 chunk 入库并生成 embedding。
        // 先 insert chunk 再 insert embedding，是因为 embedding 表需要 chunk_id 外键。
        for (int i = 0; i < drafts.size(); i++) {
            RagChunkDraft draft = drafts.get(i);
            RagChunkEntity chunk = toEntity(document.getId(), request.getDocKey(), draft, i);
            chunkMapper.insert(chunk);

            try {
                float[] vector = embeddingService.embedForStorage(toEmbeddingText(draft.contentText()));
                embeddingMapper.upsertEmbedding(chunk.getId(), embeddingModel, vector.length, HalfvecCodec.encode(vector));
                embeddingCount++;
            } catch (Exception e) {
                embeddingFailedCount++;
                log.error("JTB chunk 向量化失败：chunkId={}, chunkType={}, sectionNo={}, error={}",
                        chunk.getId(), chunk.getChunkType(), chunk.getSectionNo(), e.getMessage());
            }
        }

        int interfaceSpecCount = (int) drafts.stream()
                .filter(draft -> LayoutAwareChunkTransformer.TYPE_INTERFACE_SPEC.equals(draft.chunkType()))
                .count();
        int tableSchemaCount = (int) drafts.stream()
                .filter(draft -> LayoutAwareChunkTransformer.TYPE_TABLE_SCHEMA.equals(draft.chunkType()))
                .count();

        return new JtbRagImportResponse(
                request.getDocKey(),
                document.getId(),
                pages.size(),
                blockCount,
                drafts.size(),
                interfaceSpecCount,
                tableSchemaCount,
                embeddingCount,
                embeddingFailedCount,
                embeddingFailedCount == 0 ? "IMPORTED" : "PARTIAL"
        );
    }

    private RagChunkEntity toEntity(Long docId, String docKey, RagChunkDraft draft, int index) throws Exception {
        String contentHash = sha256(draft.contentText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        RagChunkEntity entity = new RagChunkEntity();
        entity.setDocId(docId);
        entity.setChunkKey(buildChunkKey(docKey, draft, index, contentHash));
        entity.setChunkType(draft.chunkType());
        entity.setSectionNo(draft.sectionNo());
        entity.setSectionTitle(draft.sectionTitle());
        entity.setSectionPath(draft.sectionPath());
        entity.setTableNo(draft.tableNo());
        entity.setTableTitle(draft.tableTitle());
        entity.setInterfaceCode(draft.interfaceCode());
        entity.setUrl(draft.url());
        entity.setHttpMethod(draft.httpMethod());
        entity.setPageStart(draft.pageStart());
        entity.setPageEnd(draft.pageEnd());
        entity.setContentText(draft.contentText());
        entity.setContentRaw(objectMapper.writeValueAsString(draft.contentRaw()));
        entity.setMetadata(objectMapper.writeValueAsString(draft.metadata()));
        entity.setContentHash(contentHash);
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        return entity;
    }

    private String buildChunkKey(String docKey, RagChunkDraft draft, int index, String contentHash) {
        String section = draft.sectionNo() == null ? "no-section" : draft.sectionNo();
        String table = draft.tableNo() == null ? "no-table" : draft.tableNo();
        return docKey + ":" + draft.chunkType() + ":" + section + ":" + table + ":" + index + ":"
                + contentHash.substring(0, 8);
    }

    private RagDocumentEntity findByDocKey(String docKey) {
        LambdaQueryWrapper<RagDocumentEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RagDocumentEntity::getDocKey, docKey).last("LIMIT 1");
        return documentMapper.selectOne(wrapper);
    }

    private void deleteExistingDocument(Long docId) {
        // rag_chunk_embedding 通过 FK ON DELETE CASCADE 删除；如果目标数据库未执行最新 schema，
        // 这里会在编译后首次调用时报错，从而提醒先执行 SQL。
        LambdaQueryWrapper<RagChunkEntity> chunkWrapper = new LambdaQueryWrapper<>();
        chunkWrapper.eq(RagChunkEntity::getDocId, docId);
        chunkMapper.delete(chunkWrapper);
        documentMapper.deleteById(docId);
    }

    private String normalizeEmbeddingModel(String requestModel) {
        if (requestModel != null && !requestModel.isBlank()
                && !requestModel.equals(embeddingProperties.model())) {
            throw new IllegalArgumentException("当前 debug 导入不支持覆盖 embeddingModel。请求值="
                    + requestModel + "，实际配置 llm.embedding.model=" + embeddingProperties.model()
                    + "。请保持两者一致，避免入库模型名和检索模型名不一致。");
        }
        return embeddingProperties.model();
    }

    private String toEmbeddingText(String contentText) {
        if (contentText == null || contentText.length() <= EMBEDDING_TEXT_MAX_CHARS) {
            return contentText;
        }

        // 第 1 步：只截断“送给 embedding 模型的输入”，不截断 rag_chunk.content_text。
        // 这里不要再追加“内容过长”的说明文本：本地 embedding 服务当前物理批限制是 256 token，
        // 额外说明文字本身也会占 token，反而会导致已经截断的 chunk 继续向量化失败。
        // 生产级实现应在 Transformer 阶段把超长表格按字段组继续拆小；本阶段先保证导入和检索链路可稳定验证。
        return contentText.substring(0, EMBEDDING_TEXT_MAX_CHARS);
    }

    private String sha256(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }
}
