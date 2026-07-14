package com.example.aiagent.springai.review;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 第八阶段核心：最终输出门禁 Advisor。
 *
 * <p>职责：
 * 1. 让模型先正常完成回答；
 * 2. 在回答真正返回给业务层之前，执行规则评审和可选的 LLM Judge；
 * 3. 如果发现高风险问题，就把原答案改写成“诚实兜底答案”。
 *
 * <p>为什么把 Review 放在最终输出前，而不是前置：
 * Reflection / Evaluation 的目标是“审输出”，
 * 所以必须先拿到候选答案，再决定是放行还是拦截。
 *
 * <p>为什么不直接抛异常：
 * 对用户来说，“模型回答有问题”不应该表现成 500。
 * 生产系统更合理的做法是：
 * - 对外返回诚实、可解释、不会误导用户的兜底文本；
 * - 对内把评审发现写进 context，供日志、调试接口、评测报告消费。
 */
@Component
public class ReviewAdvisor implements CallAdvisor, StreamAdvisor {

    /**
     * 把 Review 放在比较靠后的位置，确保：
     * - Memory / Retrieval / ToolCalling 等前置增强都已完成；
     * - 当前 Advisor 拿到的是“最终候选答案”。
     */
    private static final int REVIEW_ORDER = Ordered.LOWEST_PRECEDENCE - 10;

    /**
     * 评审结果放入 response.context() 的 key。
     */
    public static final String REVIEW_RESULT = "springai.review.result";

    private final RuleBasedReviewer ruleBasedReviewer;
    private final LlmJudgeReviewer llmJudgeReviewer;

    public ReviewAdvisor(RuleBasedReviewer ruleBasedReviewer,
                         LlmJudgeReviewer llmJudgeReviewer) {
        this.ruleBasedReviewer = ruleBasedReviewer;
        this.llmJudgeReviewer = llmJudgeReviewer;
    }

