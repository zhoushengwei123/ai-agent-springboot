package com.example.aiagent.springai.rag;

import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.service.HybridSearchService;
import com.example.aiagent.springai.review.ReviewAdvisorContext;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Spring AI 版 RAG 检索 Advisor。
 *
 * <p>它接管手写 {@code RagChatService} 里"检索 + 拼上下文 + 注入 Prompt"这段编排，
 * 让 RAG 成为 ChatClient 调用链上的一个可插拔步骤。
 *
 * <h3>和手写版 RagChatService 的分工对比</h3>
 * <pre>
 * 手写版：
 *   Controller -> RagChatService.chat()
 *       -> HybridSearchService.searchWithTrace()
 *       -> 拼 RAG_SYSTEM_PROMPT
 *       -> RestClient 调模型
 *
 * Spring AI 版：
 *   Controller -> SpringAiRagChatService.chat()
 *       -> ChatClient.prompt()
 *       -> HybridRetrievalAdvisor.adviseCall()
 *           -> HybridSearchService.search()
 *           -> prompt.augmentSystemMessage(...)
 *       -> ChatModelCallAdvisor 调模型
 * </pre>
 *
 * <p>关键点：HybridSearchService 和 RerankService 没有被废弃，而是被包进 Advisor。
 * 这正是本阶段要理解的迁移方式：底层能力保留，编排位置从业务 Service 移到 Advisor 链。
 */
@Component
public class HybridRetrievalAdvisor implements CallAdvisor {

    /**
     * 默认 topK。业务层通常会从请求传入，这里只是兜底。
     */
    private static final int DEFAULT_TOP_K = 3;

    /**
     * RAG 注入模板。
     *
     * <p>和手写版保持同样的约束：只根据资料回答、无资料时诚实说明、必须说明引用来源。
     * 这保证 /api/chat/rag 和 /api/v2/rag/chat 的回答策略可对比。
     */
    private static final String RAG_SYSTEM_APPENDIX = """

            你现在处于 RAG 知识库问答模式，请严格遵守：
            1. 只根据下面的【参考资料】回答用户问题。
            2. 如果参考资料没有相关信息，回答"根据现有资料，未找到与您问题相关的信息。"。
            3. 不要使用模型自身知识补充，不要编造。
            4. 如果回答引用了资料，请说明引用了哪部分。

            【参考资料】：
            %s
            """;

    private final HybridSearchService hybridSearchService;

    public HybridRetrievalAdvisor(HybridSearchService hybridSearchService) {
        this.hybridSearchService = hybridSearchService;
    }

    /**
     * 请求进入模型前执行：检索知识库，并把资料追加到 system prompt。
     *
     * @param request 原始 ChatClient 请求
     * @param chain   后续 Advisor 链，最终会进入 ChatModelCallAdvisor 调模型
     * @return 模型响应，context 中附带 references，供业务层构造响应
     */
    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String question = resolveQuestion(request);
        int topK = resolveTopK(request);

        // 第 1 步：在 Advisor 内执行混合检索。
        // HybridSearchService 内部会做：向量召回 + 关键词召回 + RRF + Rerank。
        List<SearchResult> results = hybridSearchService.search(question, topK);

        // 第 2 步：把检索结果转换成 Prompt 里给模型看的文本。
        // 结果为空时也要注入一个明确的"无资料"信号，防止模型自由发挥。
        String contextText = results.isEmpty()
                ? "（无：本次检索没有找到与问题相关的资料）"
                : composeContext(results);

        // 第 3 步：增强 system prompt。
        // Prompt.augmentSystemMessage 是 Spring AI 2.0 提供的安全方式：
        //   - 如果已有 system，就追加内容；
        //   - 如果没有 system，就创建一个 system。
        // 这样不需要手动拆 messages，也避免破坏 Memory Advisor 已经注入的历史消息。
        Prompt augmentedPrompt = request.prompt()
                .augmentSystemMessage(String.format(RAG_SYSTEM_APPENDIX, contextText));

        ChatClientRequest augmentedRequest = request.mutate()
                .prompt(augmentedPrompt)
                .context(SpringAiRagAdvisorContext.INJECTED_CONTEXT, contextText)
                .context(SpringAiRagAdvisorContext.NO_CONTEXT, results.isEmpty())
                .build();

        // 第 4 步：继续执行后续 Advisor 和模型调用。
        ChatClientResponse response = chain.nextCall(augmentedRequest);

        // 第 5 步：把引用来源放入响应 context。
        // ChatClientResponse 是不可变 record，用 mutate() 复制并追加 context。
        return response.mutate()
                .context(SpringAiRagAdvisorContext.REFERENCES, toReferences(results))
                .context(SpringAiRagAdvisorContext.INJECTED_CONTEXT, contextText)
                .context(SpringAiRagAdvisorContext.NO_CONTEXT, results.isEmpty())
                // 第八阶段补充：把 RAG 事实透传给 ReviewAdvisor。
                // 这样最终输出门禁就不需要重新检索或猜测“本轮有没有来源”。
                .context(ReviewAdvisorContext.CHAIN_TYPE, "rag")
                .context(ReviewAdvisorContext.REQUIRE_REFERENCES, true)
                .context(ReviewAdvisorContext.REFERENCES, toReferences(results))
                .context(ReviewAdvisorContext.NO_CONTEXT, results.isEmpty())
                .context(ReviewAdvisorContext.USER_QUESTION, question)
                .build();
    }

    /**
     * Advisor 名称会出现在调试和观察链路中。
     */
    @Override
    public String getName() {
        return "HybridRetrievalAdvisor";
    }

    /**
     * 排序放在 Memory Advisor 之后、模型调用之前。
     *
     * <p>本 Advisor 不依赖 prompt 里是否已经注入历史，因为问题由 context 显式传入；
     * 但放在 Memory 之后更符合直觉：先还原对话输入，再做 RAG 增强，最后调模型。
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 100;
    }

    /**
     * 从 request.context 读取本轮问题。
     */
    private String resolveQuestion(ChatClientRequest request) {
        Object question = request.context().get(SpringAiRagAdvisorContext.QUESTION);
        if (question instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new IllegalArgumentException("缺少 RAG 检索问题：" + SpringAiRagAdvisorContext.QUESTION);
    }

    /**
     * 从 request.context 读取 topK，兼容 Integer/String 两种形式。
     */
    private int resolveTopK(ChatClientRequest request) {
        Object topK = request.context().get(SpringAiRagAdvisorContext.TOP_K);
        if (topK instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        if (topK instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s);
        }
        return DEFAULT_TOP_K;
    }

    /**
     * 拼接给模型看的资料文本。
     */
    private String composeContext(List<SearchResult> results) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < results.size(); i++) {
            SearchResult result = results.get(i);
            builder.append("[资料 ").append(i + 1).append("] ")
                    .append("(来源: ").append(result.getSource())
                    .append(", 相关度: ").append(String.format("%.4f", result.getSimilarity()))
                    .append(")\n")
                    .append(result.getContent());
            if (i < results.size() - 1) {
                builder.append("\n\n");
            }
        }
        return builder.toString();
    }

    /**
     * 把检索结果转换成 API 响应里的引用来源。
     */
    private List<RagChatResponse.Reference> toReferences(List<SearchResult> results) {
        return results.stream()
                .map(result -> new RagChatResponse.Reference(
                        result.getChunkId(),
                        truncate(result.getContent(), 100),
                        result.getSource(),
                        result.getSimilarity()))
                .toList();
    }

    private String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        return text.length() > maxLength ? text.substring(0, maxLength) + "..." : text;
    }
}
