package com.example.aiagent.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 生产级 Token Budget 配置。
 *
 * <p>职责边界：本类只声明“本应用愿意为一次模型请求、一次 Agent Run 花多少 Token”，
 * 不把 GLM-5.2 的物理 1M Context Window 当成业务预算。模型窗口是供应商能力上限，
 * 业务预算才是成本、延迟和稳定性的治理边界。</p>
 *
 * <p>预算公式：</p>
 * <pre>
 * effectiveInputBudget = min(maxInputTokens,
 *     modelContextWindowTokens - reservedOutputTokens - safetyMarginTokens)
 * </pre>
 *
 * <p>其中 reservedOutputTokens 必须预留；否则输入刚好塞满窗口时，模型没有空间生成回答，
 * 会触发 context overflow 或把回答截断。</p>
 */
@Validated
@ConfigurationProperties(prefix = "llm.token-budget")
public class TokenBudgetProperties {

    /** 总开关。关闭后仍会估算并记录指标，但不会因超预算拒绝请求，方便灰度观察。 */
    private boolean enabled = true;

    /** 当前模型的物理上下文窗口。GLM-5.2 当前按 1M 配置，换模型时必须同步调整。 */
    @Min(value = 4096, message = "llm.token-budget.model-context-window-tokens 不能小于 4096")
    private int modelContextWindowTokens = 1_000_000;

    /** 单次请求允许发送给模型的最大输入 Token，是日常业务真正使用的硬上限。 */
    @Min(value = 1024, message = "llm.token-budget.max-input-tokens 不能小于 1024")
    private int maxInputTokens = 16_000;

    /** 为模型可见答案和 reasoning 预留的输出 Token，不参与输入上下文拼接。 */
    @Min(value = 128, message = "llm.token-budget.reserved-output-tokens 不能小于 128")
    private int reservedOutputTokens = 2_048;

    /** Token 估算与供应商 tokenizer 存在偏差时的安全缓冲，避免临界值请求被供应商拒绝。 */
    @Min(value = 64, message = "llm.token-budget.safety-margin-tokens 不能小于 64")
    private int safetyMarginTokens = 1_024;

    /** 每个工具 Schema 的保守预留值。工具定义会在 Agent 每轮请求中重复发送，不能漏算。 */
    @Min(value = 32, message = "llm.token-budget.tool-schema-reserve-per-tool 不能小于 32")
    private int toolSchemaReservePerTool = 160;

    /** 一次显式 ReAct / Multi-Agent Run 的累计预算，达到后必须以可解释 stopReason 结束。 */
    @Min(value = 1024, message = "llm.token-budget.max-agent-run-tokens 不能小于 1024")
    private int maxAgentRunTokens = 30_000;

    /** 字符启发式估算的膨胀系数；没有官方 tokenizer 时宁可保守，不要贴着窗口冒险。 */
    @DecimalMin(value = "1.0", message = "llm.token-budget.estimate-safety-ratio 不能小于 1")
    @DecimalMax(value = "2.0", message = "llm.token-budget.estimate-safety-ratio 不能大于 2")
    private double estimateSafetyRatio = 1.15D;

    /**
     * 计算本次请求真正可用的输入预算。
     *
     * @return 在模型窗口和业务上限双重约束下可安全发送的输入 Token 数。
     */
    public int effectiveInputBudget() {
        int windowBudget = modelContextWindowTokens - reservedOutputTokens - safetyMarginTokens;
        return Math.max(0, Math.min(maxInputTokens, windowBudget));
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getModelContextWindowTokens() { return modelContextWindowTokens; }
    public void setModelContextWindowTokens(int modelContextWindowTokens) { this.modelContextWindowTokens = modelContextWindowTokens; }
    public int getMaxInputTokens() { return maxInputTokens; }
    public void setMaxInputTokens(int maxInputTokens) { this.maxInputTokens = maxInputTokens; }
    public int getReservedOutputTokens() { return reservedOutputTokens; }
    public void setReservedOutputTokens(int reservedOutputTokens) { this.reservedOutputTokens = reservedOutputTokens; }
    public int getSafetyMarginTokens() { return safetyMarginTokens; }
    public void setSafetyMarginTokens(int safetyMarginTokens) { this.safetyMarginTokens = safetyMarginTokens; }
    public int getToolSchemaReservePerTool() { return toolSchemaReservePerTool; }
    public void setToolSchemaReservePerTool(int toolSchemaReservePerTool) { this.toolSchemaReservePerTool = toolSchemaReservePerTool; }
    public int getMaxAgentRunTokens() { return maxAgentRunTokens; }
    public void setMaxAgentRunTokens(int maxAgentRunTokens) { this.maxAgentRunTokens = maxAgentRunTokens; }
    public double getEstimateSafetyRatio() { return estimateSafetyRatio; }
    public void setEstimateSafetyRatio(double estimateSafetyRatio) { this.estimateSafetyRatio = estimateSafetyRatio; }
}
