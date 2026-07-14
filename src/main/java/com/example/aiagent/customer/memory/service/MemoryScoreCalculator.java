package com.example.aiagent.customer.memory.service;

import com.example.aiagent.config.MemoryRecallProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 长期记忆召回综合排序（finalScore）计算器（阶段 I 核心）。
 *
 * <p>把 finalScore 计算从 {@code CustomerAgentEventMemoryService} 抽出来独立成类的目的：
 * <ol>
 *   <li><b>可单测</b>：纯函数（输入 hit Map + properties + now → 输出 double），
 *       不依赖 Spring/DB/向量服务，单测覆盖 4 种 source 的 trust 映射、recency 衰减曲线、
 *       权重和归一化、边界值（importance=0/1、Δt=0/极大）。</li>
 *   <li><b>职责单一</b>：{@code CustomerAgentEventMemoryService} 已经承担"写事件 + 召回事件"
 *       两大块（800+ 行），把排序公式塞进去会让它更难读。抽出来后，调参实验只看这一个类。</li>
 *   <li><b>对齐 RAG</b>：项目 RAG 的 rerank 也是独立 {@code RerankService} + provider 模式，
 *       记忆的 finalScore 用同样的"独立可换"结构。</li>
 * </ol>
 *
 * <h3>公式</h3>
 * <pre>
 *   finalScore = semanticScore * w1 + importance * w2 + recencyScore * w3 + sourceTrust * w4
 * </pre>
 * <ul>
 *   <li><b>semanticScore</b>：召回路径给的原始分。向量召回 = 1 - cosine_distance（0~1）；
 *       SQL 召回 = recency 占位分（0~0.5）。直接读 hit Map 的 {@code score} 字段。</li>
 *   <li><b>importance</b>：事件重要度（0~1，写入时定死）。读 hit Map 的 {@code importance} 字段。</li>
 *   <li><b>recencyScore</b>：时间新近度。recencyScore = exp(-Δt / halfLifeHours)，
 *       Δt = now - createdAt。读 hit Map 的 {@code createdAt} 字段。</li>
 *   <li><b>sourceTrust</b>：来源可信度。按 hit Map 的 {@code sourceType} 查 properties.sourceTrust 映射，
 *       未命中默认 0.5（保守中性分）。</li>
 * </ul>
 *
 * <h3>权重归一化</h3>
 * <p>四个权重（w1~w4）从 properties 读，<b>不强制总和=1</b>。如果用户在 yml 里配了
 * 0.6/0.3/0.2/0.1（总和 1.2），calculator 内部会做归一化（每个权重除以总和），
 * 保证 finalScore 落在 [0,1] 区间。这让调参更宽容——不用手算让权重凑齐 1.0。</p>
 *
 * <h3>协作</h3>
 * <ul>
 *   <li>被 {@code CustomerAgentEventMemoryService.mergeAndRank} 调用，对每条去重后的候选算 finalScore；</li>
 *   <li>读 {@link MemoryRecallProperties} 拿权重和半衰期。</li>
 * </ul>
 *
 * <h3>为什么不用 LLM-as-judge 做精排</h3>
 * <p>项目已有 {@code LlmJudgeRerankProvider}（RAG 在用），但记忆召回量小（候选 ≤15 条），
 * 第一版用纯加权公式够用且可解释（每条分数都能拆成 4 项讲清楚）。LLM-as-judge 留作
 * 阶段 I 之后的优化项（路线图明确"本阶段用 binary-relevance NDCG 即可"）。</p>
 */
@Component
public class MemoryScoreCalculator {

    /** hit Map 里各字段的 key 名（对齐 vectorRecall / addEventToMap 组装时用的 key）。 */
    private static final String KEY_SCORE = "score";
    private static final String KEY_IMPORTANCE = "importance";
    private static final String KEY_CREATED_AT = "createdAt";
    private static final String KEY_SOURCE_TYPE = "sourceType";

    /** 未在 properties.sourceTrust 映射里命中时的默认可信度（保守中性）。 */
    private static final double DEFAULT_SOURCE_TRUST = 0.5;

    /** createdAt 缺失时给的 recency 兜底分（按"不新不旧"处理，避免极端惩罚老数据）。 */
    private static final double DEFAULT_RECENCY_SCORE = 0.5;

