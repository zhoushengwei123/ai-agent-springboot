package com.example.aiagent.customer.copilot.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 会话摘要请求。
 *
 * @param tenantId 租户边界。
 * @param conversationId 要摘要的会话 ID。
 * @param agentId 请求摘要的客服 ID。
 * @param messageLimit 纳入摘要的最近消息数，不传默认 20。
 */
public record CopilotSummaryRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotNull(message = "conversationId 不能为空") Long conversationId,
        Long agentId,
        Integer messageLimit
) {
}
