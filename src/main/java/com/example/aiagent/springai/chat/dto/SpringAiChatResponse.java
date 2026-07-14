package com.example.aiagent.springai.chat.dto;

/**
 * Spring AI 版聊天响应（第 1 阶段）。
 *
 * 职责：
 *   承载 /api/v2/chat 接口的响应体。
 *
 * 设计说明：
 *   - 字段和手写版 ChatResponse 保持一致（conversationId + answer），
 *     方便前端在 /api/chat 和 /api/v2/chat 之间无感切换。
 *   - 第 1 阶段只返回纯文本 answer。后续阶段接入 ChatMemory / RAG / Trace 后，
 *     这里会扩展（如 token 用量、检索来源、trace_id 等）。
 *
 * @param conversationId 本次请求归属的会话 ID（第一次请求时由后端生成）
 * @param answer         大模型的完整回答
 */
public record SpringAiChatResponse(
        String conversationId,
        String answer
) {
}
