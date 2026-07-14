package com.example.aiagent.customer.approval.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 取消待审批动作的请求。
 *
 * <p>用于 {@code POST /api/v1/cs/pending-actions/{id}/cancel}。
 * 取消和拒绝的差异是「发起方」：取消通常由发起方主动撤回（用户改主意），
 * 拒绝由审批方驳回（主管不同意）。两者都会让动作进入终态、不再执行。</p>
 *
 * @param tenantId 租户 ID，多租户隔离边界。
 * @param operatorId 操作人 ID。
 * @param reason 取消原因，可为空。
 */
public record CancelActionRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        Long operatorId,

        String reason
) {
}
