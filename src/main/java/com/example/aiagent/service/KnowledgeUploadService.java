package com.example.aiagent.service;

import com.example.aiagent.dto.ParsedDocument;
import com.example.aiagent.dto.TextChunk;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.PgKnowledgeDocumentMapper;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.pgmapper.entity.PgKnowledgeDocumentEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识库文档上传服务。
 *
 * <h3>职责（步骤 4 完整版）</h3>
 * <ol>
 *   <li>接收上传的文件</li>
 *   <li>计算文件哈希（SHA-256），用于去重</li>
 *   <li>调用 Tika 解析成纯文本</li>
 *   <li>调用 TextCleaner 清洗文本</li>
 *   <li>把原始文件存到磁盘（后续可换对象存储）</li>
 *   <li>把文档元数据存到 PostgreSQL 的 knowledge_document 表</li>
 *   <li>调用 RecursiveCharacterTextSplitter 切分</li>
 *   <li>对每个 chunk 调用 Embedding（截断到 4000 维），UPDATE 回 embedding 字段</li>
 *   <li>返回 documentId</li>
 * </ol>
 *
 * <h3>文档状态机</h3>
 * <pre>
 *   PROCESSING   刚入库，等待切分
 *       ↓
 *   VECTORIZING  切分完成，逐 chunk 向量化中（步骤 4 新增）
 *       ↓
 *   READY        全部向量化成功，可被检索
 *   PARTIAL      部分向量化失败（可被检索但召回不全，运维需补做）
 * </pre>
 *
 * <h3>事务说明</h3>
 * 这里用了 @Transactional：
 *   knowledge_document 和 knowledge_chunk 都在 PostgreSQL，用默认事务管理器即可。
 *
 * <b>⚠️ 已知隐患（生产环境需优化）</b>：把慢速的 Embedding 网络调用放在事务内，
 * 会长时间占用数据库连接（30 个 chunk × 1 秒 = 30 秒占用一个连接）。
 * 生产环境应改成：先快速 insert 所有 chunk（短事务）→ 异步任务做向量化（独立事务）。
 * 学习阶段保持简单，先这样实现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeUploadService {

    private final DocumentParserService documentParserService;
    private final TextCleanerService textCleanerService;
    private final RecursiveCharacterTextSplitter textSplitter;
    private final PgKnowledgeDocumentMapper documentMapper;
    private final PgKnowledgeChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;

    /**
     * 文件存储根目录。
     * 配置在 application.yml，默认 ./data/uploads
     * 生产环境换成对象存储（MinIO / OSS / S3）。
     */
    @Value("${knowledge.upload-dir:./data/uploads}")
    private String uploadDir;

    /**
     * 允许上传的文件最大大小（字节）。
     * 默认 50MB，防止恶意上传超大文件。
     */
    @Value("${knowledge.max-file-size:52428800}")
    private long maxFileSize;

    /**
     * 上传并解析文档。
     *
     * @param file 用户上传的文件（MultipartFile）
     * @return 文档 ID（documentId）
     */
    @Transactional
    public Long uploadAndParse(MultipartFile file) throws Exception {
        // 1. 参数校验
        validateFile(file);

        String fileName = file.getOriginalFilename();
        byte[] content = file.getBytes();
        log.info("上传文档: {}, 大小: {} 字节", fileName, content.length);

        // 2. 计算文件哈希（SHA-256），用于去重
        String fileHash = sha256(content);

        // 3. 去重检查：同一个文件（哈希相同）不允许重复入库
        //    企业实战：要么拒绝重复，要么"已存在就返回旧 documentId"
        //    这里采用"已存在就拒绝"，避免重复存储
        Long existingId = findDocumentByHash(fileHash);
        if (existingId != null) {
            log.warn("文档已存在（哈希 {}），documentId={}，拒绝重复上传", fileHash, existingId);
            throw new IllegalStateException("文档已存在，documentId=" + existingId + "，请勿重复上传");
        }

        // 4. 调用 Tika 解析
        ParsedDocument parsed = documentParserService.parse(fileName, content);

        // 5. 文本清洗
        String cleanedText = textCleanerService.clean(parsed.getText());
        log.info("文本清洗完成: {} → {} 字符", parsed.getCharCount(), cleanedText.length());

        if (cleanedText.isBlank()) {
            throw new IllegalStateException("解析后的文本为空，可能是不支持的格式或扫描件 PDF（需要 OCR）");
        }

        // 6. 存原始文件到磁盘
        //    文件名用 documentId 命名更安全（避免文件名注入攻击）
        //    但此时还没 documentId，先存临时文件，插入 DB 后再重命名
        String storedFilePath = storeFile(fileName, content, fileHash);

        // 7. 构造文档实体，存到 PostgreSQL
        PgKnowledgeDocumentEntity doc = new PgKnowledgeDocumentEntity();
        doc.setTitle(parsed.getTitle());
        doc.setSourceType(inferSourceType(fileName, parsed.getContentType()));
        doc.setFileHash(fileHash);
        doc.setFilePath(storedFilePath);
        doc.setFileSize((long) content.length);
        doc.setMimeType(parsed.getContentType());
        doc.setStatus("PROCESSING");  // 处理中（切分完成后改 READY）
        doc.setChunkCount(0);
        doc.setMetadata(objectMapper.writeValueAsString(parsed.getMetadata()));
        doc.setCreatedAt(LocalDateTime.now());
        doc.setUpdatedAt(LocalDateTime.now());

        documentMapper.insert(doc);
        log.info("文档入库成功: documentId={}, title={}", doc.getId(), doc.getTitle());

        // 8. 智能切分 + 逐 chunk 向量化（步骤 4 新增向量化）
        //    流程：切分 → 每个 chunk 入库 → 调 Embedding（截断到 4000 维）→ UPDATE 向量字段
        //
        //    为什么 chunk 入库和向量化要分两步（先 insert 再 update）：
        //      BaseMapper.insert 不支持 pgvector 的 ::halfvec 类型转换（实体里 embedding 是 String）。
        //      所以先 insert 拿到 chunk id，再用自定义 SQL（带 ::halfvec）把向量 UPDATE 回去。
        List<TextChunk> chunks = textSplitter.split(cleanedText);

        // 切分完成 → 状态流转到 VECTORIZING（向量化进行中）
        // 这样如果中途进程挂了，重启后能查"卡在 VECTORIZING 的文档"补做向量化（可观测性）。
        doc.setStatus("VECTORIZING");
        doc.setChunkCount(chunks.size());
        doc.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(doc);

        int vectorizedOk = 0;   // 向量化成功的 chunk 数
        int vectorizedFail = 0; // 向量化失败的 chunk 数
        int vectorDim = 0;      // 记录向量维度（所有 chunk 维度相同，记一次即可）
        long vectorizeTotalStart = System.currentTimeMillis();

        for (TextChunk chunk : chunks) {
            PgKnowledgeChunkEntity chunkEntity = new PgKnowledgeChunkEntity();
            chunkEntity.setDocumentId(doc.getId());
            chunkEntity.setContent(chunk.getContent());
            chunkEntity.setChunkIndex(chunk.getIndex());
            chunkEntity.setSource(doc.getTitle());
            chunkEntity.setCharCount(chunk.getCharCount());
            chunkEntity.setStatus("active");
            chunkEntity.setCreatedAt(LocalDateTime.now());
            // embedding 字段暂时为 null，下面 update 回去
            chunkMapper.insert(chunkEntity);

            // ---- 逐 chunk 向量化（步骤 4 核心）----
            // embedForStorage 内部会做维度截断（5120 → 4000），保证入库维度和查询维度一致。
            // 单个 chunk 失败不中断整体（部分成功容错），失败的 chunk 的 embedding 仍是 null，
            // 检索时 searchByVector 的 SQL 会自然跳过它（HNSW 索引不包含 embedding 为 null 的行）。
            try {
                long t0 = System.currentTimeMillis();
                float[] vector = embeddingService.embedForStorage(chunk.getContent());
                vectorDim = vector.length;
                String halfvecStr = HalfvecCodec.encode(vector);
                chunkMapper.updateEmbedding(chunkEntity.getId(), halfvecStr);
                vectorizedOk++;
                log.debug("chunk {}/{} 向量化成功: id={}, 耗时={}ms, 维度={}",
                        chunk.getIndex() + 1, chunks.size(), chunkEntity.getId(),
                        System.currentTimeMillis() - t0, vectorDim);
            } catch (Exception e) {
                vectorizedFail++;
                log.error("chunk {}/{} 向量化失败: id={}, 内容预览='{}', 错误={}",
                        chunk.getIndex() + 1, chunks.size(), chunkEntity.getId(),
                        truncate(chunk.getContent(), 60), e.getMessage());
                // 不抛异常，继续处理下一个 chunk
            }
        }

        long vectorizeCost = System.currentTimeMillis() - vectorizeTotalStart;

        // 9. 更新文档状态为 READY，记录向量化结果
        //    部分失败时状态标为 PARTIAL，便于运维识别"这份文档没完全向量化，需要补做"。
        boolean allVectorized = vectorizedFail == 0;
        doc.setStatus(allVectorized ? "READY" : "PARTIAL");
        if (!allVectorized) {
            doc.setErrorMessage(vectorizedFail + " 个 chunk 向量化失败");
        }
        doc.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(doc);

        log.info("文档处理完成: documentId={}, 切分 {} 个 chunk, 向量化成功 {}, 失败 {}, 维度 {}, 总耗时 {}ms",
                doc.getId(), chunks.size(), vectorizedOk, vectorizedFail, vectorDim, vectorizeCost);

        // 向量化全部失败时抛异常，让上层知道这份文档不可用（检索不到任何内容）
        if (vectorizedOk == 0) {
            throw new IllegalStateException(
                    "文档切分出 " + chunks.size() + " 个 chunk，但向量化全部失败，请检查 Embedding 服务是否可用");
        }
        return doc.getId();
    }

    /**
     * 文件校验。
     */
    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件不能为空");
        }
        if (file.getSize() > maxFileSize) {
            throw new IllegalArgumentException(
                    "文件超过大小限制: " + file.getSize() + " > " + maxFileSize);
        }
        String fileName = file.getOriginalFilename();
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
    }

    /**
     * 计算 SHA-256 哈希。
     *
     * 为什么用 SHA-256 不用 MD5：
     *   MD5 有碰撞风险（两个不同文件可能哈希相同）
     *   SHA-256 碰撞概率极低（2^128 分之一）
     *   企业去重场景必须用 SHA-256
     */
    private String sha256(byte[] content) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(content);
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    /**
     * 按文件哈希查询是否已存在（去重）。
     */
    private Long findDocumentByHash(String fileHash) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PgKnowledgeDocumentEntity> wrapper =
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        wrapper.eq(PgKnowledgeDocumentEntity::getFileHash, fileHash)
               .select(PgKnowledgeDocumentEntity::getId)
               .last("LIMIT 1");
        PgKnowledgeDocumentEntity existing = documentMapper.selectOne(wrapper);
        return existing != null ? existing.getId() : null;
    }

    /**
     * 把原始文件存到磁盘。
     *
     * 文件名策略：{hash前16位}_{原始文件名}
     *   - hash 前缀避免同名文件覆盖
     *   - 保留原始文件名便于人工排查
     */
    private String storeFile(String fileName, byte[] content, String fileHash) throws IOException {
        Path uploadPath = Paths.get(uploadDir);
        if (!Files.exists(uploadPath)) {
            Files.createDirectories(uploadPath);
            log.info("创建上传目录: {}", uploadPath.toAbsolutePath());
        }

        String storedName = fileHash.substring(0, 16) + "_" + sanitizeFileName(fileName);
        Path target = uploadPath.resolve(storedName);
        Files.copy(new java.io.ByteArrayInputStream(content), target, StandardCopyOption.REPLACE_EXISTING);

        log.info("文件已存储: {}", target.toAbsolutePath());
        return target.toAbsolutePath().toString();
    }

    /**
     * 文件名清洗（防止路径遍历攻击）。
     *
     * 攻击场景：用户上传文件名为 "../../etc/passwd" 的文件
     * 如果直接拼路径，可能覆盖系统文件。
     * 清洗：去掉路径分隔符和特殊字符。
     */
    private String sanitizeFileName(String fileName) {
        return fileName.replaceAll("[\\\\/]", "_")
                       .replaceAll("[^a-zA-Z0-9._\\u4e00-\\u9fa5-]", "_");
    }

    /**
     * 根据文件名和内容类型推断 sourceType。
     */
    private String inferSourceType(String fileName, String contentType) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".pdf")) return "pdf";
        if (lower.endsWith(".doc") || lower.endsWith(".docx")) return "word";
        if (lower.endsWith(".xls") || lower.endsWith(".xlsx")) return "excel";
        if (lower.endsWith(".ppt") || lower.endsWith(".pptx")) return "ppt";
        if (lower.endsWith(".md")) return "markdown";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "html";
        if (lower.endsWith(".txt")) return "text";
        if (contentType != null && contentType.contains("pdf")) return "pdf";
        return "unknown";
    }

    /**
     * 截断字符串（日志预览用，避免日志被超长文本刷屏）。
     */
    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }
}
