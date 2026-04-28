package com.example.aiagent.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 结构化输出练习请求。
 *
 * 这里仍然只接收一个 message。
 * 但和普通聊天不同，这个接口要求模型返回固定 JSON 结构。
 */
public record JsonPromptRequest(
        /**
         * 用户输入的一句话。
         *
         * 例如：
         * "帮我写一个 Spring Boot Controller"
         */
        @NotBlank(message = "message 不能为空")
        String message
) {
}
