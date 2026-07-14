package com.example.aiagent.customer.retail.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 创建电商售后单请求。
 *
 * <p>用于创建退货、换货、仅退款等售后申请。
 * 阶段 4 会先做资格判断；不符合规则时返回 400，不创建售后单和退款记录。</p>
 */
public record CreateAfterSalesRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotBlank(message = "orderNo 不能为空")
        String orderNo,

        @NotBlank(message = "caseType 不能为空")
        String caseType,

        @NotBlank(message = "reasonCode 不能为空")
        String reasonCode,

        @NotBlank(message = "reasonText 不能为空")
        String reasonText,

        BigDecimal requestedAmount
) {
}
