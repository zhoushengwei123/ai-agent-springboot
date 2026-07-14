package com.example.aiagent.customer.agent.eval.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 启动一次 AgentGraph 全链路评估的请求。
 *
 * <p>第一版采用同步执行：调用接口后逐条跑真实 chatWithGraph，并把每条结果落库。
 * 后续如果数据集变大，可以在保持同一 DTO 的前提下把 Runner 改成异步队列。</p>
 */
public record AgentGraphEvalRunRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,
        @NotNull(message = "datasetId 不能为空")
        Long datasetId,
        String runName,
        String agentVersion,
        String intentModelVersion,
        String ragConfigSnapshotJson,
        String evalConfigJson,
        Long baselineRunId,
        Integer limit
) {
}