    /**
     * 计算单条召回事件的 finalScore。
     *
     * <p>这个方法是纯函数：相同输入永远得到相同输出，不读时钟（now 由调用方传入），
     * 不查 DB（properties 已注入）。这是可单测的关键。</p>
     *
     * @param hit        召回事件 Map，必须含 score/importance/sourceType，建议含 createdAt
     * @param properties 权重和半衰期配置
     * @param now        当前时间（由调用方传，便于单测固定时间）
     * @return finalScore，归一化后落在 [0,1] 区间
     */
    public double computeFinalScore(Map<String, Object> hit, MemoryRecallProperties properties, LocalDateTime now) {
        // 第 1 步：读原始分。score 是召回路径给的（向量=相似度，SQL=recency 占位），直接用。
        // 为什么不做归一化：两路 score 已经都在 [0,1]（SQL 路 0~0.5），量纲一致。
        double semanticScore = toDouble(hit.get(KEY_SCORE), 0.0);

        // 第 2 步：读重要度。importance 是 BigDecimal，转 double。
        double importance = toDouble(hit.get(KEY_IMPORTANCE), 0.0);

        // 第 3 步：算 recency。recencyScore = exp(-Δt / halfLife)。
        // 为什么用指数衰减：线性对"半年前 vs 一年前"和"一周前 vs 一天前"给同样的差值，
        // 违反"近期重要"直觉；指数让近期差异显著、远期收敛。
        double recencyScore = computeRecencyScore(hit.get(KEY_CREATED_AT), properties.getRecencyHalfLifeHours(), now);

        // 第 4 步：查来源可信度。未命中给 0.5（保守中性，既不奖励也不惩罚未知来源）。
        String sourceType = String.valueOf(hit.get(KEY_SOURCE_TYPE));
        double sourceTrust = properties.getSourceTrust().getOrDefault(sourceType, DEFAULT_SOURCE_TRUST);

        // 第 5 步：读权重并归一化。归一化让 yml 配置更宽容（不用手算凑 1.0）。
        double w1 = properties.getSemanticWeight();
        double w2 = properties.getImportanceWeight();
        double w3 = properties.getRecencyWeight();
        double w4 = properties.getSourceTrustWeight();
        double weightSum = w1 + w2 + w3 + w4;
        // 防御：四个权重都配成 0 时除零，退化为等权（各 0.25）。
        if (weightSum <= 0) {
            w1 = w2 = w3 = w4 = 0.25;
            weightSum = 1.0;
        }

        // 第 6 步：加权求和。每项先归一化权重（除以 weightSum），再乘以该项分值。
        double finalScore = (semanticScore * w1 + importance * w2 + recencyScore * w3 + sourceTrust * w4) / weightSum;

        // 第 7 步：夹到 [0,1]。理论上各项都在 [0,1] 且权重归一化后 finalScore 也在 [0,1]，
        // 但浮点误差可能让结果略超（如 1.0000000002），夹一下保险。
        return Math.max(0.0, Math.min(1.0, finalScore));
    }

    /**
     * 计算 recency 分：recencyScore = exp(-Δt / halfLifeHours)。
     *
     * <p>Δt = now - createdAt，转成小时。如果 createdAt 缺失或异常，给默认分 0.5
     * （保守处理：不极端惩罚老数据，也不极端奖励"看似很新"的缺失数据）。</p>
     */
    private double computeRecencyScore(Object createdAtObj, int halfLifeHours, LocalDateTime now) {
        if (!(createdAtObj instanceof LocalDateTime createdAt) || now == null) {
            return DEFAULT_RECENCY_SCORE;
        }
        long hours = Math.max(0, Duration.between(createdAt, now).toHours());
        // halfLifeHours 至少为 1（properties 已校验 @Min(1)），不会除零。
        return Math.exp(-(double) hours / halfLifeHours);
    }

    /**
     * 把 hit Map 里取出的 Object 安全转 double。
     * 兼容 BigDecimal（importance）/ Number / String 三种情况。
     */
    private double toDouble(Object value, double defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof BigDecimal bd) {
            return bd.doubleValue();
        }
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
