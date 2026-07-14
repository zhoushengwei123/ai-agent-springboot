package com.example.aiagent.customer.ticket.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 单个工单自动分流请求。
 *
 * <p>这个 DTO 用于 {@code POST /api/v1/cs/tickets/route}。
 * 它不承载分流规则本身，规则来自 {@code cs_ticket_routing_rule} 和 Service 中的确定性兜底策略。</p>
 *
 * @param tenantId 当前租户 ID，所有工单、队列、客服、规则查询都必须受它约束。
 * @param ticketId 要分流的工单 ID，必须属于当前租户。
 * @param forceReroute 是否强制重新分流；false 时已 ASSIGNED 的工单不会重复分配。
 * @param operatorId 操作人 ID；自动任务可不传，人工触发时可传当前管理员或系统用户 ID。
 */
public record TicketRouteRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "ticketId 不能为空")
        Long ticketId,

        Boolean forceReroute,

        Long operatorId
) {
}
