package com.example.aiagent.springai.rag.jtb.dto;

import java.util.List;

/**
 * JTB RAG debug 搜索响应。
 *
 * <p>这里的 answer 是“调试摘要”，不是最终 LLM 生成答案。第一阶段先验证切片与召回：
 * 如果召回的 chunk 正确，后续再接 ChatClient 生成答案才有意义。</p>
 */
public record JtbRagSearchResponse(
        String queryId,
        String answer,
        List<Citation> citations,
        List<RetrievedChunk> retrievedChunks
) {

    public record Citation(
            String chunkType,
            String sectionNo,
            String tableNo,
            Integer pageStart,
            Integer pageEnd
    ) {
    }

    public record RetrievedChunk(
            Long chunkId,
            double score,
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
            String contentRaw
    ) {
    }
}
