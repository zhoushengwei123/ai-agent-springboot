package com.example.aiagent.agent.tool;

/**
 * 工具策略决策（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   ToolPolicy.check() 的返回值，表达"允许/拒绝"以及拒绝原因。
 *
 * @param allowed  是否允许执行
 * @param reason   拒绝原因（allowed=false 时有值，会作为错误信息）
 */
public record ToolPolicyDecision(boolean allowed, String reason) {

    /** 便捷构造：允许执行。 */
    public static ToolPolicyDecision allow() {
        return new ToolPolicyDecision(true, null);
    }

    /** 便捷构造：拒绝执行。 */
    public static ToolPolicyDecision deny(String reason) {
        return new ToolPolicyDecision(false, reason);
    }
}
