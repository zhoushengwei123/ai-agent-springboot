package com.example.aiagent.agent.tool;

import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * ToolGateway 默认实现（第 2 阶段核心 —— 工具治理 + 执行 + 归一化）。
 *
 * 职责：
 *   把"工具执行"从 AgentExecutor 里彻底解耦。AgentExecutor 从此只调 ToolGateway.execute()，
 *   不再直接调 ToolRegistry.execute()。
 *
 * 治理流水线（execute 方法的执行步骤）：
 *   1. 查工具是否存在 → 不存在返回 TOOL_NOT_FOUND
 *   2. 查风险等级 + 跑 ToolPolicy → 拒绝返回 VALIDATION_FAILED
 *   3. 执行工具（try-catch 兜底）→ 异常返回 EXECUTION_FAILED
 *   4. 成功返回 SUCCESS
 *
 * 关键设计：异常归一化。
 *   无论工具内部抛什么异常，ToolGateway 都吞掉，转成带 errorMessage 的 ToolExecutionResult。
 *   上层 AgentExecutor 不再需要 try-catch，直接查 result.isSuccess() 判断。
 *   errorMessage 会作为 Observation 喂回模型（Agent 自愈的关键）。
 *
 * 协作：
 *   - ToolRegistry：按 name 查工具对象（纯注册中心）
 *   - ToolPolicy：执行前策略检查（权限/限流扩展点）
 *
 * 为什么是 @Component：
 *   AgentExecutor 通过构造注入它。整个应用一个单例。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DefaultToolGateway implements ToolGateway {

    private final ToolRegistry toolRegistry;
    private final ToolPolicy toolPolicy;

    /**
     * 执行一次工具调用（经过完整治理流水线）。
     *
     * 本方法是 AgentExecutor 唯一的工具执行入口。无论成功失败都返回 ToolExecutionResult，
     * 不抛异常（所有异常已被归一化成 EXECUTION_FAILED）。
     *
     * @param request 工具执行请求
     * @return 统一结果（含状态、结果/错误、耗时）
     */
    @Override
    public ToolExecutionResult execute(ToolExecutionRequest request) {
        long startTime = System.currentTimeMillis();
        String toolName = request.toolName();

        // 第 1 步：查工具是否存在。
        // 工具不存在说明模型输出了不存在的工具名（模型幻觉或 schema 不一致），
        // 返回 TOOL_NOT_FOUND，让模型在下一轮换工具（retryable=true）。
        AiTool tool = toolRegistry.getTool(toolName);
        if (tool == null) {
            long costMs = System.currentTimeMillis() - startTime;
            log.warn("ToolGateway 工具不存在 toolName={}", toolName);
            return ToolExecutionResult.failure(
                    ToolExecutionStatus.TOOL_NOT_FOUND, toolName,
                    "工具不存在：" + toolName, true, costMs);
        }

        // 第 2 步：查风险等级 + 跑策略检查。
        ToolRiskLevel riskLevel = resolveRiskLevel(tool);
        ToolPolicyDecision decision = toolPolicy.check(request, riskLevel);
        if (!decision.allowed()) {
            long costMs = System.currentTimeMillis() - startTime;
            log.warn("ToolGateway 策略拒绝 toolName={}, reason={}", toolName, decision.reason());
            return ToolExecutionResult.failure(
                    ToolExecutionStatus.VALIDATION_FAILED, toolName,
                    decision.reason(), false, costMs);
        }

        // 第 3 步：执行工具（try-catch 兜底，把异常归一化）。
        // 关键：这里吞掉所有异常，不让它飞到 AgentExecutor。
        // 失败原因会作为 errorMessage，最终作为 Observation 喂回模型。
        try {
            String result = tool.execute(request.arguments());
            long costMs = System.currentTimeMillis() - startTime;
            log.info("ToolGateway 工具执行成功 toolName={}, costMs={}", toolName, costMs);
            return ToolExecutionResult.success(toolName, result, costMs);
        } catch (Exception ex) {
            long costMs = System.currentTimeMillis() - startTime;
            log.warn("ToolGateway 工具执行失败 toolName={}, costMs={}, error={}",
                    toolName, costMs, ex.getMessage());
            // 大多数执行异常是可重试的（数据库连不上、第三方超时），告诉模型可以重试。
            return ToolExecutionResult.failure(
                    ToolExecutionStatus.EXECUTION_FAILED, toolName,
                    "工具执行失败：" + ex.getMessage(), true, costMs);
        }
    }

    /**
     * 查询工具的风险等级。
     *
     * 本阶段的映射规则（简单，后续可扩展）：
     *   isActionTool() == true  → ACTION
     *   否则                     → READ_ONLY
     */
    @Override
    public ToolRiskLevel riskLevelOf(String toolName) {
        AiTool tool = toolRegistry.getTool(toolName);
        if (tool == null) {
            return null;
        }
        return resolveRiskLevel(tool);
    }

    /**
     * 根据工具对象解析风险等级（内部方法）。
     *
     * 本阶段用 isActionTool() 做粗粒度映射。
     * 后续可以扩展成：工具自己声明风险等级（AiTool 接口加 riskLevel() 方法），
     * 或从配置/数据库读取。
     */
    private ToolRiskLevel resolveRiskLevel(AiTool tool) {
        return tool.isActionTool() ? ToolRiskLevel.ACTION : ToolRiskLevel.READ_ONLY;
    }
}
