package com.example.aiagent.customer.agent.dto;

import com.example.aiagent.customer.intent.IntentAnalysisResponse;

import java.util.List;
import java.util.Map;

/**
 * 阶段 5.5 Spring AI Tool Calling 版客服 Agent 响应。
 *
 * <p>这个响应和阶段 4.5 的 {@link CustomerAgentChatResponse} 不同：
 * 阶段 4.5 返回的是规则路由结果；阶段 5.5 返回的是 ChatClient + ToolCallingAdvisor 执行后的模型最终回答。
 * 工具调用明细目前由各工具写入 toolResults 摘要，后续阶段可升级为统一 tool_call_log。</p>
 *
 * @param answer 模型基于工具结果生成的最终回答。
 * @param conversationId 会话 ID。
 * @param userMessageId 用户消息 ID。
 * @param aiMessageId AI 消息 ID。
 * @param intent 前置意图识别结果，用于风控和响应调试。
 * @param mode 执行模式，当前固定为 SPRING_AI_TOOL_CALLING。
 * @param handoffRequired 是否需要人工接管。
 * @param toolResults 工具执行摘要。
 * @param trace 调试 trace。
 */
public record CustomerAgentToolCallingResponse(
        String answer,
        Long conversationId,
        Long userMessageId,
        Long aiMessageId,
        IntentAnalysisResponse intent,
        String mode,
        boolean handoffRequired,
        List<CustomerAgentChatResponse.ToolResult> toolResults,
        Map<String, Object> trace
) {
}
