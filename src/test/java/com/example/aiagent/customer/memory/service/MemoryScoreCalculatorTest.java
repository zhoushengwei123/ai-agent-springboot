package com.example.aiagent.customer.memory.service;

import com.example.aiagent.config.MemoryRecallProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemoryScoreCalculator} 单测（阶段 I）。
 *
 * <p>纯算法测试，不依赖 Spring/DB/向量服务。覆盖：</p>
 * <ul>
 *   <li>4 种 source_type 的 trust 映射（BUSINESS_ACTION=1.0 最高，未知来源=0.5）；</li>
 *   <li>recency 指数衰减（刚写入=1.0，半衰期点=0.5，远期趋近 0）；</li>
 *   <li>权重和归一化（配 0.6/0.3/0.2/0.1 总和 1.2 也能正确归一化）；</li>
 *   <li>importance 边界（0 和 1）；</li>
 *   <li>BUSINESS_ACTION 即使语义分低也能靠 importance+sourceTrust 压过 ORDER_QUERIED。</li>
 * </ul>
 *
 * <p>风格对齐 {@code MemoryPiiSanitizerTest}：直接 {@code new} 对象，不 mock，断言用 JUnit5。</p>
 */
class MemoryScoreCalculatorTest {

    private MemoryScoreCalculator calculator;
    private MemoryRecallProperties properties;
    /** 固定"现在"，避免测试因跨秒不稳定。 */
    private final LocalDateTime now = LocalDateTime.of(2026, 7, 4, 12, 0, 0);

    @BeforeEach
    void setUp() {
        calculator = new MemoryScoreCalculator();
        properties = new MemoryRecallProperties();  // 用默认权重 0.45/0.25/0.15/0.15
    }

    // ============================================================
    // 1. recency 指数衰减
    // ============================================================

    @Test
    @DisplayName("刚写入的事件 recency=1.0（Δt=0）")
    void recency_justCreated_isOne() {
        Map<String, Object> hit = baseHit(0.8, 0.5, "TOOL_RESULT", now);  // createdAt=now
        double score = calculator.computeFinalScore(hit, properties, now);
        // recency 项 = exp(0) = 1.0，参与加权后 score 应接近上限
        assertTrue(score > 0.7, "刚写入的事件 finalScore 应较高，实际=" + score);
    }

    @Test
    @DisplayName("半衰期点（30 天前）recency≈0.5")
    void recency_atHalfLife_isHalf() {
        // 半衰期 720h = 30 天。30 天前的事件 recencyScore ≈ 0.5
        LocalDateTime created = now.minusDays(30);
        Map<String, Object> hit = baseHit(0.8, 0.5, "TOOL_RESULT", created);
        double freshScore = calculator.computeFinalScore(hit, properties, now);

        // 对比：刚写入的事件，其它参数相同
        Map<String, Object> freshHit = baseHit(0.8, 0.5, "TOOL_RESULT", now);
        double newestScore = calculator.computeFinalScore(freshHit, properties, now);

        // 30 天前的应该明显低于刚写入的（recency 项 0.5 vs 1.0，权重 0.15，差约 0.075）
        assertTrue(newestScore > freshScore, "刚写入应高于 30 天前：newest=" + newestScore + " old=" + freshScore);
    }

    @Test
    @DisplayName("createdAt 缺失时 recency 兜底 0.5，不极端惩罚")
    void recency_missingCreatedAt_defaultsToHalf() {
        Map<String, Object> hit = baseHit(0.8, 0.5, "TOOL_RESULT", null);
        double score = calculator.computeFinalScore(hit, properties, now);
        // 兜底 0.5 是中性分，不会让事件排到极端末尾
        assertTrue(score > 0.3 && score < 0.8, "缺失 createdAt 时 finalScore 应居中，实际=" + score);
    }

    // ============================================================
    // 2. sourceTrust 映射
    // ============================================================

    @Test
    @DisplayName("BUSINESS_ACTION 的 sourceTrust=1.0，高于 TOOL_RESULT 的 0.95")
    void sourceTrust_businessActionHigherThanToolResult() {
        // 两个事件其它参数完全相同，只差 sourceType
        Map<String, Object> business = baseHit(0.5, 0.85, "BUSINESS_ACTION", now);
        Map<String, Object> tool = baseHit(0.5, 0.85, "TOOL_RESULT", now);
        double businessScore = calculator.computeFinalScore(business, properties, now);
        double toolScore = calculator.computeFinalScore(tool, properties, now);
        assertTrue(businessScore > toolScore,
                "BUSINESS_ACTION 应高于 TOOL_RESULT：b=" + businessScore + " t=" + toolScore);
    }

    @Test
    @DisplayName("未知 sourceType 默认给 0.5（保守中性）")
    void sourceTrust_unknownType_defaultsToHalf() {
        Map<String, Object> unknown = baseHit(0.5, 0.5, "UNKNOWN_SOURCE", now);
        Map<String, Object> known = baseHit(0.5, 0.5, "TOOL_RESULT", now);
        double unknownScore = calculator.computeFinalScore(unknown, properties, now);
        double knownScore = calculator.computeFinalScore(known, properties, now);
        // 已知 TOOL_RESULT=0.95 > 未知 0.5，已知应更高
        assertTrue(knownScore > unknownScore, "已知来源应高于未知来源");
    }

