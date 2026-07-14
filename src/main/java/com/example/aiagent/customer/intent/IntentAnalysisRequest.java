package com.example.aiagent.customer.intent;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 意图识别请求 DTO。
 *
 * <p>这个请求用于阶段 2 的调试接口：调用方可以直接传一段文本，让系统返回意图、情绪、风险和路由建议。
 * 它不负责创建会话或写消息；如果需要写回数据库，应调用按 messageId 分析的接口。</p>
 */
public record IntentAnalysisRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotBlank(message = "messageText 不能为空")
        String messageText
) {
}
