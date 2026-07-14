package com.example.aiagent.springai.agent;

import com.example.aiagent.agent.tool.ToolGateway;
import com.example.aiagent.agent.tool.ToolRiskLevel;
import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SpringAiReActExecutor 单元测试（第 5 阶段：Spring AI 版 ReAct + Trace）。
 *
 * <p>测试目标：
 * 只验证 ReAct 循环引擎本身，不连真实 LLM、不连数据库、不启动 Spring 容器。
 * 真实模型会有随机性，不能稳定复现 FINAL_ANSWER、FINISH_TOOL、MAX_ITERATIONS
 * 这些边界；这里用 StubChatModel 固定返回，才能把循环控制测试清楚。</p>
 *
 * <p>覆盖范围：
 * - 模型直接回答：stopReason=FINAL_ANSWER
 * - 模型先调工具再回答：生成 TOOL step，并把 ToolResponseMessage 喂回下一轮
 * - 模型调用 finish：stopReason=FINISH_TOOL
 * - 模型一直调用工具：达到 maxIterations 后 stopReason=MAX_ITERATIONS</p>
 */
class SpringAiReActExecutorTest {

    private AgentProperties agentProperties;
    private ToolRegistry toolRegistry;
    private ToolGateway toolGateway;
    private ObjectMapper objectMapper;
    private ChatModelProperties chatModelProperties;
    private TokenBudgetManager tokenBudgetManager;

    @BeforeEach
    void setUp() {
        agentProperties = new AgentProperties();
        agentProperties.setMaxIterations(3);
        agentProperties.setAllowActionToolInLoop(false);

        toolRegistry = mock(ToolRegistry.class);
        toolGateway = mock(ToolGateway.class);
        when(toolGateway.riskLevelOf("calculate")).thenReturn(ToolRiskLevel.READ_ONLY);
        when(toolGateway.riskLevelOf(SpringAiReActExecutor.FINISH_TOOL)).thenReturn(ToolRiskLevel.READ_ONLY);
        when(toolGateway.riskLevelOf("sendNotification")).thenReturn(ToolRiskLevel.ACTION);

        objectMapper = new ObjectMapper();
        chatModelProperties = new ChatModelProperties(
                "test-key", "http://localhost:8080/v1", "test-model", 0.1,
                2_048, "test-prompt", "v1", "你是测试助手"
        );
        tokenBudgetManager = mock(TokenBudgetManager.class);
        when(tokenBudgetManager.maxAgentRunTokens()).thenReturn(30_000);
        when(tokenBudgetManager.recordSpringAiUsage(any(), any(), any())).thenReturn(0);
    }

    @Test
    void shouldFinishWhenModelReturnsPlainAssistantMessage() {
        StubChatModel chatModel = new StubChatModel(List.of(
                new AssistantMessage("这是最终回答")
        ));
        SpringAiReActExecutor executor = newExecutor(chatModel);

        SpringAiAgentExecutionResult result =
                executor.execute(initialMessages(), List.of(calculateTool()), noActionHandler());

        assertThat(result.finished()).isTrue();
        assertThat(result.truncated()).isFalse();
        assertThat(result.stopReason()).isEqualTo("FINAL_ANSWER");
        assertThat(result.finalAnswer()).isEqualTo("这是最终回答");
        assertThat(result.steps()).extracting(AgentStep::actionType).containsExactly("FINAL");
    }

    @Test
    void shouldExecuteToolAndContinueUntilFinalAnswer() {
        StubChatModel chatModel = new StubChatModel(List.of(
                assistantToolCall("call_1", "calculate", "{\"expression\":\"1+1\"}", "我先计算。"),
                new AssistantMessage("1+1=2")
        ));
        SpringAiReActExecutor executor = newExecutor(chatModel);

        SpringAiAgentExecutionResult result =
                executor.execute(initialMessages(), List.of(calculateTool()), noActionHandler());

        assertThat(result.stopReason()).isEqualTo("FINAL_ANSWER");
        assertThat(result.finalAnswer()).isEqualTo("1+1=2");
        assertThat(result.steps()).extracting(AgentStep::actionType)
                .containsExactly("TOOL", "FINAL");
        assertThat(result.steps().get(0).toolName()).isEqualTo("calculate");
        assertThat(result.steps().get(0).observation()).contains("\"result\":\"2\"");
        assertThat(chatModel.prompts()).hasSize(2);
        assertThat(chatModel.instructionSnapshots().get(1)).hasSize(4);
    }

    @Test
    void shouldStopWhenModelCallsFinishTool() {
        StubChatModel chatModel = new StubChatModel(List.of(
                assistantToolCall(
                        "call_finish",
                        SpringAiReActExecutor.FINISH_TOOL,
                        "{\"answer\":\"任务已完成。\"}",
                        "信息足够，准备结束。")
        ));
        SpringAiReActExecutor executor = newExecutor(chatModel);

        SpringAiAgentExecutionResult result =
                executor.execute(initialMessages(), List.of(calculateTool()), noActionHandler());

        assertThat(result.finished()).isTrue();
        assertThat(result.stopReason()).isEqualTo("FINISH_TOOL");
        assertThat(result.finalAnswer()).isEqualTo("任务已完成。");
        assertThat(result.steps()).extracting(AgentStep::actionType).containsExactly("FINAL");
        assertThat(result.messagesSnapshot()).hasSize(3);
    }

