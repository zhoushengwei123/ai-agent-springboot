package com.example.aiagent.customer.retail.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 发票补开请求。
 *
 * <p>titleMasked 和 taxNoMasked 必须由调用方传脱敏值。
 * 本项目不保存完整发票抬头和完整税号，避免学习项目误存敏感信息。</p>
 */
public record InvoiceRequestCreateRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotBlank(message = "orderNo 不能为空")
        String orderNo,

        @NotBlank(message = "invoiceType 不能为空")
        String invoiceType,

        @NotBlank(message = "titleMasked 不能为空")
        String titleMasked,

        String taxNoMasked
) {
}
