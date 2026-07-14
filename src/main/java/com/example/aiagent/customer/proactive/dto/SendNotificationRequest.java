package com.example.aiagent.customer.proactive.dto;
import jakarta.validation.constraints.NotNull;

/**
 * 发送通知请求（手动触发发送待发任务）。
 * @param tenantId 租户边界。
 * @param taskId 通知任务 ID。
 */
public record SendNotificationRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        @NotNull(message = "taskId 不能为空") Long taskId
) {}
