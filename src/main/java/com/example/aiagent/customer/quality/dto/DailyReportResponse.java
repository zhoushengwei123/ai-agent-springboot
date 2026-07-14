package com.example.aiagent.customer.quality.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 主管日报响应。
 */
public record DailyReportResponse(
        Long tenantId, String reportDate,
        int totalConversations, int totalTickets, int resolvedTickets,
        BigDecimal avgQualityScore, BigDecimal aiResolutionRate, BigDecimal handoffRate,
        int knowledgeGaps, int riskEvents,
        String summary
) {}
