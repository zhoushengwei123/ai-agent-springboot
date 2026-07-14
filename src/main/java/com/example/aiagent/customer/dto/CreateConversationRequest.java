package com.example.aiagent.customer.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 创建客服会话请求。
 *
 * <p>阶段 1 的创建会话只做“业务底座入库”，不调用 LLM，不做意图识别。
 * 这样可以先验证多租户、客户、会话、消息这条基础链路是否稳定。</p>
 */
public record CreateConversationRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "customerId 不能为空")
        Long customerId,

        @NotBlank(message = "channelType 不能为空")
        String channelType,

        @NotBlank(message = "firstMessage 不能为空")
        String firstMessage
) {
}
