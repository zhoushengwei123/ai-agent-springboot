package com.example.aiagent.agent;

import com.example.aiagent.dto.AgentStep;

import java.util.List;
import java.util.Map;

/**
 * Agent 执行器输出包。
 *
 * AgentExecutor.execute 方法返回这个对象，
 * 业务层（ReActAgentService）根据 finished/truncated/pendingActionId 决定怎么处理。
 *
 * 字段语义：
 * @param finalAnswer      最终回答。三种情况下都有值：
 *                         1. 正常完成 = 模型自然语言回答
 *                         2. 动作型工具拦截 = 确认提示文字
 *                         3. 被截断 = 截断原因说明
 * @param steps            完整 trace，每一步的 Thought/Action/Observation
 * @param finished         true = 正常走到 Final Answer 结束
 * @param truncated        true = 因达到 maxIterations 被强制截断
 * @param pendingActionId  非空 = 动作型工具被拦截，业务层应该返回确认提示
 * @param messagesSnapshot 执行器内部累积后的完整 messages 快照，恢复执行时必须使用它
 * @param stopReason       停止原因：FINAL_ANSWER / FINISH_TOOL / BLOCKED_ON_CONFIRM / MAX_ITERATIONS
 */
public record AgentExecutionResult(
        String finalAnswer,
        List<AgentStep> steps,
        boolean finished,
        boolean truncated,
        Long pendingActionId,
        List<Map<String, Object>> messagesSnapshot,
        String stopReason
) {
    public AgentExecutionResult(String finalAnswer,
                                List<AgentStep> steps,
                                boolean finished,
                                boolean truncated,
                                Long pendingActionId) {
        this(finalAnswer, steps, finished, truncated, pendingActionId, List.of(),
                resolveStopReason(finished, truncated, pendingActionId));
    }

    private static String resolveStopReason(boolean finished, boolean truncated, Long pendingActionId) {
        if (pendingActionId != null) {
            return "BLOCKED_ON_CONFIRM";
        }
        if (truncated) {
            return "MAX_ITERATIONS";
        }
        if (finished) {
            return "FINAL_ANSWER";
        }
        return "UNKNOWN";
    }
}
