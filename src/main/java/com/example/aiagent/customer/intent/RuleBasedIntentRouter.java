package com.example.aiagent.customer.intent;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 基于规则的客服意图路由器。
 *
 * <p>这个类负责阶段 2 的第一版可落地意图识别：用关键词规则识别物流、退款、投诉、预约、保单理赔、
 * SaaS 故障、政务政策、发票、优惠券、主动服务等高频客服场景。
 * 它不负责调用 LLM，不负责写库，也不负责真正分配工单；这些由后续 Service、LLM Router 和 Workflow 完成。</p>
 *
 * <p>为什么阶段 2 先做规则：
 * 生产客服系统不能把所有流量都直接交给 LLM。退款、投诉、监管、辱骂、理赔这些高风险场景必须有可解释、
 * 可测试、可快速兜底的规则层。LLM 后续适合补充语义泛化，但不应该替代硬规则。</p>
 */
@Component
public class RuleBasedIntentRouter implements IntentRouter {

    private static final String INTENT_UNKNOWN = "UNKNOWN";
    private static final String BUSINESS_GENERAL = "GENERAL";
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
    private static final String SOURCE_RULE = "RULE";

    private final List<IntentRule> intentRules = List.of(
            new IntentRule("LOGISTICS", "RETAIL", ROUTE_SELF_SERVICE, 0.86,
                    List.of("物流", "快递", "运单", "配送", "派送", "没收到", "签收", "包裹", "发货")),
            new IntentRule("REFUND", "RETAIL", ROUTE_HUMAN_QUEUE, 0.88,
                    // “能退 / 还能退 / 质量问题 / 超过七天”是售后咨询里的真实自然语言表达。
                    // 如果只配置“退款、退货”这类标准词，用户问“签收超过七天但质量问题还能退吗”
                    // 会因为命中“材料”而被误判到保险理赔，导致 agent/chat 不能进入售后 RAG。
                    List.of("退款", "退钱", "退货", "换货", "退换", "售后", "赔付", "补偿",
                            "能退", "还能退", "质量问题", "七天", "超过七天", "签收超过")),
            new IntentRule("INVOICE", "RETAIL", ROUTE_SELF_SERVICE, 0.82,
                    List.of("发票", "开票", "补开发票", "抬头", "税号")),
            new IntentRule("COUPON", "RETAIL", ROUTE_SELF_SERVICE, 0.78,
                    List.of("优惠券", "券", "补券", "折扣", "满减")),
            new IntentRule("COMPLAINT", "COMPLAINT", ROUTE_ESCALATION_QUEUE, 0.92,
                    List.of("投诉", "举报", "差评", "监管", "消协", "12315", "曝光", "起诉", "律师")),
            new IntentRule("APPOINTMENT", "APPOINTMENT", ROUTE_SELF_SERVICE, 0.84,
                    List.of("预约", "改约", "取消预约", "挂号", "排班", "时间段", "号源")),
            new IntentRule("INSURANCE_CLAIM", "FINANCE_INSURANCE", ROUTE_HUMAN_QUEUE, 0.87,
                    List.of("理赔", "保单", "保险", "赔案", "材料", "核保", "保费", "受益人")),
            new IntentRule("TECH_SUPPORT", "SAAS_IT", ROUTE_HUMAN_QUEUE, 0.85,
                    List.of("报错", "故障", "登录不了", "接口失败", "超时", "500", "404", "崩溃", "日志")),
            new IntentRule("POLICY_CONSULT", "GOVERNMENT", ROUTE_SELF_SERVICE, 0.83,
                    List.of("政策", "材料", "办理", "政务", "窗口", "流程", "审批", "补贴", "资格")),
            new IntentRule("PROACTIVE_NOTICE", "NOTIFICATION", ROUTE_SELF_SERVICE, 0.76,
                    List.of("提醒", "到期", "续费", "延迟", "异常", "缺材料", "通知"))
    );

    private final List<String> angryKeywords = List.of("垃圾", "骗子", "太差", "忍不了", "再也不用", "曝光", "起诉");
    private final List<String> highRiskKeywords = List.of("投诉", "举报", "监管", "消协", "12315", "起诉", "律师", "曝光");
    private final List<String> criticalRiskKeywords = List.of("监管投诉", "媒体曝光", "集体投诉", "法院", "报警");

