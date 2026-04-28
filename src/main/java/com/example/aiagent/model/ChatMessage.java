package com.example.aiagent.model;

/**
 * 对话消息。
 *
 * 这是 OpenAI 兼容 messages 数组里最核心的数据结构。
 *
 * role 的常见取值：
 * system：系统规则
 * user：用户消息
 * assistant：模型回复
 */
public record ChatMessage(
        String role,
        String content
) {
}
