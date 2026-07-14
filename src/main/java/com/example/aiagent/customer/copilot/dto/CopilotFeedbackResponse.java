package com.example.aiagent.customer.copilot.dto;

/**
 * Copilot 反馈响应。
 *
 * @param feedbackId 反馈记录 ID。
 * @param suggestionId 关联的建议 ID。
 * @param suggestionStatus 建议更新后的状态（ACCEPTED/EDITED/REJECTED）。
 * @param message 给前端的提示信息。
 */
public record CopilotFeedbackResponse(
        Long feedbackId,
        Long suggestionId,
        String suggestionStatus,
        String message
) {
}
