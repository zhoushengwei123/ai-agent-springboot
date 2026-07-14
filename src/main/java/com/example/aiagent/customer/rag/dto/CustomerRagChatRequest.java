package com.example.aiagent.customer.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 客服知识库问答请求。
 *
 * <p>这个请求用于阶段 3 的客服 RAG 问答接口。
 * 如果传 conversationId，系统会把用户消息、AI 回复和 citation 写入会话链路；
 * 如果不传 conversationId，则只做一次无会话检索问答。</p>
 */
public record CustomerRagChatRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "knowledgeSpaceId 不能为空")
        Long knowledgeSpaceId,

        Long conversationId,

        @NotBlank(message = "question 不能为空")
        String question,

        Integer topK,

        Double minSimilarity,

        List<String> chunkTypes
) {
}
