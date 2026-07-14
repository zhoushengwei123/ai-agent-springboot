package com.example.aiagent.customer.retail.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 优惠券补偿请求。
 *
 * <p>用于客服在物流延迟、售后体验差等场景下发放补偿券。
 * 阶段 4 只记录内部补偿单，不接营销券系统。</p>
 */
public record CouponCompensationRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "customerId 不能为空")
        Long customerId,

        @NotBlank(message = "reasonCode 不能为空")
        String reasonCode,

        BigDecimal couponAmount
) {
}
