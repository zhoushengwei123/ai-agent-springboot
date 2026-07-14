package com.example.aiagent.customer.approval.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 人工审批通过待审批动作的请求。
 *
 * <p>用于 {@code POST /api/v1/cs/pending-actions/{id}/approve}。
 * 这是阶段 5.6 的「人工审批链路」入口，高风险动作（requiresApproval=true）必须走这条。
 * 低风险动作也可以走这条（相当于主管主动接管），用户确认和主管审批对低风险动作效果相同。</p>
 *
 * <p>注意：本接口不需要 confirmToken，因为审批人身份由 supervisorId + 后续权限校验保证。
 * 阶段 5.6 先用 supervisorId 占位，后续接入 RBAC 时再补权限校验。</p>
 *
 * @param tenantId 租户 ID，多租户隔离边界。
 * @param supervisorId 审批主管 ID，会写入 cs_pending_action.approved_by 和审计。
 * @param comment 审批备注，可为空。
 */
public record ApproveActionRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "supervisorId 不能为空")
        Long supervisorId,

        String comment
) {
}
