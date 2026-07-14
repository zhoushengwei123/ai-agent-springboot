package com.example.aiagent.customer.copilot.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 推荐回复请求。
 *
 * <p>Copilot 会先调 RAG 拿知识引用，再基于引用 + 会话上下文生成回复草稿。</p>
 *
 * @param tenantId 租户边界。
 * @param conversationId 会话 ID。
 * @param agentId 客服 ID。
 * @param customerQuestion 可选；不传时用会话里最后一条客户消息作为问题。
 * @param knowledgeSpaceId 知识空间 ID，不传默认 12。
 */
public record CopilotReplyRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotNull(message = "conversationId 不能为空") Long conversationId,
        Long agentId,
        String customerQuestion,
        Long knowledgeSpaceId
) {
}
