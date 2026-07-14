package com.example.aiagent.springai.advisor;

/**
 * ApprovalRequiredAdvisor 上下文键常量。
 *
 * <p>为什么集中成常量类：
 * 第六阶段的 Spring AI Human Approval 链路，需要在 Service 和 Advisor 之间通过
 * ChatClientRequest.context() 传递少量运行时信息，例如 conversationId、agentRunId。
 * 如果在两边直接手写字符串：
 * - 很容易拼错，导致 Advisor 读不到值；
 * - 后续重构时不方便全局搜索；
 * - 学习文档里也不容易把“这就是一份协议”讲清楚。
 *
 * 所以这里把上下文 key 明确收敛成一份“内部协议”常量。</p>
 */
public final class ApprovalRequiredAdvisorContext {

    /** 当前对话的 conversationId，创建 pending_action 时要落库。 */
    public static final String CONVERSATION_ID = "approval.conversationId";

    /** 当前 Spring AI Agent 对应的 agent_run.id，阻断时要把 pending_action 关联到它。 */
    public static final String AGENT_RUN_ID = "approval.agentRunId";

    private ApprovalRequiredAdvisorContext() {
    }
}
