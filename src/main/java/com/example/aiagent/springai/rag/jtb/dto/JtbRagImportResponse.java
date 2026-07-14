package com.example.aiagent.springai.rag.jtb.dto;

/**
 * JTB OCR JSON 导入响应。
 *
 * <p>这些计数字段用于第一轮验收：如果 pageCount/blockCount 和 OCR 文件统计不一致，
 * 说明 Reader 有问题；如果 chunkCount/interfaceSpecCount/tableSchemaCount 不符合预期，
 * 说明切片策略需要调整；如果 embeddingCount 明显小于 chunkCount，则要检查 embedding 服务。</p>
 */
public record JtbRagImportResponse(
        String docKey,
        long documentId,
        int pageCount,
        int blockCount,
        int chunkCount,
        int interfaceSpecCount,
        int tableSchemaCount,
        int embeddingCount,
        int embeddingFailedCount,
        String status
) {
}
