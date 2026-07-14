package com.example.aiagent.customer.ticket.dto;

import java.util.List;

/**
 * 批量分流响应。
 *
 * <p>这个 DTO 用于展示批量任务处理了多少工单，以及每条工单的分流结果。
 * 它不隐藏单条失败，生产批处理应该允许部分成功、部分失败，并把失败原因写入 results。</p>
 *
 * @param tenantId 租户 ID。
 * @param scannedCount 本次扫描到的工单数量。
 * @param routedCount 成功路由数量。
 * @param skippedCount 跳过数量。
 * @param failedCount 失败数量。
 * @param results 每条工单的分流结果。
 */
public record TicketBatchRouteResponse(
        Long tenantId,
        int scannedCount,
        int routedCount,
        int skippedCount,
        int failedCount,
        List<TicketRouteResponse> results
) {
}
