package com.example.aiagent.customer.copilot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Copilot 反馈请求（采纳/编辑/拒绝）。
 *
 * @param suggestionId 要反馈的建议 ID。
 * @param tenantId 租户边界。
 * @param agentId 客服 ID。
 * @param feedbackType ACCEPTED / EDITED / REJECTED。
 * @param editedText 编辑后的文本（EDITED 时必填）。
 * @param reason 拒绝或修改原因。
 */
public record CopilotFeedbackRequest(
        @NotNull(message = "suggestionId 不能为空") Long suggestionId,
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        Long agentId,
        @NotBlank(message = "feedbackType 不能为空") String feedbackType,
        String editedText,
        String reason
) {
}
