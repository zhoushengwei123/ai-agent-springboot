package com.example.aiagent.customer.intent;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;

/**
 * 基于 Spring AI Structured Output 的 LLM 意图路由器。
 *
 * <p>这个类负责阶段 12.5 的第二层语义补充：
 * 当规则层命中 UNKNOWN、命中多条候选或只靠“材料/流程/通知”这类泛化词弱命中时，
 * 由模型做一次结构化分类，把自由文本收敛成稳定的
 * {@link IntentAnalysisResponse}。</p>
 *
 * <p>它不负责决定“什么时候该调 LLM、什么时候直接信规则”；
 * 这个调度逻辑属于 {@link HybridIntentRouter}。
 * 它也不负责消息写回数据库，写回仍由 {@link IntentAnalysisService} 完成。
 * 这样设计的原因是把“语义理解”与“路由编排/持久化”拆开，后续要替换模型、
 * 补 provider-native structured output 或做缓存时，只需要改这一个类。</p>
 */
@Slf4j
@Component
public class LlmIntentRouter implements IntentRouter {

    private static final String INTENT_UNKNOWN = "UNKNOWN";
    private static final String BUSINESS_GENERAL = "GENERAL";
    private static final String ROUTE_SELF_SERVICE = "SELF_SERVICE";
    private static final String ROUTE_HUMAN_QUEUE = "HUMAN_QUEUE";
    private static final String ROUTE_ESCALATION_QUEUE = "ESCALATION_QUEUE";
    private static final String SENTIMENT_NEUTRAL = "NEUTRAL";
    private static final String SENTIMENT_NEGATIVE = "NEGATIVE";
    private static final String SENTIMENT_ANGRY = "ANGRY";
    private static final String RISK_NONE = "NONE";
    private static final String RISK_MEDIUM = "MEDIUM";
    private static final String RISK_HIGH = "HIGH";
    private static final String RISK_CRITICAL = "CRITICAL";
    private static final String SOURCE_LLM = "LLM";

    private final CustomerIntentProperties intentProperties;
    private final ChatClient chatClient;

    /**
     * 构造 LLM 路由器。
     *
     * @param intentProperties 意图识别模块配置，控制温度、关键词上限和 structured output 开关。
     * @param chatClientBuilder Spring AI 自动装配的 ChatClient.Builder。
     */
    public LlmIntentRouter(CustomerIntentProperties intentProperties,
                           ChatClient.Builder chatClientBuilder) {
        this.intentProperties = intentProperties;

        // 第 1 步：构造意图识别专用 ChatClient。
        // 为什么这里就把 system prompt 固定住：
        // 意图识别不是普通聊天，而是一个稳定的“分类器”能力；
        // 把分类规则收口成默认 system，能保证所有调用共享同一套边界，不会在业务层四处复制 Prompt。
        this.chatClient = chatClientBuilder
                .defaultSystem(buildSystemPrompt())
                .build();
    }

    /**
     * 调用 LLM 做结构化意图识别。
     *
     * <p>调用时机：仅在 {@link HybridIntentRouter} 判断规则层不够稳时调用。
     * tenantId 当前阶段不参与 Prompt，只保留接口签名一致性，为后续租户级分类策略预留位置。
     * 返回值是已经过后端规范化和安全兜底的结构化结果。</p>
     */
    @Override
    public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
        // 第 1 步：空文本直接走 UNKNOWN。
        // LLM 分类器的目标是补语义盲区，不是替代基础参数校验；空文本没有必要调模型。
        if (!StringUtils.hasText(messageText)) {
            return buildUnknownFallback("消息文本为空，LLM 分类直接返回 UNKNOWN");
        }

