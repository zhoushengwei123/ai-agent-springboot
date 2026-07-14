package com.example.aiagent.springai.agent;

import com.example.aiagent.agent.tool.ToolRiskLevel;
import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.token.TokenBudgetSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Spring AI 版 ReAct 循环执行器（第 5 阶段核心）。
 *
 * <p>职责：
 * 用 Spring AI 的 ChatModel、Message、ToolCallback、ToolResponseMessage 重写手写版
 * AgentExecutor 的核心循环。它不再手写 OpenAI JSON 请求体，也不再手动拼
 * role=tool 的 Map，而是使用 Spring AI 2.0 的类型体系表达同一件事。</p>
 *
 * <p>和 ToolCallingAdvisor 的关系：
 * Spring AI 默认可以用 ToolCallingAdvisor 自动完成“模型返回 tool_calls → 执行工具
 * → 把工具结果喂回模型 → 再次调用模型”的循环。但自动循环会把中间步骤藏起来，
 * 本项目第 5 阶段的学习目标是 trace 和 stopReason，所以这里把 Advisor 隐式做的事
 * 展开成显式 for 循环：每一轮都能记录 AgentStep、落 agent_step 表、保留 maxIterations
 * 安全阀。</p>
 *
 * <p>设计边界：
 * - 本类负责循环、工具分发、Message 追加、stopReason。
 * - 本类不负责创建会话、不负责保存 agent_run、不负责创建 pending_action。
 * - 动作型工具通过 SpringAiActionToolHandler 回调交给 Service 层。</p>
 */
@Slf4j
@Component
public class SpringAiReActExecutor {

    /** 和手写 AgentExecutor 保持一致：finish 是模型显式收尾信号。 */
    public static final String FINISH_TOOL = "finish";

    private final ChatModel chatModel;
    private final AgentProperties agentProperties;
    /** 与手写链路共用的主模型输出上限，避免 Spring AI 路径出现第二套硬编码预算。 */
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;
    private final ToolRegistry toolRegistry;
    private final com.example.aiagent.agent.tool.ToolGateway toolGateway;
    /** 显式 ChatModel 循环不会经过 ChatClient Advisor，因此必须在 Executor 内接入 Token Budget。 */
    private final TokenBudgetManager tokenBudgetManager;

    public SpringAiReActExecutor(ChatModel chatModel,
                                 AgentProperties agentProperties,
                                 ChatModelProperties chatModelProperties,
                                 ObjectMapper objectMapper,
                                 ToolRegistry toolRegistry,
                                 com.example.aiagent.agent.tool.ToolGateway toolGateway,
                                 TokenBudgetManager tokenBudgetManager) {
        this.chatModel = chatModel;
        this.agentProperties = agentProperties;
        this.chatModelProperties = chatModelProperties;
        this.objectMapper = objectMapper;
        this.toolRegistry = toolRegistry;
        this.toolGateway = toolGateway;
        this.tokenBudgetManager = tokenBudgetManager;
    }

