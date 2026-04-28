package com.example.aiagent.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 聊天请求参数。
 *
 * record 是 Java 16+ 的语法，适合定义简单数据对象。
 * 它会自动生成构造方法、getter、equals、hashCode、toString。
 *
 * 这里等价于一个只有 message 字段的 DTO。
 */
public record ChatRequest(
        /**
         * 会话 ID。
         *
         * 第一次聊天可以不传，后端会自动创建并在响应里返回。
         * 后续继续对话时，把上一次返回的 conversationId 带回来，
         * 后端就能查到历史消息，让模型理解上下文。
         */
        String conversationId,

        /**
         * 用户输入的问题。
         *
         * @NotBlank 表示：
         * 1. 不能是 null。
         * 2. 不能是空字符串 ""。
         * 3. 不能全是空格 "   "。
         *
         * message 参数是发给大模型的用户消息。
         */
        @NotBlank(message = "message 不能为空")
        String message
) {
}
