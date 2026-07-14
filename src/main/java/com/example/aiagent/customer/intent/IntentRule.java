package com.example.aiagent.customer.intent;

import java.util.List;

/**
 * 意图识别规则定义。
 *
 * <p>这个 record 只描述一条规则，不直接执行分析。
 * 执行分析由 {@link RuleBasedIntentRouter} 完成。
 * 这样设计的原因是：规则数据和匹配流程分离后，后续可以把规则迁移到数据库、配置中心或运营后台，而不用重写路由算法。</p>
 *
 * @param intentCode 命中后输出的主意图。
 * @param businessType 命中后输出的业务类型。
 * @param routeTarget 命中后建议的路由目标。
 * @param baseConfidence 命中基础置信度。
 * @param keywords 关键词列表，只要文本命中其中任意一个就认为规则命中。
 */
public record IntentRule(
        String intentCode,
        String businessType,
        String routeTarget,
        double baseConfidence,
        List<String> keywords
) {
}