    /**
     * 执行 Spring AI 版 ReAct 循环。
     *
     * @param initialMessages 初始消息，通常是 system + history
     * @param toolCallbacks   Spring AI 从 @Tool 方法生成的工具回调
     * @param actionHandler   动作型工具拦截回调
     * @return 完整执行结果
     */
    public SpringAiAgentExecutionResult execute(List<Message> initialMessages,
                                                List<ToolCallback> toolCallbacks,
                                                SpringAiActionToolHandler actionHandler) {
        // 第 1 步：防御性拷贝。Executor 会不断追加 assistant/tool message，
        // 不能污染 Service 传进来的原始历史列表。
        List<Message> messages = new ArrayList<>(initialMessages);
        List<AgentStep> steps = new ArrayList<>();
        Map<String, ToolCallback> callbackMap = indexCallbacks(toolCallbacks);
        int accumulatedRunTokens = 0;

        // 第 2 步：进入 ReAct 主循环。每一轮都只让模型“决定下一步”，
        // 工具执行和 Observation 追加由本类显式处理，便于 trace。
        for (int iteration = 1; iteration <= agentProperties.getMaxIterations(); iteration++) {
            long stepStart = System.currentTimeMillis();

            ModelCall modelCall = callModel(messages, toolCallbacks);
            accumulatedRunTokens += modelCall.consumedTokens();
            if (accumulatedRunTokens > tokenBudgetManager.maxAgentRunTokens()) {
                String budgetAnswer = "本次任务已达到累计 Token 预算（"
                        + tokenBudgetManager.maxAgentRunTokens()
                        + "），系统已停止继续推理。请缩小问题范围或拆分任务。";
                steps.add(new AgentStep(
                        iteration, "", "TRUNCATED", null, null, budgetAnswer,
                        System.currentTimeMillis() - stepStart, false
                ));
                return new SpringAiAgentExecutionResult(
                        budgetAnswer, steps, false, true, null,
                        List.copyOf(messages), "TOKEN_BUDGET_EXCEEDED"
                );
            }
            ChatResponse response = modelCall.response();
            AssistantMessage assistant = response.getResult().getOutput();
            String thought = assistant.getText();

            // 第 3 步：没有 tool_calls 就是自然结束。
            // 这和手写版的 FINAL_ANSWER 语义保持一致。
            if (!assistant.hasToolCalls()) {
                String finalAnswer = StringUtils.hasText(thought) ? thought : "";
                steps.add(new AgentStep(
                        iteration, finalAnswer, "FINAL",
                        null, null, finalAnswer,
                        System.currentTimeMillis() - stepStart, true
                ));
                messages.add(assistant);
                return new SpringAiAgentExecutionResult(
                        finalAnswer, steps, true, false, null,
                        List.copyOf(messages), "FINAL_ANSWER"
                );
            }

            // 第 4 步：把 assistant tool_calls 原样追加到 messages。
            // OpenAI/Spring AI 协议要求：ToolResponseMessage 必须跟在带 toolCalls 的
            // AssistantMessage 后面，否则下一轮模型无法把 Observation 对回 Action。
            messages.add(assistant);

            // 第 5 步：执行本轮所有工具调用。
            // 学习阶段按顺序执行，避免并发让 trace 顺序变复杂。
            for (AssistantMessage.ToolCall toolCall : assistant.getToolCalls()) {
                String toolCallId = normalizeToolCallId(toolCall.id());
                String toolName = toolCall.name();
                JsonNode arguments = readArguments(toolCall.arguments());

                if (FINISH_TOOL.equals(toolName)) {
                    String finalAnswer = arguments.path("answer").asText(thought);
                    steps.add(new AgentStep(
                            iteration, thought, "FINAL",
                            FINISH_TOOL, arguments, finalAnswer,
                            System.currentTimeMillis() - stepStart, true
                    ));
                    return new SpringAiAgentExecutionResult(
                            finalAnswer, steps, true, false, null,
                            List.copyOf(messages), "FINISH_TOOL"
                    );
                }

                ToolRiskLevel riskLevel = toolGateway.riskLevelOf(toolName);
                if (riskLevel == ToolRiskLevel.ACTION && !agentProperties.isAllowActionToolInLoop()) {
                    AiTool tool = toolRegistry.getTool(toolName);
                    String confirmMessage = tool != null
                            ? tool.buildConfirmMessage(arguments)
                            : "即将执行动作型工具：" + toolName + "，请确认是否执行？";
                    Long pendingActionId = actionHandler.onActionToolBlocked(
                            toolCallId, toolName, arguments, confirmMessage);
                    steps.add(new AgentStep(
                            iteration, thought, "ACTION_TOOL_BLOCKED",
                            toolName, arguments, "等待用户确认后执行",
                            System.currentTimeMillis() - stepStart, true
                    ));
                    return new SpringAiAgentExecutionResult(
                            confirmMessage, steps, false, false, pendingActionId,
                            List.copyOf(messages), "BLOCKED_ON_CONFIRM"
                    );
                }

                ToolCallback callback = callbackMap.get(toolName);
                String observation;
                boolean success;

                // 第 6 步：执行 Spring AI ToolCallback。
                // ToolCallback 来自 @Tool 方法，负责参数反序列化、方法调用、返回值序列化。
                // 这里不再调手写 ToolRegistry.execute()，这是第 5 阶段和手写版的关键差异。
                try {
                    if (callback == null) {
                        throw new IllegalStateException("Spring AI 未注册工具：" + toolName);
                    }
                    observation = callback.call(toolCall.arguments());
                    success = true;
                } catch (Exception ex) {
                    observation = "工具执行失败：" + ex.getMessage();
                    success = false;
                    log.warn("Spring AI 工具执行失败 toolName={}, error={}", toolName, ex.getMessage());
                }

                steps.add(new AgentStep(
                        iteration, thought, success ? "TOOL" : "ERROR",
                        toolName, arguments, observation,
                        System.currentTimeMillis() - stepStart, success
                ));

                // 第 7 步：把工具执行结果包装成 Spring AI 的 ToolResponseMessage。
                // 这一步等价于手写版追加 role=tool 的 Map，但类型安全且跟框架协议一致。
                messages.add(ToolResponseMessage.builder()
                        .responses(List.of(new ToolResponseMessage.ToolResponse(
                                toolCallId, toolName, observation)))
                        .build());
            }
        }

        // 第 8 步：达到最大循环次数仍未自然结束，强制截断。
        String truncatedAnswer = "已达到最大推理步数（" + agentProperties.getMaxIterations()
                + "），任务未能完成。请缩小问题范围或拆分成多个子任务。";
        steps.add(new AgentStep(
                agentProperties.getMaxIterations(), "",
                "TRUNCATED", null, null, truncatedAnswer,
                0, false
        ));
        return new SpringAiAgentExecutionResult(
                truncatedAnswer, steps, false, true, null,
                List.copyOf(messages), "MAX_ITERATIONS"
        );
    }

