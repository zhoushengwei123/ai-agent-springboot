package com.example.aiagent.customer.intent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 规则 + LLM 双路意图路由器。
 *
 * <p>这是阶段 12.5 的主入口，也是当前项目真正注入到 {@link IntentAnalysisService}
 * 的 {@link IntentRouter} 实现。
 * 它的职责不是自己做关键词匹配，也不是自己直接调模型，而是编排两层能力：</p>
 *
 * <pre>
 * 第 1 层：RuleBasedIntentRouter
 *   - 快、稳、可解释
 *   - 负责高频硬规则、低成本兜底
 *
 * 第 2 层：LlmIntentRouter
 *   - 补语义泛化
 *   - 负责 UNKNOWN、弱命中、冲突命中、泛化词场景
 * </pre>
 *
 * <p>为什么要单独做一个 HybridRouter，而不是把 LLM 逻辑塞进 RuleBasedIntentRouter：
 * 规则层和语义层本质上是两种不同的分类机制，混在一个类里会让“何时信规则、何时信模型、
 * 降级时退回哪一层”全部耦合在一起，后续很难讲清楚设计取舍。
 * 拆成三层（Rule / LLM / Hybrid）后，这一段代码就能直接作为面试里的工程化样例。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HybridIntentRouter implements IntentRouter {

    private static final String INTENT_UNKNOWN = "UNKNOWN";
    private static final String ROUTE_SELF_SERVICE = "SELF_SERVICE";
    private static final String ROUTE_HUMAN_QUEUE = "HUMAN_QUEUE";
    private static final String ROUTE_ESCALATION_QUEUE = "ESCALATION_QUEUE";
    private static final String SENTIMENT_NEUTRAL = "NEUTRAL";
    private static final String SENTIMENT_NEGATIVE = "NEGATIVE";
    private static final String SENTIMENT_ANGRY = "ANGRY";
    private static final String RISK_NONE = "NONE";
    private static final String RISK_LOW = "LOW";
    private static final String RISK_MEDIUM = "MEDIUM";
    private static final String RISK_HIGH = "HIGH";
    private static final String RISK_CRITICAL = "CRITICAL";
    private static final String SOURCE_RULE_ACCEPTED = "HYBRID_RULE_ACCEPTED";
    private static final String SOURCE_RULE_FALLBACK = "HYBRID_RULE_FALLBACK";
    private static final String SOURCE_LLM_CONFIRMED = "HYBRID_LLM_CONFIRMED";
    private static final String SOURCE_LLM_OVERRIDE = "HYBRID_LLM_OVERRIDE";

    private final CustomerIntentProperties intentProperties;
    private final RuleBasedIntentRouter ruleBasedIntentRouter;
    private final LlmIntentRouter llmIntentRouter;

    /**
     * 执行双路意图识别。
     *
     * <p>执行顺序：
     * <ol>
     *   <li>先跑规则层，拿到主结果和诊断快照。</li>
     *   <li>如果规则结果足够稳，直接返回规则结果。</li>
     *   <li>如果规则结果不稳，再调 LLM 做结构化分类。</li>
     *   <li>把 LLM 结果和规则层风险/路由做保守合并，避免模型把高风险降级。</li>
     *   <li>如果 LLM 失败，降级回规则结果。</li>
     * </ol>
     * </p>
     */
    @Override
    public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
        // 第 1 步：先跑规则层。
        // 即使后面要调 LLM，规则层结果也不能跳过，因为它既是快速分类器，也是 LLM 失败时的兜底。
        RuleIntentAnalysisSnapshot ruleSnapshot = ruleBasedIntentRouter.analyzeWithDiagnostics(tenantId, messageText);

        // 第 2 步：规则结果足够稳时，直接接受。
        // 这里的“稳”不是只看 confidence，还要结合是否多规则冲突、是否只靠泛化关键词命中。
        if (shouldAcceptRuleDirectly(ruleSnapshot)) {
            return buildRuleAcceptedResponse(ruleSnapshot.result());
        }

        // 第 3 步：如果配置关闭了 LLM，直接返回规则兜底。
        // 这让模块可以在本地模型不可用、线上限流或 A/B 实验时快速退回纯规则模式。
        if (!intentProperties.isLlmEnabled()) {
            return buildRuleFallbackResponse(ruleSnapshot.result(), "当前关闭了 LLM 意图补充，回退规则结果");
        }

        try {
            // 第 4 步：规则不稳时，调 LLM 做结构化分类。
            IntentAnalysisResponse llmResult = llmIntentRouter.analyze(tenantId, messageText);
            return mergeRuleAndLlm(ruleSnapshot, llmResult);
        } catch (Exception exception) {
            // 第 5 步：模型失败时回退规则层。
            // 这是生产护栏：意图识别可以“不够聪明”，但不能因为模型抖动就让主流程直接 500。
            log.warn("HybridIntentRouter 调 LLM 失败，回退规则层，messageText={}，error={}",
                    trimForLog(messageText), exception.getMessage());
            return buildRuleFallbackResponse(ruleSnapshot.result(), "LLM 分类失败，回退到规则结果");
        }
    }

    /**
     * 判断是否可以直接接受规则结果。
     */
    private boolean shouldAcceptRuleDirectly(RuleIntentAnalysisSnapshot snapshot) {
        IntentAnalysisResponse ruleResult = snapshot.result();

        // 第 1 步：LLM 全局关闭时，规则一定直接接受。
        if (!intentProperties.isLlmEnabled()) {
            return true;
        }

        // 第 2 步：UNKNOWN 不能直接接受。
        // 规则已经承认“看不懂”，应优先给 LLM 一个理解自然语言的机会。
        if (INTENT_UNKNOWN.equalsIgnoreCase(ruleResult.intentCode())) {
            return false;
        }

        // 第 3 步：配置要求强制走 LLM 的意图，不直接接受。
        if (containsIgnoreCase(intentProperties.getForceLlmIntents(), ruleResult.intentCode())) {
            return false;
        }

        // 第 4 步：只靠单个泛化关键词命中，不直接接受。
        // 例如“材料”“流程”本身不够表达主诉求，容易把理赔、政务、售后混到一起。
        if (isGenericWeakHit(ruleResult)) {
            return false;
        }

        // 第 5 步：多规则竞争且领先不明显时，不直接接受。
        // 这类消息通常同时出现“物流 + 投诉”“退款 + 材料”“预约 + 政务”等信号，规则排序不够稳。
        if (isAmbiguous(snapshot)) {
            return false;
        }

        // 第 6 步：其余情况再看置信度是否达到直通阈值。
        return ruleResult.confidence() >= intentProperties.getRuleDirectAcceptConfidence();
    }

    /**
     * 判断是否属于“泛化词弱命中”。
     */
    private boolean isGenericWeakHit(IntentAnalysisResponse ruleResult) {
        return ruleResult.matchedKeywords().size() == 1
                && containsIgnoreCase(intentProperties.getGenericAmbiguousKeywords(), ruleResult.matchedKeywords().get(0));
    }

    /**
     * 判断规则层是否存在明显歧义。
     */
    private boolean isAmbiguous(RuleIntentAnalysisSnapshot snapshot) {
        if (snapshot.matchedRuleCount() < 2 || snapshot.secondKeywordHitCount() == null) {
            return false;
        }
        return snapshot.bestKeywordHitCount() - snapshot.secondKeywordHitCount()
                <= intentProperties.getRuleAmbiguityKeywordGap();
    }

    /**
     * 合并规则层和 LLM 层结果。
     *
     * <p>核心原则：主意图可以让 LLM 改写，但风险、路由和升级标记必须保守合并，
     * 不能因为模型更“乐观”就把规则层识别到的高风险降下去。</p>
     */
    private IntentAnalysisResponse mergeRuleAndLlm(RuleIntentAnalysisSnapshot snapshot,
                                                   IntentAnalysisResponse llmResult) {
        IntentAnalysisResponse ruleResult = snapshot.result();

        // 第 1 步：如果 LLM 仍然返回 UNKNOWN，而规则层至少有一个业务判断，就回退规则结果。
        // 这说明模型并没有提供比规则更好的信息，保留规则结果更稳。
        if (INTENT_UNKNOWN.equalsIgnoreCase(llmResult.intentCode())
                && !INTENT_UNKNOWN.equalsIgnoreCase(ruleResult.intentCode())) {
            return buildRuleFallbackResponse(ruleResult, "LLM 仍返回 UNKNOWN，保留规则结果");
        }

        // 第 2 步：主意图、业务类型优先采用 LLM。
        // 这是 Hybrid 的核心收益：让 LLM 去修正“退款 + 投诉威胁被硬拐成 COMPLAINT”这类场景。
        String intentCode = llmResult.intentCode();
        String businessType = llmResult.businessType();

        // 第 3 步：风险和路由采用更保守的一侧。
        String mergedRisk = moreSevereRisk(ruleResult.riskLevel(), llmResult.riskLevel());
        String mergedSentiment = moreSevereSentiment(ruleResult.sentiment(), llmResult.sentiment(), mergedRisk);
        boolean shouldEscalate = ruleResult.shouldEscalate()
                || llmResult.shouldEscalate()
                || RISK_HIGH.equals(mergedRisk)
                || RISK_CRITICAL.equals(mergedRisk);
        String mergedRoute = shouldEscalate
                ? ROUTE_ESCALATION_QUEUE
                : moreConservativeRoute(ruleResult.routeTarget(), llmResult.routeTarget());

        // 第 4 步：关键词合并去重。
        // 规则层关键词更贴近“命中了什么”，LLM 层关键词更贴近“理解成了什么”，两者都保留更利于排查。
        List<String> mergedKeywords = mergeKeywords(ruleResult.matchedKeywords(), llmResult.matchedKeywords());

        // 第 5 步：构造 explanation 和 source。
        String source = ruleResult.intentCode().equalsIgnoreCase(llmResult.intentCode())
                ? SOURCE_LLM_CONFIRMED
                : SOURCE_LLM_OVERRIDE;
        String explanation = buildMergedExplanation(snapshot, ruleResult, llmResult, mergedRisk, shouldEscalate);

        return new IntentAnalysisResponse(
                intentCode,
                businessType,
                mergedSentiment,
                mergedRisk,
                mergedRoute,
                shouldEscalate,
                Math.max(ruleResult.confidence(), llmResult.confidence()),
                mergedKeywords,
                source,
                explanation
        );
    }

    /**
     * 把“规则直通”改写成 Hybrid 视角的响应。
     */
    private IntentAnalysisResponse buildRuleAcceptedResponse(IntentAnalysisResponse ruleResult) {
        return new IntentAnalysisResponse(
                ruleResult.intentCode(),
                ruleResult.businessType(),
                ruleResult.sentiment(),
                ruleResult.riskLevel(),
                ruleResult.routeTarget(),
                ruleResult.shouldEscalate(),
                ruleResult.confidence(),
                ruleResult.matchedKeywords(),
                SOURCE_RULE_ACCEPTED,
                "Hybrid 直接接受规则结果：" + ruleResult.explanation()
        );
    }

    /**
     * 把“规则回退”改写成 Hybrid 视角的响应。
     */
    private IntentAnalysisResponse buildRuleFallbackResponse(IntentAnalysisResponse ruleResult, String reason) {
        return new IntentAnalysisResponse(
                ruleResult.intentCode(),
                ruleResult.businessType(),
                ruleResult.sentiment(),
                ruleResult.riskLevel(),
                ruleResult.routeTarget(),
                ruleResult.shouldEscalate(),
                ruleResult.confidence(),
                ruleResult.matchedKeywords(),
                SOURCE_RULE_FALLBACK,
                reason + "；规则解释：" + ruleResult.explanation()
        );
    }

    /**
     * 风险等级保守合并。
     */
    private String moreSevereRisk(String left, String right) {
        return riskRank(left) >= riskRank(right) ? left : right;
    }

    /**
     * 情绪保守合并。
     */
    private String moreSevereSentiment(String left, String right, String mergedRisk) {
        if (RISK_HIGH.equals(mergedRisk) || RISK_CRITICAL.equals(mergedRisk)) {
            return SENTIMENT_ANGRY;
        }
        return sentimentRank(left) >= sentimentRank(right) ? left : right;
    }

    /**
     * 非升级场景下选择更保守的路由。
     */
    private String moreConservativeRoute(String left, String right) {
        return routeRank(left) >= routeRank(right) ? left : right;
    }

    /**
     * 合并关键词。
     */
    private List<String> mergeKeywords(List<String> ruleKeywords, List<String> llmKeywords) {
        Set<String> merged = new LinkedHashSet<>();
        merged.addAll(ruleKeywords == null ? List.of() : ruleKeywords);
        merged.addAll(llmKeywords == null ? List.of() : llmKeywords);
        List<String> result = new ArrayList<>();
        for (String keyword : merged) {
            if (!StringUtils.hasText(keyword)) {
                continue;
            }
            result.add(keyword.trim());
            if (result.size() >= intentProperties.getMaxKeywords()) {
                break;
            }
        }
        return result;
    }

    /**
     * 生成双路合并解释。
     */
    private String buildMergedExplanation(RuleIntentAnalysisSnapshot snapshot,
                                          IntentAnalysisResponse ruleResult,
                                          IntentAnalysisResponse llmResult,
                                          String mergedRisk,
                                          boolean shouldEscalate) {
        return "规则候选=" + snapshot.candidateIntentCodes()
                + "，规则主结果=" + ruleResult.intentCode()
                + "，LLM 主结果=" + llmResult.intentCode()
                + "，最终风险=" + mergedRisk
                + "，升级=" + shouldEscalate
                + "；规则解释：" + ruleResult.explanation()
                + "；LLM 解释：" + llmResult.explanation();
    }

    private boolean containsIgnoreCase(List<String> values, String candidate) {
        if (!StringUtils.hasText(candidate) || values == null || values.isEmpty()) {
            return false;
        }
        String normalized = candidate.trim().toUpperCase(Locale.ROOT);
        return values.stream()
                .filter(StringUtils::hasText)
                .map(value -> value.trim().toUpperCase(Locale.ROOT))
                .anyMatch(normalized::equals);
    }

    private int riskRank(String value) {
        return switch (normalize(value)) {
            case RISK_CRITICAL -> 5;
            case RISK_HIGH -> 4;
            case RISK_MEDIUM -> 3;
            case RISK_LOW -> 2;
            case RISK_NONE -> 1;
            default -> 0;
        };
    }

    private int sentimentRank(String value) {
        return switch (normalize(value)) {
            case SENTIMENT_ANGRY -> 3;
            case SENTIMENT_NEGATIVE -> 2;
            case SENTIMENT_NEUTRAL -> 1;
            default -> 0;
        };
    }

    private int routeRank(String value) {
        return switch (normalize(value)) {
            case ROUTE_ESCALATION_QUEUE -> 3;
            case ROUTE_HUMAN_QUEUE -> 2;
            case ROUTE_SELF_SERVICE -> 1;
            default -> 0;
        };
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private String trimForLog(String messageText) {
        if (!StringUtils.hasText(messageText)) {
            return "";
        }
        String normalized = messageText.trim().replaceAll("\\s+", " ");
        return normalized.length() > 120 ? normalized.substring(0, 120) + "..." : normalized;
    }
}
