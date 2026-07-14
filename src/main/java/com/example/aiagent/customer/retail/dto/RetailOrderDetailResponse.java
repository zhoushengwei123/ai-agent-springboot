package com.example.aiagent.customer.retail.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 电商订单详情响应。
 *
 * <p>用于客服查询订单时一次性返回订单主信息、商品明细和物流信息。
 * 这个响应是售后动作的前置上下文，客服必须先确认订单状态和可退数量，再发起退货或退款。</p>
 */
public record RetailOrderDetailResponse(
        Long id,
        Long tenantId,
        Long customerId,
        String orderNo,
        String orderStatus,
        String paymentStatus,
        String fulfillmentStatus,
        BigDecimal orderAmount,
        BigDecimal paidAmount,
        String currency,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime paidAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime deliveredAt,
        String receiverRegion,
        List<RetailOrderItemResponse> items,
        List<RetailLogisticsResponse> logistics
) {
}
