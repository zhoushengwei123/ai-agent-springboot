package com.example.aiagent.springai.workflow;

import java.util.List;

/**
 * ChatClient 在“是否满足退款条件”节点产出的结构化结论。
 *
 * @param eligible 是否满足退款条件
 * @param reason 结论摘要，直接给后续总结节点复用
 * @param evidence 支撑该结论的关键证据，通常来自订单状态和退款规则
 */
public record OrderRefundDecision(
        boolean eligible,
        String reason,
        List<String> evidence
) {
}
