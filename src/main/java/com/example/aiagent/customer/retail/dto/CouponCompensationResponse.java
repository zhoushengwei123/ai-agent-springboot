package com.example.aiagent.customer.retail.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 优惠券补偿响应。
 *
 * <p>返回补偿单号、券码、面额、状态和有效期，便于客服直接告知用户。</p>
 */
public record CouponCompensationResponse(
        Long id,
        String compensationNo,
        String couponCode,
        String couponName,
        BigDecimal couponAmount,
        String compensationStatus,
        String reasonCode,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime issuedAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime expiresAt
) {
}
