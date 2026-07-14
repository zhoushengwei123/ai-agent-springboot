package com.example.aiagent.customer.agent.eval.dto;

import java.util.Map;

/**
 * AgentGraph 评估 run 的轻量响应。
 *
 * @param runId 本次评估任务 ID。
 * @param status DONE / FAILED。
 * @param itemCount 实际执行样本数。
 * @param passedCount 通过样本数。
 * @param overallMetrics 聚合指标。
 * @param costMs 总耗时。
 */
public record AgentGraphEvalRunResponse(
        Long runId,
        String status,
        int itemCount,
        int passedCount,
        Map<String, Object> overallMetrics,
        long costMs
) {
}
