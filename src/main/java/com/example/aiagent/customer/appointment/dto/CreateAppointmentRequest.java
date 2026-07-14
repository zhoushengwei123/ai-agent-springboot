package com.example.aiagent.customer.appointment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 创建预约请求。
 *
 * @param tenantId 租户 ID。
 * @param customerId 客户 ID。
 * @param serviceCode 服务编码（如 MEDICAL-GP）。
 * @param slotNo 时段编号。
 */
public record CreateAppointmentRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotNull(message = "customerId 不能为空") Long customerId,
        @NotBlank(message = "serviceCode 不能为空") String serviceCode,
        @NotBlank(message = "slotNo 不能为空") String slotNo
) {
}
