package com.example.aiagent.customer.approval.dto;

import java.util.Map;

/**
 * 动作执行结果响应。
 *
 * <p>用于确认/审批接口在「自动执行」分支的返回值。
 * 阶段 5.6 的策略是：低风险用户确认 → 立即执行并返回结果；
 * 高风险主管审批 → 立即执行并返回结果。这样调用方一次请求就能拿到最终业务结果。</p>
 *
 * @param businessActionId 业务动作 ID。
 * @param actionNo 业务动作编号。
 * @param actionType 动作类型。
 * @param actionStatus 执行后的最终状态，SUCCEEDED 或 FAILED。
 * @param result 执行结果快照（业务 Service 的返回值），失败时为空。
 * @param errorMessage 失败原因，成功时为空。
 */
public record ExecuteActionResult(
        Long businessActionId,
        String actionNo,
        String actionType,
        String actionStatus,
        Map<String, Object> result,
        String errorMessage
) {
}
