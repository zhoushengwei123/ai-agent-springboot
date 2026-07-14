package com.example.aiagent.customer.retail.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发票补开响应。
 *
 * <p>返回发票申请号、状态和金额，便于客服告知用户“已受理，等待开票”。</p>
 */
public record InvoiceRequestResponse(
        Long id,
        String invoiceNo,
        String invoiceType,
        String invoiceStatus,
        String titleMasked,
        String taxNoMasked,
        BigDecimal amount,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime requestedAt
) {
}
