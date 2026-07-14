package com.example.aiagent.customer.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 会话消息响应 DTO。
 *
 * <p>消息接口返回的是会话时间线中的单条消息。
 * 当前阶段先返回文本、发送者、风险和意图；后续接入附件、引用来源、富内容时再扩展字段。</p>
 */
public record CsMessageResponse(
        Long id,
        Long tenantId,
        Long conversationId,
        String senderType,
        Long senderId,
        String messageType,
        String contentText,
        Boolean llmGenerated,
        String riskLevel,
        String intentCode,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime createdAt
) {
}
