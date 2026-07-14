package com.example.aiagent.customer.retail.dto;

import java.math.BigDecimal;

/**
 * 电商订单商品明细响应。
 *
 * <p>用于订单详情接口展示 SKU、数量、金额和可退数量。
 * 可退数量是售后资格判断的重要输入，不能只返回商品名称。</p>
 */
public record RetailOrderItemResponse(
        Long id,
        String skuCode,
        String skuName,
        String categoryCode,
        String categoryName,
        Integer quantity,
        BigDecimal unitPrice,
        BigDecimal itemAmount,
        Integer refundableQty,
        String itemStatus
) {
}
