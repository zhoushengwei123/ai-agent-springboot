package com.example.aiagent.springai.agent;

import com.example.aiagent.dto.AgentStep;
import org.springframework.ai.chat.messages.Message;

import java.util.List;

/**
 * Spring AI 版 ReAct 执行结果。
 *
 * <p>职责：
 * Executor 是纯循环引擎，它不能直接返回 HTTP DTO，也不直接操作数据库终态。
 * 这个 record 是 Executor 和 Service 之间的内部契约：Executor 告诉 Service
 * 最终回答、trace、stopReason、是否被截断，以及最新 messages 快照。</p>
 *
 * @param finalAnswer       最终回答或确认提示
 * @param steps             本次执行产生的步骤
 * @param finished          是否正常完成
 * @param truncated         是否达到 maxIterations
 * @param pendingActionId   动作型工具拦截产生的 pending_action.id
 * @param messagesSnapshot  最新 Spring AI Message 快照，用于 agent_run 调试记录
 * @param stopReason        FINAL_ANSWER / FINISH_TOOL / MAX_ITERATIONS / BLOCKED_ON_CONFIRM
 */
public record SpringAiAgentExecutionResult(
        String finalAnswer,
        List<AgentStep> steps,
        boolean finished,
        boolean truncated,
        Long pendingActionId,
        List<Message> messagesSnapshot,
        String stopReason
) {
}
