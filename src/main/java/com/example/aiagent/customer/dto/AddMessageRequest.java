package com.example.aiagent.customer.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 追加会话消息请求。
 *
 * <p>追加消息时必须带 {@code tenantId} 和 {@code conversationId}。
 * 这不是重复参数，而是为了强制调用方在接口层就明确租户边界，防止只凭全局 ID 误操作其它租户数据。</p>
 */
public record AddMessageRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "conversationId 不能为空")
        Long conversationId,

        @NotBlank(message = "senderType 不能为空")
        String senderType,

        Long senderId,

        @NotBlank(message = "contentText 不能为空")
        String contentText
) {
}
