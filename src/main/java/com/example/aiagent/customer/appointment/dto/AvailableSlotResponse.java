package com.example.aiagent.customer.appointment.dto;

import java.time.LocalDateTime;

/**
 * 可用时段响应。
 *
 * @param slotId 时段 ID。
 * @param slotNo 时段编号。
 * @param serviceName 服务名称。
 * @param startAt 开始时间。
 * @param endAt 结束时间。
 * @param capacity 总容量。
 * @param bookedCount 已预约数。
 * @param remaining 剩余可预约数。
 */
public record AvailableSlotResponse(
        Long slotId,
        String slotNo,
        String serviceName,
        LocalDateTime startAt,
        LocalDateTime endAt,
        int capacity,
        int bookedCount,
        int remaining
) {
}
