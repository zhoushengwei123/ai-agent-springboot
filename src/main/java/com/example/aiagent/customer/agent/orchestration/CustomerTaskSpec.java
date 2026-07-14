package com.example.aiagent.customer.agent.orchestration;

import java.util.List;
import java.util.Map;

/**
 * 一个可独立路由、执行和审计的客服子任务。
 *
 * <p>它是 MultiIntentPlanner 与后续 Dispatcher/Executor 的稳定协议。Planner 负责填写语义字段，
 * Dispatcher 负责填写 {@code agentRole/toolNames}，执行节点只允许更新状态和结果，避免每个节点
 * 各自发明一套 Map key。</p>
 *
 * @param taskId 后端生成的本轮唯一任务 ID，不接受模型自定义。
 * @param originalIndex 用户诉求的原始顺序，最终回答必须按它排序而不是按并发完成顺序。
 * @param sourceSpan 触发本任务的用户原文片段，用于完整性核对。
 * @param taskType 受控任务类型。
 * @param agentRole 后端确定性分配的领域 Agent；规划阶段可以是 UNASSIGNED。
 * @param normalizedQuery 给该子任务执行器的规范化问题。
 * @param requiredSlots 执行前必须具备的上下文字段，例如 orderNo。
 * @param businessKeys 后端校验后的业务键；订单号只能来自 allowedOrderNos。
 * @param requiresApproval 是否属于只能提议、必须人工确认的动作任务。
 * @param confidence Planner 对该拆分的置信度，后端会限制在 0～1。
 * @param status 当前任务状态。
 * @param toolNames Dispatcher 下发的工具白名单，只用于观测；真正执行仍使用 ToolCallback 白名单。
 * @param planningReason 为什么形成这个任务，供 trace/debug 使用。
 */
public record CustomerTaskSpec(
        String taskId,
        int originalIndex,
        String sourceSpan,
        CustomerTaskType taskType,
        CustomerAgentRole agentRole,
        String normalizedQuery,
        List<String> requiredSlots,
        Map<String, String> businessKeys,
        boolean requiresApproval,
        double confidence,
        CustomerTaskStatus status,
        List<String> toolNames,
        String planningReason
) {
}
