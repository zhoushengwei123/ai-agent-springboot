package com.example.aiagent.springai.review;

/**
 * 第八阶段 ReviewAdvisor 上下文 key 协议。
 *
 * <p>为什么单独收口成一个常量类：
 * ReviewAdvisor 不是一个孤立组件，它要和 RAG 链路、Agent 链路、评测链路共享上下文字段。
 * 如果把 key 字符串散落在多个 Service / Advisor / Controller 里，后面一旦改名就很难排查。
 *
 * <p>这类上下文本质上就是“Advisor 之间的协议”：
 * - 前置链路负责把事实写进去；
 * - ReviewAdvisor 负责读取这些事实并做最终输出门禁；
 * - 评测接口则可直接复用同一套上下文来做回归验证。
 */
public final class ReviewAdvisorContext {

    private ReviewAdvisorContext() {
    }

    /**
     * 当前链路类型。
     *
     * <p>取值示例：
     * - {@code rag}
     * - {@code approval-agent}
     * - {@code workflow}
     *
     * 用途：
     * 让 ReviewAdvisor 在日志、调试接口、评测报告里区分这次评审发生在哪条链路上。
     */
    public static final String CHAIN_TYPE = "springai.review.chainType";

    /**
     * 是否要求回答必须带引用来源。
     *
     * <p>典型场景：
     * - RAG 问答：必须要求引用来源
     * - 普通闲聊：通常不要求
     */
    public static final String REQUIRE_REFERENCES = "springai.review.requireReferences";

    /**
     * RAG 实际检索出的引用来源列表。
     *
     * <p>数据来源：第 4 阶段 {@code HybridRetrievalAdvisor}。
     * ReviewAdvisor 不重新查库，它只消费前面链路已经查出来的事实。
     */
    public static final String REFERENCES = "springai.review.references";

    /**
     * 本轮是否确实没有检索到资料。
     *
     * <p>如果是 true，说明模型应该诚实说“没查到资料”，而不是编一段带引用口吻的回答。
     */
    public static final String NO_CONTEXT = "springai.review.noContext";

    /**
     * 是否要求最终答案是合法 JSON。
     *
     * <p>第八阶段先通过 debug / verify 接口演示这类门禁，不强行改所有业务响应契约。
     */
    public static final String REQUIRE_JSON = "springai.review.requireJson";

    /**
     * 当前 run 是否仍存在未确认动作。
     *
     * <p>这是第八阶段“拦截未执行动作幻觉”的关键事实。
     * 只要这里是 true，而模型却说“已经发送通知/已经执行成功”，就要被拦下。
     */
    public static final String HAS_PENDING_ACTION = "springai.review.hasPendingAction";

    /**
     * 当前未确认动作的工具名。
     *
     * <p>先保留单个字段即可，因为当前项目的审批主链路一次只阻断一个高风险动作。
     */
    public static final String PENDING_TOOL_NAME = "springai.review.pendingToolName";

    /**
     * 当前未确认动作的确认提示。
     *
     * <p>门禁失败时可以把它拼到诚实兜底文本里，明确告诉前端“还差哪一步没确认”。</p>
     */
    public static final String PENDING_CONFIRM_MESSAGE = "springai.review.pendingConfirmMessage";

    /**
     * LLM-as-Judge 是否开启。
     *
     * <p>第八阶段默认把 LLM Judge 做成可开关增强，而不是所有请求都强依赖第二次模型调用。
     * 这样更适合学习阶段逐步验证规则门禁和二次评审的边界。
     */
    public static final String ENABLE_LLM_JUDGE = "springai.review.enableLlmJudge";

    /**
     * 本轮用户问题。
     *
     * <p>规则评审本身通常不需要问题原文，但 LLM Judge 评审时需要完整输入上下文。
     */
    public static final String USER_QUESTION = "springai.review.userQuestion";
}
