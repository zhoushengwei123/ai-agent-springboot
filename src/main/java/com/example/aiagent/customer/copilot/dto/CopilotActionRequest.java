package com.example.aiagent.customer.copilot.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 下一步动作建议请求。
 *
 * @param tenantId 租户边界。
 * @param conversationId 会话 ID（用于读会话上下文）。
 * @param ticketId 可选工单 ID（用于读工单状态）。
 * @param agentId 客服 ID。
 */
public record CopilotActionRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        Long conversationId,
        Long ticketId,
        Long agentId
) {
}
