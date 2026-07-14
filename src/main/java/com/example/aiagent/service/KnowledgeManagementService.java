package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.PgKnowledgeDocumentMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.pgmapper.entity.PgKnowledgeDocumentEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库管理服务（第五阶段步骤 7 新增）。
 *
 * <h3>职责（填补 KnowledgeBaseService/KnowledgeUploadService 的空缺）</h3>
 * <ul>
 *   <li>文档列表查询（之前没有，管理页看不到知识库有哪些文档）</li>
 *   <li>删除文档（级联删 chunk，DB 的 ON DELETE CASCADE 已就绪）</li>
 *   <li>知识库统计（总文档/chunk/向量数/状态分布）</li>
 *   <li>重新向量化（embedding 服务升级后，对存量 chunk 重算向量）</li>
 * </ul>
 *
 * <h3>和现有 Service 的分工</h3>
 * <pre>
 *   KnowledgeBaseService       —— 一键初始化教学数据（硬编码 14 段）
 *   KnowledgeUploadService     —— 单文件上传解析向量化
 *   KnowledgeManagementService —— 本类，文档 CRUD + 统计 + 重建（本步骤新增）
 * </pre>
 * 三者操作同一组表（knowledge_document / knowledge_chunk），各司其职。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeManagementService {

    private final PgKnowledgeDocumentMapper documentMapper;
    private final PgKnowledgeChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;

    /**
     * 文档列表（含每个文档的 chunk 数）。
     *
     * <p>为什么要在 Service 层补 chunk 数而不是直接靠 document.chunkCount 字段：
     * chunkCount 是冗余字段，可能不准（部分失败时会更新但偶有遗漏）。
     * 管理页面要求"看到真实情况"，所以这里用 COUNT 实时统计。
     */
    public List<Map<String, Object>> listDocuments() {
        LambdaQueryWrapper<PgKnowledgeDocumentEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(PgKnowledgeDocumentEntity::getCreatedAt);
        List<PgKnowledgeDocumentEntity> docs = documentMapper.selectList(wrapper);

        return docs.stream().map(doc -> {
            // 实时统计每个文档的 chunk 数（更准）
            long actualChunks = countChunksByDocument(doc.getId());
            long vectorized = countVectorizedChunks(doc.getId());

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", doc.getId());
            m.put("title", doc.getTitle());
            m.put("sourceType", doc.getSourceType());
            m.put("status", doc.getStatus());
            m.put("fileSize", doc.getFileSize());
            m.put("chunkCount", doc.getChunkCount());       // 字段记录的（可能不准）
            m.put("actualChunks", actualChunks);            // 实时统计的
            m.put("vectorizedChunks", vectorized);          // 已向量化的
            m.put("createdAt", doc.getCreatedAt());
            return m;
        }).toList();
    }

    /**
     * 删除文档（级联删除其所有 chunk）。
     *
     * <p>DB 层 knowledge_chunk.document_id 外键带 ON DELETE CASCADE，
     * 所以 deleteById(document) 会自动连带删除该文档下所有 chunk。
     * 这是 DB 层保证的级联，不需要在 Java 里手动遍历删 chunk。
     *
     * <h3>为什么不在 Java 里手动删 chunk</h3>
     * <ul>
     *   <li>DB CASCADE 更可靠（不会因为 Java 代码漏删导致脏数据）</li>
     *   <li>一条 DELETE 触发 DB 内部级联，比 Java 循环删快得多</li>
     *   <li>事务一致性：要么全删成功，要么全不动</li>
     * </ul>
     *
     * @param documentId 文档 ID
     * @return 删除的 chunk 数（用于返回给前端确认）
     */
    @Transactional
    public Map<String, Object> deleteDocument(Long documentId) {
        PgKnowledgeDocumentEntity doc = documentMapper.selectById(documentId);
        if (doc == null) {
            throw new IllegalStateException("文档不存在: documentId=" + documentId);
        }

        // 删前统计（删了之后就查不到了）
        long chunkCount = countChunksByDocument(documentId);

        // 删文档 → DB CASCADE 自动删 chunk
        documentMapper.deleteById(documentId);

        log.info("文档已删除：documentId={}, title={}, 级联删除 chunk 数={}",
                documentId, doc.getTitle(), chunkCount);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", documentId);
        result.put("title", doc.getTitle());
        result.put("deletedChunks", chunkCount);
        result.put("success", true);
        return result;
    }

    /**
     * 知识库整体统计。
     *
     * <p>给管理后台/评测页面一个"知识库当前状态"的全局视图。
     */
    public Map<String, Object> getStats() {
        long totalDocs = documentMapper.selectCount(null);
        long totalChunks = chunkMapper.selectCount(null);

        // 按文档状态分组统计
        Map<String, Long> docsByStatus = new LinkedHashMap<>();
        for (String status : new String[]{"READY", "PARTIAL", "PROCESSING", "VECTORIZING", "FAILED"}) {
            LambdaQueryWrapper<PgKnowledgeDocumentEntity> w = new LambdaQueryWrapper<>();
            w.eq(PgKnowledgeDocumentEntity::getStatus, status);
            docsByStatus.put(status, documentMapper.selectCount(w));
        }

        // 已向量化 vs 待向量化 chunk 数
        long vectorized = countVectorizedChunksAll();
        long pending = totalChunks - vectorized;

        // 总存储大小（字节）
        LambdaQueryWrapper<PgKnowledgeDocumentEntity> w = new LambdaQueryWrapper<>();
        w.select(); // 全表
        List<PgKnowledgeDocumentEntity> all = documentMapper.selectList(null);
        long totalSize = all.stream()
                .mapToLong(d -> d.getFileSize() == null ? 0 : d.getFileSize())
                .sum();

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalDocuments", totalDocs);
        stats.put("totalChunks", totalChunks);
        stats.put("vectorizedChunks", vectorized);
        stats.put("pendingChunks", pending);
        stats.put("totalFileSize", totalSize);
        stats.put("documentsByStatus", docsByStatus);
        return stats;
    }

    /**
     * 重新向量化一个文档的所有 chunk。
     *
     * <h3>使用场景</h3>
     * <ul>
     *   <li>换了 Embedding 模型（如从 qwen 换到 bge），需要重算所有向量</li>
     *   <li>之前向量化部分失败（PARTIAL 状态），补做</li>
     *   <li>调了维度截断参数，需要重算</li>
     * </ul>
     *
     * <h3>事务说明</h3>
     * 和 KnowledgeUploadService 一样，慢速 Embedding 调用放在事务内会长时间占用连接
     * （学习阶段保持简单，生产应改异步任务）。
     *
     * @param documentId 文档 ID
     * @return 重新向量化的结果统计
     */
    @Transactional
    public Map<String, Object> revectorize(Long documentId) {
        PgKnowledgeDocumentEntity doc = documentMapper.selectById(documentId);
        if (doc == null) {
            throw new IllegalStateException("文档不存在: documentId=" + documentId);
        }

        LambdaQueryWrapper<PgKnowledgeChunkEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PgKnowledgeChunkEntity::getDocumentId, documentId)
               .eq(PgKnowledgeChunkEntity::getStatus, "active")
               .orderByAsc(PgKnowledgeChunkEntity::getChunkIndex);
        List<PgKnowledgeChunkEntity> chunks = chunkMapper.selectList(wrapper);

        if (chunks.isEmpty()) {
            throw new IllegalStateException("文档没有可向量化的 chunk: documentId=" + documentId);
        }

        // 状态机流转：READY/PARTIAL → VECTORIZING
        doc.setStatus("VECTORIZING");
        doc.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(doc);

        int ok = 0;
        int fail = 0;
        int dim = 0;
        long start = System.currentTimeMillis();

        for (PgKnowledgeChunkEntity chunk : chunks) {
            try {
                float[] vector = embeddingService.embedForStorage(chunk.getContent());
                dim = vector.length;
                String halfvecStr = HalfvecCodec.encode(vector);
                chunkMapper.updateEmbedding(chunk.getId(), halfvecStr);
                ok++;
            } catch (Exception e) {
                fail++;
                log.error("重新向量化失败：chunkId={}, 错误={}", chunk.getId(), e.getMessage());
            }
        }

        long cost = System.currentTimeMillis() - start;

        // 更新文档状态
        doc.setStatus(fail == 0 ? "READY" : "PARTIAL");
        if (fail > 0) {
            doc.setErrorMessage(fail + " 个 chunk 重新向量化失败");
        }
        doc.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(doc);

        log.info("重新向量化完成：documentId={}, chunks={}, ok={}, fail={}, dim={}, cost={}ms",
                documentId, chunks.size(), ok, fail, dim, cost);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", documentId);
        result.put("title", doc.getTitle());
        result.put("totalChunks", chunks.size());
        result.put("successCount", ok);
        result.put("failCount", fail);
        result.put("dimension", dim);
        result.put("status", doc.getStatus());
        result.put("costMs", cost);
        return result;
    }

    // ============================================================
    // 内部统计方法
    // ============================================================

    private long countChunksByDocument(Long documentId) {
        LambdaQueryWrapper<PgKnowledgeChunkEntity> w = new LambdaQueryWrapper<>();
        w.eq(PgKnowledgeChunkEntity::getDocumentId, documentId);
        return chunkMapper.selectCount(w);
    }

    private long countVectorizedChunks(Long documentId) {
        // embedding IS NOT NULL 表示已向量化
        // 注意：用自定义 SQL 更准（IS NOT NULL 判断），这里用 selectCount + wrapper
        LambdaQueryWrapper<PgKnowledgeChunkEntity> w = new LambdaQueryWrapper<>();
        w.eq(PgKnowledgeChunkEntity::getDocumentId, documentId)
         .isNotNull(PgKnowledgeChunkEntity::getEmbedding);
        return chunkMapper.selectCount(w);
    }

    private long countVectorizedChunksAll() {
        LambdaQueryWrapper<PgKnowledgeChunkEntity> w = new LambdaQueryWrapper<>();
        w.isNotNull(PgKnowledgeChunkEntity::getEmbedding);
        return chunkMapper.selectCount(w);
    }
}
