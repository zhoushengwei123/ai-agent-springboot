package com.example.aiagent.customer.intent;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 将“模型分类结果”转成“客服业务决策”的策略层。
 *
 * <p>模型第一版只训练 {@code primaryIntent}，不直接预测风险、路由、升级等字段。
 * 原因是这些字段有强业务约束：例如用户说“12315、起诉、监管”，即使模型预测为退款，
 * Java 侧也必须强制提升风险并路由到升级队列。把这层规则放在 Java 中，线上更可解释、
 * 更容易灰度，也更符合生产风控要求。</p>
 */
@Component
public class IntentDecisionPolicy {

    private static final String BUSINESS_RETAIL = "RETAIL";
    private static final String BUSINESS_GENERAL = "GENERAL";
    private static final String BUSINESS_COMPLAINT = "COMPLAINT";
    private static final String BUSINESS_APPOINTMENT = "APPOINTMENT";
    private static final String BUSINESS_FINANCE_INSURANCE = "FINANCE_INSURANCE";
    private static final String BUSINESS_SAAS_IT = "SAAS_IT";
    private static final String BUSINESS_GOVERNMENT = "GOVERNMENT";
    private static final String BUSINESS_NOTIFICATION = "NOTIFICATION";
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
    private static final String SOURCE_MODEL = "MODEL";

    private static final List<String> HIGH_RISK_KEYWORDS = List.of("投诉", "举报", "监管", "消协", "12315", "起诉", "律师", "曝光");
    private static final List<String> CRITICAL_RISK_KEYWORDS = List.of("监管投诉", "媒体曝光", "集体投诉", "法院", "报警");
    private static final List<String> ANGRY_KEYWORDS = List.of("垃圾", "骗子", "太差", "忍不了", "再也不用", "没人处理");

    /**
     * 将模型输出转成当前项目使用的 {@link IntentAnalysisResponse}。
     *
     * <p>prediction 是 Python 模型返回的主意图和概率；messageText 用于 Java 侧高风险关键词兜底；
     * properties 用于控制低置信阈值和 trace 分数数量。返回值可直接进入
     * {@link IntentAnalysisService} 的写回逻辑。</p>
     */
    public IntentAnalysisResponse toResponse(IntentPredictionResult prediction,
                                             String messageText,
                                             IntentModelProperties properties) {
        String intentCode = normalizeIntent(prediction.primaryIntent(), prediction.confidence(), properties.getMinConfidence());
        String riskLevel = detectRiskLevel(messageText, intentCode);
        boolean shouldEscalate = shouldEscalate(intentCode, riskLevel);
        String sentiment = detectSentiment(messageText, riskLevel);
        String routeTarget = shouldEscalate ? ROUTE_ESCALATION_QUEUE : routeFor(intentCode);

        return new IntentAnalysisResponse(
                intentCode,
                businessTypeFor(intentCode),
                sentiment,
                riskLevel,
                routeTarget,
                shouldEscalate,
                round(prediction.confidence()),
                topScoreKeywords(prediction.scores(), properties.getMaxScoreItems()),
                SOURCE_MODEL,
                buildExplanation(prediction, intentCode, riskLevel, properties)
        );
    }

    private String normalizeIntent(String primaryIntent, double confidence, double minConfidence) {
        if (!StringUtils.hasText(primaryIntent) || confidence < minConfidence) {
            return "UNKNOWN";
        }
        return primaryIntent.trim().toUpperCase(Locale.ROOT);
    }

    private String businessTypeFor(String intentCode) {
        return switch (intentCode) {
            case "LOGISTICS", "REFUND", "INVOICE", "COUPON" -> BUSINESS_RETAIL;
            case "COMPLAINT" -> BUSINESS_COMPLAINT;
            case "APPOINTMENT" -> BUSINESS_APPOINTMENT;
            case "INSURANCE_CLAIM" -> BUSINESS_FINANCE_INSURANCE;
            case "TECH_SUPPORT" -> BUSINESS_SAAS_IT;
            case "POLICY_CONSULT" -> BUSINESS_GOVERNMENT;
            case "PROACTIVE_NOTICE" -> BUSINESS_NOTIFICATION;
            default -> BUSINESS_GENERAL;
        };
    }

    private String routeFor(String intentCode) {
        return switch (intentCode) {
            case "LOGISTICS", "INVOICE", "COUPON", "APPOINTMENT", "POLICY_CONSULT", "PROACTIVE_NOTICE" -> ROUTE_SELF_SERVICE;
            case "COMPLAINT" -> ROUTE_ESCALATION_QUEUE;
            default -> ROUTE_HUMAN_QUEUE;
        };
    }

    private String detectRiskLevel(String messageText, String intentCode) {
        String normalized = normalizeText(messageText);
        if (containsAny(normalized, CRITICAL_RISK_KEYWORDS)) {
            return RISK_CRITICAL;
        }
        if ("COMPLAINT".equals(intentCode) || containsAny(normalized, HIGH_RISK_KEYWORDS)) {
            return RISK_HIGH;
        }
        if (containsAny(normalized, ANGRY_KEYWORDS)) {
            return RISK_MEDIUM;
        }
        return switch (intentCode) {
            case "REFUND", "INSURANCE_CLAIM", "TECH_SUPPORT" -> RISK_LOW;
            default -> RISK_NONE;
        };
    }

    private String detectSentiment(String messageText, String riskLevel) {
        if (RISK_HIGH.equals(riskLevel) || RISK_CRITICAL.equals(riskLevel)) {
            return SENTIMENT_ANGRY;
        }
        String normalized = normalizeText(messageText);
        if (RISK_MEDIUM.equals(riskLevel)
                || normalized.contains("不满意")
                || normalized.contains("太慢")
                || normalized.contains("没人处理")) {
            return SENTIMENT_NEGATIVE;
        }
        return SENTIMENT_NEUTRAL;
    }

    private boolean shouldEscalate(String intentCode, String riskLevel) {
        return "COMPLAINT".equals(intentCode)
                || RISK_HIGH.equals(riskLevel)
                || RISK_CRITICAL.equals(riskLevel);
    }

    private List<String> topScoreKeywords(Map<String, Double> scores, int maxScoreItems) {
        if (scores == null || scores.isEmpty()) {
            return List.of();
        }
        return scores.entrySet()
                .stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(maxScoreItems)
                .map(entry -> entry.getKey() + "=" + round(entry.getValue()))
                .toList();
    }

    private String buildExplanation(IntentPredictionResult prediction,
                                    String finalIntent,
                                    String riskLevel,
                                    IntentModelProperties properties) {
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("modelVersion", prediction.modelVersion());
        trace.put("datasetVersion", prediction.datasetVersion());
        trace.put("rawIntent", prediction.primaryIntent());
        trace.put("finalIntent", finalIntent);
        trace.put("confidence", round(prediction.confidence()));
        trace.put("minConfidence", properties.getMinConfidence());
        trace.put("riskLevel", riskLevel);
        trace.put("latencyMs", prediction.latencyMs());
        return "模型意图分类结果：" + trace;
    }

    private String normalizeText(String messageText) {
        return messageText == null ? "" : messageText.trim().toLowerCase(Locale.ROOT);
    }

    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream()
                .map(keyword -> keyword.toLowerCase(Locale.ROOT))
                .anyMatch(text::contains);
    }

    private double round(double value) {
        return BigDecimal.valueOf(value)
                .setScale(4, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
