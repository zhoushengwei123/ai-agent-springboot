package com.example.aiagent.agent.tool;

/**
 * 工具执行网关（第 2 阶段核心 —— 工具治理的统一入口）。
 *
 * 职责：
 *   所有工具执行都必须经过这里。ToolGateway 在执行前做治理检查，
 *   在执行后归一化结果/异常，向上层（AgentExecutor）提供统一的 ToolExecutionResult。
 *
 * 这是本阶段最重要的设计（也是面试核心故事）：
 *   你手写 ToolGateway 是为了把"工具治理（权限/校验/审计/超时）"从 AgentExecutor 里解耦。
 *   AgentExecutor 从此只管"循环编排"，不再关心"工具怎么执行、失败了怎么处理"。
 *
 *   ★ 关键：这个设计思想与 Spring AI 2.0 的官方设计不谋而合 ——
 *     Spring AI 2.0 把工具执行从 ChatModel 里移除，统一交给 ToolCallingAdvisor（一个 Advisor）。
 *     你在第 2 步用 @Tool 重写时，会发现 ToolCallingAdvisor 做的事和你的 ToolGateway 一致：
 *     都是"把工具治理从执行器里解耦"。
 *
 * 和现有 ToolRegistry 的分工：
 *   ToolRegistry：工具的"注册中心"（按 name 找工具、提供 schema）。纯数据查询，无治理。
 *   ToolGateway：工具的"执行网关"（治理 + 执行 + 归一化）。内部委托 ToolRegistry 找工具。
 *
 *   调用链：AgentExecutor → ToolGateway.execute() → ToolRegistry.getTool() → AiTool.execute()
 */
public interface ToolGateway {

    /**
     * 执行一次工具调用（经过治理）。
     *
     * 这是 AgentExecutor 唯一的工具执行入口。
     * 无论成功失败，都返回 ToolExecutionResult（不抛异常，异常已被归一化）。
     *
     * @param request 工具执行请求（工具名、参数、上下文）
     * @return 统一的结果对象（含状态、结果/错误、耗时）
     */
    ToolExecutionResult execute(ToolExecutionRequest request);

    /**
     * 查询工具的风险等级（AgentExecutor 拦截动作型工具时用）。
     *
     * 为什么放在 ToolGateway 而不是直接问 ToolRegistry：
     *   风险等级是"治理信息"，归 ToolGateway 管。ToolRegistry 只管"工具存不存在"。
     *   后续如果风险等级来自配置/数据库，统一在 ToolGateway 层封装。
     *
     * @param toolName 工具名
     * @return 风险等级；工具不存在时返回 null（由调用方决定怎么处理）
     */
    ToolRiskLevel riskLevelOf(String toolName);
}
