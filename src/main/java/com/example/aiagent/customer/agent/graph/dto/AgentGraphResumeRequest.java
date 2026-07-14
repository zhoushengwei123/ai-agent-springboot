package com.example.aiagent.customer.agent.graph.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 阶段 5.7 AgentGraph 恢复请求（备用入口）。
 *
 * <p>正常情况下，图的恢复由 {@code BusinessActionExecutor} 在动作执行成功后自动回调
 * {@code AgentGraphService.resumeAfterApproval(pendingActionId)} 触发，<b>不需要前端手动调</b>。
 * 这个 DTO 对应的 {@code POST /api/v1/cs/agent/chat-graph/resume} 接口是<b>手动恢复入口</b>，
 * 用于：调试、补偿（自动回调失败时手动重试）、或前端主动查询恢复后的最终结果。</p>
 *
 * @param tenantId 租户边界。
 * @param pendingActionId 待确认动作 ID（通过它反查 business_action.agent_run_id 定位要恢复的图）。
 */
public record AgentGraphResumeRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "pendingActionId 不能为空")
        Long pendingActionId
) {
}
