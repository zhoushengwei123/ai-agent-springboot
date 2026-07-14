package com.example.aiagent.dto;

import java.time.LocalDateTime;

/**
 * 模拟内部订单系统返回 DTO。
 *
 * 这个 DTO 代表“内部 REST API 的响应结构”，不是直接给模型看的工具结果。
 * 工具层会再做一次字段筛选后，才把最小必要信息交给模型。
 */
public record InternalOrderResponse(
        boolean found,
        String orderNo,
        Long customerId,
        String status,
        String statusText,
        String receiverMaskedName,
        String receiverMaskedPhone,
        LocalDateTime paidAt,
        LocalDateTime shippedAt,
        LocalDateTime deliveredAt
) {
}
