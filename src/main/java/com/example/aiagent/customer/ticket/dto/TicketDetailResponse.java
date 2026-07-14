package com.example.aiagent.customer.ticket.dto;

import com.example.aiagent.customer.dto.CsTicketResponse;

import java.util.List;

/**
 * 工单详情响应。
 *
 * <p>这个 DTO 把工单主表、分配历史、事件流和 SLA 放在一个响应里，
 * 方便阶段 5 在 Apifox 中验证“自动分流不是只改主表，而是完整写审计链路”。</p>
 *
 * @param ticket 工单主状态。
 * @param assignments 分配历史。
 * @param events 工单事件流。
 * @param slas SLA 记录。
 */
public record TicketDetailResponse(
        CsTicketResponse ticket,
        List<TicketAssignmentResponse> assignments,
        List<TicketEventResponse> events,
        List<TicketSlaResponse> slas
) {
}
