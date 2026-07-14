package com.example.aiagent.agent.tool;

import org.springframework.stereotype.Component;

/**
 * 默认工具策略（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   ToolPolicy 的默认实现。本阶段只做最小化的风险等级检查。
 *
 * 本阶段策略（学习阶段，最小放行）：
 *   - READ_ONLY   → 放行
 *   - ACTION      → 放行（动作型工具的拦截由 AgentExecutor 层的 isActionTool 逻辑处理，
 *                           不在 ToolPolicy 里重复，避免双重拦截）
 *   - HIGH_RISK   → 拒绝（本阶段没有高风险工具，预留；真出现就拒绝，安全第一）
 *   - INTERNAL    → 拒绝（内部工具不暴露给模型）
 *
 * 后续阶段会扩展（不在本阶段做）：
 *   - 第 6 阶段：HIGH_RISK 走人工确认
 *   - 真正权限系统：按 userId 校验是否有权调用该工具
 *   - 限流：按 userId / toolName 限流
 *
 * 为什么是 @Component：
 *   ToolGateway 通过构造注入它。未来要换策略，实现一个新的 ToolPolicy Bean，
 *   用 @Primary 或 @ConditionalOnProperty 切换，不用改 ToolGateway。
 */
@Component
public class DefaultToolPolicy implements ToolPolicy {

    @Override
    public ToolPolicyDecision check(ToolExecutionRequest request, ToolRiskLevel riskLevel) {
        // 第 1 步：高风险工具直接拒绝（本阶段安全兜底，虽然还没有 HIGH_RISK 工具）。
        if (riskLevel == ToolRiskLevel.HIGH_RISK) {
            return ToolPolicyDecision.deny("高风险工具，需要人工确认后执行：" + request.toolName());
        }

        // 第 2 步：内部工具不暴露给模型（预留）。
        if (riskLevel == ToolRiskLevel.INTERNAL) {
            return ToolPolicyDecision.deny("内部工具，不允许通过模型调用：" + request.toolName());
        }

        // 第 3 步：READ_ONLY / ACTION 放行。
        // 注意：ACTION 工具的"动作拦截"由 AgentExecutor 层处理（沿用现有 isActionTool 逻辑），
        //       ToolPolicy 不重复拦截，职责单一。
        return ToolPolicyDecision.allow();
    }
}
