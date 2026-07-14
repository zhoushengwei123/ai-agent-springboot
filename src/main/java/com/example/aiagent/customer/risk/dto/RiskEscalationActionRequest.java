package com.example.aiagent.customer.risk.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 主管处理风险升级的请求。
 *
 * @param escalationId 升级记录 ID（路径变量）。
 * @param tenantId 租户边界。
 * @param supervisorId 主管 ID。
 * @param action 动作：ACCEPT/RESOLVE/CANCEL。
 * @param comment 处理备注。
 */
public record RiskEscalationActionRequest(
        @NotNull(message = "escalationId 不能为空") Long escalationId,
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        Long supervisorId,
        @NotBlank(message = "action 不能为空") String action,
        String comment
) {
}