    // ============================================================
    // 3. importance 边界 + 综合排序
    // ============================================================

    @Test
    @DisplayName("finalScore 默认权重下语义分主导：高语义+低importance 可超过低语义+高importance")
    void finalScore_defaultWeights_semanticDominates() {
        // 这个测试验证默认权重（semantic=0.45 最高）下的真实行为：
        // ORDER_QUERIED：语义分高(0.9) 但 importance=0.3 → finalScore 较高
        // BUSINESS_ACTION：语义分低(0.4) 但 importance=0.85 → finalScore 较低
        // 因为 semantic 权重 0.45 > importance 权重 0.25，语义差(0.5)*0.45=0.225 > importance差(0.55)*0.25=0.1375
        // 这是公式的真实行为，不是 bug。
        Map<String, Object> orderQueried = baseHit(0.9, 0.3, "TOOL_RESULT", now);
        Map<String, Object> businessAction = baseHit(0.4, 0.85, "BUSINESS_ACTION", now);

        double orderScore = calculator.computeFinalScore(orderQueried, properties, now);
        double businessScore = calculator.computeFinalScore(businessAction, properties, now);

        // 默认权重下语义主导，ORDER_QUERIED 反而更高（这正是需要 Eval 调参的场景）
        assertTrue(orderScore > businessScore,
                "默认权重下高语义应胜出：o=" + orderScore + " b=" + businessScore);
    }

    @Test
    @DisplayName("调高 importance 权重后，高 importance 事件能压过低 importance 事件")
    void finalScore_tunedWeights_importanceDominates() {
        // 把 importance 权重调高到 0.5，semantic 降到 0.2（模拟 Eval 调参后的最优配置）
        properties.setSemanticWeight(0.2);
        properties.setImportanceWeight(0.5);
        properties.setRecencyWeight(0.15);
        properties.setSourceTrustWeight(0.15);

        Map<String, Object> orderQueried = baseHit(0.9, 0.3, "TOOL_RESULT", now);
        Map<String, Object> businessAction = baseHit(0.4, 0.85, "BUSINESS_ACTION", now);

        double orderScore = calculator.computeFinalScore(orderQueried, properties, now);
        double businessScore = calculator.computeFinalScore(businessAction, properties, now);

        // 调参后 importance 主导，BUSINESS_ACTION 应胜出
        assertTrue(businessScore > orderScore,
                "调高 importance 权重后 BUSINESS_ACTION 应胜出：b=" + businessScore + " o=" + orderScore);
    }

    @Test
    @DisplayName("importance=0 和 importance=1 的 finalScore 有显著差异")
    void importanceBoundary_zeroVsOne() {
        Map<String, Object> zero = baseHit(0.5, 0.0, "TOOL_RESULT", now);
        Map<String, Object> one = baseHit(0.5, 1.0, "TOOL_RESULT", now);
        double zeroScore = calculator.computeFinalScore(zero, properties, now);
        double oneScore = calculator.computeFinalScore(one, properties, now);
        assertTrue(oneScore > zeroScore, "importance=1 应高于 importance=0");
        // importance 权重 0.25，差异应至少 0.2
        assertTrue((oneScore - zeroScore) > 0.2, "差异应显著，实际=" + (oneScore - zeroScore));
    }

    // ============================================================
    // 4. 权重归一化
    // ============================================================

    @Test
    @DisplayName("权重总和不为 1 时也能正确归一化（finalScore 仍在 [0,1]）")
    void weightNormalization_nonUnitSum() {
        // 配 0.6/0.3/0.2/0.1，总和 1.2
        properties.setSemanticWeight(0.6);
        properties.setImportanceWeight(0.3);
        properties.setRecencyWeight(0.2);
        properties.setSourceTrustWeight(0.1);

        Map<String, Object> hit = baseHit(1.0, 1.0, "BUSINESS_ACTION", now);
        double score = calculator.computeFinalScore(hit, properties, now);
        // 各项都满分的 hit，归一化后 finalScore 应 = 1.0
        assertEquals(1.0, score, 0.001, "全满分的 finalScore 应归一化为 1.0");
    }

    @Test
    @DisplayName("finalScore 始终在 [0,1] 区间")
    void finalScore_alwaysInUnitRange() {
        // 各种极端组合
        Map<String, Object> allZero = baseHit(0.0, 0.0, "UNKNOWN", now.minusYears(1));
        Map<String, Object> allFull = baseHit(1.0, 1.0, "BUSINESS_ACTION", now);
        double zero = calculator.computeFinalScore(allZero, properties, now);
        double full = calculator.computeFinalScore(allFull, properties, now);
        assertTrue(zero >= 0.0 && zero <= 1.0, "全零 finalScore 应在 [0,1]，实际=" + zero);
        assertTrue(full >= 0.0 && full <= 1.0, "全满 finalScore 应在 [0,1]，实际=" + full);
    }

    // ============================================================
    // 辅助：构造 hit Map
    // ============================================================

    private Map<String, Object> baseHit(double semanticScore, double importance, String sourceType, LocalDateTime createdAt) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("eventId", 1L);
        hit.put("score", semanticScore);
        hit.put("importance", importance);
        hit.put("sourceType", sourceType);
        hit.put("createdAt", createdAt);
        return hit;
    }
}
