package com.example.aiagent.springai.rag.jtb.dto;

/**
 * JTB chunk 详情响应。
 *
 * <p>这个 DTO 用于 debug 接口，不面向最终用户。它会返回 contentRaw，
 * 方便核对某个 chunk 是否正确保留了原始 OCR table/html/bbox 等溯源信息。</p>
 */
public record JtbRagChunkDetailResponse(
        Long chunkId,
        String chunkType,
        String sectionNo,
        String sectionTitle,
        String tableNo,
        String tableTitle,
        String interfaceCode,
        String url,
        String httpMethod,
        Integer pageStart,
        Integer pageEnd,
        String contentText,
        String contentRaw,
        String metadata
) {
}
