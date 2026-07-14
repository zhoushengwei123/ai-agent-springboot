package com.example.aiagent.service.evaluation;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * RAG 评测指标计算器（第五阶段步骤 7 核心，纯算法类）。
 *
 * <h3>这个类做什么</h3>
 * 给定"检索结果"和"标准答案"，计算 4 个 IR（信息检索）经典指标：
 * <ul>
 *   <li>{@link #recallAtK} —— 召回率</li>
 *   <li>{@link #precisionAtK} —— 准确率</li>
 *   <li>{@link #reciprocalRank} / {@link #mrr} —— MRR 平均倒数排名（RAG 最重要）</li>
 *   <li>{@link #ndcgAtK} —— NDCG 归一化折损累计增益（进阶）</li>
 * </ul>
 *
 * <h3>为什么是纯算法类（无 Spring 依赖）</h3>
 * <ul>
 *   <li>所有方法都是静态的，输入输出都是纯数据，不依赖任何 Bean/DB/网络</li>
 *   <li>方便单元测试（每个指标都能用手算数据验证）</li>
 *   <li>方便在评测 Service 和评测文档之间复用（文档里的手算示例都来自这里）</li>
 * </ul>
 *
 * <h3>核心概念：retrieved vs relevant</h3>
 * <pre>
 *   retrieved   —— 系统实际检索/精排返回的 chunkId 有序列表（已排序，越靠前越好）
 *   relevant    —— 标准答案：这个问题应该命中的 chunkId 集合（ground truth）
 *
 *   评测的本质：retrieved 里有没有 relevant，排在第几位，有多少个。
 * </pre>
 */
public final class EvaluationMetricsCalculator {

    private EvaluationMetricsCalculator() {
        // 工具类，禁止实例化
    }

    // ============================================================
    // 指标 1：Recall@K（召回率）—— 关心"该找到的有没有找到"
    // ============================================================

    /**
     * 召回率 Recall@K。
     *
     * <h3>公式</h3>
     * <pre>
     *   Recall@K = |retrieved[0..K) ∩ relevant| / |relevant|
     *            = 前 K 个结果里命中的正确 chunk 数 / 全部应命中的正确 chunk 数
     * </pre>
     *
     * <h3>手算示例</h3>
     * <pre>
     *   relevant = {chunk5}（年假那段，共 1 个应命中）
     *   retrieved = [chunk5, chunk8, chunk2]（top3）
     *   K = 3
     *   Recall@3 = |{chunk5} ∩ {chunk5}| / |{chunk5}|
     *            = 1 / 1 = 1.0（100%）
     *
     *   如果 retrieved = [chunk8, chunk2, chunk9]（没召回 chunk5）
     *   Recall@3 = 0 / 1 = 0.0（漏了，召回率为 0）
     * </pre>
     *
     * <h3>含义</h3>
     * 召回率衡量"系统性"——这个系统能不能把该找的都找回来。
     * RAG 里召回率低意味着"模型根本没看到正确资料"，回答必然错。
     *
     * @param retrieved 实际检索到的 chunkId 列表（有序，越靠前越优先）
     * @param relevant  标准答案 chunkId 集合
     * @param k         截断位置（只看前 k 个）
     * @return [0.0, 1.0]，1.0 表示全部召回
     */
    public static double recallAtK(List<Long> retrieved, Set<Long> relevant, int k) {
        if (relevant == null || relevant.isEmpty()) {
            // 没有标准答案时无法计算召回率，返回 1.0（避免拉低整体均分，也符合"无约束即满分"）
            // 注意：这种情况通常说明评测集设计有问题，业务层应该告警。
            return 1.0;
        }
        int hits = countHits(retrieved, relevant, k);
        return (double) hits / relevant.size();
    }

    // ============================================================
    // 指标 2：Precision@K（准确率）—— 关心"找回来的有没有掺水"
    // ============================================================

    /**
     * 准确率 Precision@K。
     *
     * <h3>公式</h3>
     * <pre>
     *   Precision@K = |retrieved[0..K) ∩ relevant| / K
     *               = 前 K 个结果里命中的正确 chunk 数 / K
     * </pre>
     *
     * <h3>手算示例</h3>
     * <pre>
     *   relevant = {chunk5}
     *   retrieved = [chunk5, chunk8, chunk2]
     *   K = 3
     *   Precision@3 = 1 / 3 = 0.333（3 个里只有 1 个是对的）
     * </pre>
     *
     * <h3>含义</h3>
     * 准确率衡量"纯净性"——返回的结果里有多少是真有用的。
     * RAG 里准确率低意味着"塞给模型一堆无关资料"，可能干扰回答。
     *
     * <h3>和 Recall 的区别</h3>
     * <pre>
     *   Recall:    命中数 / 应命中总数   （分母是 relevant 的大小）
     *   Precision: 命中数 / 返回总数     （分母是 K）
     *   一个关心"漏没漏"，一个关心"掺没掺水"
     * </pre>
     */
    public static double precisionAtK(List<Long> retrieved, Set<Long> relevant, int k) {
        if (k <= 0) {
            return 0.0;
        }
        Set<Long> rel = relevant == null ? new HashSet<>() : relevant;
        int hits = countHits(retrieved, rel, k);
        // 分母是 min(k, 实际返回数)，因为可能返回不足 k 个
        int denominator = Math.min(k, retrieved == null ? 0 : retrieved.size());
        return denominator == 0 ? 0.0 : (double) hits / denominator;
    }

    // ============================================================
    // 指标 3：MRR（Mean Reciprocal Rank）—— RAG 最重要的指标 ★
    // ============================================================

    /**
     * 单个问题的倒数排名 RR（Reciprocal Rank）。
     *
     * <h3>公式</h3>
     * <pre>
     *   RR = 1 / rank_of_first_hit
     *      = 1 / (第一个正确答案在 retrieved 里的排名)
     * </pre>
     *
     * <h3>手算示例</h3>
     * <pre>
     *   relevant = {chunk5}
     *   情况 A：retrieved = [chunk5, ...]   → 第一个命中排第 1 → RR = 1/1 = 1.0
     *   情况 B：retrieved = [chunk8, chunk5, ...] → 排第 2 → RR = 1/2 = 0.5
     *   情况 C：retrieved = [chunk8, chunk2, chunk5] → 排第 3 → RR = 1/3 ≈ 0.333
     *   情况 D：retrieved = [chunk8, chunk2, chunk9] → 完全没命中 → RR = 0.0
     * </pre>
     *
     * <h3>为什么 RAG 用 MRR 而不是 Recall</h3>
     * RAG 只把 top3 注入 Prompt，正确答案哪怕在 top20 也等于没用。
     * MRR 直接反映"用户实际能拿到的质量"——排得越靠前，RR 越接近 1。
     * 这也是为什么步骤 6 的 Rerank 这么重要：把正确答案从第 3 提到第 1，
     * RR 从 0.333 → 1.0，MRR 大幅提升。
     *
     * @param k 截断位置（只在前 k 个里找第一个命中）
     * @return [0.0, 1.0]，0.0 表示前 k 个里没有任何命中
     */
    public static double reciprocalRank(List<Long> retrieved, Set<Long> relevant, int k) {
        if (retrieved == null || retrieved.isEmpty() || relevant == null || relevant.isEmpty()) {
            return 0.0;
        }
        Set<Long> rel = new HashSet<>(relevant);
        int limit = Math.min(k, retrieved.size());
        for (int i = 0; i < limit; i++) {
            if (rel.contains(retrieved.get(i))) {
                // i 从 0 开始，rank 从 1 开始，所以 +1
                return 1.0 / (i + 1);
            }
        }
        return 0.0; // 前 k 个里没有命中
    }

    /**
     * 平均倒数排名 MRR（Mean Reciprocal Rank）。
     *
     * <p>对一批问题的 RR 取平均，反映"整个评测集上正确答案平均排在第几位"。
     *
     * <pre>
     *   MRR = (Σ RR_i) / N，其中 N 是问题总数
     * </pre>
     */
    public static double mrr(List<Double> reciprocalRanks) {
        if (reciprocalRanks == null || reciprocalRanks.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (double rr : reciprocalRanks) {
            sum += rr;
        }
        return sum / reciprocalRanks.size();
    }

    // ============================================================
    // 指标 4：NDCG@K（归一化折损累计增益）—— 进阶，考虑相关性程度和排名位置
    // ============================================================

    /**
     * NDCG@K（二值相关性版本，即"相关=1，不相关=0"）。
     *
     * <h3>公式</h3>
     * <pre>
     *   DCG@K  = Σ_{i=1}^{K} rel_i / log2(i + 1)      （rel_i 是第 i 位的增益，二值时是 0 或 1）
     *   IDCG@K = 理想排序下的 DCG（所有相关项都排在最前面）
     *   NDCG@K = DCG@K / IDCG@K                        （归一化到 [0, 1]）
     * </pre>
     *
     * <h3>为什么要除以 log2(i+1)</h3>
     * 这是"排名折损"——排得越靠后，贡献越小。
     * 第 1 位：1/log2(2) = 1/1 = 1.0（满分）
     * 第 2 位：1/log2(3) ≈ 0.63
     * 第 3 位：1/log2(4) = 0.5
     * 第 10 位：1/log2(11) ≈ 0.29
     * 这和 MRR 的"1/rank"思想一致：靠前更重要，但 NDCG 的衰减更平缓。
     *
     * <h3>手算示例</h3>
     * <pre>
     *   relevant = {chunk5}，二值相关性
     *   retrieved = [chunk5, chunk8, chunk2]，K = 3
     *   rel 序列 = [1, 0, 0]（第1位相关，2/3位不相关）
     *
     *   DCG@3  = 1/log2(2) + 0/log2(3) + 0/log2(4)
     *          = 1.0 + 0 + 0 = 1.0
     *   IDCG@3 = 理想排序 [1, 0, 0]（仅有的 1 个相关项排第 1）
     *          = 1.0
     *   NDCG@3 = 1.0 / 1.0 = 1.0（完美排序）
     *
     *   如果 retrieved = [chunk8, chunk5, chunk2]（相关项排第 2）：
     *   rel 序列 = [0, 1, 0]
     *   DCG@3  = 0 + 1/log2(3) + 0 ≈ 0.63
     *   IDCG@3 = 1.0
     *   NDCG@3 = 0.63 / 1.0 ≈ 0.63
     * </pre>
     *
     * <h3>和 MRR 的区别</h3>
     * MRR 只看"第一个命中排第几"；NDCG 还考虑了"其他命中项的位置"和"多个相关项的分布"。
     * 当一个问题有多个相关 chunk 时（relevant 有多个），NDCG 比 MRR 更能反映整体排序质量。
     *
     * @param retrieved 实际检索结果
     * @param relevant  标准答案（二值相关性：在 relevant 里就是 1，否则 0）
     * @param k         截断位置
     * @return [0.0, 1.0]，1.0 表示完美排序
     */
    public static double ndcgAtK(List<Long> retrieved, Set<Long> relevant, int k) {
        if (retrieved == null || retrieved.isEmpty() || relevant == null || relevant.isEmpty() || k <= 0) {
            return 0.0;
        }
        Set<Long> rel = new HashSet<>(relevant);

        // 计算 DCG@K（实际排序的折扣累计增益）
        double dcg = 0.0;
        int limit = Math.min(k, retrieved.size());
        for (int i = 0; i < limit; i++) {
            double gain = rel.contains(retrieved.get(i)) ? 1.0 : 0.0;
            // i 从 0 开始，位置 = i+1，折扣 = 1/log2(i+2)
            dcg += gain / log2(i + 2);
        }

        // 计算 IDCG@K（理想排序的折扣累计增益）
        // 理想排序：所有相关项都排在最前面。
        // 理论上能排进前 K 位的相关项数量 = min(K, relevant总数)
        int idealHits = Math.min(k, rel.size());
        double idcg = 0.0;
        for (int i = 0; i < idealHits; i++) {
            // 理想情况下，前 idealHits 位都是 gain=1
            idcg += 1.0 / log2(i + 2);
        }

        return idcg == 0.0 ? 0.0 : dcg / idcg;
    }

    // ============================================================
    // 工具方法
    // ============================================================

    /**
     * 统计前 K 个结果里命中了多少个相关项。
     */
    private static int countHits(List<Long> retrieved, Set<Long> relevant, int k) {
        if (retrieved == null || retrieved.isEmpty() || relevant == null || relevant.isEmpty()) {
            return 0;
        }
        Set<Long> rel = new HashSet<>(relevant);
        int limit = Math.min(k, retrieved.size());
        int hits = 0;
        for (int i = 0; i < limit; i++) {
            if (rel.contains(retrieved.get(i))) {
                hits++;
            }
        }
        return hits;
    }

    /**
     * log2（JDK 没有原生 log2，用换底公式 log2(x) = ln(x)/ln(2)）。
     */
    private static double log2(double x) {
        return Math.log(x) / Math.log(2);
    }
}
