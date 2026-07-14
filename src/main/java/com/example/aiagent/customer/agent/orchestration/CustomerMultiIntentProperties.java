package com.example.aiagent.customer.agent.orchestration;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * `/chat-graph` 结构化多意图规划配置。
 *
 * <p>所有关键开关和预算集中在这里，方便按 SHADOW/CANARY/ACTIVE 方式灰度。
 * 当前阶段使用 {@code enabled} 作为总开关：关闭时仍生成一个规则兜底任务并走旧执行能力，
 * 不会让 Graph 因 Planner 服务不可用而整体 500。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.agent.multi-intent")
public class CustomerMultiIntentProperties {

    /** 总开关；关闭时不调用 Planner LLM，使用确定性规则生成任务总账。 */
    private boolean enabled = true;

    /** 是否允许调用 LLM 做语义拆分；false 用于本地故障降级和确定性回归。 */
    private boolean llmEnabled = true;

    /** Provider Native Structured Output；兼容模型不完整支持时保持 false。 */
    private boolean useProviderStructuredOutput = false;

    /** 一轮最多允许的子任务数；超过上限必须追问/分批，不能无限 fan-out。 */
    @Min(1)
    @Max(5)
    private int maxTasks = 3;

    /** Planner 温度；任务拆分需要稳定复现，因此默认 0。 */
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private double temperature = 0.0;

    /** Planner 最大等待时间；超时后立即使用规则兜底。 */
    private Duration plannerTimeout = Duration.ofMillis(1500);

    /** 低于该置信度的 UNKNOWN/含糊任务必须进入 NEED_CLARIFICATION。 */
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private double minTaskConfidence = 0.60;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isLlmEnabled() { return llmEnabled; }
    public void setLlmEnabled(boolean llmEnabled) { this.llmEnabled = llmEnabled; }
    public boolean isUseProviderStructuredOutput() { return useProviderStructuredOutput; }
    public void setUseProviderStructuredOutput(boolean useProviderStructuredOutput) { this.useProviderStructuredOutput = useProviderStructuredOutput; }
    public int getMaxTasks() { return maxTasks; }
    public void setMaxTasks(int maxTasks) { this.maxTasks = maxTasks; }
    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }
    public Duration getPlannerTimeout() { return plannerTimeout; }
    public void setPlannerTimeout(Duration plannerTimeout) { this.plannerTimeout = plannerTimeout; }
    public double getMinTaskConfidence() { return minTaskConfidence; }
    public void setMinTaskConfidence(double minTaskConfidence) { this.minTaskConfidence = minTaskConfidence; }
}
