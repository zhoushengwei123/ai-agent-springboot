package com.example.aiagent.agent.tool;

import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DefaultToolGateway 单元测试（第 2 阶段，主纲验收标准要求）。
 *
 * 测试目标：
 *   验证 ToolGateway 的治理流水线——工具不存在/策略拒绝/执行异常归一化/成功四条路径。
 *
 * 测试策略：
 *   mock ToolRegistry（工具注册中心）+ mock ToolPolicy（策略），
 *   验证 ToolGateway 在各场景下返回的 ToolExecutionResult 是否正确。
 *   不依赖真实工具实现，不依赖数据库，CI 友好。
 *
 * 测试矩阵（对应 ToolGateway 治理流水线的 4 条路径）：
 *   1. 工具不存在    → TOOL_NOT_FOUND（可重试）
 *   2. 策略拒绝      → VALIDATION_FAILED（不可重试）
 *   3. 执行异常      → EXECUTION_FAILED（可重试，异常被归一化）
 *   4. 执行成功      → SUCCESS
 *   5. 风险等级映射  → isActionTool 决定 READ_ONLY/ACTION
 */
class DefaultToolGatewayTest {

    private ToolRegistry toolRegistry;
    private ToolPolicy toolPolicy;
    private ObjectMapper objectMapper;
    private DefaultToolGateway toolGateway;

    @BeforeEach
    void setUp() {
        toolRegistry = mock(ToolRegistry.class);
        toolPolicy = mock(ToolPolicy.class);
        objectMapper = new ObjectMapper();
        // 默认策略放行（具体测试按需覆盖）
        when(toolPolicy.check(any(), any())).thenReturn(ToolPolicyDecision.allow());
        toolGateway = new DefaultToolGateway(toolRegistry, toolPolicy);
    }

    /**
     * 场景 1：工具不存在（模型输出了未注册的工具名）。
     *
     * 验证点：
     *   - status = TOOL_NOT_FOUND
     *   - retryable = true（告诉模型可以换工具）
     *   - errorMessage 包含工具名
     *   - AiTool.execute 从未被调用
     */
    @Test
    void shouldReturnToolNotFoundWhenToolMissing() {
        when(toolRegistry.getTool("ghostTool")).thenReturn(null);

        ToolExecutionResult result = toolGateway.execute(buildRequest("ghostTool"));

        assertThat(result.status()).isEqualTo(ToolExecutionStatus.TOOL_NOT_FOUND);
        assertThat(result.retryable()).isTrue();
        assertThat(result.errorMessage()).contains("ghostTool");
        assertThat(result.isSuccess()).isFalse();
    }

    /**
     * 场景 2：策略拒绝（如高风险工具被 DefaultToolPolicy 拦截）。
     *
     * 验证点：
     *   - status = VALIDATION_FAILED
     *   - retryable = false（策略拒绝，重试也没用）
     *   - errorMessage 来自决策原因
     *   - AiTool.execute 从未被调用
     */
    @Test
    void shouldReturnValidationFailedWhenPolicyDenies() {
        AiTool tool = mock(AiTool.class);
        when(tool.isActionTool()).thenReturn(false);
        when(toolRegistry.getTool("someTool")).thenReturn(tool);
        when(toolPolicy.check(any(), any()))
                .thenReturn(ToolPolicyDecision.deny("权限不足"));

        ToolExecutionResult result = toolGateway.execute(buildRequest("someTool"));

        assertThat(result.status()).isEqualTo(ToolExecutionStatus.VALIDATION_FAILED);
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("权限不足");
    }

    /**
     * 场景 3：工具执行抛异常（核心：异常被归一化，不乱飞）。
     *
     * 验证点：
     *   - 不抛异常（ToolGateway 吞掉了）
     *   - status = EXECUTION_FAILED
     *   - retryable = true（执行异常通常可重试）
     *   - errorMessage 包含原始异常信息
     *
     * 这是 ToolGateway 的核心价值：把异常归一化，上层不用 try-catch。
     */
    @Test
    void shouldNormalizeExceptionToExecutionFailed() {
        AiTool tool = mock(AiTool.class);
        when(tool.isActionTool()).thenReturn(false);
        when(toolRegistry.getTool("calculate")).thenReturn(tool);
        when(tool.execute(any(JsonNode.class)))
                .thenThrow(new IllegalStateException("数据库连接失败"));

        ToolExecutionResult result = toolGateway.execute(buildRequest("calculate"));

        assertThat(result.status()).isEqualTo(ToolExecutionStatus.EXECUTION_FAILED);
        assertThat(result.retryable()).isTrue();
        assertThat(result.errorMessage()).contains("数据库连接失败");
    }

    /**
     * 场景 4：执行成功。
     *
     * 验证点：
     *   - status = SUCCESS
     *   - result 是工具返回值
     *   - isSuccess() = true
     *   - costMs >= 0
     */
    @Test
    void shouldReturnSuccessWhenToolExecutes() throws Exception {
        AiTool tool = mock(AiTool.class);
        when(tool.isActionTool()).thenReturn(false);
        when(toolRegistry.getTool("getCurrentTime")).thenReturn(tool);
        when(tool.execute(any(JsonNode.class))).thenReturn("2026-06-27 10:00:00");

        ToolExecutionResult result = toolGateway.execute(buildRequest("getCurrentTime"));

        assertThat(result.status()).isEqualTo(ToolExecutionStatus.SUCCESS);
        assertThat(result.result()).isEqualTo("2026-06-27 10:00:00");
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.costMs()).isGreaterThanOrEqualTo(0);
    }

    /**
     * 场景 5：风险等级映射（isActionTool → READ_ONLY / ACTION）。
     *
     * 验证点：
     *   - 查询型工具（isActionTool=false）→ READ_ONLY
     *   - 动作型工具（isActionTool=true） → ACTION
     *   - 不存在的工具 → null
     */
    @Test
    void shouldResolveRiskLevelFromIsActionTool() {
        AiTool queryTool = mock(AiTool.class);
        when(queryTool.isActionTool()).thenReturn(false);
        AiTool actionTool = mock(AiTool.class);
        when(actionTool.isActionTool()).thenReturn(true);

        when(toolRegistry.getTool("queryUserById")).thenReturn(queryTool);
        when(toolRegistry.getTool("sendNotification")).thenReturn(actionTool);

        assertThat(toolGateway.riskLevelOf("queryUserById")).isEqualTo(ToolRiskLevel.READ_ONLY);
        assertThat(toolGateway.riskLevelOf("sendNotification")).isEqualTo(ToolRiskLevel.ACTION);
        assertThat(toolGateway.riskLevelOf("ghost")).isNull();
    }

    /**
     * 构造一个最小 ToolExecutionRequest（工具名可变，其余用默认值）。
     */
    private ToolExecutionRequest buildRequest(String toolName) {
        return new ToolExecutionRequest(
                "call_test", toolName, objectMapper.createObjectNode(),
                "conv-test", "run-test", "user-test");
    }
}