    /**
     * 同步链路评审入口。
     */
    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        return reviewAndRewrite(request, response);
    }

    /**
     * 流式链路评审入口。
     *
     * <p>当前项目第八阶段不做 token 级流中间态重写，而是等流式结果聚合成
     * ChatClientResponse 后再做最终门禁。
     * 这和第六阶段审批流的取舍一致：优先保证“最终行为正确、可解释”，
     * 而不是过早追求复杂的中间态控制。
     */
    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(request).map(response -> reviewAndRewrite(request, response));
    }

    @Override
    public String getName() {
        return "ReviewAdvisor";
    }

    @Override
    public int getOrder() {
        return REVIEW_ORDER;
    }

    /**
     * 第 8 阶段真正的输出门禁主逻辑。
     *
     * <p>执行顺序：
     * 1. 取出模型原始最终答案；
     * 2. 先跑规则评审；
     * 3. 若配置允许，再跑 LLM Judge；
     * 4. 只要存在 blocking finding，就改写最终答案；
     * 5. 无论是否改写，都把 ReviewResult 放到 context，供上层可观测和评测使用。
     */
    private ChatClientResponse reviewAndRewrite(ChatClientRequest request, ChatClientResponse response) {
        String answer = readAssistantText(response);
        Map<String, Object> mergedContext = mergeContext(request.context(), response.context());

        // 第 1 步：规则评审是第一道硬门槛。
        List<ReviewFinding> findings = new ArrayList<>(ruleBasedReviewer.review(answer, mergedContext));

        // 第 2 步：只有在开启开关时才做 LLM Judge，避免所有请求都多一次模型成本。
        String judgeSummary = null;
        if (Boolean.TRUE.equals(mergedContext.get(ReviewAdvisorContext.ENABLE_LLM_JUDGE))) {
            List<ReviewFinding> judgeFindings = llmJudgeReviewer.review(
                    String.valueOf(mergedContext.getOrDefault(ReviewAdvisorContext.USER_QUESTION, "")),
                    answer,
                    mergedContext
            );
            findings.addAll(judgeFindings);
            if (!judgeFindings.isEmpty()) {
                judgeSummary = judgeFindings.get(0).message();
            }
        }

        boolean blocking = findings.stream().anyMatch(ReviewFinding::blocking);
        ReviewResult reviewResult;
        if (blocking) {
            // 第 3 步：命中阻断规则时，不把错误原文继续放给用户，而是返回诚实兜底文本。
            // 这里不是“美化失败”，而是明确告诉用户：当前链路还缺事实，系统不会伪造完成态。
            String fallbackAnswer = buildFallbackAnswer(findings, mergedContext);
            reviewResult = ReviewResult.rejected(fallbackAnswer, List.copyOf(findings), judgeSummary);
            return rewriteResponse(response, fallbackAnswer, reviewResult);
        }

        reviewResult = ReviewResult.approved(List.copyOf(findings), judgeSummary);
        return response.mutate()
                .context(REVIEW_RESULT, reviewResult)
                .build();
    }

    /**
     * 用诚实兜底答案改写最终响应。
     */
    private ChatClientResponse rewriteResponse(ChatClientResponse response,
                                               String fallbackAnswer,
                                               ReviewResult reviewResult) {
        AssistantMessage original = response.chatResponse().getResult().getOutput();
        AssistantMessage rewrittenAssistant = AssistantMessage.builder()
                .content(fallbackAnswer)
                .properties(original == null ? Map.of() : original.getMetadata())
                .toolCalls(original == null ? List.of() : original.getToolCalls())
                .build();

        ChatResponse rewrittenChatResponse = ChatResponse.builder()
                .from(response.chatResponse())
                .generations(List.of(new Generation(rewrittenAssistant,
                        response.chatResponse().getResult().getMetadata())))
                .build();

        return response.mutate()
                .chatResponse(rewrittenChatResponse)
                .context(REVIEW_RESULT, reviewResult)
                .build();
    }

    /**
     * 构造诚实兜底答案。
     *
     * <p>原则：
     * - 不把内部规则编码暴露给终端用户；
     * - 但要明确告诉用户“为什么现在不能把动作当成已完成”；
     * - 有待确认动作时，优先把确认提示暴露出来，方便前端直接引导下一步。
     */
    private String buildFallbackAnswer(List<ReviewFinding> findings, Map<String, Object> context) {
        boolean hasPending = Boolean.TRUE.equals(context.get(ReviewAdvisorContext.HAS_PENDING_ACTION));
        if (hasPending) {
            Object confirmMessage = context.get(ReviewAdvisorContext.PENDING_CONFIRM_MESSAGE);
            if (confirmMessage != null) {
                return "当前高风险动作还未完成确认，我不能把它当成已执行。"
                        + "请先完成确认后再继续。"
                        + "\n确认提示：" + confirmMessage;
            }
            return "当前高风险动作还未完成确认，我不能把它当成已执行。请先完成确认后再继续。";
        }

        for (ReviewFinding finding : findings) {
            if ("RAG_REFERENCE_MISSING".equals(finding.code())) {
                return "当前回答缺少可追溯的资料来源说明。为了避免无依据回答，请重新检查引用来源后再输出。";
            }
            if ("INVALID_JSON_OUTPUT".equals(finding.code())) {
                return "当前回答没有满足约定的 JSON 输出格式。为了避免下游解析失败，请重新生成合法 JSON。";
            }
        }

        return "当前回答未通过最终质量门禁。为了避免误导用户，系统没有直接返回未经校验的结果。";
    }

    private String readAssistantText(ChatClientResponse response) {
        if (response == null || response.chatResponse() == null || response.chatResponse().getResult() == null) {
            return "";
        }
        AssistantMessage assistantMessage = response.chatResponse().getResult().getOutput();
        return assistantMessage == null ? "" : assistantMessage.getText();
    }

    private Map<String, Object> mergeContext(Map<String, Object> requestContext, Map<String, Object> responseContext) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (requestContext != null) {
            merged.putAll(requestContext);
        }
        if (responseContext != null) {
            merged.putAll(responseContext);
        }
        return merged;
    }
}
