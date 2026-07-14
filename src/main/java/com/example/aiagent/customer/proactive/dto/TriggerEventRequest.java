package com.example.aiagent.customer.proactive.dto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 触发主动服务事件请求。
 * @param tenantId 租户边界。
 * @param eventType 事件类型（LOGISTICS_DELAY/MATERIAL_MISSING/SERVICE_EXPIRE/PAYMENT_DUE）。
 * @param businessRefType 业务引用类型（ORDER/CLAIM/APPOINTMENT）。
 * @param businessRefId 业务引用 ID。
 * @param customerId 客户 ID。
 */
public record TriggerEventRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotBlank(message = "eventType 不能为空") String eventType,
        @NotBlank(message = "businessRefType 不能为空") String businessRefType,
        Long businessRefId,
        Long customerId
) {}
