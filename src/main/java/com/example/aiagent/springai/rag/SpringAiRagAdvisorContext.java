package com.example.aiagent.springai.rag;

/**
 * Spring AI RAG Advisor 的上下文键常量。
 *
 * <p>为什么单独放一个常量类：
 * Spring AI 2.0 的 Advisor 通过 {@code ChatClientRequest.context()} 在链路中传递临时数据。
 * 如果每个类都手写字符串 key，很容易出现拼写不一致，导致 Advisor 取不到 topK、
 * Service 取不到 references。集中成常量后，调用方和 Advisor 使用同一份协议。
 */
public final class SpringAiRagAdvisorContext {

    /**
     * 本次 RAG 要检索的问题。
     *
     * <p>正常等于用户当前问题。显式传这个字段，是为了避免 Advisor 去猜
     * {@code Prompt} 里最后一条 user message；当 Memory Advisor 也在链路里时，
     * prompt 里可能已经混入历史消息，显式上下文更稳定。
     */
    public static final String QUESTION = "springai.rag.question";

    /**
     * 本次检索 topK。
     */
    public static final String TOP_K = "springai.rag.topK";

    /**
     * Advisor 检索到的引用来源列表。
     */
    public static final String REFERENCES = "springai.rag.references";

    /**
     * Advisor 生成并注入到 system prompt 的资料文本。
     */
    public static final String INJECTED_CONTEXT = "springai.rag.injectedContext";

    /**
     * Advisor 是否因为检索无结果而只注入了"无资料"约束。
     */
    public static final String NO_CONTEXT = "springai.rag.noContext";

    private SpringAiRagAdvisorContext() {
    }
}
