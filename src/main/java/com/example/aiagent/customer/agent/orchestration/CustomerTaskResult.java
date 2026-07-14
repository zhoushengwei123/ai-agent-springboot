package com.example.aiagent.customer.agent.orchestration;

import java.util.List;
import java.util.Map;

/**
 * 领域 Agent 执行一个子任务后的统一结果协议。
 *
 * <p>Tool 返回值、pending action 和给用户看的结论分开存储，Aggregator 不需要解析自然语言判断
 * “到底有没有成功”。即使某个子任务失败，其它任务仍可返回成功结果，最终回答再逐项说明。</p>
 *
 * @param taskId 对应 CustomerTaskSpec.taskId。
 * @param taskType 任务类型。
 * @param agentRole 实际执行角色。
 * @param status 执行终态。
 * @param answer 当前子任务给用户的结论或追问。
 * @param toolResults 仅属于本任务的工具调用摘要。
 * @param pendingActions 仅属于本任务的待确认动作摘要。
 * @param errorCode 机器可读失败码。
 * @param errorMessage 排查和安全兜底信息，不应包含密钥或完整 PII。
 * @param attempts 本阶段执行尝试次数；后续重试阶段会递增。
 * @param latencyMs 子任务耗时。
 */
public record CustomerTaskResult(
        String taskId,
        CustomerTaskType taskType,
        CustomerAgentRole agentRole,
        CustomerTaskStatus status,
        String answer,
        List<Map<String, Object>> toolResults,
        List<Map<String, Object>> pendingActions,
        String errorCode,
        String errorMessage,
        int attempts,
        long latencyMs
) {
}
