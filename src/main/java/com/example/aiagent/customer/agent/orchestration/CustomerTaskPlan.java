package com.example.aiagent.customer.agent.orchestration;

import java.util.List;

/**
 * 一轮 `/chat-graph` 的结构化任务总账。
 *
 * <p>任务总账的价值不是让 Prompt 更漂亮，而是让后端能回答三个生产问题：用户提出了多少项诉求、
 * 每项交给谁、每项最终进入什么状态。没有这份总账，多工具调用即使偶尔全部成功，也无法证明没有静默遗漏。</p>
 *
 * @param planVersion 协议版本；后续字段升级时用于 checkpoint 兼容。
 * @param originalQuery 用户原始消息。
 * @param multiIntent 是否包含多个独立任务。
 * @param source 计划来源，例如 LLM、RULE_FALLBACK、HYBRID_RECOVERED。
 * @param plannerConfidence 整体规划置信度。
 * @param coverageComplete 完整性门禁是否确认显式诉求均有对应任务。
 * @param coverageFindings 门禁发现的问题或自动恢复说明。
 * @param subTasks 按用户原始顺序排列的子任务，最大数量由配置限制。
 */
public record CustomerTaskPlan(
        String planVersion,
        String originalQuery,
        boolean multiIntent,
        String source,
        double plannerConfidence,
        boolean coverageComplete,
        List<String> coverageFindings,
        List<CustomerTaskSpec> subTasks
) {
}
