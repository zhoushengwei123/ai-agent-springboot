package com.example.aiagent.customer.agent.eval.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/**
 * AgentGraph 评估成本估算配置。
 *
 * <p><b>职责</b>：只承载“评估看板里的成本估算”参数，不参与真实模型调用。
 * 当前项目的 chatWithGraph 链路没有统一拿到供应商返回的 usage 字段，所以评估模块先用字符数估算 token，
 * 再按这里配置的单价估算成本。后续如果模型网关统一返回 prompt_tokens/completion_tokens，
 * 只需要替换 {@code AgentGraphEvalObservationExtractor} 的 token 来源，本配置仍可复用。</p>
 *
 * <p><b>为什么默认单价走配置</b>：不同模型、不同厂商、不同计费周期价格都会变化。
 * 成本单价写死在代码里会让评估报表失真；放在 yml/env 中，生产可以按当前供应商价格调整。</p>
 */
@ConfigurationProperties(prefix = "customer.agent.eval.cost")
public class AgentGraphEvalCostProperties {

    /** 是否启用成本估算。关闭后仍估 token，但 estimatedCostCny 固定为 0。 */
    private boolean enabled = true;

    /** 输入 token 单价，单位：人民币 / 1000 token。 */
    private BigDecimal inputTokenPricePer1kCny = BigDecimal.ZERO;

    /** 输出 token 单价，单位：人民币 / 1000 token。 */
    private BigDecimal outputTokenPricePer1kCny = BigDecimal.ZERO;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public BigDecimal getInputTokenPricePer1kCny() {
        return inputTokenPricePer1kCny;
    }

    public void setInputTokenPricePer1kCny(BigDecimal inputTokenPricePer1kCny) {
        this.inputTokenPricePer1kCny = inputTokenPricePer1kCny;
    }

    public BigDecimal getOutputTokenPricePer1kCny() {
        return outputTokenPricePer1kCny;
    }

    public void setOutputTokenPricePer1kCny(BigDecimal outputTokenPricePer1kCny) {
        this.outputTokenPricePer1kCny = outputTokenPricePer1kCny;
    }
}
