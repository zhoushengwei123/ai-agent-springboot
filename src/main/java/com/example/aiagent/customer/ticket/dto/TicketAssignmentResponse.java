package com.example.aiagent.customer.ticket.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 工单分配历史响应。
 *
 * @param id 分配记录 ID。
 * @param fromQueueId 原队列 ID。
 * @param toQueueId 目标队列 ID。
 * @param fromAgentId 原客服 ID。
 * @param toAgentId 目标客服 ID。
 * @param assignmentType 分配类型，例如 AUTO_ROUTED、MANUAL_ASSIGN、ESCALATION。
 * @param assignmentReason 分配原因。
 * @param assignedAt 分配时间。
 */
public record TicketAssignmentResponse(
        Long id,
        Long fromQueueId,
        Long toQueueId,
        Long fromAgentId,
        Long toAgentId,
        String assignmentType,
        String assignmentReason,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime assignedAt
) {
}
