package com.example.aiagent.service.evaluation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EvaluationMetricsCalculator} 单测（阶段 I 顺带补的 RAG 遗留测试）。
 *
 * <p>这个指标类本来是第五阶段 RAG 写的，但一直没单测（项目里没有任何 EvaluationServiceTest）。
 * 阶段 I 复用它做记忆 Eval，顺手补上测试，既是 J 阶段（自动化回归）的预演，
 * 也保证复用的算法正确性。</p>
 *
 * <p>覆盖：完美召回、零召回、部分召回、K 截断、relevant 为空、MRR 批量平均、NDCG 二元相关性。</p>
 */
class EvaluationMetricsCalculatorTest {

    @Test
    @DisplayName("Recall@K：完美召回 = 1.0")
    void recallAtK_perfect() {
        List<Long> retrieved = List.of(1L, 2L, 3L);
        Set<Long> relevant = Set.of(1L, 2L);
        assertEquals(1.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("Recall@K：零召回 = 0.0")
    void recallAtK_zeroHits() {
        List<Long> retrieved = List.of(4L, 5L, 6L);
        Set<Long> relevant = Set.of(1L, 2L, 3L);
        assertEquals(0.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("Recall@K：部分召回（命中 1/3）")
    void recallAtK_partial() {
        List<Long> retrieved = List.of(1L, 5L, 6L);
        Set<Long> relevant = Set.of(1L, 2L, 3L);
        assertEquals(1.0 / 3.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("Recall@K：K 截断（relevant 在 K 之外不算命中）")
    void recallAtK_truncatedByK() {
        // relevant=4 在第 4 位，K=3 时不算命中
        List<Long> retrieved = List.of(1L, 2L, 3L, 4L);
        Set<Long> relevant = Set.of(4L);
        assertEquals(0.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 3), 0.0001);
        // K=4 时算命中
        assertEquals(1.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 4), 0.0001);
    }

    @Test
    @DisplayName("Recall@K：relevant 为空返回 1.0（无约束即满分）")
    void recallAtK_emptyRelevant() {
        List<Long> retrieved = List.of(1L, 2L);
        Set<Long> relevant = Set.of();
        assertEquals(1.0, EvaluationMetricsCalculator.recallAtK(retrieved, relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("Precision@K：完美 = 1.0，全错 = 0.0")
    void precisionAtK_extremes() {
        // 前 3 个全命中
        assertEquals(1.0, EvaluationMetricsCalculator.precisionAtK(List.of(1L, 2L, 3L), Set.of(1L, 2L, 3L), 3), 0.0001);
        // 前 3 个全没命中
        assertEquals(0.0, EvaluationMetricsCalculator.precisionAtK(List.of(4L, 5L, 6L), Set.of(1L, 2L), 3), 0.0001);
        // 部分命中（2/3）
        assertEquals(2.0 / 3.0, EvaluationMetricsCalculator.precisionAtK(List.of(1L, 2L, 6L), Set.of(1L, 2L), 3), 0.0001);
    }

    @Test
    @DisplayName("reciprocalRank：第一个命中位置在第 N 位 = 1/N")
    void reciprocalRank_positions() {
        Set<Long> relevant = Set.of(5L);
        // 命中在第一位
        assertEquals(1.0, EvaluationMetricsCalculator.reciprocalRank(List.of(5L, 2L, 3L), relevant, 3), 0.0001);
        // 命中在第二位
        assertEquals(0.5, EvaluationMetricsCalculator.reciprocalRank(List.of(1L, 5L, 3L), relevant, 3), 0.0001);
        // 命中在第三位
        assertEquals(1.0 / 3.0, EvaluationMetricsCalculator.reciprocalRank(List.of(1L, 2L, 5L), relevant, 3), 0.0001);
        // 没命中
        assertEquals(0.0, EvaluationMetricsCalculator.reciprocalRank(List.of(1L, 2L, 3L), relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("mrr：多个 RR 的平均")
    void mrr_average() {
        // RR: 1.0, 0.5, 0.0 → 平均 0.5
        double mrr = EvaluationMetricsCalculator.mrr(List.of(1.0, 0.5, 0.0));
        assertEquals(0.5, mrr, 0.0001);
    }

    @Test
    @DisplayName("ndcgAtK：完美排序 = 1.0")
    void ndcgAtK_perfectOrder() {
        // relevant 全部排在最前面，DCG = IDCG → NDCG = 1.0
        List<Long> retrieved = List.of(1L, 2L, 3L);
        Set<Long> relevant = Set.of(1L, 2L, 3L);
        assertEquals(1.0, EvaluationMetricsCalculator.ndcgAtK(retrieved, relevant, 3), 0.0001);
    }

    @Test
    @DisplayName("ndcgAtK：相关项排在后面，NDCG < 1.0")
    void ndcgAtK_suboptimalOrder() {
        // relevant=1 排在最后，NDCG 应小于 1
        List<Long> retrieved = List.of(4L, 5L, 1L);
        Set<Long> relevant = Set.of(1L);
        double ndcg = EvaluationMetricsCalculator.ndcgAtK(retrieved, relevant, 3);
        assertTrue(ndcg > 0 && ndcg < 1.0, "次优排序 NDCG 应在 (0,1)，实际=" + ndcg);
    }

    @Test
    @DisplayName("ndcgAtK：零召回 = 0.0")
    void ndcgAtK_zeroHits() {
        List<Long> retrieved = List.of(4L, 5L, 6L);
        Set<Long> relevant = Set.of(1L);
        assertEquals(0.0, EvaluationMetricsCalculator.ndcgAtK(retrieved, relevant, 3), 0.0001);
    }
}
