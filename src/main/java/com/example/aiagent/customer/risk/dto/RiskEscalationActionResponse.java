package com.example.aiagent.customer.risk.dto;

/**
 * 主管处理风险升级的响应。
 *
 * @param escalationId 升级记录 ID。
 * @param escalationStatus 更新后的升级状态。
 * @param complaintCaseStatus 联动更新后的投诉状态。
 * @param message 给前端的提示。
 */
public record RiskEscalationActionResponse(
        Long escalationId,
        String escalationStatus,
        String complaintCaseStatus,
        String message
) {
}
