package com.example.aiagent.customer.ticket.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 工单 SLA 响应。
 *
 * @param id SLA 记录 ID。
 * @param slaType SLA 类型：FIRST_RESPONSE、RESOLUTION、ESCALATION。
 * @param slaStatus SLA 状态：RUNNING、MET、BREACHED、CANCELLED。
 * @param dueAt 截止时间。
 * @param metAt 达成时间。
 * @param breachedAt 超时时间。
 * @param breachMinutes 超时分钟数。
 */
public record TicketSlaResponse(
        Long id,
        String slaType,
        String slaStatus,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime dueAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime metAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime breachedAt,
        Integer breachMinutes
) {
}
