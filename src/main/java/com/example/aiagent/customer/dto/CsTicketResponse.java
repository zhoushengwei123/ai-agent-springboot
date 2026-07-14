package com.example.aiagent.customer.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 工单响应 DTO。
 *
 * <p>工单是后续行业能力的统一承接对象。
 * 当前 DTO 暴露工单状态、类型、风险、优先级和分配信息，方便先验证种子数据和列表查询。</p>
 */
public record CsTicketResponse(
        Long id,
        Long tenantId,
        String ticketNo,
        Long customerId,
        Long conversationId,
        String ticketType,
        String ticketStatus,
        String priority,
        String riskLevel,
        String sentiment,
        Long assignedQueueId,
        Long assignedAgentId,
        String title,
        Boolean escalated,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime createdAt
) {
}
