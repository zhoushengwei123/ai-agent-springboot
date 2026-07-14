package com.example.aiagent.customer.copilot.dto;

import java.util.List;

/**
 * 相似工单响应。
 *
 * @param sourceTicketId 当前工单 ID（源）。
 * @param matches 匹配到的历史工单列表，按相似度降序。
 */
public record CopilotSimilarTicketResponse(
        Long sourceTicketId,
        List<SimilarTicketMatch> matches
) {
    /**
     * 单条相似工单匹配。
     *
     * @param matchedTicketId 匹配到的历史工单 ID。
     * @param ticketNo 历史工单编号。
     * @param ticketType 工单类型。
     * @param ticketStatus 工单状态。
     * @param title 工单标题。
     * @param matchScore 相似度分数。
     * @param matchReason 匹配原因。
     */
    public record SimilarTicketMatch(
            Long matchedTicketId,
            String ticketNo,
            String ticketType,
            String ticketStatus,
            String title,
            double matchScore,
            String matchReason
    ) {
    }
}
