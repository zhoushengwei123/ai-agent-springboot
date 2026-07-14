package com.example.aiagent.customer.approval.dto;

/**
 * 待审批动作摘要，用于 Agent Chat 响应里展示本轮生成的动作。
 *
 * <p>这个对象和 {@link CreateActionResult} 字段接近，但面向的是接口响应的「列表」展示，
 * 不包含 {@code confirmToken}（令牌只在创建动作时返回一次，列表展示不需要再次暴露）。</p>
 *
 * @param pendingActionId 待审批单 ID。
 * @param businessActionId 业务动作 ID。
 * @param actionNo 业务动作编号。
 * @param actionType 动作类型。
 * @param actionStatus 动作状态，例如 PENDING_APPROVAL。
 * @param approvalStatus 审批状态，例如 PENDING。
 * @param riskLevel 风险等级。
 * @param requiresHumanApproval 是否必须人工审批。
 * @param summary 给前端展示的一句话摘要，例如「为订单 RO-000010 申请退货退款」。
 */
public record PendingActionSummary(
        Long pendingActionId,
        Long businessActionId,
        String actionNo,
        String actionType,
        String actionStatus,
        String approvalStatus,
        String riskLevel,
        boolean requiresHumanApproval,
        String summary
) {
}
