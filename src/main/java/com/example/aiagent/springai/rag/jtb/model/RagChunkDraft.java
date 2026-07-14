package com.example.aiagent.springai.rag.jtb.model;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 入库前的 chunk 草稿。
 *
 * <p>Transformer 只负责把 OCR 版面块转换成“应该入库的知识单元”，
 * 但不应该知道数据库实体、MyBatis 或 embedding 细节。这个 record 就是转换层和
 * 入库层之间的边界对象。</p>
 */
public record RagChunkDraft(
        String chunkType,
        String sectionNo,
        String sectionTitle,
        String sectionPath,
        String tableNo,
        String tableTitle,
        String interfaceCode,
        String url,
        String httpMethod,
        int pageStart,
        int pageEnd,
        String contentText,
        JsonNode contentRaw,
        JsonNode metadata
) {
}
