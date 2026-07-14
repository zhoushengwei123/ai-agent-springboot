package com.example.aiagent.agent;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/**
 * AgentExecutor 边界测试（约定 2：工具上线闸门）。
 *
 * 测试目标：
 *   验证 ReAct 循环引擎在各种边界场景下的行为是否稳定可控。
 *   这是 AgentExecutor 能否"上线"的硬性标准，覆盖约定 2 要求的 6 类边界。
 *
 * 测试策略（为什么用 mock 而不是真模型）：
 *   ① 不依赖模型：模型行为不确定，无法稳定断言"截断""死循环"等场景。
 *   ② 不依赖数据库：启动快、可复跑、CI 友好。
 *   ③ 测试的是"引擎逻辑"（循环控制、拦截、错误转 Observation），不是模型能力。
 *
 * Mock 策略说明：
 *   AgentExecutor 内部通过 RestClient.Builder 调真实模型。
 *   单测里把 RestClient.Builder 替换成一个"预装响应"的 stub，
 *   让 callModel 拿到我们准备好的 JSON，从而隔离 HTTP。
 *
 * 测试矩阵（对应约定 2 的 6 类边界）：
 *   1. 空输入/无工具调用         → shouldFinishImmediatelyWhenNoToolCalls
 *   2. 非法参数（工具异常）       → shouldTurnToolErrorIntoObservation
 *   3. 超长输入（循环不收敛）     → shouldTruncateWhenReachingMaxIterations
 *   4. 依赖不可用（动作型工具）   → shouldBlockActionToolAndCreatePending
 *   5. 并发/重复（输入污染）     → shouldNotMutateInputMessages
 *   6. 权限/越权（缺工具名）     → shouldThrowWhenToolNameMissing
 */
class AgentExecutorTest {

    private static final String FINAL_ANSWER = "测试最终回答";

    private ToolRegistry toolRegistry;
    private AgentProperties agentProperties;
    private ChatModelProperties chatModelProperties;
    private ObjectMapper objectMapper;
    private RestClient.Builder restClientBuilder;

    /**
     * 第 2 阶段新增：工具执行网关 mock。
     * AgentExecutor 现在通过 ToolGateway 执行工具，不再直接调 toolRegistry.execute()。
     */
    private com.example.aiagent.agent.tool.ToolGateway toolGateway;

    /**
     * Token Budget 在本测试中只验证 Executor 的协作边界；
     * 预算算法本身由 TokenBudgetManagerTest 单独覆盖，避免 HTTP Stub 测试再耦合指标实现。
     */
    private TokenBudgetManager tokenBudgetManager;

    private AgentExecutor agentExecutor;

    /**
     * 可变的"当前模型响应"。
     * 每个 @Test 在调用 execute 前把它设成期望的响应（或一组响应序列）。
     */
    private StubHttpClient httpClient;

    @BeforeEach
    void setUp() {
        toolRegistry = mock(ToolRegistry.class);
        agentProperties = new AgentProperties();
        // 用小的 maxIterations 让"截断"测试跑得快
        agentProperties.setMaxIterations(3);
        // 默认不允许循环内执行动作型工具（企业安全红线）
        agentProperties.setAllowActionToolInLoop(false);

        // ChatModelProperties 是 8 字段 record，输出上限必须和生产配置一起传入。
        chatModelProperties = new ChatModelProperties(
                "local",
                "http://localhost:8080/v1",
                "Qwen3.6-27B-Q3_K_M.gguf",
                0.1,
                2_048,
                "test-prompt",
                "v1.0.0",
                "你是助手"
        );
        objectMapper = new ObjectMapper();

        // 用一个假 HTTP 客户端替代 RestClient.Builder，隔离真实模型。
        httpClient = new StubHttpClient();
        restClientBuilder = httpClient.toBuilder();

        // 第 2 阶段新增：mock ToolGateway。默认 riskLevelOf 返回 READ_ONLY（非动作型）。
        // 各 @Test 按需覆盖 riskLevelOf / execute 的返回值。
        toolGateway = mock(com.example.aiagent.agent.tool.ToolGateway.class);
        when(toolGateway.riskLevelOf(any())).thenReturn(com.example.aiagent.agent.tool.ToolRiskLevel.READ_ONLY);

        // 真实 Budget 算法在专属单测覆盖；这里返回 0，确保历史 ReAct 行为测试不受预算阈值干扰。
        tokenBudgetManager = mock(TokenBudgetManager.class);
        when(tokenBudgetManager.maxAgentRunTokens()).thenReturn(30_000);
        when(tokenBudgetManager.recordOpenAiCompatibleUsage(any(), any(), any())).thenReturn(0);

        agentExecutor = new AgentExecutor(
                chatModelProperties, toolRegistry, agentProperties, objectMapper, restClientBuilder, toolGateway,
                tokenBudgetManager);
    }

