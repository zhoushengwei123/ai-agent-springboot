package com.example.aiagent.customer.agent.orchestration;

import java.util.List;
import java.util.Map;

/**
 * TaskAggregator 的确定性输出。
 *
 * @param outcome 整轮业务结果：SUCCESS/PARTIAL_SUCCESS/NEED_CLARIFICATION/PENDING_APPROVAL/FAILED。
 * @param answerSkeleton 按原诉求顺序生成的回答骨架，后续 LLM 只能润色不能改变任务状态事实。
 * @param terminalComplete 是否每个 TaskSpec 都存在一个合法终态 TaskResult。
 * @param summary 机器可读计数，供响应、评测和看板使用。
 * @param normalizedResults 按 originalIndex 排序并完成终态兜底的结果列表。
 */
public record CustomerTaskAggregation(
        String outcome,
        String answerSkeleton,
        boolean terminalComplete,
        Map<String, Object> summary,
        List<CustomerTaskResult> normalizedResults
) {
}
