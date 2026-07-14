package com.example.aiagent.customer.intent;

/**
 * 消息分析并写回后的响应 DTO。
 *
 * <p>这个响应把 messageId、conversationId 和分析结果放在一起，方便 Apifox 调试时确认：
 * 哪条消息被分析、写回到了哪个会话、最终分类结果是什么。</p>
 *
 * @param tenantId 当前租户 ID。
 * @param messageId 被分析的消息 ID。
 * @param conversationId 消息所属会话 ID。
 * @param result 意图识别结果。
 */
public record AnalyzeMessageResponse(
        Long tenantId,
        Long messageId,
        Long conversationId,
        IntentAnalysisResponse result
) {
}
