package com.example.aiagent.customer.appointment.dto;

import java.time.LocalDateTime;

/**
 * 预约单响应。
 *
 * @param bookingId 预约单 ID。
 * @param bookingNo 预约单号。
 * @param serviceName 服务名称。
 * @param serviceType 服务类型。
 * @param slotNo 时段编号。
 * @param slotStartAt 时段开始时间。
 * @param slotEndAt 时段结束时间。
 * @param bookingStatus 预约状态。
 * @param bookedAt 预约创建时间。
 * @param locationName 服务地点。
 */
public record AppointmentBookingResponse(
        Long bookingId,
        String bookingNo,
        String serviceName,
        String serviceType,
        String slotNo,
        LocalDateTime slotStartAt,
        LocalDateTime slotEndAt,
        String bookingStatus,
        LocalDateTime bookedAt,
        String locationName
) {
}
