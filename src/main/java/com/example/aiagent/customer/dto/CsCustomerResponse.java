package com.example.aiagent.customer.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 客户响应 DTO。
 *
 * <p>这里只返回脱敏后的联系方式，不返回任何明文敏感信息。
 * 这是客服平台的基本安全边界：查询客户主档可以帮助客服识别用户，但不能泄漏隐私数据。</p>
 */
public record CsCustomerResponse(
        Long id,
        Long tenantId,
        String customerNo,
        String customerName,
        String customerLevel,
        String customerStatus,
        String phoneMasked,
        String emailMasked,
        @JsonFormat(pattern = CustomerDateTimeFormat.DATE_TIME, timezone = CustomerDateTimeFormat.TIME_ZONE)
        LocalDateTime createdAt
) {
}
