package com.example.aiagent.token;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Spring AI 全局 Token Budget Advisor。
 *
 * <p>顺序放在 Retrieval 之后、Review 之前：这样它看到的是 RAG 已注入、Memory 已加载后的最终
 * Prompt，预算判断才有意义；同时它位于模型调用之前，超预算不会产生供应商费用。</p>
 */
@Component
public class TokenBudgetAdvisor implements CallAdvisor, StreamAdvisor {

    /** Advisor context 中的操作名；业务链路可覆盖，避免所有指标都叫 unknown。 */
    public static final String OPERATION = "token_budget.operation";

    private final TokenBudgetManager tokenBudgetManager;
    private final TokenUsageRecorder tokenUsageRecorder;

    public TokenBudgetAdvisor(TokenBudgetManager tokenBudgetManager,
                              TokenUsageRecorder tokenUsageRecorder) {
        this.tokenBudgetManager = tokenBudgetManager;
        this.tokenUsageRecorder = tokenUsageRecorder;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String operation = operationOf(request);
        TokenBudgetSnapshot snapshot = tokenBudgetManager.requirePrompt(operation, request.prompt());
        ChatClientResponse response = chain.nextCall(request);
        tokenUsageRecorder.recordSpringAiUsage(operation, response, snapshot);
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String operation = operationOf(request);
        TokenBudgetSnapshot snapshot = tokenBudgetManager.requirePrompt(operation, request.prompt());
        AtomicBoolean actualUsageRecorded = new AtomicBoolean(false);
        // 流式 Provider 通常只会在最后一个 chunk 附带 usage。这里一旦发现真实 usage 就只记录一次；
        // 如果整个流都没有 usage，完成时再记录保守估算，不能对每一个 chunk 重复累计。
        return chain.nextStream(request)
                .doOnNext(response -> {
                    if (hasUsage(response) && actualUsageRecorded.compareAndSet(false, true)) {
                        tokenUsageRecorder.recordSpringAiUsage(operation, response, snapshot);
                    }
                })
                .doOnComplete(() -> {
                    if (!actualUsageRecorded.get()) {
                        tokenUsageRecorder.recordOpenAiCompatibleUsage(operation, null, snapshot);
                    }
                });
    }

    @Override
    public String getName() {
        return "TokenBudgetAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 50;
    }

    private String operationOf(ChatClientRequest request) {
        Object value = request.context().get(OPERATION);
        return value instanceof String operation && !operation.isBlank() ? operation : "spring-ai-chat";
    }

    /** 判断当前 chunk 是否真的带有 Provider usage，避免 recorder 因缺失数据退化为估算后又继续扫描。 */
    private boolean hasUsage(ChatClientResponse response) {
        return response != null
                && response.chatResponse() != null
                && response.chatResponse().getMetadata() != null
                && response.chatResponse().getMetadata().getUsage() != null;
    }
}
