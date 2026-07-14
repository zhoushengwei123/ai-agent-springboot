package com.example.aiagent.customer.proactive.dto;
import java.time.LocalDateTime;

/**
 * 通知任务响应。
 * @param taskId 任务 ID。
 * @param taskNo 任务编号。
 * @param channelType 渠道类型。
 * @param taskStatus 任务状态。
 * @param contentText 通知内容。
 * @param scheduledAt 计划发送时间。
 * @param sentAt 实际发送时间。
 * @param customerId 客户 ID。
 */
public record NotificationTaskResponse(
        Long taskId, String taskNo, String channelType, String taskStatus,
        String contentText, LocalDateTime scheduledAt, LocalDateTime sentAt, Long customerId
) {}
