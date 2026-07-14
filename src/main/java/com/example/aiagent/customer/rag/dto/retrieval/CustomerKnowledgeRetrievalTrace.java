package com.example.aiagent.customer.rag.dto.retrieval;

import java.util.List;

/**
 * 客服 RAG 检索 trace。
 *
 * <p>这个对象负责记录一次 RAG 检索从向量召回、关键词召回、RRF 融合到 Rerank 的全过程。
 * 它不负责参与排序，也不负责写 citation；它是“可观测性快照”，用于接口响应和
 * {@code cs_knowledge_retrieval_log.trace_json} 落库。</p>
 */
public record CustomerKnowledgeRetrievalTrace(
        /** 本次实际执行的原问题和受预算 Multi-Query 变体，按执行顺序保留。 */
        List<String> retrievalQueries,

        /** 是否额外执行了 Exact Recall；仅表示通道启用，不泄露原始模型内部推理。 */
        boolean exactRecallUsed,

        /** 向量召回是否可用。 */
        boolean vectorAvailable,

        /** 向量召回不可用或降级时的原因。 */
        String vectorFallbackReason,

        /** 关键词召回是否可用。 */
        boolean keywordAvailable,

        /** 关键词召回不可用或降级时的原因。 */
        String keywordFallbackReason,

        /** Rerank 是否启用。 */
        boolean rerankEnabled,

        /** 本次实际使用的 Rerank provider。 */
        String rerankProvider,

        /** 向量召回耗时，单位毫秒。 */
        long vectorCostMs,

        /** ES 关键词召回耗时，单位毫秒。 */
        long keywordCostMs,

        /** RRF 融合耗时，单位毫秒。 */
        long rrfCostMs,

        /** Rerank 精排耗时，单位毫秒。 */
        long rerankCostMs,

        /** 向量召回候选摘要。 */
        List<CandidateTrace> vectorCandidates,

        /** 关键词召回候选摘要。 */
        List<CandidateTrace> keywordCandidates,

        /** RRF 融合候选摘要。 */
        List<CandidateTrace> rrfCandidates,

        /** Rerank 精排候选摘要。 */
        List<CandidateTrace> rerankCandidates
) {

    /**
     * 单条候选在 trace 中的摘要。
     *
     * @param chunkId chunk 主键。
     * @param rank 当前阶段排名。
     * @param score 当前阶段分数。
     * @param documentTitle 文档标题。
     * @param sectionTitle 章节标题。
     * @param preview 内容预览。
     */
    public record CandidateTrace(
            Long chunkId,
            Integer rank,
            Double score,
            String documentTitle,
            String sectionTitle,
            String preview
    ) {
    }
}
