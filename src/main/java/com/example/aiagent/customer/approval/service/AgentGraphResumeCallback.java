package com.example.aiagent.customer.approval.service;

/**
 * AgentGraph 恢复回调接口（阶段 5.7 新增）。
 *
 * <p>这个接口用于解耦 {@link BusinessActionExecutor}（5.6 审批执行器）和
 * {@code CustomerServiceAgentGraphService}（5.7 AgentGraph 编排），避免循环依赖。</p>
 *
 * <p>调用时机：{@link BusinessActionExecutor#approveAndExecute} 在动作执行成功后，
 * 检查 business_action 是否关联了 agent_run_id；如果关联了，就调用本回调触发图恢复。</p>
 *
 * <p>实现方：{@code CustomerServiceAgentGraphService} 实现本接口，
 * 在 {@link #onActionSucceeded(Long)} 里执行 updateState + invoke(null) 恢复图。
 * {@link BusinessActionExecutor} 通过 {@code @Lazy Optional<AgentGraphResumeCallback>} 注入，
 * 这样：
 * <ul>
 *   <li>5.6 场景（/chat-with-actions）下没有 AgentGraph bean，Optional 为空，回调被跳过。</li>
 *   <li>5.7 场景（/chat-graph）下 Optional 有值，回调触发图恢复。</li>
 *   <li>循环依赖由 @Lazy 破解（Spring 在第一次使用时才创建代理）。</li>
 * </ul>
 * </p>
 */
@FunctionalInterface
public interface AgentGraphResumeCallback {

    /**
     * 动作执行成功后触发 AgentGraph 恢复。
     *
     * <p>实现方应：
     * <ol>
     *   <li>从 pendingActionId 反查 business_action.agent_run_id。</li>
     *   <li>如果 agent_run_id 为 null（非 AgentGraph 场景），直接返回。</li>
     *   <li>否则执行 updateState + invoke(null) 恢复图，让图从 ApprovalGate 继续走完剩余节点。</li>
     * </ol>
     * </p>
     *
     * <p>异常处理：实现方应自行 catch 异常并记录日志，<b>不要向上抛</b>，
     * 因为回调失败不应影响主流程（动作已经执行成功了，图恢复失败可以手动重试）。</p>
     *
     * @param pendingActionId 刚确认/审批通过的待审批动作 ID。
     */
    void onActionSucceeded(Long pendingActionId);
}
