package com.example.aiagent.service.rerank;

import com.example.aiagent.config.RerankProperties;
import com.example.aiagent.dto.RerankCandidate;
import com.example.aiagent.dto.RagTrace;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Rerank 精排门面服务（第五阶段步骤 6 核心）。
 *
 * <h3>门面（Facade）模式在这里的作用</h3>
 * 调用方（{@code HybridSearchService}）只想"给我重排好的 topK"，不关心：
 * <ul>
 *   <li>当前用哪个 Provider（配置决定）</li>
 *   <li>Provider 挂了怎么降级</li>
 *   <li>分数怎么排序、怎么过滤、怎么截 topK</li>
 *   <li>trace 明细怎么收集</li>
 * </ul>
 * 这些"编排逻辑"全部收敛在 RerankService 里，Provider 只管"打分"。
 * 这样新增一种 Rerank 方式（如 Jina/Cohere）时，只加 Provider，门面不动。
 *
 * <h3>对外只暴露一个方法 {@link #rerank}</h3>
 * 输入：用户问题 + 召回候选 + 最终 topK。
 * 输出：精排后的候选列表（已排序、已过滤、已截 topK）+ trace 明细。
 *
 * <h3>完整精排流程（5 步）</h3>
 * <pre>
 *   1. 判断是否启用 Rerank（provider=none 直接旁路，返回原顺序）
 *   2. 选 Provider：按配置选 tei / llm-judge
 *   3. 打分：调用 Provider.rerank() 给每个候选填 rerankScore
 *      └─ 降级：主 Provider 异常 → 自动切到 LlmJudgeRerankProvider
 *   4. 排序：按 rerankScore 降序（关 Rerank 时按 originalScore 降序）
 *   5. 过滤 + 截 topK：
 *      ├─ 分数 < min-score 的丢弃
 *      └─ 取前 topK 个，回填 rankAfter
 * </pre>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RerankService {

    private final RerankProperties rerankProperties;
    private final TeiRerankProvider teiRerankProvider;
    private final LlmJudgeRerankProvider llmJudgeRerankProvider;

    /**
     * 执行精排（用配置文件的 Rerank 开关）。
     *
     * @param query      用户问题
     * @param candidates 召回阶段的候选（需已填好 originalScore 和 rankBefore）
     * @param topK       最终返回几个
     * @return 精排结果 + trace
     */
    public RerankResult rerank(String query, List<RerankCandidate> candidates, int topK) {
        return rerank(query, candidates, topK, null);
    }

    /**
     * 执行精排（支持临时覆盖 Rerank 开关）。
     *
     * <h3>为什么要 override 参数</h3>
     * 评测场景（步骤 7）需要对比"开 Rerank vs 关 Rerank"的效果，
     * 但不能改全局配置（会影响线上请求）。
     * override=null 走配置，override=true/false 强制开/关，
     * 只影响本次调用，线程安全。
     *
     * @param rerankOverride null=用配置；true=强制开；false=强制关
     */
    public RerankResult rerank(String query, List<RerankCandidate> candidates, int topK,
                               Boolean rerankOverride) {
        long start = System.currentTimeMillis();
        List<RagTrace.RerankScore> scoreDetails = new ArrayList<>();
        String usedProvider = "none";
        // override 优先：评测对比时用
        boolean rerankEnabled = rerankOverride != null ? rerankOverride : rerankProperties.isEnabled();

        // ============================================================
        // 步骤 1：未启用 Rerank → 直接按 originalScore 排序返回
        // ============================================================
        // 这是"向后兼容"的关键：开发期可以设 provider=none 关掉精排，
        // 行为完全退回步骤 5，方便对比"开/关 Rerank"的效果差异。
        if (!rerankEnabled || candidates.isEmpty()) {
            List<RerankCandidate> kept = sortByOriginalScore(candidates, topK);
            buildTraceDetails(kept, "none", scoreDetails);
            long cost = System.currentTimeMillis() - start;
            return new RerankResult(kept, scoreDetails, "none", false, cost);
        }

        // ============================================================
        // 步骤 2 + 3：选 Provider 打分（含降级）
        // ============================================================
        RerankProvider provider = selectProvider();
        usedProvider = provider.name();

        try {
            provider.rerank(query, candidates);
        } catch (Exception e) {
            // ============================================================
            // 降级：主 Provider 异常 → 切到 LLM-as-judge
            // ============================================================
            // 企业容灾标准动作：主力 Cross-Encoder 服务挂了，自动降级到 LLM 当裁判，
            // 保证 RAG 不中断。降级会在 trace 里记录 usedProvider=llm-judge，
            // 运维能看到"这次本来要用 tei 但降级了"。
            log.warn("Rerank 主 Provider [{}] 失败，降级到 LLM-as-judge：{}", usedProvider, e.getMessage());
            usedProvider = "llm-judge(fallback)";
            try {
                llmJudgeRerankProvider.rerank(query, candidates);
            } catch (Exception fallbackEx) {
                // 双保险：连降级方案都失败，用原始分数兜底
                log.error("Rerank 降级也失败，全部使用原始分数：{}", fallbackEx.getMessage());
                for (RerankCandidate c : candidates) {
                    c.setRerankScore(c.getOriginalScore());
                }
                usedProvider = "none(fallback-failed)";
            }
        }

        // ============================================================
        // 步骤 4 + 5：按 rerankScore 排序 → 阈值过滤 → topK 截取 → 回填 rankAfter
        // ============================================================
        List<RerankCandidate> ranked = rankAndFilterAndTopK(candidates, topK);

        // ============================================================
        // 结果保护：精排后如果一个都不剩，回退到 RRF 原始排序结果
        // ============================================================
        // 线上检索不能因为“精排模型分数偏保守”直接把结果清空，否则：
        //   1. 召回明明已经找到了相关 chunk，却向上层返回 found=false
        //   2. Workflow / Agent 会误以为知识库里没有资料
        //
        // 这里的回退不是“伪造知识”，而是保留同一批真实候选，只是不再用过严的 min-score
        // 把它们全部过滤掉。企业里这是典型的 retrieval fail-open 策略。
        if (ranked.isEmpty() && !candidates.isEmpty()) {
            log.warn("Rerank 结果为空，回退到原始召回排序：provider={}, query='{}', 候选={}",
                    usedProvider, query, candidates.size());
            usedProvider = usedProvider + "(empty-fallback)";
            ranked = sortByOriginalScore(candidates, topK);
        }

        buildTraceDetails(ranked, usedProvider, scoreDetails);

        long cost = System.currentTimeMillis() - start;
        log.debug("Rerank 完成：provider={}, query='{}', 候选={}, 返回={}, cost={}ms",
                usedProvider, query, candidates.size(), ranked.size(), cost);

        return new RerankResult(ranked, scoreDetails, usedProvider, true, cost);
    }

    /**
     * 按配置选择 Provider。
     * 当前支持 tei / llm-judge，未识别的默认走 llm-judge（最安全的兜底）。
     */
    private RerankProvider selectProvider() {
        if (rerankProperties.isProvider("tei")) {
            return teiRerankProvider;
        }
        // llm-judge 或未识别的都走这里（兜底思想：宁可慢，不能错）
        return llmJudgeRerankProvider;
    }

    /**
     * 未启用 Rerank 时的排序逻辑（按 originalScore 降序 + topK）。
     */
    private List<RerankCandidate> sortByOriginalScore(List<RerankCandidate> candidates, int topK) {
        List<RerankCandidate> copy = new ArrayList<>(candidates);
        copy.sort(Comparator.comparingDouble(RerankCandidate::getOriginalScore).reversed());
        List<RerankCandidate> top = copy.subList(0, Math.min(topK, copy.size()));
        // 回填 rankAfter 和 finalScore
        for (int i = 0; i < top.size(); i++) {
            top.get(i).setRankAfter(i + 1);
            top.get(i).setFinalScore(top.get(i).getOriginalScore());
        }
        return new ArrayList<>(top);
    }

    /**
     * 排序 + 阈值过滤 + topK 截取 + 回填 rankAfter。
     */
    private List<RerankCandidate> rankAndFilterAndTopK(List<RerankCandidate> candidates, int topK) {
        double minScore = rerankProperties.getMinScore();

        // 按 rerankScore 降序排序
        List<RerankCandidate> sorted = candidates.stream()
                .sorted(Comparator.comparingDouble(RerankCandidate::getRerankScore).reversed())
                .collect(Collectors.toList());

        // 回填 rankAfter（所有候选都填，trace 能看到完整名次变化）
        for (int i = 0; i < sorted.size(); i++) {
            sorted.get(i).setRankAfter(i + 1);
            sorted.get(i).setFinalScore(sorted.get(i).getRerankScore());
        }

        // 阈值过滤：rerankScore < minScore 的丢弃
        // 过滤放在回填 rankAfter 之后，这样 trace 里能看到"第 X 名因为分数低被过滤"
        List<RerankCandidate> passed = new ArrayList<>();
        for (RerankCandidate c : sorted) {
            if (c.getRerankScore() >= minScore) {
                passed.add(c);
            }
        }

        // 取 topK
        return passed.subList(0, Math.min(topK, passed.size())).stream()
                .collect(Collectors.toList());
    }

    /**
     * 构造 trace 明细（每条候选一份 RerankScore）。
     * 注意：这里给"所有参与排序的候选"都生成 trace，而不只是 topK，
     * 前端能据此画"完整名次变化图"（哪些被精排提上来了、哪些被压下去了）。
     */
    private void buildTraceDetails(List<RerankCandidate> allRanked, String provider,
                                   List<RagTrace.RerankScore> scoreDetails) {
        // 为了 trace 完整，这里接收的 allRanked 可能只是 topK，
        // 完整的候选名次变化由调用方在排序前已填好 rankAfter，
        // 这里只对最终返回的列表生成 trace（避免 trace 过大）。
        for (RerankCandidate c : allRanked) {
            scoreDetails.add(new RagTrace.RerankScore(
                    c.getChunkId(),
                    c.getSource(),
                    c.getOriginalScore(),
                    c.getRerankScore(),
                    c.getRankBefore(),
                    c.getRankAfter(),
                    c.getRankChange(),
                    c.getFinalScore(),
                    truncate(c.getContent(), 80)
            ));
        }
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    /**
     * 精排结果复合对象。
     */
    public static class RerankResult {
        /** 精排后最终保留的候选（已排序、已过滤、已截 topK）。 */
        private final List<RerankCandidate> kept;
        /** 每条候选的 trace 明细。 */
        private final List<RagTrace.RerankScore> scoreDetails;
        /** 实际使用的 Provider（含降级标记，如 "llm-judge(fallback)"）。 */
        private final String usedProvider;
        /** 是否启用了 Rerank。 */
        private final boolean rerankEnabled;
        /** 精排总耗时。 */
        private final long costMs;

        public RerankResult(List<RerankCandidate> kept, List<RagTrace.RerankScore> scoreDetails,
                            String usedProvider, boolean rerankEnabled, long costMs) {
            this.kept = kept;
            this.scoreDetails = scoreDetails;
            this.usedProvider = usedProvider;
            this.rerankEnabled = rerankEnabled;
            this.costMs = costMs;
        }

        public List<RerankCandidate> getKept() { return kept; }
        public List<RagTrace.RerankScore> getScoreDetails() { return scoreDetails; }
        public String getUsedProvider() { return usedProvider; }
        public boolean isRerankEnabled() { return rerankEnabled; }
        public long getCostMs() { return costMs; }
    }
}
