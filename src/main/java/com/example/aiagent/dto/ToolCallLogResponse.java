package com.example.aiagent.dto;

import java.time.LocalDateTime;

/**
 * 工具调用审计日志响应 DTO。
 *
 * 注意：Controller 不直接返回 ToolCallLogEntity。
 * Entity 对应数据库表，DTO 对应接口响应。
 * 这样以后数据库字段变化时，不会直接影响前端接口契约。
 */
public record ToolCallLogResponse(
        Long id,
        String conversationId,
        String toolCallId,
        String toolName,
        String argumentsJson,
        String resultJson,
        String status,
        String errorMessage,
        Long costMs,
        LocalDateTime createdAt
) {
}
