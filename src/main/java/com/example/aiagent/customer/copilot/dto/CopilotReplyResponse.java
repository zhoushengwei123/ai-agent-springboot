package com.example.aiagent.customer.copilot.dto;

import java.util.List;

/**
 * 推荐回复响应。
 *
 * @param suggestionId Copilot 建议 ID。
 * @param replyDraft 回复草稿正文。
 * @param confidence 置信度 0-1。
 * @param citations 引用的知识库来源列表。
 */
public record CopilotReplyResponse(
        Long suggestionId,
        String replyDraft,
        double confidence,
        List<Citation> citations
) {
    /** 单条引用来源。 */
    public record Citation(Long chunkId, String documentTitle, String sectionTitle, Double score, String citationText) {
    }
}
