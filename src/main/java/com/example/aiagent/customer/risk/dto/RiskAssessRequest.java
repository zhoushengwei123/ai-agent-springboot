package com.example.aiagent.customer.risk.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 风险判断请求（手动触发或 AgentGraph 内部调用）。
 *
 * @param tenantId 租户边界。
 * @param messageText 要判断的用户消息文本。
 * @param conversationId 可选会话 ID（落 risk_event 用）。
 * @param ticketId 可选工单 ID（落 risk_event 用）。
 */
public record RiskAssessRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotBlank(message = "messageText 不能为空") String messageText,
        Long conversationId,
        Long ticketId
) {
}
