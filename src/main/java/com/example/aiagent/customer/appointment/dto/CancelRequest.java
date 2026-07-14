package com.example.aiagent.customer.appointment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 取消预约请求。
 *
 * @param tenantId 租户 ID。
 * @param bookingNo 预约单号。
 * @param reason 取消原因。
 * @param operatorId 操作人 ID。
 */
public record CancelRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotBlank(message = "bookingNo 不能为空") String bookingNo,
        String reason,
        Long operatorId
) {
}
