package com.example.aiagent.customer.intent;

import jakarta.validation.constraints.NotNull;

/**
 * 按消息 ID 执行意图识别的请求 DTO。
 *
 * <p>这个请求用于“已入库消息”的分析和写回。
 * 与 {@link IntentAnalysisRequest} 不同，它不直接传文本，而是根据 tenantId + messageId 从数据库加载消息，
 * 这样可以验证多租户边界，并把识别结果写回对应的 cs_message 和 cs_conversation。</p>
 */
public record AnalyzeMessageRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "messageId 不能为空")
        Long messageId
) {
}
