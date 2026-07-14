package com.example.aiagent.customer.risk.dto;

/**
 * 风险事件列表项响应。
 *
 * @param riskEventId 风险事件 ID。
 * @param riskType 风险类型。
 * @param riskLevel 风险等级。
 * @param riskSource 判断来源。
 * @param riskSummary 风险摘要。
 * @param handledStatus 处理状态。
 * @param conversationId 会话 ID。
 * @param ticketId 工单 ID。
 * @param createdAt 创建时间。
 */
public record RiskEventResponse(
        Long riskEventId,
        String riskType,
        String riskLevel,
        String riskSource,
        String riskSummary,
        String handledStatus,
        Long conversationId,
        Long ticketId,
        String createdAt
) {
}
