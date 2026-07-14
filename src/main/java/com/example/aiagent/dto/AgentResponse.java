package com.example.aiagent.dto;

import java.util.List;

/**
 * Agent 接口响应体。
 *
 * 对应接口：POST /api/agent/chat
 *
 * 和 ChatResponse 的区别：
 *   ChatResponse 只返回最终 answer。
 *   AgentResponse 额外返回 steps（每一步的 Thought/Action/Observation），
 *   让前端能可视化 Agent 的完整思维过程。
 *
 * @param conversationId    会话 ID。客户端下一次继续对话时回传它
 * @param answer            Agent 的最终自然语言回答（如果被动作型工具拦截，这里是"确认提示"）
 * @param steps             每一步的 trace，用于 agent.html 可视化和调试
 * @param finished          true = 正常走到 Final Answer 结束；
 *                          false = 被强制截断（达到 maxIterations）或被动作型工具拦截
 * @param truncated         true = 因达到 maxIterations 被截断（这是异常情况，前端应该提示）
 * @param requiresConfirmation 当动作型工具被拦截时为 true，前端应展示确认提示
 * @param pendingActionId      当 requiresConfirmation=true 时，前端拿这个 ID 调确认接口
 */
public record AgentResponse(
        String conversationId,
        String answer,
        List<AgentStep> steps,
        boolean finished,
        boolean truncated,
        Boolean requiresConfirmation,
        Long pendingActionId
) {

    /**
     * 普通完成的简化构造（不需要确认、未被截断）。
     */
    public AgentResponse(String conversationId, String answer, List<AgentStep> steps) {
        this(conversationId, answer, steps, true, false, null, null);
    }
}
