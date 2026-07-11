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
        String answer,

        /**
         * 是否需要人工确认。
         *
         * 当动作型工具被触发时，后端不会直接执行，而是创建 pending_action。
         * 此时 requiresConfirmation = true，前端应该展示确认提示。
         *
         * 普通回答和查询型工具调用时，requiresConfirmation = null。
         */
        Boolean requiresConfirmation,

        /**
         * 待确认动作 ID。
         *
         * 当 requiresConfirmation = true 时，前端拿到这个 ID，
         * 用户确认后调用 /api/pending-actions/{pendingActionId}/confirm。
         * 用户取消则调用 /api/pending-actions/{pendingActionId}/cancel。
         */
        Long pendingActionId
) {
    /**
     * 普通回答的简化构造（不需要确认）。
     */
    public ChatResponse(String conversationId, String answer) {
        this(conversationId, answer, null, null);
    }
}
