package com.example.aiagent.token;

import com.example.aiagent.config.TokenBudgetProperties;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.List;
import java.util.Map;

/**
 * 全链路输入 Token 预算门禁。
 *
 * <p>本类不是“把文本粗暴截断”的工具。它先给出可观测预算快照；若上游已完成 RAG 限额、
 * 历史摘要和 Tool Result 裁剪仍然超预算，才在真正调用模型前失败。这样不会破坏
 * Tool Call 与 Tool Response 的配对协议，也不会悄悄丢失用户事实。</p>
 */
@Component
public class TokenBudgetManager {

    private static final int MESSAGE_ENVELOPE_TOKENS = 4;

    private final TokenBudgetProperties properties;
    private final TokenEstimator estimator;
    private final TokenUsageRecorder usageRecorder;

    public TokenBudgetManager(TokenBudgetProperties properties,
                              TokenEstimator estimator,
                              TokenUsageRecorder usageRecorder) {
        this.properties = properties;
        this.estimator = estimator;
        this.usageRecorder = usageRecorder;
    }

    /**
     * 检查手写 OpenAI-compatible messages 请求。
     *
     * @param operation 操作名，只用于低基数指标，例如 chat / agent / rag。
     * @param messages  将发送给模型的 role/content/tool 消息。
     * @param toolCount 本轮实际发送的工具数；每个工具额外预留 Schema Token。
     * @return 预算快照；超预算时抛出 413，不会请求 Provider。
     */
    public TokenBudgetSnapshot requireMapMessages(String operation,
                                                   List<? extends Map<?, ?>> messages,
                                                   int toolCount) {
        int messageTokens = 0;
        if (messages != null) {
            for (Map<?, ?> message : messages) {
                messageTokens += MESSAGE_ENVELOPE_TOKENS + estimator.estimateText(String.valueOf(message));
            }
        }
        return require(operation, messageTokens, reserveToolSchemaTokens(toolCount));
    }

    /**
     * 检查 Spring AI Prompt。ToolResponseMessage 要按真实 responseData 估算，避免只算空文本。
     */
    public TokenBudgetSnapshot requirePrompt(String operation, Prompt prompt) {
        int messageTokens = 0;
        if (prompt != null) {
            for (Message message : prompt.getInstructions()) {
                messageTokens += MESSAGE_ENVELOPE_TOKENS + estimateMessage(message);
            }
        }
        int toolCount = 0;
        if (prompt != null && prompt.getOptions() instanceof ToolCallingChatOptions options
                && options.getToolCallbacks() != null) {
            toolCount = options.getToolCallbacks().size();
        }
        return require(operation, messageTokens, reserveToolSchemaTokens(toolCount));
    }

    /** 读取配置的单次 Agent Run 累计预算。 */
    public int maxAgentRunTokens() {
        return properties.getMaxAgentRunTokens();
    }

    /**
     * 记录 OpenAI-compatible 响应 usage，并返回本次 Run 应累计的 Token 数。
     *
     * <p>Provider 不返回 usage 时返回“输入估算 + 输出预留”，不能把未知输出按 0 处理。</p>
     */
    public int recordOpenAiCompatibleUsage(String operation, JsonNode response, TokenBudgetSnapshot snapshot) {
        return usageRecorder.recordOpenAiCompatibleUsage(operation, response, snapshot);
    }

    /** 记录直接调用 Spring AI ChatModel 的真实 usage。 */
    public int recordSpringAiUsage(String operation, ChatResponse response, TokenBudgetSnapshot snapshot) {
        return usageRecorder.recordSpringAiUsage(operation, response, snapshot);
    }

    private TokenBudgetSnapshot require(String operation, int messageTokens, int toolReserveTokens) {
        int estimatedInput = messageTokens + toolReserveTokens;
        TokenBudgetSnapshot snapshot = new TokenBudgetSnapshot(
                operation,
                messageTokens,
                toolReserveTokens,
                estimatedInput,
                properties.effectiveInputBudget(),
                properties.getReservedOutputTokens(),
                estimatedInput > properties.effectiveInputBudget()
        );

        if (snapshot.exceeded() && properties.isEnabled()) {
            usageRecorder.recordBudgetRejected(snapshot);
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "模型输入上下文超过应用 Token 预算：estimated=" + snapshot.estimatedInputTokens()
                            + ", allowed=" + snapshot.allowedInputTokens()
                            + "。请缩短问题、减少上下文或拆分任务后重试。");
        }
        return snapshot;
    }

    private int estimateMessage(Message message) {
        if (message instanceof ToolResponseMessage toolResponseMessage) {
            return toolResponseMessage.getResponses().stream()
                    .mapToInt(response -> estimator.estimateText(response.responseData()))
                    .sum();
        }
        return estimator.estimateText(message == null ? null : message.getText());
    }

    private int reserveToolSchemaTokens(int toolCount) {
        return Math.max(0, toolCount) * properties.getToolSchemaReservePerTool();
    }
}
