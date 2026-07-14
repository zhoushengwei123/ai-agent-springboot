package com.example.aiagent.customer.agent.dto;

import com.example.aiagent.customer.approval.dto.PendingActionSummary;
import com.example.aiagent.customer.intent.IntentAnalysisResponse;

import java.util.List;
import java.util.Map;

/**
 * 阶段 5.6 Human Approval 版客服 Agent Chat 响应。
 *
 * <p>这个响应在阶段 5.5 的 {@link CustomerAgentToolCallingResponse} 基础上增加 {@code pendingActions} 字段，
 * 用于展示本轮模型自主「提议」的有副作用动作。它是阶段 5.6 接口
 * {@code POST /api/v1/cs/agent/chat-with-actions} 的响应模型。</p>
 *
 * <p>和 {@link CustomerAgentToolCallingResponse} 的区别：
 * <ul>
 *   <li>新增 {@code pendingActions}：本轮生成的待确认动作列表，前端要据此展示「确认按钮」。</li>
 *   <li>mode 固定为 {@code SPRING_AI_TOOL_CALLING_WITH_ACTIONS}，便于区分 5.5 的纯只读模式。</li>
 *   <li>{@code toolResults} 同时包含只读工具结果和动作提议摘要，方便调用方一次看完整个工具链。</li>
 * </ul>
 * </p>
 *
 * @param answer 模型基于工具结果和动作提议生成的最终回答。
 * @param conversationId 会话 ID。
 * @param userMessageId 用户消息 ID。
 * @param aiMessageId AI 消息 ID。
 * @param intent 前置意图识别结果。
 * @param mode 执行模式，固定为 SPRING_AI_TOOL_CALLING_WITH_ACTIONS。
 * @param handoffRequired 是否需要人工接管。
 * @param toolResults 工具执行摘要（含只读工具和动作提议）。
 * @param pendingActions 本轮生成的待确认动作列表。
 * @param trace 调试 trace。
 */
public record CustomerAgentActionChatResponse(
        String answer,
        Long conversationId,
        Long userMessageId,
        Long aiMessageId,
        IntentAnalysisResponse intent,
        String mode,
        boolean handoffRequired,
        List<CustomerAgentChatResponse.ToolResult> toolResults,
        List<PendingActionSummary> pendingActions,
        Map<String, Object> trace
) {
}