        try {
            // 第 2 步：用 Spring AI 的 .entity(...) 做结构化输出。
            // 这一步不是“让模型自由输出 JSON 再手写解析”，而是：
            //   1. Spring AI 根据 IntentClassification record 自动生成 schema；
            //   2. validateSchema() 在模型返回不合法时自动把错误追加进 Prompt 重试；
            //   3. entity(...) 最终直接还原成 Java record。
            IntentClassification classification = chatClient.prompt()
                    .user(buildUserPrompt(messageText))
                    .options(OpenAiChatOptions.builder()
                            .temperature(intentProperties.getLlmTemperature()))
                    .call()
                    .entity(IntentClassification.class, spec -> {
                        spec.validateSchema();
                        if (intentProperties.isUseProviderStructuredOutput()) {
                            spec.useProviderStructuredOutput();
                        }
                    });

            // 第 3 步：把模型 record 规范化为项目统一的 IntentAnalysisResponse。
            // 这里继续做后端兜底，是因为“模型返回了一个能解析的对象”不等于“业务上完全可信”。
            return toResponse(classification);
        } catch (Exception exception) {
            log.warn("LLM 意图识别失败，messageText={}，error={}",
                    trimForLog(messageText), exception.getMessage());
            throw new IllegalStateException("LLM 意图识别失败", exception);
        }
    }

    /**
     * 构造分类器 system prompt。
     *
     * <p>这段 Prompt 重点约束“主意图”和“风险”的关系：
     * 用户可能一边问退款，一边说“再不处理我就投诉”，
     * 这时主意图应保持 REFUND，riskLevel / routeTarget 独立升高；
     * 只有当用户主诉本身就是维权、举报、追责时，intentCode 才应归到 COMPLAINT。</p>
     */
    private String buildSystemPrompt() {
        return """
                你是一个生产级智能客服意图识别引擎。
                你不负责回答用户，只负责把用户消息分类成结构化字段。

                分类原则：
                1. intentCode 识别“主诉求”，优先用户真正想办的业务，而不是尾部情绪词。
                2. 如果用户主要在问退款、物流、发票、优惠券、预约、理赔、技术故障，但句子里夹带“投诉、12315、起诉、曝光”等威胁，
                   intentCode 仍优先业务主诉求；riskLevel、routeTarget、shouldEscalate 单独升高。
                3. 只有当用户主诉本身是投诉、举报、维权、追责、监管升级时，intentCode 才归为 COMPLAINT。
                4. 如果信息不足或语义不明确，intentCode 选 UNKNOWN，不要硬猜。
                5. matchedKeywords 只能摘录用户原文中真实出现的短语，最多 %s 个，不要编造。

                可选 intentCode：
                LOGISTICS, REFUND, INVOICE, COUPON, COMPLAINT, APPOINTMENT, INSURANCE_CLAIM, TECH_SUPPORT, POLICY_CONSULT, PROACTIVE_NOTICE, UNKNOWN

                可选 businessType：
                RETAIL, COMPLAINT, APPOINTMENT, FINANCE_INSURANCE, SAAS_IT, GOVERNMENT, NOTIFICATION, GENERAL

                可选 sentiment：
                NEUTRAL, NEGATIVE, ANGRY

                可选 riskLevel：
                NONE, LOW, MEDIUM, HIGH, CRITICAL

                可选 routeTarget：
                SELF_SERVICE, HUMAN_QUEUE, ESCALATION_QUEUE

                路由含义：
                1. SELF_SERVICE：自助回答或知识库回答即可。
                2. HUMAN_QUEUE：需要人工客服继续处理，但不是高风险升级。
                3. ESCALATION_QUEUE：存在投诉、监管、法律或严重舆情风险，需要优先升级。
                """.formatted(intentProperties.getMaxKeywords());
    }

    /**
     * 构造用户 prompt。
     *
     * <p>把原文单独包起来，是为了避免模型把它当成普通对话上下文继续聊天。
     * 这里再次强调“请分类，不要回答”，降低本地模型返回自然语言解释的概率。</p>
     */
    private String buildUserPrompt(String messageText) {
        return """
                请分析下面这条客服用户消息，并按 schema 返回结构化分类结果。
                不要回答用户，不要补充办理建议，只做分类。

                用户消息：
                %s
                """.formatted(messageText);
    }

    /**
     * 把结构化 record 转成项目统一响应。
     *
     * <p>这里会做第二次后端兜底：
     * 空字段补默认值、confidence 限制在 0~1、keywords 去空去重限长、
     * risk/route/shouldEscalate 做保守收敛。
     * 这一步体现的是“模型输出只是候选，后端规范化才是最终业务边界”。</p>
     */
    private IntentAnalysisResponse toResponse(IntentClassification classification) {
        String intentCode = classification.intentCode() == null ? INTENT_UNKNOWN : classification.intentCode().name();
        String businessType = classification.businessType() == null ? BUSINESS_GENERAL : classification.businessType().name();
        String sentiment = classification.sentiment() == null ? SENTIMENT_NEUTRAL : classification.sentiment().name();
        String riskLevel = classification.riskLevel() == null ? RISK_NONE : classification.riskLevel().name();
        String routeTarget = classification.routeTarget() == null ? ROUTE_HUMAN_QUEUE : classification.routeTarget().name();
        double confidence = clampConfidence(classification.confidence());
        List<String> matchedKeywords = sanitizeKeywords(classification.matchedKeywords());

        // 第 1 步：用更保守的方式收敛 shouldEscalate。
        // 模型给的布尔值可以参考，但真正的升级条件仍然由风险和路由字段共同决定。
        boolean shouldEscalate = classification.shouldEscalate()
                || ROUTE_ESCALATION_QUEUE.equals(routeTarget)
                || RISK_HIGH.equals(riskLevel)
                || RISK_CRITICAL.equals(riskLevel);

        // 第 2 步：如果已经判定需要升级，routeTarget 统一提升到升级队列。
        // 这样可以避免模型给出 “risk=HIGH 但 route=SELF_SERVICE” 这种自相矛盾结果。
        if (shouldEscalate) {
            routeTarget = ROUTE_ESCALATION_QUEUE;
        }

        // 第 3 步：给 explanation 兜底。
        String explanation = StringUtils.hasText(classification.explanation())
                ? classification.explanation().trim()
                : "LLM 结构化分类完成";

        return new IntentAnalysisResponse(
                intentCode,
                businessType,
                normalizeSentiment(sentiment, riskLevel),
                riskLevel,
                routeTarget,
                shouldEscalate,
                confidence,
                matchedKeywords,
                SOURCE_LLM,
                explanation
        );
    }

    /**
     * 根据风险等级收敛情绪字段。
     *
     * <p>如果模型给出了过轻的情绪，但风险已经是 HIGH/CRITICAL，
     * 我们统一抬到 ANGRY，避免会话列表和风控状态出现明显冲突。</p>
     */
    private String normalizeSentiment(String sentiment, String riskLevel) {
        if (RISK_HIGH.equals(riskLevel) || RISK_CRITICAL.equals(riskLevel)) {
            return SENTIMENT_ANGRY;
        }
        if (RISK_MEDIUM.equals(riskLevel) && SENTIMENT_NEUTRAL.equals(sentiment)) {
            return SENTIMENT_NEGATIVE;
        }
        return sentiment;
    }

    /**
     * 清洗关键词列表。
     */
    private List<String> sanitizeKeywords(List<String> matchedKeywords) {
        if (matchedKeywords == null || matchedKeywords.isEmpty()) {
            return List.of();
        }
        return matchedKeywords.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .limit(intentProperties.getMaxKeywords())
                .toList();
    }

    /**
     * 把 confidence 收敛到 0~1。
     */
    private double clampConfidence(double confidence) {
        if (Double.isNaN(confidence) || Double.isInfinite(confidence)) {
            return 0.5;
        }
        return Math.max(0.0, Math.min(1.0, confidence));
    }

    /**
     * 构造 LLM 层兜底 UNKNOWN。
     */
    private IntentAnalysisResponse buildUnknownFallback(String explanation) {
        return new IntentAnalysisResponse(
                INTENT_UNKNOWN,
                BUSINESS_GENERAL,
                SENTIMENT_NEUTRAL,
                RISK_NONE,
                ROUTE_HUMAN_QUEUE,
                false,
                0.35,
                List.of(),
                SOURCE_LLM,
                explanation
        );
    }

    /**
     * 裁剪日志里的原文，避免整段用户消息刷屏。
     */
    private String trimForLog(String messageText) {
        if (!StringUtils.hasText(messageText)) {
            return "";
        }
        String normalized = messageText.trim().replaceAll("\\s+", " ");
        return normalized.length() > 120 ? normalized.substring(0, 120) + "..." : normalized;
    }

    /**
     * LLM 结构化输出 record。
     *
     * <p>为什么这里用 enum 而不是 String：
     * Spring AI 在 {@code .entity(...)} 时会根据 enum 自动生成 JSON schema 枚举值，
     * 约束模型只能在给定标签集合里选，避免返回“refund_request”“发物流单”这种项目里不存在的标签。</p>
     */
    private record IntentClassification(
            IntentCode intentCode,
            BusinessType businessType,
            Sentiment sentiment,
            RiskLevel riskLevel,
            RouteTarget routeTarget,
            boolean shouldEscalate,
            @DecimalMin("0.0") @DecimalMax("1.0") double confidence,
            @Size(max = 5) List<String> matchedKeywords,
            String explanation
    ) {
    }

    private enum IntentCode {
        LOGISTICS,
        REFUND,
        INVOICE,
        COUPON,
        COMPLAINT,
        APPOINTMENT,
        INSURANCE_CLAIM,
        TECH_SUPPORT,
        POLICY_CONSULT,
        PROACTIVE_NOTICE,
        UNKNOWN
    }

    private enum BusinessType {
        RETAIL,
        COMPLAINT,
        APPOINTMENT,
        FINANCE_INSURANCE,
        SAAS_IT,
        GOVERNMENT,
        NOTIFICATION,
        GENERAL
    }

    private enum Sentiment {
        NEUTRAL,
        NEGATIVE,
        ANGRY
    }

    private enum RiskLevel {
        NONE,
        LOW,
        MEDIUM,
        HIGH,
        CRITICAL
    }

    private enum RouteTarget {
        SELF_SERVICE,
        HUMAN_QUEUE,
        ESCALATION_QUEUE
    }
}
