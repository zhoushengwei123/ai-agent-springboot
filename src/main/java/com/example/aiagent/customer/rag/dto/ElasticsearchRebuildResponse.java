package com.example.aiagent.customer.rag.dto;

/**
 * Elasticsearch 知识库索引重建响应。
 *
 * @param tenantId 租户 ID。
 * @param knowledgeSpaceId 知识空间 ID。
 * @param indexName 写入的 Elasticsearch 索引名。
 * @param indexedCount 成功写入或覆盖的 chunk 数量。
 * @param keywordAnalyzer 关键词字段使用的中文分词器。
 */
public record ElasticsearchRebuildResponse(
        Long tenantId,
        Long knowledgeSpaceId,
        String indexName,
        int indexedCount,
        String keywordAnalyzer
) {
}
