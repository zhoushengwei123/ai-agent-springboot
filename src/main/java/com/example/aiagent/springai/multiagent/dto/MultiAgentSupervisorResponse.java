package com.example.aiagent.springai.multiagent.dto;

import java.util.List;
import java.util.Map;

/**
 * 第九阶段最小 supervisor 模式响应体。
 *
 * @param conversationId 会话 ID
 * @param runId 对应的 `agent_run.id`
 * @param answer 最终给用户的答案
 * @param status 当前运行状态，主要是 `DONE / FAILED`
 * @param finished 是否已进入终态
 * @param collaborationRounds 实际协作轮数
 * @param estimatedTokenCost 粗略估算的 token 成本
 * @param finalAgent 最后输出答案的 agent，按约束只能是 supervisor 或 reviewer
 * @param agentWhitelist 各 agent 允许访问的能力白名单，便于 debug
 * @param trace 协作轨迹
 */
public record MultiAgentSupervisorResponse(
        String conversationId,
        Long runId,
        String answer,
        String status,
        boolean finished,
        int collaborationRounds,
        int estimatedTokenCost,
        String finalAgent,
        Map<String, List<String>> agentWhitelist,
        List<MultiAgentTraceStep> trace
) {
}
