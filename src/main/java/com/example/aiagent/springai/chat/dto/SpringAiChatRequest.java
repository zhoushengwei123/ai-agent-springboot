package com.example.aiagent.springai.chat.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Spring AI 版聊天请求参数（第 1 阶段）。
 *
 * 职责：
 *   承载 /api/v2/chat 接口的请求体。
 *
 * 和手写版 ChatRequest 的关系（双轨并存）：
 *   - 手写版 ChatRequest（com.example.aiagent.dto.ChatRequest）→ 给 /api/chat 用
 *   - 本类 SpringAiChatRequest → 给 /api/v2/chat 用
 *   两者字段几乎一致（conversationId + message），但分属不同包，互不干扰。
 *   这样做是为了"对照基准"：面试时能直接对比两套请求体，讲清迁移前后差异。
 *
 * 为什么用 record：
 *   - 不可变、自动生成构造/getter/equals/hashCode/toString
 *   - Spring Boot 3+ + Jackson 对 record 的反序列化支持完善
 *
 * @param conversationId 会话 ID，第一次可不传（后端自动创建并在响应返回）
 * @param message        用户本次输入的问题，不能为空
 */
public record SpringAiChatRequest(
        String conversationId,

        @NotBlank(message = "message 不能为空")
        String message
) {
}
