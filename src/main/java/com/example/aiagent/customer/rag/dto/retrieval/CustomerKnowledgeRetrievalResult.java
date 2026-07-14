package com.example.aiagent.customer.rag.dto.retrieval;

import java.util.List;

/**
 * 客服 RAG 混合检索结果。
 *
 * <p>这个对象是 {@code CustomerKnowledgeHybridRetrievalService} 的返回值。
 * 它把最终可用于回答的候选、RRF 原始候选、命中状态和 trace 一起返回给上层
 * {@code CustomerKnowledgeRagService}。</p>
 */
public record CustomerKnowledgeRetrievalResult(
        /** 最终候选，已经过 RRF 和 Rerank 排序，可用于答案生成与 citation。 */
        List<CustomerKnowledgeRecallCandidate> finalCandidates,

        /** RRF 融合后的候选，用于 retrievedChunks 调试展示。 */
        List<CustomerKnowledgeRecallCandidate> rrfCandidates,

        /** HIT / LOW_CONFIDENCE / NO_HIT。 */
        String hitStatus,

        /** 本次检索策略，例如 HYBRID_RERANK。 */
        String retrievalStrategy,

        /** 完整检索 trace。 */
        CustomerKnowledgeRetrievalTrace trace
) {
}
