package com.example.aiagent.springai.workflow;

/**
 * ChatClient 在“准备通知内容”节点生成的结构化通知方案。
 *
 * @param recipient 通知接收人，例如 `user:1` 或脱敏手机号
 * @param channel 通知渠道
 * @param templateCode 模板编码
 * @param message 经过业务事实约束后的最终通知正文
 */
public record OrderRefundNotificationPlan(
        String recipient,
        String channel,
        String templateCode,
        String message
) {
}
