package com.example.aiagent.customer.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 导入文本知识文档请求。
 *
 * <p>这是阶段 3 的最小生产闭环入口：先支持 TEXT/MARKDOWN 这类已解析文本，
 * PDF、Word、OCR JSON 后续都可以先解析成文本或结构化 chunk，再复用同一套版本、chunk、embedding、active 切换逻辑。</p>
 */
public record ImportTextDocumentRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "knowledgeSpaceId 不能为空")
        Long knowledgeSpaceId,

        @NotBlank(message = "documentKey 不能为空")
        String documentKey,

        @NotBlank(message = "title 不能为空")
        String title,

        @NotBlank(message = "sourceType 不能为空")
        String sourceType,

        @NotBlank(message = "sourceUri 不能为空")
        String sourceUri,

        @NotBlank(message = "content 不能为空")
        String content,

        Boolean activate
) {
}
