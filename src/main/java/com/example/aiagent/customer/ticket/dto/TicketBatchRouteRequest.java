package com.example.aiagent.customer.ticket.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 批量自动分流请求。
 *
 * <p>这个 DTO 用于 {@code POST /api/v1/cs/tickets/route-open}。
 * 它会扫描当前租户下 OPEN 或可选状态的工单，并按最大数量逐个执行自动分流。</p>
 *
 * @param tenantId 当前租户 ID。
 * @param status 要扫描的工单状态；不传时默认 OPEN。
 * @param limit 最多处理多少条，Service 会限制上限，防止一次批量任务压垮数据库。
 * @param operatorId 操作人 ID；系统自动任务可不传。
 */
public record TicketBatchRouteRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        String status,

        Integer limit,

        Long operatorId
) {
}
