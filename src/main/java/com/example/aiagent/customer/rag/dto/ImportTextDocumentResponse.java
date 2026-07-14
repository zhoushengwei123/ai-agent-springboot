package com.example.aiagent.customer.rag.dto;

/**
 * 文本文档导入响应。
 *
 * <p>用于返回本次导入对应的文档、版本、chunk、embedding 数，以及是否激活。
 * 这些字段是排查 RAG 导入链路最关键的状态，不应该只返回一个 documentId。</p>
 */
public record ImportTextDocumentResponse(
        Long tenantId,
        Long knowledgeSpaceId,
        Long documentId,
        Long documentVersionId,
        Integer versionNo,
        String sourceHash,
        Integer chunkCount,
        Integer embeddingCount,
        String versionStatus,
        Boolean activated
) {
}
