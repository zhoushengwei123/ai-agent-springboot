package com.example.aiagent.customer.rag.dto;

import jakarta.validation.constraints.NotNull;

/**
 * Elasticsearch 知识库索引重建请求。
 *
 * <p>这个请求用于手动把 PostgreSQL 中某个租户、某个知识空间的 ACTIVE chunk
 * 重建到 Elasticsearch。它不携带文档正文；正文永远以 PostgreSQL 的
 * {@code cs_knowledge_chunk} 为准，ES 只是可重建的检索索引。</p>
 *
 * @param tenantId 当前租户 ID，来自 HTTP body，是 ES 索引重建的租户边界。
 * @param knowledgeSpaceId 知识空间 ID，来自 HTTP body，用于限定只同步一个知识库。
 */
public record ElasticsearchRebuildRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "knowledgeSpaceId 不能为空")
        Long knowledgeSpaceId
) {
}
