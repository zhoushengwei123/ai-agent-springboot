package com.example.aiagent.springai.review;

/**
 * 单条评审发现。
 *
 * <p>第八阶段的目标不是只返回一个布尔值，而是要能讲清楚：
 * - 为什么被拦；
 * - 是哪条规则命中的；
 * - 后续应该怎么降级。
 *
 * 这样学习文档、调试接口、评测报告都能直接复用这份结构。
 *
 * @param code 规则编码。用于日志、评测、前端稳定识别。
 * @param message 给人看的解释，强调“为什么被判失败”。
 * @param blocking 这条发现是否足以阻断最终输出。
 */
public record ReviewFinding(
        String code,
        String message,
        boolean blocking
) {
}
