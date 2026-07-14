package com.example.aiagent.customer.agent.eval.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 创建 AgentGraph 评估样本的请求。
 *
 * <p>一条样本包含“输入 query”和“期望链路行为”。期望行为统一存放在 expectedJson，
 * 例如 expected.intent、expected.tools、expected.approval、expected.answer。</p>
 */
public record AgentGraphEvalItemCreateRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,
        @NotNull(message = "customerId 不能为空")
        Long customerId,
        String conversationSeedJson,
        @NotBlank(message = "messageText 不能为空")
        String messageText,
        String orderNo,
        String scenario,
        @NotBlank(message = "expectedJson 不能为空")
        String expectedJson,
        String tagsJson,
        String sourceType,
        String labelQuality
) {
}
