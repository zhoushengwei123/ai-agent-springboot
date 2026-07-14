package com.example.aiagent.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客服长期记忆召回排序配置（阶段 I 新增）。
 *
 * <p>对应 application.yml 里的 {@code customer.memory.recall} 节点。
 *
 * <h3>作用边界</h3>
 * <ul>
 *   <li>只负责「混合召回后的综合排序（finalScore）」相关参数；</li>
 *   <li>不负责召回候选数（{@code VECTOR_CANDIDATES}/{@code SQL_CANDIDATES} 仍是常量，
 *       因为它们是 HNSW 索引设计层面的参数，不属于排序调参）；</li>
 *   <li>也不负责 embedding 模型本身（归 {@link EmbeddingModelProperties}）。</li>
 * </ul>
 *
 * <h3>为什么这些值要外化到配置</h3>
 * <p>阶段 I 的核心交付之一是「可调参 + 可对比」的 Eval 闭环。权重写死在代码里意味着每次
 * 调参都要改代码 + 重新编译，无法做 A/B 对比。外化到 properties 后：
 * <ol>
 *   <li>改 application.yml + 重启即可跑新一轮 Eval；</li>
 *   <li>两次 run 的 {@code cs_memory_eval_run.overall_metrics} 直接对比，定位最优权重；</li>
 *   <li>不同租户/不同业务线可以用 profile 覆盖不同权重（生产级能力预留）。</li>
 * </ol>
 *
 * <h3>协作</h3>
 * <ul>
 *   <li>被 {@code MemoryScoreCalculator} 读取，计算每条召回事件的 finalScore；</li>
 *   <li>被 {@code CustomerAgentEventMemoryService} 读取，判断 importance 阈值（是否向量化）。</li>
 * </ul>
 *
 * <h3>设计原则</h3>
 * <p>权重之和不强制等于 1.0（会在 calculator 里做归一化），但建议配置时保持总和≈1.0，
 * 让 finalScore 落在 [0,1] 区间，便于和 score 字段在同一量纲对比。
 */
@Validated
@ConfigurationProperties(prefix = "customer.memory.recall")
public class MemoryRecallProperties {

    // ============================================================
    // 1. finalScore 四路加权（核心调参项）
    // ============================================================
    // finalScore = semanticScore * w1 + importance * w2 + recencyScore * w3 + sourceTrust * w4
    // 详见 MemoryScoreCalculator。默认值取自 docs/memory/memory-enterprise-hardening-roadmap.md
    // 阶段 I 推荐公式（§7.3）。

    /**
     * 语义相似度权重（向量召回的 1-cosine_distance，或 SQL 召回的 recency 占位分）。
     *
     * <p>默认 0.45。语义是召回的第一相关性信号，所以权重最高。
     * 调高 → 更看重"语义像不像"；调低 → 让重要度/新近度/可信度来主导排序。
     */
    @DecimalMin(value = "0.0", message = "semantic-weight 不能小于 0")
    @DecimalMax(value = "1.0", message = "semantic-weight 不能大于 1")
    private double semanticWeight = 0.45;

    /**
     * 事件重要度权重（importance 字段，0~1）。
     *
     * <p>默认 0.25。importance 在写入时就定死了（ORDER_QUERIED=0.3、BUSINESS_ACTION=0.85），
     * 让高价值业务动作天然排在前面，避免"看一眼订单"的低价值事件压倒"真执行了售后"。
     */
    @DecimalMin(value = "0.0", message = "importance-weight 不能小于 0")
    @DecimalMax(value = "1.0", message = "importance-weight 不能大于 1")
    private double importanceWeight = 0.25;

    /**
     * 时间新近度权重（recencyScore，指数衰减，见 {@link #recencyHalfLifeHours}）。
     *
     * <p>默认 0.15。客服场景里"上周的事"通常比"半年前的事"更相关，但不是主导因素
     * （语义和重要度优先），所以权重较低。
     */
    @DecimalMin(value = "0.0", message = "recency-weight 不能小于 0")
    @DecimalMax(value = "1.0", message = "recency-weight 不能大于 1")
    private double recencyWeight = 0.15;

    /**
     * 来源可信度权重（sourceTrust，按 source_type 查 {@link #sourceTrust} 映射）。
     *
     * <p>默认 0.15。让业务系统确认过的事件（BUSINESS_ACTION，confidence=1.0）天然排在
     * 工具结果（TOOL_RESULT，confidence=0.95）前面，体现"事实 > 推断"的治理原则。
     */
    @DecimalMin(value = "0.0", message = "source-trust-weight 不能小于 0")
    @DecimalMax(value = "1.0", message = "source-trust-weight 不能大于 1")
    private double sourceTrustWeight = 0.15;

    // ============================================================
    // 2. recency 衰减参数
    // ============================================================

