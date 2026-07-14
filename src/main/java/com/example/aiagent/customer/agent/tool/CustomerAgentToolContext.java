package com.example.aiagent.customer.agent.tool;

import java.util.List;

/**
 * 阶段 5.5 客服 Agent 工具调用上下文。
 *
 * <p>这个上下文不暴露给模型，而是由后端在调用 ChatClient 前写入 ThreadLocal。
 * 这样 {@code @Tool} 方法可以读取 tenantId、customerId、conversationId、knowledgeSpaceId、allowedOrderNos 等安全上下文，
 * 但模型无法通过工具参数伪造租户或客户身份。</p>
 *
 * <p>为什么不用模型传 tenantId：
 * Tool Calling 的参数来自模型输出，模型输出永远不能作为权限边界。
 * 多租户系统必须由后端控制租户上下文，否则用户一句“帮我查 tenantId=2 的订单”就可能越权。</p>
 *
 * <p>为什么要有 allowedOrderNos：
 * 大模型可能在上下文不足时猜一个看起来合理的订单号。
 * 订单、物流、退款资格属于用户私域数据，工具层不能只校验“格式像不像订单号”，
 * 还必须校验“这个订单号是否由当前请求显式提供”。</p>
 *
 * <p>阶段 5.6 扩展（只增不删）：
 * 新增 {@code riskLevel} 和 {@code customerName} 字段，供动作请求工具（{@code CustomerAgentActionTools}）使用。
 * 5.5 的旧调用方仍然可用，因为提供了 {@link #forReadOnly} 兼容工厂方法，
 * 且 {@code riskLevel}/{@code customerName} 在只读场景下传 null 不会影响 5.5 已验收行为。</p>
 */
public final class CustomerAgentToolContext {

    private static final ThreadLocal<Context> CONTEXT_HOLDER = new ThreadLocal<>();

    private CustomerAgentToolContext() {
    }

    /**
     * 写入当前线程工具上下文。
     *
     * <p>调用时机：CustomerAgentToolCallingService 调 ChatClient 前。
     * context 是当前 HTTP 请求已经校验过的安全上下文。
     * 副作用：写入 ThreadLocal，必须在 finally 中 clear，避免线程复用导致上下文泄漏。</p>
     */
    public static void set(Context context) {
        CONTEXT_HOLDER.set(context);
    }

    /**
     * 读取当前线程工具上下文。
     *
     * <p>调用时机：每个 {@code @Tool} 方法执行时。
     * 返回值是当前安全上下文；如果为空，说明工具被错误地脱离 agent/chat 调用。</p>
     */
    public static Context require() {
        Context context = CONTEXT_HOLDER.get();
        if (context == null) {
            throw new IllegalStateException("CustomerAgentToolContext 未初始化，禁止脱离 agent/chat 调用客服工具");
        }
        return context;
    }

    /**
     * 清理当前线程工具上下文。
     *
     * <p>调用时机：CustomerAgentToolCallingService 的 finally 块。
     * 副作用：清理 ThreadLocal，防止 Tomcat 线程复用时把上一个用户的 tenantId 泄漏给下一个请求。</p>
     */
    public static void clear() {
        CONTEXT_HOLDER.remove();
    }

    /**
     * 阶段 5.5 只读场景的兼容工厂方法。
     *
     * <p>调用时机：阶段 5.5 的 {@code CustomerAgentToolCallingService} 在不改造原有 Context 构造的前提下，
     * 通过这个工厂构造一个 riskLevel/customerName 都为 null 的上下文。
     * 这样 5.5 已验收代码不需要大改，又能复用同一个 Context 类型。</p>
     *
     * @param tenantId 当前租户 ID。
     * @param customerId 当前客户 ID。
     * @param conversationId 当前会话 ID。
     * @param knowledgeSpaceId 当前知识库空间 ID。
     * @param topK RAG topK。
     * @param minSimilarity RAG 低置信度阈值。
     * @param allowedOrderNos 当前请求显式授权的订单号列表。
     * @return 只读场景使用的 Context（riskLevel/customerName 为 null）。
     */
    public static Context forReadOnly(Long tenantId,
                                      Long customerId,
                                      Long conversationId,
                                      Long knowledgeSpaceId,
                                      Integer topK,
                                      Double minSimilarity,
                                      List<String> allowedOrderNos) {
        return new Context(tenantId, customerId, conversationId, knowledgeSpaceId,
                topK, minSimilarity, allowedOrderNos, null, null, null);
    }

    /**
     * 工具调用安全上下文。
     *
     * @param tenantId 当前租户 ID，由后端校验。
     * @param customerId 当前客户 ID，由后端校验。
     * @param conversationId 当前会话 ID，由后端创建或校验。
     * @param knowledgeSpaceId 当前知识库空间 ID。
     * @param topK RAG topK。
     * @param minSimilarity RAG 低置信度阈值。
     * @param allowedOrderNos 当前请求显式授权给模型使用的订单号列表，来自 request.orderNo 或 messageText 抽取结果。
     * @param riskLevel 当前会话风险等级（NONE/LOW/MEDIUM/HIGH/CRITICAL），来自阶段 2 意图识别；
     *                  阶段 5.6 动作请求工具会用它做风险覆盖；只读场景下可为 null。
     * @param customerName 当前客户名（用于发券等动作摘要展示）；只读场景下可为 null。
     * @param agentRunId 当前 AgentGraph 的 runId（阶段 5.7 新增）；
     *                   动作请求工具把它写入 pending_action payload，BusinessActionService 创建动作时
     *                   读它写入 cs_business_action.agent_run_id，这样审批通过后能回调图恢复；
     *                   非 AgentGraph 场景（5.6 /chat-with-actions）下为 null。
     */
    public record Context(
            Long tenantId,
            Long customerId,
            Long conversationId,
            Long knowledgeSpaceId,
            Integer topK,
            Double minSimilarity,
            List<String> allowedOrderNos,
            String riskLevel,
            String customerName,
            Long agentRunId
    ) {
    }
}
