package com.example.aiagent.springai.agent.dto;

import com.example.aiagent.dto.AgentStep;

import java.util.List;

/**
 * Spring AI 版 Agent 响应体。
 *
 * <p>为什么不直接修改旧 AgentResponse：
 * 第 5 阶段新增了 runId、traceId、stopReason 这些可观测字段；
 * 旧 /api/agent/chat 仍作为手写版对照，不应该因为 v2 接口学习需求改变返回契约。</p>
 *
 * @param conversationId       会话 ID
 * @param runId                agent_run.id，用于查询 agent_step 回放
 * @param traceId              本次执行的 trace ID
 * @param answer               最终回答或拦截提示
 * @param steps                本次请求内存 trace
 * @param finished             是否正常完成
 * @param truncated            是否达到 maxIterations 被截断
 * @param stopReason           FINAL_ANSWER / FINISH_TOOL / MAX_ITERATIONS / BLOCKED_ON_CONFIRM
 * @param requiresConfirmation 是否需要人工确认
 * @param pendingActionId      待确认动作 ID；没有则为 null
 */
public record SpringAiAgentResponse(
        String conversationId,
        Long runId,
        String traceId,
        String answer,
        List<AgentStep> steps,
        boolean finished,
        boolean truncated,
        String stopReason,
        Boolean requiresConfirmation,
        Long pendingActionId
) {
}
