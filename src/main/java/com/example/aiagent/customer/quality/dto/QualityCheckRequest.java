package com.example.aiagent.customer.quality.dto;
import jakarta.validation.constraints.NotNull;

/**
 * 质检扫描请求。
 * @param tenantId 租户边界。
 * @param runType 扫描类型：DAILY/MANUAL/SAMPLE/FULL。
 * @param days 扫描最近多少天的会话，默认 1。
 */
public record QualityCheckRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        String runType,
        Integer days
) {}
