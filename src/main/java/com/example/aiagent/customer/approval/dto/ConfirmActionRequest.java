package com.example.aiagent.customer.approval.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 用户自助确认待审批动作的请求。
 *
 * <p>用于 {@code POST /api/v1/cs/pending-actions/{id}/confirm}。
 * 这是阶段 5.6 的「用户确认链路」入口：低风险动作允许用户单次确认直接放行；
 * 高风险动作（requiresApproval=true）会被 Service 拒绝，必须走 {@link ApproveActionRequest}。</p>
 *
 * <p>{@code confirmToken} 是防重放令牌：它在创建动作时一次性下发，确认时必须匹配。
 * 这避免了「别人拿到 pendingActionId 就能确认」的越权风险。</p>
 *
 * @param tenantId 租户 ID，多租户隔离边界。
 * @param confirmToken 单次确认令牌，来自创建动作时的返回。
 * @param operatorId 确认人 ID，通常是客户 ID。
 */
public record ConfirmActionRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotBlank(message = "confirmToken 不能为空")
        String confirmToken,

        Long operatorId
) {
}
