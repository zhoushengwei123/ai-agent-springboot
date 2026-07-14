package com.example.aiagent.customer.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 会话响应 DTO。
 *
 * <p>会话响应只返回会话主状态，不内联全部消息。
 * 原因是会话列表通常只需要状态和最后消息时间；消息明细应该通过独立接口分页获取，避免列表接口过重。</p>
 */
public record CsConversationResponse(
        Long id,
        Long tenantId,
        String conversationNo,
        Long customerId,
        String channelType,
        String conversationStatus,
        String currentIntent,
        String sentiment,
        String riskLevel,
        Long assignedQueueId,
        Long assignedAgentId,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime lastMessageAt,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime createdAt
) {
}
