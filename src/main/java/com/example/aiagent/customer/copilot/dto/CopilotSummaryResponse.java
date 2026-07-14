package com.example.aiagent.customer.copilot.dto;

import java.util.List;

/**
 * 会话摘要响应。
 *
 * @param suggestionId Copilot 建议 ID（cs_copilot_suggestion）。
 * @param conversationId 会话 ID。
 * @param summaryText 摘要正文。
 * @param keyIntents 关键意图列表。
 * @param riskSummary 风险摘要。
 */
public record CopilotSummaryResponse(
        Long suggestionId,
        Long conversationId,
        String summaryText,
        List<String> keyIntents,
        String riskSummary
) {
}
