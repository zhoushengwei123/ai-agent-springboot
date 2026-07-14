package com.example.aiagent.customer.copilot.dto;

import java.util.List;

/**
 * 知识引用响应（纯检索结果）。
 *
 * @param suggestionId Copilot 建议 ID（KNOWLEDGE_REFERENCE 类型）。
 * @param hitStatus HIT / LOW_CONFIDENCE / NO_HIT。
 * @param answer RAG 生成的答案。
 * @param citations 引用来源列表。
 */
public record CopilotKnowledgeResponse(
        Long suggestionId,
        String hitStatus,
        String answer,
        List<Citation> citations
) {
    public record Citation(Long chunkId, String documentTitle, String sectionTitle, Double score, String citationText) {
    }
}
