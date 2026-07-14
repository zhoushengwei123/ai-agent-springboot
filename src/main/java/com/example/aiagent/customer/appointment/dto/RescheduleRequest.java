package com.example.aiagent.customer.appointment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 改约请求。
 *
 * @param tenantId 租户 ID。
 * @param bookingNo 预约单号。
 * @param newSlotNo 新时段编号。
 * @param reason 改约原因。
 */
public record RescheduleRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotBlank(message = "bookingNo 不能为空") String bookingNo,
        @NotBlank(message = "newSlotNo 不能为空") String newSlotNo,
        String reason
) {
}
