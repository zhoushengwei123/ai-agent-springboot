package com.example.aiagent.customer.intent;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;

/**
 * 客服意图识别配置。
 *
 * <p>这个类负责承载阶段 12.5「规则 + LLM 双路意图识别」的运行参数：
 * 是否开启 LLM 语义补充、规则结果在什么条件下可以直接接受、哪些意图或关键词要强制进入
 * LLM 二次判断，以及 LLM 结构化输出的温度和关键词数量上限。</p>
 *
 * <p>为什么把这些参数外化到配置而不是写死在 {@code HybridIntentRouter}：
 * 第一，意图识别是一个需要持续调优的模块，阈值和规则会随着知识库、业务域和模型能力变化；
 * 第二，学习项目后续会做 debug、回放和面试复盘，把参数写在 yml 里更容易解释
 * “为什么这轮流量走了规则、为什么另一轮走了 LLM”；第三，未来如果要做租户级差异化，
 * 也更容易从配置中心或数据库迁移。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.intent")
public class CustomerIntentProperties {

    /**
     * 是否开启 LLM 语义补充。
     *
     * <p>true 表示先跑规则，再在 UNKNOWN / 冲突 / 泛化词场景下调用 LLM 结构化分类；
     * false 表示完全退回旧版纯规则路由，便于做 A/B 对比和故障降级。</p>
     */
    private boolean llmEnabled = true;

    /**
     * 规则结果可直接接受的最小置信度。
     *
     * <p>如果规则结果置信度达到这个阈值，且没有命中“多规则冲突 / 泛化关键词 / 强制走 LLM 的意图”，
     * HybridIntentRouter 会直接接受规则结果，不再额外调模型，节省时延和 token 成本。</p>
     */
    @DecimalMin(value = "0.0", message = "customer.intent.rule-direct-accept-confidence 不能小于 0")
    @DecimalMax(value = "1.0", message = "customer.intent.rule-direct-accept-confidence 不能大于 1")
    private double ruleDirectAcceptConfidence = 0.88;

    /**
     * 判断“多规则冲突”的关键词命中数差值阈值。
     *
     * <p>例如第一名命中 2 个关键词、第二名命中 1 个关键词，差值只有 1，
     * 说明这条消息同时沾到了两个意图，规则层不够稳，应该交给 LLM 进一步理解主诉求。
     * 设为 0 表示只有并列才算冲突；设为 1 表示“领先不明显”也算冲突。</p>
     */
    @Min(value = 0, message = "customer.intent.rule-ambiguity-keyword-gap 不能小于 0")
    private int ruleAmbiguityKeywordGap = 1;

    /**
     * 单轮 LLM 意图分类时允许输出的关键词数量上限。
     *
     * <p>这个值既用于 Prompt 约束，也用于后端兜底裁剪，避免模型返回很长的关键词列表，
     * 让调试结果失去可读性。</p>
     */
    @Min(value = 1, message = "customer.intent.max-keywords 不能小于 1")
    private int maxKeywords = 5;

    /**
     * LLM 分类调用的温度。
     *
     * <p>意图识别属于结构化判定，不需要创作性，默认保持低温度，尽量减少抖动。</p>
     */
    @DecimalMin(value = "0.0", message = "customer.intent.llm-temperature 不能小于 0")
    @DecimalMax(value = "2.0", message = "customer.intent.llm-temperature 不能大于 2")
    private double llmTemperature = 0.1;

    /**
     * 是否启用 Provider Native Structured Output。
     *
     * <p>Spring AI 2.0 支持在 {@code .entity(...)} 上同时打开：
     * <ul>
     *   <li>{@code validateSchema()}：响应回来后做 schema 校验，失败自动重试</li>
     *   <li>{@code useProviderStructuredOutput()}：请求发出去时就要求 provider 按 schema 返回</li>
     * </ul>
     * </p>
     *
     * <p>本项目默认 false，因为很多本地 OpenAI 兼容服务只兼容基础 chat/completions，
     * 不一定完整支持 provider-native schema 参数。需要时可以手动打开做实验。</p>
     */
    private boolean useProviderStructuredOutput = false;

    /**
     * 即使规则命中，也要强制进入 LLM 二次判断的意图列表。
     *
     * <p>UNKNOWN 一定要进，因为规则本身已经承认“没看懂”；
     * POLICY_CONSULT / PROACTIVE_NOTICE 也默认进入，因为这两类规则里有较多泛化词，
     * 比如“材料、流程、通知、异常”，很容易和理赔、售后、预约混淆。</p>
     */
    private List<String> forceLlmIntents = new ArrayList<>(List.of(
            "UNKNOWN",
            "POLICY_CONSULT",
            "PROACTIVE_NOTICE"
    ));

    /**
     * 容易造成规则误判的泛化关键词。
     *
     * <p>如果规则层只靠其中一个词命中，例如“材料”“流程”，
     * 往往不足以代表用户真实主诉求，应该交给 LLM 做语义补充。</p>
     */
    private List<String> genericAmbiguousKeywords = new ArrayList<>(List.of(
            "材料",
            "流程",
            "资格",
            "办理",
            "通知",
            "异常"
    ));

    public boolean isLlmEnabled() {
        return llmEnabled;
    }

    public void setLlmEnabled(boolean llmEnabled) {
        this.llmEnabled = llmEnabled;
    }

    public double getRuleDirectAcceptConfidence() {
        return ruleDirectAcceptConfidence;
    }

    public void setRuleDirectAcceptConfidence(double ruleDirectAcceptConfidence) {
        this.ruleDirectAcceptConfidence = ruleDirectAcceptConfidence;
    }

    public int getRuleAmbiguityKeywordGap() {
        return ruleAmbiguityKeywordGap;
    }

    public void setRuleAmbiguityKeywordGap(int ruleAmbiguityKeywordGap) {
        this.ruleAmbiguityKeywordGap = ruleAmbiguityKeywordGap;
    }

    public int getMaxKeywords() {
        return maxKeywords;
    }

    public void setMaxKeywords(int maxKeywords) {
        this.maxKeywords = maxKeywords;
    }

    public double getLlmTemperature() {
        return llmTemperature;
    }

    public void setLlmTemperature(double llmTemperature) {
        this.llmTemperature = llmTemperature;
    }

    public boolean isUseProviderStructuredOutput() {
        return useProviderStructuredOutput;
    }

    public void setUseProviderStructuredOutput(boolean useProviderStructuredOutput) {
        this.useProviderStructuredOutput = useProviderStructuredOutput;
    }

    public List<String> getForceLlmIntents() {
        return forceLlmIntents;
    }

    public void setForceLlmIntents(List<String> forceLlmIntents) {
        this.forceLlmIntents = forceLlmIntents;
    }

    public List<String> getGenericAmbiguousKeywords() {
        return genericAmbiguousKeywords;
    }

    public void setGenericAmbiguousKeywords(List<String> genericAmbiguousKeywords) {
        this.genericAmbiguousKeywords = genericAmbiguousKeywords;
    }
}
