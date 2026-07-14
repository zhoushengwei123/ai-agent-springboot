package com.example.aiagent.customer.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 租户响应 DTO。
 *
 * <p>DTO 负责定义接口对外暴露的字段，避免 Controller 直接返回 Entity。
 * 这样后续 Entity 增加内部字段、审计字段或敏感字段时，不会自动泄漏给接口调用方。</p>
 */
public record CsTenantResponse(
        Long id,
        String tenantCode,
        String tenantName,
        String tenantStatus,
        String industryType,
        String contactName,
        String contactEmail,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime createdAt
) {
}
