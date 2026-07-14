package com.example.aiagent.agent.tool;

/**
 * 工具执行策略（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   在工具真正执行前，做"是否允许执行"的检查。
 *   这是工具治理的核心扩展点——权限、限流、配额、黑白名单都从这里接。
 *
 * 设计理由（为什么抽成接口而不是写死在 ToolGateway 里）：
 *   - 治理策略会变化（学习阶段简单放行，生产阶段要接权限系统）
 *   - 抽成接口后，换策略不用改 ToolGateway（开闭原则）
 *   - 后续阶段（第 6 阶段 Human Approval）可以实现更严格的策略
 *
 * 本阶段的默认实现（见 DefaultToolPolicy）：
 *   只做风险等级检查（READ_ONLY 放行），其它全部放行。
 *   真正的权限系统/限流系统留后续阶段。
 */
public interface ToolPolicy {

    /**
     * 检查工具是否允许执行。
     *
     * @param request 工具执行请求
     * @param riskLevel 工具的风险等级（由 ToolGateway 根据工具查出来传入）
     * @return 策略决策（允许/拒绝 + 原因）
     */
    ToolPolicyDecision check(ToolExecutionRequest request, ToolRiskLevel riskLevel);
}
