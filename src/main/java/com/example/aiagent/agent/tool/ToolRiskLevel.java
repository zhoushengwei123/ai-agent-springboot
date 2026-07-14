package com.example.aiagent.agent.tool;

/**
 * 工具风险等级（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   给每个工具打一个风险标签，ToolPolicy 据此决定执行策略。
 *
 * 为什么需要风险分级（生产环境的核心安全机制）：
 *   - 只读工具（查时间、查用户）即使被模型滥用，也不会改数据，风险低
 *   - 动作工具（发通知、改状态）一旦执行就有副作用，需要更严格的控制
 *   - 高风险工具（删数据、转账）必须人工确认
 *   - 内部工具（健康检查、内部 API）可能根本不该暴露给模型
 *
 * 和现有 AiTool.isActionTool() 的关系：
 *   isActionTool() 是 boolean（只有"查询/动作"两档），粒度粗。
 *   ToolRiskLevel 是 4 档枚举，更精细。本阶段用枚举表达风险等级，
 *   ToolGateway 在执行前根据风险等级决定是否拦截。
 *
 * 映射关系（本阶段约定）：
 *   isActionTool() == false  → READ_ONLY
 *   isActionTool() == true   → ACTION
 *   （HIGH_RISK / INTERNAL 本阶段暂不使用，预留扩展）
 */
public enum ToolRiskLevel {

    /**
     * 只读工具：查时间、查用户、查订单状态、查知识库。
     * 无副作用，ToolPolicy 直接放行。
     */
    READ_ONLY,

    /**
     * 动作工具：发通知、改状态。
     * 有副作用。本阶段在 Agent 循环里默认拦截（走人工确认），由 AgentCallbacks 处理。
     * ToolGateway 本身不强制拦截，拦截策略在 AgentExecutor 层（沿用现有 isActionTool 逻辑）。
     */
    ACTION,

    /**
     * 高风险工具：删数据、转账、退款。
     * 预留：第 6 阶段（Human Approval）会用，必须人工确认才能执行。
     */
    HIGH_RISK,

    /**
     * 内部工具：健康检查、内部管理 API。
     * 预留：不暴露给模型，只在后端内部调用。
     */
    INTERNAL
}