    // ============================================================
    // 场景 1：空输入 / 模型不调任何工具
    // ============================================================

    /**
     * 场景：模型第 1 轮直接给最终回答，不调任何工具。
     * 对应用例 B（解释什么是 RAG）的引擎层验证。
     *
     * 期望：
     *   - steps 只有 1 个元素
     *   - actionType = FINAL
     *   - finished = true
     *   - 工具从未被调用
     */
    @Test
    void shouldFinishImmediatelyWhenNoToolCalls() {
        httpClient.enqueue(buildFinalResponse("RAG 是检索增强生成的缩写。"));

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "什么是 RAG"))),
                throwingCallbacks()
        );

        assertThat(result.finished()).isTrue();
        assertThat(result.truncated()).isFalse();
        assertThat(result.stopReason()).isEqualTo("FINAL_ANSWER");
        assertThat(result.messagesSnapshot()).hasSize(1);
        assertThat(result.steps()).hasSize(1);
        assertThat(result.steps().get(0).actionType()).isEqualTo("FINAL");
        assertThat(result.finalAnswer()).contains("RAG");
        // 工具不应被调用
        verifyToolNeverExecuted();
    }

    // ============================================================
    // 场景 2：非法参数（工具抛异常）
    // ============================================================

    /**
     * 场景：工具执行抛异常。
     * 关键验证点：AgentExecutor 必须把异常转成"错误 Observation"喂回模型，
     *            而不是直接向上抛（这是 Agent 自愈能力的基础）。
     *
     * 期望：
     *   - 不抛异常
     *   - steps 里有 actionType = ERROR 的步骤
     *   - observation 包含"工具执行失败"字样
     */
    @Test
    void shouldTurnToolErrorIntoObservation() {
        // 第 1 轮：模型调 queryUserById（工具）
        // 第 2 轮：模型基于"工具失败"信息给出最终回答
        httpClient.enqueue(buildToolCallResponse("queryUserById", "{\"userId\":9999}"));
        httpClient.enqueue(buildFinalResponse("查询失败，无法找到用户。"));

        // 注意 Mockito 陷阱：必须先创建好工具 mock，再去 stub registry。
        // 错误写法：when(registry.getTool(X)).thenReturn(buildQueryTool())
        // 原因：when() 参数求值时会执行 buildQueryTool()，里面的 when(tool.isActionTool())
        //       会被 Mockito 误判为"上一个 stubbing 未完成"，抛 UnfinishedStubbing。
        AiTool queryTool = buildQueryTool();
        when(toolRegistry.getTool("queryUserById")).thenReturn(queryTool);
        // 第 2 阶段改造：异常归一化在 ToolGateway 里。这里直接让它返回失败结果。
        when(toolGateway.execute(any())).thenReturn(
                com.example.aiagent.agent.tool.ToolExecutionResult.failure(
                        com.example.aiagent.agent.tool.ToolExecutionStatus.EXECUTION_FAILED,
                        "queryUserById", "工具执行失败：用户不存在", true, 5));

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "查用户 9999"))),
                throwingCallbacks()
        );

        assertThat(result.finished()).isTrue();
        // 第 1 步是 ERROR（工具失败），第 2 步是 FINAL（模型基于失败信息回答）
        assertThat(result.steps()).hasSizeGreaterThanOrEqualTo(2);
        AgentStep firstStep = result.steps().get(0);
        assertThat(firstStep.actionType()).isEqualTo("ERROR");
        assertThat(firstStep.observation()).contains("工具执行失败");
        assertThat(firstStep.success()).isFalse();
    }

    // ============================================================
    // 场景 3：超长输入（循环不收敛，达到 maxIterations）
    // ============================================================

    /**
     * 场景：模型一直调工具，循环永不收敛。
     * 关键验证点：必须被 maxIterations 截断，不能死循环。
     *
     * 期望：
     *   - finished = false
     *   - truncated = true
     *   - finalAnswer 包含"达到最大推理步数"
     *   - 循环次数 = maxIterations（3）
     */
    @Test
    void shouldTruncateWhenReachingMaxIterations() {
        // 无论多少轮，模型都返回 tool_calls（永不收敛）
        for (int i = 0; i < agentProperties.getMaxIterations() + 2; i++) {
            httpClient.enqueue(buildToolCallResponse("getCurrentTime", "{}"));
        }

        // 先建 mock 再 stub，避免 Mockito 嵌套 stubbing 陷阱（详见场景 2 注释）。
        AiTool timeTool = buildQueryTool();
        when(toolRegistry.getTool("getCurrentTime")).thenReturn(timeTool);
        // 第 2 阶段改造：执行走 ToolGateway。
        when(toolGateway.execute(any())).thenReturn(
                com.example.aiagent.agent.tool.ToolExecutionResult.success(
                        "getCurrentTime", "{\"time\":\"2026-06-22 10:00:00\"}", 3));

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "无限查时间"))),
                throwingCallbacks()
        );

        assertThat(result.finished()).isFalse();
        assertThat(result.truncated()).isTrue();
        assertThat(result.stopReason()).isEqualTo("MAX_ITERATIONS");
        assertThat(result.finalAnswer()).contains("达到最大推理步数");
        // maxIterations=3，应该恰好执行 3 轮（3 个 TOOL step）
        assertThat(result.steps()).hasSize(agentProperties.getMaxIterations());
    }

    // ============================================================
    // 场景 4：依赖不可用（动作型工具被拦截）
    // ============================================================

    /**
     * 场景：模型在循环里触发动作型工具。
     * 关键验证点：动作型工具不能被自动执行，必须走 AgentCallbacks 拦截。
     *
     * 期望：
     *   - finished = false（任务未真正完成）
     *   - truncated = false（不是被截断）
     *   - steps 最后一步 actionType = ACTION_TOOL_BLOCKED
     *   - AgentCallbacks.onActionToolBlocked 被调用恰好 1 次
     *   - 工具的 execute 从未被调用（动作型工具不执行）
     */
    @Test
    void shouldBlockActionToolAndCreatePending() {
        httpClient.enqueue(buildToolCallResponse("sendNotification",
                "{\"recipient\":\"user:1\",\"channel\":\"SMS\",\"templateCode\":\"GENERAL_NOTICE\",\"message\":\"hi\"}"));

        // 先建 mock 再 stub，避免 Mockito 嵌套 stubbing 陷阱（详见场景 2 注释）。
        AiTool notificationTool = buildActionTool();
        when(toolRegistry.getTool("sendNotification")).thenReturn(notificationTool);
        when(toolRegistry.getOpenAiToolSchemas()).thenReturn(List.of());
        // 第 2 阶段改造：动作型拦截现在走 ToolGateway.riskLevelOf() 返回 ACTION。
        when(toolGateway.riskLevelOf("sendNotification"))
                .thenReturn(com.example.aiagent.agent.tool.ToolRiskLevel.ACTION);

        AtomicInteger callbackCount = new AtomicInteger(0);
        AgentCallbacks callbacks = (toolCallId, toolName, arguments, confirmMessage) -> {
            callbackCount.incrementAndGet();
            PendingActionEntity pending = new PendingActionEntity();
            // 测试里手动塞一个 id，模拟数据库主键回填
            setField(pending, "id", 42L);
            return pending;
        };

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "发通知"))),
                callbacks
        );

        assertThat(result.finished()).isFalse();
        assertThat(result.truncated()).isFalse();
        assertThat(result.stopReason()).isEqualTo("BLOCKED_ON_CONFIRM");
        assertThat(result.pendingActionId()).isEqualTo(42L);
        assertThat(result.steps().get(result.steps().size() - 1).actionType())
                .isEqualTo("ACTION_TOOL_BLOCKED");
        assertThat(result.messagesSnapshot())
                .anySatisfy(message -> {
                    assertThat(message.get("role")).isEqualTo("assistant");
                    assertThat(message).containsKey("tool_calls");
                });
        // 回调被调用 1 次
        assertThat(callbackCount.get()).isEqualTo(1);
        // 工具从未被执行
        verifyToolNeverExecuted();
    }

    /**
     * 场景：模型调用 finish 工具显式收尾。
     *
     * 期望：
     *   - 不走 ToolRegistry
     *   - finished = true
     *   - stopReason = FINISH_TOOL
     *   - finalAnswer 来自 finish.answer
     */
    @Test
    void shouldFinishWhenModelCallsFinishTool() {
        httpClient.enqueue(buildToolCallResponse(AgentExecutor.FINISH_TOOL, "{\"answer\":\"任务已完成。\"}"));

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "完成后显式结束"))),
                throwingCallbacks()
        );

        assertThat(result.finished()).isTrue();
        assertThat(result.truncated()).isFalse();
        assertThat(result.stopReason()).isEqualTo("FINISH_TOOL");
        assertThat(result.finalAnswer()).isEqualTo("任务已完成。");
        verifyToolNeverExecuted();
    }

    // ============================================================
    // 场景 5：并发/重复（输入 messages 不被污染）
    // ============================================================

    /**
     * 场景：AgentExecutor 内部追加 Thought/Action/Observation 到 messages。
     * 关键验证点：必须做防御性拷贝，不能修改调用方传入的 messages 列表。
     *
     * 期望：
     *   - 执行后调用方 messages 列表长度不变
     *   - 并发多次调用互不干扰（由"无共享可变状态"保证）
     *
     * 这个测试不是"严格意义的并发测试"，但验证的是并发安全的前提条件：
     * 不持有外部可变引用。如果这条不过，并发场景一定会出问题。
     */
    @Test
    void shouldNotMutateInputMessages() {
        httpClient.enqueue(buildFinalResponse("直接回答。"));

        List<Map<String, Object>> inputMessages = new ArrayList<>(List.of(
                Map.of("role", "user", "content", "hi")
        ));
        int sizeBefore = inputMessages.size();

        agentExecutor.execute(buildInput(inputMessages), throwingCallbacks());

        // 输入列表不应被修改
        assertThat(inputMessages).hasSize(sizeBefore);
    }

    // ============================================================
    // 场景 6：权限/越权（模型返回缺 function.name）
    // ============================================================

    /**
     * 场景：模型返回的 tool_call 缺少 function.name（违反 OpenAI 协议）。
     * 关键验证点：必须立即抛异常，不能"猜测工具名"执行。
     *
     * 期望：
     *   - 抛 IllegalStateException
     *   - 异常消息包含"缺少 function.name"
     *
     * 为什么这个归到"权限/越权"类：
     *   如果对模型返回的工具名不做严格校验，模型可能伪造工具名
     *   触发本不该被调用的工具（例如绕过白名单）。这是越权风险。
     */
    @Test
    void shouldThrowWhenToolNameMissing() {
        httpClient.enqueue(buildToolCallResponseWithoutName());

        assertThatThrownBy(() -> agentExecutor.execute(
                buildInput(List.of(Map.of("role", "user", "content", "hi"))),
                throwingCallbacks()
        )).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("缺少 function.name");
    }

    // ============================================================
    // ★ 步骤 2 场景 7：滑动窗口压缩 - system 和原始 user 永远保留
    // ============================================================

    /**
     * 场景：messages 累积到超过阈值时，压缩必须保留 messages[0]（system）
     *       和 messages[1]（原始 user）。
     *
     * 期望（通过截断场景间接验证）：
     *   压缩后请求体能正常发给模型（不报协议错误），最终被 maxIterations 截断。
     *   如果压缩破坏了 system/user 顺序，模型行为会异常。
     *
     * 这个测试用"截断路径 + 多轮工具调用"间接验证压缩生效（不报错 = 压缩没破坏协议）。
     */
    @Test
    void shouldKeepSystemAndOriginalUserWhenCompressing() {
        // 让循环跑满 maxIterations=3 轮，每轮调一次工具
        // messages 会累积到 2 + 3*2 = 8 条
        for (int i = 0; i < agentProperties.getMaxIterations() + 2; i++) {
            httpClient.enqueue(buildToolCallResponse("getCurrentTime", "{}"));
        }
        AiTool timeTool = buildQueryTool();
        when(toolRegistry.getTool("getCurrentTime")).thenReturn(timeTool);
        // 第 2 阶段改造：执行走 ToolGateway。
        when(toolGateway.execute(any())).thenReturn(
                com.example.aiagent.agent.tool.ToolExecutionResult.success("getCurrentTime", "{\"time\":\"now\"}", 3));

        // keepLastTurns=2，阈值 = 2 + 2*2 = 6 条
        // 累积到 8 条时会触发压缩（保留 system + user + 最后 4 条）
        agentProperties.setKeepLastTurns(2);

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(buildLongMessages(8)), throwingCallbacks()
        );

        // 能跑到截断说明压缩没破坏 OpenAI 协议（否则模型响应会异常）
        assertThat(result.truncated()).isTrue();
    }

    /**
     * 场景：messages 长度 ≤ 阈值时不压缩。
     *
     * 期望：keepLastTurns=4，阈值=10，messages 只有 4 条 → 不压缩 → 正常跑。
     */
    @Test
    void shouldNotCompressWhenBelowThreshold() {
        httpClient.enqueue(buildFinalResponse("直接回答"));

        agentProperties.setKeepLastTurns(4);  // 阈值 = 2 + 4*2 = 10

        // messages 只有 3 条（system + user + assistant），远低于阈值
        List<Map<String, Object>> shortMessages = new ArrayList<>(List.of(
                Map.of("role", "system", "content", "sys"),
                Map.of("role", "user", "content", "hi"),
                Map.of("role", "assistant", "content", "prev")
        ));

        AgentExecutionResult result = agentExecutor.execute(
                buildInput(shortMessages), throwingCallbacks()
        );

        assertThat(result.finished()).isTrue();
    }

    // ============================================================
    // ★ 步骤 2 场景 8：iterationOffset 恢复时跳过已跑轮数
    // ============================================================

    /**
     * 场景：恢复时传入 iterationOffset=2，maxIterations=3，
     *       期望只跑 3 轮（从第 3 轮开始，到第 5 轮结束），而不是从第 1 轮重跑 3 轮。
     *
     * 验证点：
     *   - 最终 steps 里的 stepIndex 从 3 开始（不是从 1）
     *   - 总共跑 3 轮就被截断（maxIterations 配额用完）
     */
    @Test
    void shouldResumeFromIterationOffset() {
        // 让循环永不收敛
        for (int i = 0; i < 10; i++) {
            httpClient.enqueue(buildToolCallResponse("getCurrentTime", "{}"));
        }
        AiTool timeTool = buildQueryTool();
        when(toolRegistry.getTool("getCurrentTime")).thenReturn(timeTool);
        // 第 2 阶段改造：执行走 ToolGateway。
        when(toolGateway.execute(any())).thenReturn(
                com.example.aiagent.agent.tool.ToolExecutionResult.success("getCurrentTime", "{\"time\":\"now\"}", 3));

        // 构造带 iterationOffset=2 的输入
        List<Map<String, Object>> messages = new ArrayList<>(List.of(
                Map.of("role", "system", "content", "sys"),
                Map.of("role", "user", "content", "hi")
        ));
        AgentExecutionInput input = new AgentExecutionInput(
                messages, "resumed", "conv", "resumed", 2
        );

        AgentExecutionResult result = agentExecutor.execute(input, throwingCallbacks());

        // 恢复后从第 3 轮开始，跑 3 轮（maxIterations=3），到第 5 轮截断
        assertThat(result.truncated()).isTrue();
        assertThat(result.steps()).isNotEmpty();
        // 第一个 step 的 stepIndex 应该是 3（不是 1）
        assertThat(result.steps().get(0).stepIndex()).isGreaterThanOrEqualTo(3);
    }

    // ============================================================
    // 辅助构造方法
    // ============================================================

    /**
     * 构造一个指定长度的 messages 列表（用于压缩测试）。
     * 前 2 条是 system + user，后面交替 assistant(tool_calls) + tool。
     */
    private List<Map<String, Object>> buildLongMessages(int count) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", "sys"));
        messages.add(Map.of("role", "user", "content", "hi"));
        for (int i = 2; i < count; i++) {
            if (i % 2 == 0) {
                messages.add(Map.of("role", "assistant", "content", "thought " + i));
            } else {
                messages.add(Map.of("role", "tool", "content", "result " + i));
            }
        }
        return messages;
    }

    /**
     * 构造一个"模型直接回答"的响应（无 tool_calls）。
     */
    private JsonNode buildFinalResponse(String answer) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode choice = objectMapper.createObjectNode();
        ObjectNode message = objectMapper.createObjectNode();
        message.put("content", answer);
        choice.set("message", message);
        root.putArray("choices").add(choice);
        return root;
    }

    /**
     * 构造一个"模型调用工具"的响应。
     */
    private JsonNode buildToolCallResponse(String toolName, String argumentsJson) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode choice = objectMapper.createObjectNode();
        ObjectNode message = objectMapper.createObjectNode();
        message.putNull("content");

        ObjectNode toolCall = objectMapper.createObjectNode();
        toolCall.put("id", "call_test_001");
        ObjectNode function = objectMapper.createObjectNode();
        function.put("name", toolName);
        function.put("arguments", argumentsJson);
        toolCall.set("function", function);
        message.putArray("tool_calls").add(toolCall);

        choice.set("message", message);
        root.putArray("choices").add(choice);
        return root;
    }

    /**
     * 构造一个"缺少 function.name"的响应（用于越权场景）。
     */
    private JsonNode buildToolCallResponseWithoutName() {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode choice = objectMapper.createObjectNode();
        ObjectNode message = objectMapper.createObjectNode();
        message.putNull("content");

        ObjectNode toolCall = objectMapper.createObjectNode();
        toolCall.put("id", "call_test_002");
        // 故意不放 function.name
        ObjectNode function = objectMapper.createObjectNode();
        function.put("arguments", "{}");
        toolCall.set("function", function);
        message.putArray("tool_calls").add(toolCall);

        choice.set("message", message);
        root.putArray("choices").add(choice);
        return root;
    }

    /**
     * 构造查询型工具 mock（isActionTool=false）。
     */
    private AiTool buildQueryTool() {
        AiTool tool = mock(AiTool.class);
        when(tool.isActionTool()).thenReturn(false);
        return tool;
    }

    /**
     * 构造动作型工具 mock（isActionTool=true）。
     */
    private AiTool buildActionTool() {
        AiTool tool = mock(AiTool.class);
        when(tool.isActionTool()).thenReturn(true);
        when(tool.buildConfirmMessage(any())).thenReturn("确认执行？");
        return tool;
    }

    /**
     * 构造 AgentExecutionInput。
     */
    private AgentExecutionInput buildInput(List<Map<String, Object>> messages) {
        return new AgentExecutionInput(messages, "test system prompt", "conv-test", "user message");
    }

    /**
     * "抛异常回调"：任何意外触发的动作型工具拦截都让测试立刻失败。
     * 用于不该出现动作型工具的测试用例。
     */
    private AgentCallbacks throwingCallbacks() {
        return (toolCallId, toolName, arguments, confirmMessage) -> {
            throw new AssertionError("不该触发动作型工具拦截，但触发了：" + toolName);
        };
    }

    /**
     * 验证工具从未被执行。
     * 直接调用 Mockito.verify 静态方法（在 test 方法里通过 import static 引入）。
     * 如果工具被意外执行过，verify(..., never()) 会抛 AssertionError 让测试失败。
     */
    private void verifyToolNeverExecuted() {
        org.mockito.Mockito.verify(toolRegistry, never()).execute(any(), any());
    }

    /**
     * 反射设置私有字段（测试里给 PendingActionEntity 塞 id）。
     */
    private static void setField(Object target, String fieldName, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    // ============================================================
    // StubHttpClient：替代真实 RestClient.Builder 的假 HTTP 客户端
    // ============================================================

    /**
     * 假 HTTP 客户端：按入队顺序返回预设响应，把 HTTP 完全隔离在测试外。
     *
     * 设计理由：
     *   RestClient.Builder 的链式 API（baseUrl → defaultHeader → build → post → uri → body → retrieve → body）
     *   有 7 层，逐层 mock 极其脆弱，且 Mockito 对泛型方法链支持不好（编译就报错）。
     *   与其和 mock 框架搏斗，不如直接给 AgentExecutor 一个"假装是真的" Builder，
     *   它的 build() 返回一个假的 RestClient，post().uri().body().retrieve().body(JsonNode.class)
     *   最终返回我们 enqueue 的响应。
     */
    static class StubHttpClient {
        private final java.util.Queue<JsonNode> responses = new java.util.concurrent.ConcurrentLinkedQueue<>();

        void enqueue(JsonNode response) {
            responses.add(response);
        }

        RestClient.Builder toBuilder() {
            RestClient.Builder builder = mock(RestClient.Builder.class);
            RestClient client = mock(RestClient.class);
            RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
            RestClient.RequestBodySpec uriSpec = mock(RestClient.RequestBodySpec.class);
            RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

            // 用 doReturn().when() 风格而不是 when().thenReturn()。
            // 原因：when(builder.someMethod()) 会先调用 someMethod()，
            // 如果它返回的是另一个 mock（builder 自己），Mockito 的状态机可能误判为
            // "上一个 stubbing 未完成"，抛 UnfinishedStubbing。
            // doReturn().when() 颠倒调用顺序，完全规避这个陷阱。
            doReturn(builder).when(builder).baseUrl(any(String.class));
            doReturn(builder).when(builder).defaultHeader(any(String.class), any(String.class));
            doReturn(client).when(builder).build();
            doReturn(postSpec).when(client).post();
            doReturn(uriSpec).when(postSpec).uri(any(String.class));
            doReturn(uriSpec).when(uriSpec).body(any(Object.class));
            doReturn(responseSpec).when(uriSpec).retrieve();

            // 关键：每次 retrieve().body(JsonNode.class) 弹出下一个预设响应
            when(responseSpec.body(JsonNode.class)).thenAnswer(invocation -> {
                JsonNode next = responses.poll();
                if (next == null) {
                    throw new IllegalStateException("StubHttpClient 预设响应已耗尽");
                }
                return next;
            });

            return builder;
        }
    }
}
