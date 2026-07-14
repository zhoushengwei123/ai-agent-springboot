package com.example.aiagent.agent.tool;

/**
 * 工具执行结果状态（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   标准化工具执行后的状态，让上层（AgentExecutor）能统一处理，不用 try-catch 乱飞。
 *
 * 为什么需要标准化状态（对比手写版 v1）：
 *   v1 的 ToolRegistry.execute() 失败时直接 throw Exception，
 *   AgentExecutor 不得不用 try-catch 包着（AgentExecutor.java:224-230）。
 *   这导致"工具不存在"和"工具执行内部异常"混在一起，上层无法区分处理。
 *
 *   v2 的 ToolGateway 统一返回 ToolExecutionResult（带 status），
 *   上层根据 status 决定怎么把结果/错误喂回模型，不再需要 try-catch。
 *
 * 状态机：
 *   SUCCESS      工具执行成功，result 字段有值
 *   TOOL_NOT_FOUND  工具名未注册（模型输出了不存在的工具）→ 可重试（让模型换工具）
 *   VALIDATION_FAILED  参数校验失败（模型生成的参数不合法）→ 可重试（让模型重新生成参数）
 *   EXECUTION_FAILED   工具执行内部异常（如数据库连不上）→ 根据 retryable 判断
 */
public enum ToolExecutionStatus {

    /** 工具执行成功。 */
    SUCCESS,

    /** 工具未注册（模型输出了不存在的工具名）。 */
    TOOL_NOT_FOUND,

    /** 参数校验失败（模型生成的参数不合法）。 */
    VALIDATION_FAILED,

    /** 工具执行内部异常（如下游服务不可用、数据库异常）。 */
    EXECUTION_FAILED
}
