package com.example.aiagent.customer.intent;

import java.util.List;

/**
 * 规则层意图识别诊断快照。
 *
 * <p>这个对象只服务阶段 12.5 的 HybridIntentRouter，不直接暴露给 Controller。
 * 它补上了纯 {@link IntentAnalysisResponse} 看不到的关键信息：
 * 规则层一共命中了多少条候选、第一名和第二名关键词命中数差多少。
 * 这些诊断信息决定了 HybridIntentRouter 是直接接受规则结果，还是继续调用 LLM 做语义补充。</p>
 *
 * @param result 规则层最终给出的第一名结果。
 * @param matchedRuleCount 本轮一共命中了多少条规则。
 * @param candidateIntentCodes 所有命中的候选意图编码，按规则排序后的顺序返回。
 * @param bestKeywordHitCount 第一名规则命中的关键词数量。
 * @param secondKeywordHitCount 第二名规则命中的关键词数量；没有第二名时为 null。
 */
public record RuleIntentAnalysisSnapshot(
        IntentAnalysisResponse result,
        int matchedRuleCount,
        List<String> candidateIntentCodes,
        int bestKeywordHitCount,
        Integer secondKeywordHitCount
) {
}
