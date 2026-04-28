package com.example.aiagent.dto;

/**
 * 原始模型响应。
 *
 * 这个 DTO 用于教学：观察模型在 Prompt 不严格时到底会返回什么。
 * 注意：真实业务接口一般不要直接依赖原始自然语言结果。
 */
public record RawModelResponse(
        /**
         * 模型原始返回内容。
         */
        String content
) {
}