    /**
     * 调用模型并携带 Spring AI 工具 schema。
     *
     * <p>注意：
     * 这里使用 ChatModel 而不是原始 RestClient。ChatModel 会接入 Spring AI 的模型抽象和
     * ChatModel observation；ToolCallingChatOptions 负责把 ToolCallback 的定义交给模型。</p>
     */
    private ModelCall callModel(List<Message> messages, List<ToolCallback> toolCallbacks) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(toolCallbacks)
                .temperature(0.1)
                .maxTokens(chatModelProperties.maxOutputTokens())
                .build();
        Prompt prompt = new Prompt(messages, options);
        TokenBudgetSnapshot snapshot = tokenBudgetManager.requirePrompt("springai-react-agent", prompt);
        ChatResponse response = chatModel.call(prompt);
        int consumedTokens = tokenBudgetManager.recordSpringAiUsage("springai-react-agent", response, snapshot);
        return new ModelCall(response, consumedTokens);
    }

    private Map<String, ToolCallback> indexCallbacks(List<ToolCallback> toolCallbacks) {
        return toolCallbacks.stream()
                .collect(Collectors.toMap(
                        callback -> callback.getToolDefinition().name(),
                        Function.identity(),
                        (left, right) -> left,
                        LinkedHashMap::new
                ));
    }

    private JsonNode readArguments(String arguments) {
        if (!StringUtils.hasText(arguments)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(arguments);
        } catch (Exception ex) {
            throw new IllegalStateException("模型返回的工具参数不是合法 JSON：" + arguments, ex);
        }
    }

    private String normalizeToolCallId(String id) {
        if (StringUtils.hasText(id)) {
            return id;
        }
        return "call_" + UUID.randomUUID();
    }

    /** 一轮 Spring AI ChatModel 调用的响应和累计预算消耗。 */
    private record ModelCall(ChatResponse response, int consumedTokens) {
    }
}
