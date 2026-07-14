package com.example.aiagent.springai.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.chat.messages.Message;

import java.util.List;

/**
 * Human Approval 中断异常。
 *
 * <p>为什么这里用“特定异常”而不是让 Advisor 直接写 HTTP 响应：
 * Spring AI 的 Advisor 处在 ChatClient 内部调用链上，它的职责是“决定这次模型调用
 * 是否还能继续往后走”，而不是直接关心 Controller 怎么回前端。
 *
 * 第六阶段主纲要求的做法正是：
 * - Advisor 发现动作型工具不能自动执行；
 * - 不在 Advisor 里阻塞等待人工确认；
 * - 而是抛出一个带完整中断上下文的特定异常；
 * - 业务层接住后持久化状态、返回 pending_action 给前端。
 *
 * 这样分层最清楚：
 * Advisor 只负责“中断判定 + 生成中断上下文”，
 * Service 负责“怎么保存、怎么返回、怎么恢复”。</p>
 *
 * @param agentRunId        本次 Spring AI Agent 的 agent_run.id
 * @param pendingActionId   新创建的 pending_action.id
 * @param confirmMessage    返回给用户的确认提示
 * @param messagesSnapshot  被中断那一刻的 Spring AI Message 快照（已包含 assistant tool_calls）
 * @param thought           模型本轮 assistant 文本（可理解为本轮的 Thought）
 * @param toolName          被拦截的动作型工具名
 * @param arguments         被拦截工具的参数
 */
public record ApprovalRequiredException(
        Long agentRunId,
        Long pendingActionId,
        String confirmMessage,
        List<Message> messagesSnapshot,
        String thought,
        String toolName,
        JsonNode arguments
) {
}
