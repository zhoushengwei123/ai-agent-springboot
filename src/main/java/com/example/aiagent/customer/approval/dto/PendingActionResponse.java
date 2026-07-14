package com.example.aiagent.customer.approval.dto;

/**
 * 待审批动作列表项响应。
 *
 * <p>用于 {@code GET /api/v1/cs/pending-actions} 列表接口。
 * 字段精简，避免把 request_payload 整块 JSONB 暴露到列表里。</p>
 *
 * @param pendingActionId 待审批单 ID。
 * @param businessActionId 业务动作 ID。
 * @param actionNo 业务动作编号。
 * @param actionType 动作类型。
 * @param actionStatus 业务动作状态。
 * @param approvalStatus 审批状态。
 * @param riskLevel 风险等级。
 * @param requiresApproval 是否需要人工审批。
 * @param conversationId 来源会话 ID，可为空。
 * @param ticketId 关联工单 ID，可为空。
 * @param approvalReason 审批原因。
 * @param expiresAt 过期时间（ISO 字符串），可为空。
 * @param createdAt 创建时间（ISO 字符串）。
 */
public record PendingActionResponse(
        Long pendingActionId,
        Long businessActionId,
        String actionNo,
        String actionType,
        String actionStatus,
        String approvalStatus,
        String riskLevel,
        boolean requiresApproval,
        Long conversationId,
        Long ticketId,
        String approvalReason,
        String expiresAt,
        String createdAt
) {
}
