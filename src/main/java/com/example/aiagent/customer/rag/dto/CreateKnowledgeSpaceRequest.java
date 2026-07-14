package com.example.aiagent.customer.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 创建客服知识空间请求。
 *
 * <p>阶段 3 用它创建一个可检索的知识库边界。
 * 后续文档导入和问答都必须带 knowledgeSpaceId，不能全租户知识混查。</p>
 */
public record CreateKnowledgeSpaceRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotBlank(message = "spaceCode 不能为空")
        String spaceCode,

        @NotBlank(message = "spaceName 不能为空")
        String spaceName,

        @NotBlank(message = "spaceType 不能为空")
        String spaceType
) {
}