    /**
     * recency 指数衰减的半衰期（小时）。
     *
     * <p>默认 720 小时 = 30 天。recencyScore = exp(-Δt / halfLifeHours)：
     * <ul>
     *   <li>刚刚写入：Δt=0，recencyScore=1.0；</li>
     *   <li>30 天前：Δt=720，recencyScore=0.5（半衰）；</li>
     *   <li>60 天前：Δt=1440，recencyScore=0.25。</li>
     * </ul>
     *
     * <p>为什么用指数衰减不用线性：线性对"半年前 vs 一年前"和"一周前 vs 一天前"
     * 给同样的差值，违反记忆"近期重要"的直觉。指数衰减让近期差异显著、远期差异收敛。
     *
     * <p>客服场景的合理范围：7 天（168h，只关心最近）~ 90 天（2160h，长期客户画像）。
     */
    @Min(value = 1, message = "recency-half-life-hours 不能小于 1")
    private int recencyHalfLifeHours = 720;

    // ============================================================
    // 3. 来源可信度映射
    // ============================================================

    /**
     * source_type → 可信度分（0~1）的映射。
     *
     * <p>默认值对齐阶段 B 的 confidence 设计：
     * <ul>
     *   <li>BUSINESS_ACTION = 1.0（业务系统确认的硬事实）；</li>
     *   <li>TOOL_RESULT = 0.95（工具调用的产物）；</li>
     *   <li>TICKET = 0.9（工单系统产物）；</li>
     *   <li>RISK_EVENT = 0.9（风控系统产物）。</li>
     * </ul>
     *
     * <p>用 Map 而非 switch：方便增删 source_type 不改代码（只改 yml），也方便不同租户定制。
     * 未命中的 source_type 在 calculator 里默认给 0.5（保守中性分）。
     *
     * <p>注意：这里是「来源可信度」，和事件表里的 confidence 字段语义重合但有区别——
     * confidence 是单条事件的置信度（可能因业务上下文调整），sourceTrust 是「这一类来源
     * 默认有多可信」。第一版用 sourceTrust 参与 finalScore，confidence 字段留给后续
     * 更细粒度的调权。
     */
    private Map<String, Double> sourceTrust = new LinkedHashMap<>(Map.of(
            "BUSINESS_ACTION", 1.0,
            "TOOL_RESULT", 0.95,
            "TICKET", 0.9,
            "RISK_EVENT", 0.9
    ));

    // ============================================================
    // 4. 选择性 embedding 阈值（从 CustomerAgentEventMemoryService 迁入）
    // ============================================================

    /**
     * importance 阈值：≥ 该值的事件才生成 embedding（计划书 §8.6.1 选择性 embedding）。
     *
     * <p>默认 0.4。原先是 {@code CustomerAgentEventMemoryService} 里的 {@code private static final}
     * 常量，阶段 I 把它搬到 properties 的目的：
     * <ul>
     *   <li>做 Eval 调参实验时，可能想试 0.3 或 0.5 的阈值，看召回质量变化；</li>
     *   <li>不同租户/业务线可能想用不同阈值（订单查询密集的业务调高到 0.5，售后密集的调低到 0.3）。</li>
     * </ul>
     *
     * <p>迁移兼容：{@code CustomerAgentEventMemoryService} 原来的 {@code EMBEDDING_THRESHOLD}
     * 常量会改成读 properties，保持行为不变。
     */
    @DecimalMin(value = "0.0", message = "embedding-threshold 不能小于 0")
    @DecimalMax(value = "1.0", message = "embedding-threshold 不能大于 1")
    private double embeddingThreshold = 0.4;

    // ============================================================
    // getter / setter（对齐 AgentProperties 风格：手写，不用 Lombok）
    // ============================================================

    public double getSemanticWeight() {
        return semanticWeight;
    }

    public void setSemanticWeight(double semanticWeight) {
        this.semanticWeight = semanticWeight;
    }

    public double getImportanceWeight() {
        return importanceWeight;
    }

    public void setImportanceWeight(double importanceWeight) {
        this.importanceWeight = importanceWeight;
    }

    public double getRecencyWeight() {
        return recencyWeight;
    }

    public void setRecencyWeight(double recencyWeight) {
        this.recencyWeight = recencyWeight;
    }

    public double getSourceTrustWeight() {
        return sourceTrustWeight;
    }

    public void setSourceTrustWeight(double sourceTrustWeight) {
        this.sourceTrustWeight = sourceTrustWeight;
    }

    public int getRecencyHalfLifeHours() {
        return recencyHalfLifeHours;
    }

    public void setRecencyHalfLifeHours(int recencyHalfLifeHours) {
        this.recencyHalfLifeHours = recencyHalfLifeHours;
    }

    public Map<String, Double> getSourceTrust() {
        return sourceTrust;
    }

    public void setSourceTrust(Map<String, Double> sourceTrust) {
        this.sourceTrust = sourceTrust;
    }

    public double getEmbeddingThreshold() {
        return embeddingThreshold;
    }

    public void setEmbeddingThreshold(double embeddingThreshold) {
        this.embeddingThreshold = embeddingThreshold;
    }
}
