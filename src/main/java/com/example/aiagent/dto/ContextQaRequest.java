package com.example.aiagent.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 基于上下文问答的请求。
 *
 * 这里先只传 question。
 * context 暂时由后端写死，用来模拟后续 RAG 检索出来的资料。
 */
public record ContextQaRequest(
        /**
         * 用户问题。
         *
         * 示例：
         * "员工每年有几天年假？"
         */
        @NotBlank(message = "question 不能为空")
        String question
) {
}
