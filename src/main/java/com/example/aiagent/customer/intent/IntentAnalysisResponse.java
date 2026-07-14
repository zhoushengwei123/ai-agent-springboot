package com.example.aiagent.customer.intent;

import java.util.List;

/**
 * 意图识别响应 DTO。
 *
 * <p>这个对象是阶段 2 的核心结果模型，既用于纯文本分析接口，也用于消息入库后的写回结果。
 * 它不直接等同于数据库表，而是把“模型/规则分析结果”和“路由建议”封装成一个可观察的响应。</p>
 *
 * @param intentCode 主意图编码，例如 REFUND、LOGISTICS、COMPLAINT。
 * @param businessType 业务类型，通常用于后续路由到电商、预约、保险、政务、SaaS 等行业能力。
 * @param sentiment 情绪分类：POSITIVE、NEUTRAL、NEGATIVE、ANGRY。
 * @param riskLevel 风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。
 * @param routeTarget 建议路由目标，例如 SELF_SERVICE、HUMAN_QUEUE、ESCALATION_QUEUE。
 * @param shouldEscalate 是否建议升级人工或主管。
 * @param confidence 规则识别置信度，0 到 1。
 * @param matchedKeywords 命中的关键词，用于调试和面试讲解。
 * @param analysisSource 分析来源。阶段 2 为 RULE；阶段 12.5 起会出现 HYBRID_RULE_ACCEPTED /
 * HYBRID_LLM_CONFIRMED / HYBRID_LLM_OVERRIDE / HYBRID_RULE_FALLBACK 等结果。
 * @param explanation 可读解释，说明为什么得到该分类。
 */
public record IntentAnalysisResponse(
        String intentCode,
        String businessType,
        String sentiment,
        String riskLevel,
        String routeTarget,
        boolean shouldEscalate,
        double confidence,
        List<String> matchedKeywords,
        String analysisSource,
        String explanation
) {
}
