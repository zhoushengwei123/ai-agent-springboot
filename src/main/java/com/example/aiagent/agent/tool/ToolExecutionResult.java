package com.example.aiagent.agent.tool;

/**
 * 工具执行结果（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   标准化工具执行结果，让上层（AgentExecutor）统一处理，不再需要 try-catch。
 *
 * 和 v1 ToolRegistry.execute() 的本质区别：
 *   v1：成功返回 String，失败 throw Exception（上层被迫 try-catch）
 *   v2：成功/失败都返回 ToolExecutionResult，上层查 status 判断（无 try-catch）
 *
 * 字段对照主纲 V2 第 2 阶段定义：
 *   status        执行状态（见 ToolExecutionStatus 枚举）
 *   toolName      工具名（失败时也带上，便于审计/日志）
 *   result        成功结果（status=SUCCESS 时有值，否则 null）
 *   errorMessage  错误信息（status≠SUCCESS 时有值，会作为 Observation 喂回模型）
 *   errorCode     错误码（预留：分类统计、告警）
 *   retryable     是否可重试（告诉模型"换个工具/重新生成参数"还是"放弃"）
 *   costMs        耗时（毫秒，审计用）
 *
 * @param status      执行状态
 * @param toolName    工具名
 * @param result      成功结果（status=SUCCESS 时有值）
 * @param errorMessage 错误信息（status≠SUCCESS 时有值）
 * @param errorCode   错误码（预留）
 * @param retryable   是否可重试
 * @param costMs      耗时毫秒
 */
public record ToolExecutionResult(
        ToolExecutionStatus status,
        String toolName,
        String result,
        String errorMessage,
        String errorCode,
        boolean retryable,
        long costMs
) {

    /**
     * 便捷构造：成功结果。
     *
     * @param toolName 工具名
     * @param result   成功结果字符串
     * @param costMs   耗时
     * @return status=SUCCESS 的结果
     */
    public static ToolExecutionResult success(String toolName, String result, long costMs) {
        return new ToolExecutionResult(ToolExecutionStatus.SUCCESS, toolName, result, null, null, false, costMs);
    }

    /**
     * 便捷构造：失败结果。
     *
     * @param status       失败状态（TOOL_NOT_FOUND / VALIDATION_FAILED / EXECUTION_FAILED）
     * @param toolName     工具名
     * @param errorMessage 错误信息（会作为 Observation 喂回模型）
     * @param retryable    是否可重试
     * @param costMs       耗时
     * @return 对应失败状态的结果
     */
    public static ToolExecutionResult failure(ToolExecutionStatus status, String toolName,
                                              String errorMessage, boolean retryable, long costMs) {
        return new ToolExecutionResult(status, toolName, null, errorMessage, null, retryable, costMs);
    }

    /**
     * 是否执行成功（上层用这个判断，不用直接比 status 枚举）。
     */
    public boolean isSuccess() {
        return status == ToolExecutionStatus.SUCCESS;
    }
}
