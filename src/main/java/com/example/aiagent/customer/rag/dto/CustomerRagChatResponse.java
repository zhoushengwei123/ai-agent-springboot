package com.example.aiagent.customer.rag.dto;

import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRetrievalTrace;

import java.util.List;

/**
 * 客服知识库问答响应。
 *
 * <p>这个响应强制包含 citations。只要 hitStatus 是 HIT，就必须能看到引用来源；
 * 如果是 LOW_CONFIDENCE 或 NO_HIT，answer 必须是兜底话术，不能编造答案。</p>
 *
 * @param answer 回答正文。
 * @param hitStatus HIT、LOW_CONFIDENCE、NO_HIT。
 * @param queryId 检索日志 queryId。
 * @param userMessageId 写入会话时的用户消息 ID；无会话问答为空。
 * @param aiMessageId 写入会话时的 AI 消息 ID；无会话问答为空。
 * @param citations 引用来源列表。
 * @param retrievedChunks 召回 chunk 摘要。
 * @param trace 混合检索 trace，包含 vector、keyword、RRF、Rerank 各阶段候选和降级原因。
 */
public record CustomerRagChatResponse(
        String answer,
        String hitStatus,
        String queryId,
        Long userMessageId,
        Long aiMessageId,
        List<Citation> citations,
        List<RetrievedChunk> retrievedChunks,
        CustomerKnowledgeRetrievalTrace trace
) {

    /**
     * 引用来源 DTO。
     *
     * @param chunkId chunk ID。
     * @param documentTitle 文档标题。
     * @param sectionTitle 章节标题。
     * @param pageStart 起始页。
     * @param pageEnd 结束页。
     * @param score 相似度分数。
     * @param citationText 引用片段。
     */
    public record Citation(
            Long chunkId,
            String documentTitle,
            String sectionTitle,
            Integer pageStart,
            Integer pageEnd,
            Double score,
            String citationText
    ) {
    }

    /**
     * 召回 chunk 摘要 DTO。
     *
     * @param chunkId chunk ID。
     * @param stableChunkKey 稳定 chunk key。
     * @param chunkType chunk 类型。
     * @param score 相似度分数。
     * @param contentPreview 内容预览。
     */
    public record RetrievedChunk(
            Long chunkId,
            String stableChunkKey,
            String chunkType,
            Double score,
            String contentPreview
    ) {
    }
}
