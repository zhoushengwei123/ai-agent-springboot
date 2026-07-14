package com.example.aiagent.customer.quality.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 客服绩效日统计响应。
 */
public record PerformanceResponse(
        Long agentId, LocalDate statDate,
        int assignedTickets, int resolvedTickets,
        Integer avgFirstResponseSeconds, Integer avgResolutionSeconds,
        BigDecimal csatScore, BigDecimal qualityScore, int aiAssistCount
) {}
