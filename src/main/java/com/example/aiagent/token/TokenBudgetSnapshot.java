package com.example.aiagent.token;

/**
 * 一次模型请求的 Token 预算快照。
 *
 * <p>这个对象既是拒绝超预算请求时的诊断证据，也是 Metrics/Trace 的低基数输入。
 * 不保存用户原文、conversationId 等高基数或敏感信息，避免预算观测本身成为隐私泄露点。</p>
 */
public record TokenBudgetSnapshot(
        String operation,
        int estimatedMessageTokens,
        int reservedToolSchemaTokens,
        int estimatedInputTokens,
        int allowedInputTokens,
        int reservedOutputTokens,
        boolean exceeded
) {
}
