package com.example.aiagent.customer.approval.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 拒绝待审批动作的请求。
 *
 * <p>用于 {@code POST /api/v1/cs/pending-actions/{id}/reject}。
 * 拒绝后 business_action 进入 REJECTED 终态，不会再执行业务动作。</p>
 *
 * @param tenantId 租户 ID，多租户隔离边界。
 * @param operatorId 操作人 ID（用户或主管）。
 * @param reason 拒绝原因，必填，会写入审计。
 */
public record RejectActionRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        Long operatorId,

        @NotBlank(message = "reason 不能为空")
        String reason
) {
}
