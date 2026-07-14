package com.example.aiagent.token;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Token 真实用量与预算拒绝的统一观测出口。
 *
 * <p>职责边界：</p>
 * <ul>
 *   <li>把供应商响应里的 {@code usage}（或 Spring AI {@link Usage}）转换成 Micrometer Counter；</li>
 *   <li>供应商没有返回 usage 时，明确标记为 estimated，而不是伪造“真实用量”；</li>
 *   <li>不以 conversationId、用户 ID、原始 Prompt 作为 metric tag，避免高基数和隐私问题。</li>
 * </ul>
 */
@Slf4j
@Component
public class TokenUsageRecorder {

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public TokenUsageRecorder(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    /**
     * 记录请求因输入预算不足被拒绝的事件。
     *
     * @param snapshot 当前请求的预算快照。
     */
    public void recordBudgetRejected(TokenBudgetSnapshot snapshot) {
        increment("ai.token.budget.rejected", snapshot.operation(), 1D);
        log.warn("TokenBudget 拒绝请求：operation={}, estimatedInputTokens={}, allowedInputTokens={}, toolReserve={}",
                snapshot.operation(), snapshot.estimatedInputTokens(), snapshot.allowedInputTokens(),
                snapshot.reservedToolSchemaTokens());
    }

    /**
     * 记录 OpenAI-compatible 原始 JSON 响应中的 usage。
     *
     * <p>GLM OpenAI-compatible 响应通常使用 prompt_tokens / completion_tokens / total_tokens。
     * 若某个 Provider 没返回 usage，则只记录输入估算，日志会明确标注 estimated。</p>
     */
    public int recordOpenAiCompatibleUsage(String operation, JsonNode response, TokenBudgetSnapshot snapshot) {
        JsonNode usage = response == null ? null : response.path("usage");
        Integer prompt = positiveOrNull(usage, "prompt_tokens");
        Integer completion = positiveOrNull(usage, "completion_tokens");
        Integer total = positiveOrNull(usage, "total_tokens");

        if (prompt == null && completion == null && total == null) {
            increment("ai.token.usage.estimated.input", operation, snapshot.estimatedInputTokens());
            log.debug("模型未返回 usage，记录输入估算：operation={}, estimatedInputTokens={}",
                    operation, snapshot.estimatedInputTokens());
            // 估算值还要为输出预留预算，避免 Agent Run 在 Provider 不回 usage 时无限乐观。
            return snapshot.estimatedInputTokens() + snapshot.reservedOutputTokens();
        }
        recordActual(operation, prompt, completion, total);
        if (total != null) {
            return total;
        }
        return Math.max(0, prompt == null ? 0 : prompt) + Math.max(0, completion == null ? 0 : completion);
    }

    /**
     * 记录 Spring AI ChatClientResponse 的 usage。
     *
     * <p>Spring AI 将 Provider usage 映射进 ChatResponse Metadata；这是框架链路取得真实
     * prompt/completion token 的首选方式，不需要重新按字符猜测。</p>
     */
    public int recordSpringAiUsage(String operation, ChatClientResponse response, TokenBudgetSnapshot snapshot) {
        if (response == null || response.chatResponse() == null
                || response.chatResponse().getMetadata() == null
                || response.chatResponse().getMetadata().getUsage() == null) {
            increment("ai.token.usage.estimated.input", operation, snapshot.estimatedInputTokens());
            return snapshot.estimatedInputTokens() + snapshot.reservedOutputTokens();
        }
        Usage usage = response.chatResponse().getMetadata().getUsage();
        recordActual(operation, usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
        if (usage.getTotalTokens() != null) {
            return usage.getTotalTokens();
        }
        return Math.max(0, usage.getPromptTokens() == null ? 0 : usage.getPromptTokens())
                + Math.max(0, usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens());
    }

    /** 供直接使用 ChatModel 的显式 ReAct 循环记录 usage；语义与 ChatClient 路径保持一致。 */
    public int recordSpringAiUsage(String operation, ChatResponse response, TokenBudgetSnapshot snapshot) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            increment("ai.token.usage.estimated.input", operation, snapshot.estimatedInputTokens());
            return snapshot.estimatedInputTokens() + snapshot.reservedOutputTokens();
        }
        Usage usage = response.getMetadata().getUsage();
        recordActual(operation, usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
        if (usage.getTotalTokens() != null) {
            return usage.getTotalTokens();
        }
        return Math.max(0, usage.getPromptTokens() == null ? 0 : usage.getPromptTokens())
                + Math.max(0, usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens());
    }

    private void recordActual(String operation, Integer prompt, Integer completion, Integer total) {
        if (prompt != null && prompt >= 0) {
            increment("ai.token.usage.input", operation, prompt);
        }
        if (completion != null && completion >= 0) {
            increment("ai.token.usage.output", operation, completion);
        }
        if (total != null && total >= 0) {
            increment("ai.token.usage.total", operation, total);
        }
        log.debug("记录模型真实 usage：operation={}, promptTokens={}, completionTokens={}, totalTokens={}",
                operation, prompt, completion, total);
    }

    private Integer positiveOrNull(JsonNode usage, String field) {
        if (usage == null || usage.isMissingNode() || !usage.path(field).canConvertToInt()) {
            return null;
        }
        int value = usage.path(field).asInt();
        return value >= 0 ? value : null;
    }

    private void increment(String metricName, String operation, double amount) {
        meterRegistryProvider.ifAvailable(registry -> Counter.builder(metricName)
                .description("AI Token budget and usage metric")
                .tag("operation", normalizeOperation(operation))
                .register(registry)
                .increment(amount));
    }

    private String normalizeOperation(String operation) {
        return operation == null || operation.isBlank() ? "unknown" : operation;
    }
}