    @Test
    void shouldBlockActionToolAndReturnPendingActionId() {
        StubChatModel chatModel = new StubChatModel(List.of(
                assistantToolCall(
                        "call_action",
                        "sendNotification",
                        "{\"recipient\":\"user:1\",\"channel\":\"IN_APP\",\"templateCode\":\"GENERAL_NOTICE\",\"message\":\"测试通知\"}",
                        "需要发送通知。")
        ));
        AiTool actionTool = mock(AiTool.class);
        when(actionTool.buildConfirmMessage(any())).thenReturn("确认发送这条通知吗？");
        when(toolRegistry.getTool("sendNotification")).thenReturn(actionTool);
        SpringAiReActExecutor executor = newExecutor(chatModel);

        SpringAiAgentExecutionResult result = executor.execute(
                initialMessages(),
                List.of(calculateTool()),
                (toolCallId, toolName, arguments, confirmMessage) -> 99L
        );

        assertThat(result.finished()).isFalse();
        assertThat(result.truncated()).isFalse();
        assertThat(result.pendingActionId()).isEqualTo(99L);
        assertThat(result.stopReason()).isEqualTo("BLOCKED_ON_CONFIRM");
        assertThat(result.finalAnswer()).isEqualTo("确认发送这条通知吗？");
        assertThat(result.steps()).extracting(AgentStep::actionType)
                .containsExactly("ACTION_TOOL_BLOCKED");
    }

    @Test
    void shouldTruncateWhenMaxIterationsReached() {
        agentProperties.setMaxIterations(1);
        StubChatModel chatModel = new StubChatModel(List.of(
                assistantToolCall("call_1", "calculate", "{\"expression\":\"1+1\"}", "继续计算。")
        ));
        SpringAiReActExecutor executor = newExecutor(chatModel);

        SpringAiAgentExecutionResult result =
                executor.execute(initialMessages(), List.of(calculateTool()), noActionHandler());

        assertThat(result.finished()).isFalse();
        assertThat(result.truncated()).isTrue();
        assertThat(result.stopReason()).isEqualTo("MAX_ITERATIONS");
        assertThat(result.steps()).extracting(AgentStep::actionType)
                .containsExactly("TOOL", "TRUNCATED");
    }

    private SpringAiReActExecutor newExecutor(ChatModel chatModel) {
        return new SpringAiReActExecutor(
                chatModel,
                agentProperties,
                chatModelProperties,
                objectMapper,
                toolRegistry,
                toolGateway,
                tokenBudgetManager
        );
    }

    private List<Message> initialMessages() {
        return List.of(
                new SystemMessage("你是测试 Agent"),
                new UserMessage("请完成任务")
        );
    }

    private SpringAiActionToolHandler noActionHandler() {
        return (toolCallId, toolName, arguments, confirmMessage) -> {
            throw new AssertionError("本测试不应该触发动作型工具拦截");
        };
    }

    private AssistantMessage assistantToolCall(String id, String name, String arguments, String text) {
        return AssistantMessage.builder()
                .content(text)
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, arguments)))
                .build();
    }

    private ToolCallback calculateTool() {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                        .name("calculate")
                        .description("执行安全四则运算")
                        .inputSchema("""
                                {
                                  "type": "object",
                                  "properties": {
                                    "expression": {
                                      "type": "string",
                                      "description": "四则运算表达式"
                                    }
                                  },
                                  "required": ["expression"]
                                }
                                """)
                        .build();
            }

            @Override
            public String call(String input) {
                return "{\"expression\":\"1+1\",\"result\":\"2\"}";
            }
        };
    }

    /**
     * 最小 ChatModel stub。
     *
     * <p>每次 call() 弹出一个预设 AssistantMessage，并记录收到的 Prompt。
     * 记录 Prompt 的目的，是验证工具执行后下一轮确实带上了 assistant tool_call
     * 和 tool response，而不是只看最终返回值。</p>
     */
    private static class StubChatModel implements ChatModel {

        private final Queue<AssistantMessage> outputs;
        private final List<Prompt> prompts = new java.util.ArrayList<>();
        private final List<List<Message>> instructionSnapshots = new java.util.ArrayList<>();

        private StubChatModel(List<AssistantMessage> outputs) {
            this.outputs = new ArrayDeque<>(outputs);
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            instructionSnapshots.add(List.copyOf(prompt.getInstructions()));
            AssistantMessage output = outputs.remove();
            return new ChatResponse(List.of(new Generation(output)));
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return ChatOptions.builder().build();
        }

        private List<Prompt> prompts() {
            return prompts;
        }

        private List<List<Message>> instructionSnapshots() {
            return instructionSnapshots;
        }
    }
}
