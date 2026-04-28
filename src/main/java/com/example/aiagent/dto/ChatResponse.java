package com.example.aiagent.dto;

/**
 * 普通聊天接口响应结果。
 *
 * 非流式接口 /api/chat 会返回这个对象。
 * 流式接口 /api/chat/stream 不使用这个对象，因为它返回的是 SSE 事件流。
 */
public record ChatResponse(
        /**
         * 会话 ID。
         *
         * 客户端需要保存这个值。
         * 下一次继续对话时，把它放到请求体的 conversationId 字段里。
         */
        String conversationId,

        /**
         * 大模型生成的完整回答。
         */
        String answer
) {
}
