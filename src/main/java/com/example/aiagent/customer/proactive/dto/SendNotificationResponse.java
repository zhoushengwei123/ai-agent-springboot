package com.example.aiagent.customer.proactive.dto;

/**
 * 发送通知响应。
 * @param taskId 任务 ID。
 * @param taskStatus 更新后的任务状态（SENT/FAILED）。
 * @param logId 通知日志 ID。
 * @param message 提示信息。
 */
public record SendNotificationResponse(
        Long taskId, String taskStatus, Long logId, String message
) {}
