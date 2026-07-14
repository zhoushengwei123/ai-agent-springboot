package com.example.aiagent.customer.retail.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商售后单响应。
 *
 * <p>用于创建售后、查询进度时返回售后单状态和金额。
 * 阶段 4 的状态从 REQUESTED 开始，后续审批和履约阶段继续推进。</p>
 */
public record AfterSalesCaseResponse(
        Long id,
        Long tenantId,
        String afterSalesNo,
        Long orderId,
        Long customerId,
        String caseType,
        String caseStatus,
        String reasonCode,
        String reasonText,
        java.math.BigDecimal requestedAmount,
        BigDecimal approvedAmount,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime requestedAt
) {
}