    /**
     * 分析用户文本并返回规则识别结果。
     *
     * <p>调用时机：阶段 2 的纯文本分析接口、消息入库后的写回服务都会调用。
     * tenantId 是当前租户，阶段 2 暂不按租户区分规则，但参数保留用于后续租户级规则扩展。
     * messageText 是用户原始消息。
     * 返回值包含主意图、业务类型、情绪、风险等级、路由目标、是否升级和命中关键词。
     * 副作用：无，只做内存规则匹配。</p>
     */
    @Override
    public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
        return analyzeWithDiagnostics(tenantId, messageText).result();
    }

    /**
     * 分析用户文本，并返回“结果 + 规则诊断快照”。
     *
     * <p>调用时机：阶段 12.5 的 {@link HybridIntentRouter} 会先走这一层，
     * 再根据命中规则数、第一名/第二名差距和泛化关键词情况决定是否继续调用 LLM。
     * tenantId 仍然保留，但当前规则层还不按租户切分，只为后续租户级规则扩展预留入口。
     * 返回值除了最终 {@link IntentAnalysisResponse}，还会附带规则层候选数量等诊断信息。</p>
     */
    public RuleIntentAnalysisSnapshot analyzeWithDiagnostics(Long tenantId, String messageText) {
        String normalizedText = normalizeText(messageText);
        List<IntentRuleMatch> matches = matchIntentRules(normalizedText);

        if (matches.isEmpty()) {
            return buildUnknownSnapshot(normalizedText);
        }

        IntentRuleMatch bestMatch = matches.get(0);
        String riskLevel = detectRiskLevel(normalizedText);
        String sentiment = detectSentiment(normalizedText, riskLevel);
        boolean shouldEscalate = shouldEscalate(bestMatch.rule(), riskLevel);
        String routeTarget = shouldEscalate ? ROUTE_ESCALATION_QUEUE : bestMatch.rule().routeTarget();

        IntentAnalysisResponse result = new IntentAnalysisResponse(
                bestMatch.rule().intentCode(),
                bestMatch.rule().businessType(),
                sentiment,
                riskLevel,
                routeTarget,
                shouldEscalate,
                calculateConfidence(bestMatch),
                bestMatch.matchedKeywords(),
                SOURCE_RULE,
                buildExplanation(bestMatch, riskLevel, shouldEscalate)
        );
        return new RuleIntentAnalysisSnapshot(
                result,
                matches.size(),
                matches.stream().map(match -> match.rule().intentCode()).toList(),
                bestMatch.matchedKeywords().size(),
                matches.size() > 1 ? matches.get(1).matchedKeywords().size() : null
        );
    }

    /**
     * 统一清洗文本，降低规则匹配对大小写和空白字符的敏感度。
     *
     * <p>messageText 表示原始消息文本。
     * 返回值是小写、去首尾空白后的文本。
     * 副作用：无；如果文本为空，返回空字符串，后续会进入 UNKNOWN 兜底。</p>
     */
    private String normalizeText(String messageText) {
        if (!StringUtils.hasText(messageText)) {
            return "";
        }
        return messageText.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 遍历全部规则并计算命中结果。
     *
     * <p>normalizedText 表示已经标准化的用户文本。
     * 返回值按命中关键词数量和基础置信度排序，第一条就是最推荐的主意图。
     * 副作用：无；阶段 2 采用“最强规则胜出”，后续可升级为多标签意图。</p>
     */
    private List<IntentRuleMatch> matchIntentRules(String normalizedText) {
        List<IntentRuleMatch> matches = new ArrayList<>();
        for (IntentRule rule : intentRules) {
            List<String> matchedKeywords = rule.keywords()
                    .stream()
                    .filter(keyword -> normalizedText.contains(keyword.toLowerCase(Locale.ROOT)))
                    .toList();
            if (!matchedKeywords.isEmpty()) {
                matches.add(new IntentRuleMatch(rule, matchedKeywords));
            }
        }

        matches.sort(Comparator
                .comparingInt((IntentRuleMatch match) -> match.matchedKeywords().size())
                .thenComparing(match -> match.rule().baseConfidence())
                .reversed());
        return matches;
    }

    /**
     * 检测风险等级。
     *
     * <p>normalizedText 表示标准化后的消息文本。
     * 返回值是 NONE/LOW/MEDIUM/HIGH/CRITICAL 之一。
     * 副作用：无；风险判断独立于意图规则，是因为“退款 + 投诉监管”应同时被识别为退款意图和高风险。</p>
     */
    private String detectRiskLevel(String normalizedText) {
        if (containsAny(normalizedText, criticalRiskKeywords)) {
            return RISK_CRITICAL;
        }
        if (containsAny(normalizedText, highRiskKeywords)) {
            return RISK_HIGH;
        }
        if (containsAny(normalizedText, angryKeywords)) {
            return RISK_MEDIUM;
        }
        return RISK_NONE;
    }

    /**
     * 检测情绪。
     *
     * <p>normalizedText 是标准化文本；riskLevel 是前一步识别出的风险等级。
     * 返回值是 POSITIVE/NEUTRAL/NEGATIVE/ANGRY 中的一个。
     * 副作用：无；这里让情绪受风险影响，是为了让投诉、起诉、曝光类消息直接进入强负面情绪。</p>
     */
    private String detectSentiment(String normalizedText, String riskLevel) {
        if (RISK_HIGH.equals(riskLevel) || RISK_CRITICAL.equals(riskLevel)) {
            return SENTIMENT_ANGRY;
        }
        if (RISK_MEDIUM.equals(riskLevel)
                || normalizedText.contains("不满意")
                || normalizedText.contains("太慢")
                || normalizedText.contains("没人处理")) {
            return SENTIMENT_NEGATIVE;
        }
        return SENTIMENT_NEUTRAL;
    }

    /**
     * 判断是否需要升级。
     *
     * <p>rule 是当前主意图规则；riskLevel 是独立风险识别结果。
     * 返回值为 true 表示建议进入升级队列或人工主管处理。
     * 副作用：无；投诉意图和高风险关键词任意一个命中，都不应该继续走纯自助链路。</p>
     */
    private boolean shouldEscalate(IntentRule rule, String riskLevel) {
        return ROUTE_ESCALATION_QUEUE.equals(rule.routeTarget())
                || RISK_HIGH.equals(riskLevel)
                || RISK_CRITICAL.equals(riskLevel);
    }

    /**
     * 计算规则置信度。
     *
     * <p>match 表示最佳规则命中结果。
     * 返回值范围控制在 0 到 0.99，避免规则结果伪装成绝对确定。
     * 副作用：无；命中关键词越多，置信度略微上浮，便于调试时区分弱命中和强命中。</p>
     */
    private double calculateConfidence(IntentRuleMatch match) {
        double confidence = match.rule().baseConfidence() + (match.matchedKeywords().size() - 1) * 0.03;
        double capped = Math.min(confidence, 0.99);
        return BigDecimal.valueOf(capped)
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * 构造规则命中的解释文本。
     *
     * <p>match 是最佳规则命中；riskLevel 是风险等级；shouldEscalate 表示是否升级。
     * 返回值用于接口调试、日志排查和面试讲解。
     * 副作用：无；解释文本不是给终端用户看的正式回复，而是给开发和运营看的诊断信息。</p>
     */
    private String buildExplanation(IntentRuleMatch match, String riskLevel, boolean shouldEscalate) {
        return "命中意图 " + match.rule().intentCode()
                + "，关键词=" + match.matchedKeywords()
                + "，风险=" + riskLevel
                + "，升级=" + shouldEscalate;
    }

    /**
     * 构造未知意图兜底结果。
     *
     * <p>normalizedText 表示标准化后的消息文本。
     * 返回值使用 UNKNOWN/GENERAL，并建议进入人工队列。
     * 副作用：无；生产系统宁愿低置信度转人工，也不能硬猜一个错误业务流程。</p>
     */
    private RuleIntentAnalysisSnapshot buildUnknownSnapshot(String normalizedText) {
        String riskLevel = detectRiskLevel(normalizedText);
        boolean shouldEscalate = RISK_HIGH.equals(riskLevel) || RISK_CRITICAL.equals(riskLevel);
        IntentAnalysisResponse result = new IntentAnalysisResponse(
                INTENT_UNKNOWN,
                BUSINESS_GENERAL,
                detectSentiment(normalizedText, riskLevel),
                riskLevel,
                shouldEscalate ? ROUTE_ESCALATION_QUEUE : ROUTE_HUMAN_QUEUE,
                shouldEscalate,
                0.35,
                List.of(),
                SOURCE_RULE,
                "未命中明确业务规则，进入人工兜底队列"
        );
        return new RuleIntentAnalysisSnapshot(result, 0, List.of(), 0, null);
    }

    /**
     * 判断文本是否包含任意关键词。
     *
     * <p>text 是标准化文本；keywords 是待检测关键词。
     * 返回 true 表示至少命中一个关键词。
     * 副作用：无；提取成方法是为了让风险、情绪等规则复用同一套判断。</p>
     */
    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream()
                .map(keyword -> keyword.toLowerCase(Locale.ROOT))
                .anyMatch(text::contains);
    }

    /**
     * 规则命中结果。
     *
     * <p>这个内部 record 保存某条规则命中的关键词列表。
     * 它不对外暴露，是为了避免 Controller 或 Service 依赖规则匹配细节。</p>
     */
    private record IntentRuleMatch(IntentRule rule, List<String> matchedKeywords) {
    }
}
