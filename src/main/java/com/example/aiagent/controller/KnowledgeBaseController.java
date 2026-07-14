package com.example.aiagent.controller;

import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.service.HybridSearchService;
import com.example.aiagent.service.KnowledgeBaseService;
import com.example.aiagent.service.VectorSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 知识库管理接口（PG 版，步骤 4 迁移）。
 *
 * 提供知识库的初始化和查询功能。
 * 初始化接口会把公司制度文本切片并做 Embedding（截断到 4000 维），写入 PostgreSQL pgvector。
 *
 * 调用顺序：
 * 1. POST /api/knowledge/init → 初始化知识库（约 30-60 秒，14 次 Embedding 调用）
 * 2. GET  /api/knowledge/chunks → 查看所有 chunk
 * 3. GET  /api/knowledge/chunks/{id} → 查看单个 chunk 详情
 *
 * 步骤 4 迁移点：
 *   - 返回类型从旧 MySQL 实体 KnowledgeChunkEntity 改成 PG 实体 PgKnowledgeChunkEntity
 *   - 检索底层从 MySQL JSON 内存遍历改成 pgvector HNSW
 */
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final VectorSearchService vectorSearchService;
    private final HybridSearchService hybridSearchService;

    /**
     * 初始化知识库数据。
     *
     * 会对 14 个公司制度文本分别调用 Embedding API（截断到 4000 维），约需 30-60 秒。
     * 支持重复调用（幂等），会先清理旧数据再重新初始化。
     */
    @PostMapping("/init")
    public Map<String, Object> initialize() {
        return knowledgeBaseService.initializeKnowledgeBase();
    }

    /**
     * 查看所有 chunk（不含向量数据）。
     */
    @GetMapping("/chunks")
    public List<PgKnowledgeChunkEntity> listChunks() {
        return knowledgeBaseService.listAllChunks();
    }

    /**
     * 查看单个 chunk 详情（含完整向量）。
     */
    @GetMapping("/chunks/{id}")
    public PgKnowledgeChunkEntity getChunkDetail(@PathVariable Long id) {
        return knowledgeBaseService.getChunkDetail(id);
    }

    /**
     * 向量检索测试接口。
     *
     * 输入一个查询文本，返回最相似的 topK 个 chunk。
     * 用于验证向量检索是否正常工作。
     *
     * 测试方法（Apifox）：
     *   POST http://127.0.0.1:8081/api/knowledge/search
     *   Body: { "query": "年假有几天", "topK": 3 }
     */
    @PostMapping("/search")
    public Map<String, Object> search(@RequestBody Map<String, Object> request) {
        String query = (String) request.getOrDefault("query", "");
        int topK = (int) request.getOrDefault("topK", 3);

        List<SearchResult> results = hybridSearchService.search(query, topK);

        return Map.of(
                "query", query,
                "topK", topK,
                "resultCount", results.size(),
                "results", results
        );
    }

    /**
     * 混合检索调试接口（带向量召回、关键词召回、RRF 融合明细）。
     *
     * 和 /search 的区别：
     *   /search        只返回混合检索 topK 结果
     *   /search/debug  返回 topK 结果 + vectorScores + keywordScores + hybridScores
     *
     * 测试方法：
     *   POST http://127.0.0.1:8081/api/knowledge/search/debug
     *   Body: { "query": "年假有几天", "topK": 3 }
     */
    @PostMapping("/search/debug")
    public Map<String, Object> searchDebug(@RequestBody Map<String, Object> request) {
        String query = (String) request.getOrDefault("query", "");
        int topK = (int) request.getOrDefault("topK", 3);

        HybridSearchService.SearchWithTrace result = hybridSearchService.searchWithTrace(query, topK);

        return Map.of(
                "query", query,
                "topK", topK,
                "embedCostMs", result.getEmbedCostMs(),
                "vectorSearchCostMs", result.getVectorSearchCostMs(),
                "keywordSearchCostMs", result.getKeywordSearchCostMs(),
                "totalSearchCostMs", result.getTotalSearchCostMs(),
                "topResults", result.getResults(),
                "trace", result.getTrace()
        );
    }

    /**
     * 纯向量检索调试接口。
     *
     * 步骤 5 后 /search/debug 已经改成混合检索，
     * 这个接口保留给你对比"只有向量"和"混合检索"的差异。
     */
    @PostMapping("/search/vector-debug")
    public Map<String, Object> vectorSearchDebug(@RequestBody Map<String, Object> request) {
        String query = (String) request.getOrDefault("query", "");
        int topK = (int) request.getOrDefault("topK", 3);

        VectorSearchService.SearchWithTrace result = vectorSearchService.searchWithTrace(query, topK);

        return Map.of(
                "query", query,
                "topK", topK,
                "embedCostMs", result.getEmbedCostMs(),
                "calcCostMs", result.getCalcCostMs(),
                "topResults", result.getResults(),
                "trace", result.getTrace()
        );
    }
}
