package com.example.aiagent.customer.approval.dto;

/**
 * 创建待审批动作的结果，回给「动作请求工具」并由工具序列化为 JSON 喂回模型。
 *
 * <p>这个结果的设计目标是让模型在最终回复里能清楚地告诉用户：
 * 「已经生成了一份待确认动作，编号是 XX，你需要通过 YY 方式确认」。
 * 同时 {@code requiresHumanApproval} / {@code canAutoConfirm} 让模型知道是否该提示「需要人工审批」。</p>
 *
 * @param pendingActionId 待审批单 ID（即 cs_pending_action.id）。
 * @param businessActionId 业务动作 ID（即 cs_business_action.id）。
 * @param actionNo 业务动作编号，给用户和客服沟通用的可读编号。
 * @param actionType 动作类型，回显。
 * @param riskLevel 风险等级，回显。
 * @param requiresHumanApproval 是否必须人工审批；true 时用户自助确认会被拒绝。
 * @param canAutoConfirm 是否允许用户单次确认；等价于 {@code !requiresHumanApproval}，单独列出方便模型读懂。
 * @param confirmToken 单次确认令牌；模型不应解读，仅告知用户「确认时需要提供」。
 * @param expiresAt 过期时间（ISO 字符串），超过该时间确认无效。
 * @param nextStep 给模型参考的下一步文案，例如「请告知用户确认编号并等待确认」。
 */
public record CreateActionResult(
        Long pendingActionId,
        Long businessActionId,
        String actionNo,
        String actionType,
        String riskLevel,
        boolean requiresHumanApproval,
        boolean canAutoConfirm,
        String confirmToken,
        String expiresAt,
        String nextStep
) {
}
