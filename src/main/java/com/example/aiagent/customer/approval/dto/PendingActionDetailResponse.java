package com.example.aiagent.customer.approval.dto;

import java.util.List;
import java.util.Map;

/**
 * 待审批动作详情响应。
 *
 * <p>用于 {@code GET /api/v1/cs/pending-actions/{id}} 详情接口。
 * 比 {@link PendingActionResponse} 多出请求快照、响应快照和审计流水，
 * 让审批人（主管/客服）能完整看到动作参数和历史，从而决定是否放行。</p>
 *
 * @param pendingActionId 待审批单 ID。
 * @param businessActionId 业务动作 ID。
 * @param actionNo 业务动作编号。
 * @param actionType 动作类型。
 * @param actionStatus 业务动作状态。
 * @param approvalStatus 审批状态。
 * @param riskLevel 风险等级。
 * @param requiresApproval 是否需要人工审批。
 * @param conversationId 来源会话 ID。
 * @param ticketId 关联工单 ID。
 * @param customerId 客户 ID。
 * @param tenantId 租户 ID。
 * @param approvalReason 审批原因。
 * @param requestPayload 动作请求快照（已反序列化为 Map）。
 * @param responsePayload 动作响应快照（执行成功后才有值）。
 * @param errorMessage 失败原因，FAILED 时有值。
 * @param expiresAt 过期时间（ISO 字符串）。
 * @param createdAt 创建时间（ISO 字符串）。
 * @param audits 审计流水列表，按时间升序。
 */
public record PendingActionDetailResponse(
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
        Long customerId,
        Long tenantId,
        String approvalReason,
        Map<String, Object> requestPayload,
        Map<String, Object> responsePayload,
        String errorMessage,
        String expiresAt,
        String createdAt,
        List<AuditEntry> audits
) {
    /**
     * 审计流水单项。
     *
     * @param auditType 审计类型。
     * @param operatorType 操作人类型。
     * @param operatorId 操作人 ID。
     * @param auditSummary 审计摘要。
     * @param createdAt 审计时间（ISO 字符串）。
     */
    public record AuditEntry(
            String auditType,
            String operatorType,
            Long operatorId,
            String auditSummary,
            String createdAt
    ) {
    }
}
