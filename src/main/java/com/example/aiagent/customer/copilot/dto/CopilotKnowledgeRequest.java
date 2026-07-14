package com.example.aiagent.customer.copilot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 知识引用请求（纯 RAG 检索，不生成回复）。
 *
 * @param tenantId 租户边界。
 * @param knowledgeSpaceId 知识空间 ID，不传默认 12。
 * @param question 要检索的客户问题。
 */
public record CopilotKnowledgeRequest(
        @NotNull(message = "tenantId 不能为空") Long tenantId,
        Long knowledgeSpaceId,
        @NotBlank(message = "question 不能为空") String question
) {
}
