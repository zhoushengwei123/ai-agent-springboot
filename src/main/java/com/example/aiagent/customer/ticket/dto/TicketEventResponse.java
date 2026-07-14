package com.example.aiagent.customer.ticket.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 工单事件响应。
 *
 * @param id 事件 ID。
 * @param eventType 事件类型。
 * @param fromStatus 状态变更前状态。
 * @param toStatus 状态变更后状态。
 * @param operatorType 操作人类型。
 * @param operatorId 操作人 ID。
 * @param eventSummary 事件摘要。
 * @param eventPayload 事件 JSON 快照。
 * @param createdAt 事件发生时间。
 */
public record TicketEventResponse(
        Long id,
        String eventType,
        String fromStatus,
        String toStatus,
        String operatorType,
        Long operatorId,
        String eventSummary,
        String eventPayload,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime createdAt
) {
}
