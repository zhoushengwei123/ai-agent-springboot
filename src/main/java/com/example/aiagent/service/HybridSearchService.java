package com.example.aiagent.service;

import com.example.aiagent.config.RagProperties;
import com.example.aiagent.dto.RagTrace;
import com.example.aiagent.dto.SearchResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合检索服务：向量检索 + 关键词检索 + RRF 融合。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HybridSearchService {

    /** 向量检索服务，负责语义召回。 */
    private final VectorSearchService vectorSearchService;

    /** 关键词检索服务，负责 BM25/全文检索召回。 */
    private final KeywordSearchService keywordSearchService;

    /** RAG 配置对象，负责读取 rrf-k。 */
    private final RagProperties ragProperties;

    /**
     * Rerank 精排服务（步骤 6 新增）。
     *
     * <p>放在这里而不是 RagChatService 的原因：
     * Rerank 是"检索阶段"的一部分（精排属于检索增强），不是"生成阶段"。
     * 把它收敛在 HybridSearchService 里，RagChatService 完全不感知 Rerank 的存在，
     * 保持"检索层"和"生成层"的边界清晰。
     */
    private final com.example.aiagent.service.rerank.RerankService rerankService;

    /** Rerank 配置（步骤 6 新增），读取 candidate-limit / provider 等。 */
    private final com.example.aiagent.config.RerankProperties rerankProperties;

    /**
     * 只返回混合检索结果，不返回调试 trace。
     */
    public List<SearchResult> search(String query, int topK) {
        // 调用带 trace 的方法，避免维护两套逻辑。
        return searchWithTrace(query, topK).getResults();
    }

    /**
     * 执行混合检索，并返回完整 trace。
     */
    public SearchWithTrace searchWithTrace(String query, int topK) {
        return searchWithTrace(query, topK, null);
    }

    /**
     * 执行混合检索，并返回完整 trace（步骤 7 新增：支持临时覆盖 Rerank 开关）。
     *
     * @param rerankOverride null=用配置；true=强制开 Rerank；false=强制关 Rerank。
     *                       评测对比场景用，不影响全局配置。
     */
    public SearchWithTrace searchWithTrace(String query, int topK, Boolean rerankOverride) {
        // 记录整个混合检索开始时间。
        long totalStart = System.currentTimeMillis();

        // 调用向量检索，拿到语义召回结果和向量 trace。
        VectorSearchService.SearchWithTrace vector = vectorSearchService.searchWithTrace(query, topK);

        // 调用关键词检索，拿到 BM25/全文检索召回结果和关键词 trace。
        KeywordSearchService.SearchWithTrace keyword = keywordSearchService.searchWithTrace(query, topK);

        // 从向量检索对象里取出结果列表。
        List<SearchResult> vectorResults = vector.getResults();

        // 从关键词检索对象里取出结果列表。
        List<SearchResult> keywordResults = keyword.getResults();

        // 从配置里读取 RRF 平滑常量。
        int rrfK = ragProperties.getRrfK();

        // 创建一个按 chunkId 去重的 Map，保留插入顺序便于 debug。
        Map<Long, FusionCandidate> candidateMap = new LinkedHashMap<>();

        // 遍历向量结果，记录每个 chunk 的向量排名。
        for (int i = 0; i < vectorResults.size(); i++) {
            // 取出当前向量候选。
            SearchResult r = vectorResults.get(i);

            // rank 从 1 开始，符合 RRF 公式定义。
            int rank = i + 1;

            // 根据 chunkId 获取候选对象；如果不存在就创建。
            FusionCandidate candidate = candidateMap.computeIfAbsent(
                    r.getChunkId(), id -> new FusionCandidate(r));

            // 记录该 chunk 在向量检索里的名次。
            candidate.vectorRank = rank;

            // 记录该 chunk 的向量相似度，方便调试，不直接参与 RRF 公式。
            candidate.vectorSimilarity = r.getSimilarity();
        }

        // 遍历关键词结果，记录每个 chunk 的关键词排名。
        for (int i = 0; i < keywordResults.size(); i++) {
            // 取出当前关键词候选。
            SearchResult r = keywordResults.get(i);

            // rank 从 1 开始。
            int rank = i + 1;

            // 根据 chunkId 获取候选对象；如果不存在就创建。
            FusionCandidate candidate = candidateMap.computeIfAbsent(
                    r.getChunkId(), id -> new FusionCandidate(r));

            // 记录该 chunk 在关键词检索里的名次。
            candidate.keywordRank = rank;

            // 记录该 chunk 的关键词分数，方便调试，不直接参与 RRF 公式。
            candidate.keywordScore = r.getSimilarity();
        }

        // 遍历所有去重后的候选，计算 RRF 分数。
        for (FusionCandidate candidate : candidateMap.values()) {
            // 如果有向量排名，就计算向量 RRF 贡献；没有则贡献 0。
            candidate.vectorRrfScore = candidate.vectorRank == null
                    ? 0.0
                    : rrfScore(rrfK, candidate.vectorRank);

            // 如果有关键词排名，就计算关键词 RRF 贡献；没有则贡献 0。
            candidate.keywordRrfScore = candidate.keywordRank == null
                    ? 0.0
                    : rrfScore(rrfK, candidate.keywordRank);

            // 最终融合分数 = 向量贡献 + 关键词贡献。
            candidate.finalScore = candidate.vectorRrfScore + candidate.keywordRrfScore;
        }

        // 把 Map 转成 List，准备排序。
        List<FusionCandidate> fusedCandidates = new ArrayList<>(candidateMap.values());

        // 按 RRF 最终分数倒序排序，分数越高越靠前。
        fusedCandidates.sort(Comparator.comparingDouble(FusionCandidate::getFinalScore).reversed());

        // 创建 RRF 融合明细列表（所有候选都记录，便于看完整 RRF 排名）。
        List<RagTrace.HybridScore> hybridScores = new ArrayList<>();

        // 遍历排序后的融合候选，生成 hybridScores trace。
        for (int i = 0; i < fusedCandidates.size(); i++) {
            FusionCandidate c = fusedCandidates.get(i);
            hybridScores.add(new RagTrace.HybridScore(
                    c.result.getChunkId(),                  // chunk 主键。
                    c.result.getSource(),                   // 来源描述。
                    c.vectorRank,                           // 向量排名。
                    c.keywordRank,                          // 关键词排名。
                    c.vectorRrfScore,                       // 向量 RRF 贡献。
                    c.keywordRrfScore,                      // 关键词 RRF 贡献。
                    c.finalScore,                           // 最终 RRF 分数。
                    truncate(c.result.getContent(), 80)     // 文本预览。
            ));
        }

        // ============================================================
        // ===== 步骤 6 新增：RRF 粗排 → Rerank 精排 → topK =====
        // ============================================================
        // 这是步骤 6 的核心改造点：
        //   步骤 5：RRF 排序后直接取 topK
        //   步骤 6：RRF 排序后取前 candidateLimit 个 → 交给 RerankService 精排 → 取 topK
        //
        // 为什么先取 candidateLimit 个而不是全部：
        //   Rerank 是 Cross-Encoder，每个候选都要过一次前向传播，候选越多越慢越贵。
        //   经验值 candidateLimit=20，已经覆盖了 RRF 排前 20 的优质候选，
        //   Rerank 在这 20 个里精排，既保证精度又控制成本。

        // 从 RRF 排序结果里取前 candiPdateLimit 个，转成 RerankCandidate。
        int rerankLimit = Math.min(rerankProperties.getCandidateLimit(), fusedCandidates.size());
        List<com.example.aiagent.dto.RerankCandidate> rerankCandidates = new ArrayList<>(rerankLimit);
        for (int i = 0; i < rerankLimit; i++) {
            FusionCandidate c = fusedCandidates.get(i);
            // rankBefore = RRF 融合后的名次（从 1 开始），originalScore = RRF 分数。
            rerankCandidates.add(new com.example.aiagent.dto.RerankCandidate(
                    c.result.getChunkId(),
                    c.result.getContent(),
                    c.result.getSource(),
                    c.result.getChunkIndex(),
                    c.finalScore,    // originalScore = RRF 分数
                    i + 1            // rankBefore = RRF 名次
            ));
        }

        // 调用 Rerank 门面做精排（内部按配置选 Provider、打分、排序、过滤、截 topK、降级）。
        // rerankOverride 来自 searchWithTrace 的参数：评测对比时强制开/关 Rerank，不影响全局配置。
        com.example.aiagent.service.rerank.RerankService.RerankResult rerankResult = rerankService.rerank(query, rerankCandidates, topK, rerankOverride);

        // 把精排后保留的候选转回 SearchResult（similarity 字段承载 finalScore）。
        // 注意：SearchResult 是检索层对外的统一类型，RerankService 内部用 RerankCandidate，
        //       两层模型解耦，互不依赖。
        List<SearchResult> topResults = rerankResult.getKept().stream()
                .map(rc -> new SearchResult(
                        rc.getChunkId(),
                        rc.getContent(),
                        rc.getSource(),
                        rc.getFinalScore(),    // 开 Rerank=rerankScore，关 Rerank=RRF 分数
                        rc.getChunkIndex()))
                .collect(java.util.stream.Collectors.toList());

        // 创建最终 trace 对象。
        RagTrace trace = new RagTrace();

        // 取向量 trace，复用其中的向量维度、阈值、HNSW 参数等信息。
        RagTrace vectorTrace = vector.getTrace();

        // 设置查询向量维度，例如 4000。
        trace.setQueryVectorDimension(vectorTrace.getQueryVectorDimension());

        // 设置参与融合的去重候选数。
        trace.setTotalChunksCompared(fusedCandidates.size());

        // 设置向量相似度阈值。
        trace.setMinSimilarity(vectorTrace.getMinSimilarity());

        // 设置最终 topK。
        trace.setTopK(topK);

        // 设置 HNSW 召回候选数。
        trace.setRecallLimit(vectorTrace.getRecallLimit());

        // 设置 HNSW ef_search。
        trace.setHnswEfSearch(vectorTrace.getHnswEfSearch());

        // 保持旧字段兼容：allChunkScores 仍放向量明细。
        trace.setAllChunkScores(vectorTrace.getAllChunkScores());

        // 设置向量召回明细。
        trace.setVectorScores(vectorTrace.getVectorScores());

        // 设置关键词召回明细。
        trace.setKeywordScores(keyword.getTrace().getKeywordScores());

        // 设置 RRF 融合明细。
        trace.setHybridScores(hybridScores);

        // ============================================================
        // 步骤 6 新增：把 Rerank 精排结果填进 trace
        // ============================================================
        // 前端教学页面用这些字段画"精排前后名次变化图"。
        trace.setRerankEnabled(rerankResult.isRerankEnabled());
        trace.setRerankProvider(rerankResult.getUsedProvider());
        trace.setRerankCostMs(rerankResult.getCostMs());
        trace.setRerankCandidateCount(rerankCandidates.size());
        // 注意：rerankScores 里只放了最终保留的 topK 个的 trace（避免 trace 太大）。
        // 如果要看"全部 20 个候选的名次变化"，可以从 rerankCandidates 自己遍历 rankBefore/rankAfter。
        trace.setRerankScores(rerankResult.getScoreDetails());

        // 计算整个混合检索耗时。
        long totalCostMs = System.currentTimeMillis() - totalStart;

        // 打 debug 日志。
        log.debug("混合检索完成：vector={}, keyword={}, fused={}, rerankProvider={}, rerank候选={}, topK={}, rrfK={}, cost={}ms",
                vectorResults.size(), keywordResults.size(), fusedCandidates.size(),
                rerankResult.getUsedProvider(), rerankCandidates.size(),
                topResults.size(), rrfK, totalCostMs);

        // 返回最终结果、trace 和分段耗时。
        return new SearchWithTrace(topResults, trace, vector.getEmbedCostMs(),
                vector.getCalcCostMs(), keyword.getSearchCostMs(), totalCostMs);
    }

    /**
     * 计算单路 RRF 分数。
     */
    private double rrfScore(int k, int rank) {
        // RRF 公式：1 / (k + rank)。
        return 1.0 / (k + rank);
    }

    /**
     * 截断文本，避免 trace 太长。
     */
    private String truncate(String text, int maxLen) {
        // null 直接转空字符串。
        if (text == null) return "";
        // 长文本截断，短文本原样返回。
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    /**
     * 融合候选的内部临时对象。
     */
    private static class FusionCandidate {
        /** 原始 SearchResult，保存 chunk 内容、来源等字段。 */
        private final SearchResult result;
        /** 向量检索排名，未命中时为 null。 */
        private Integer vectorRank;
        /** 关键词检索排名，未命中时为 null。 */
        private Integer keywordRank;
        /** 向量相似度，只用于 debug。 */
        private double vectorSimilarity;
        /** 关键词分数，只用于 debug。 */
        private double keywordScore;
        /** 向量 RRF 贡献分。 */
        private double vectorRrfScore;
        /** 关键词 RRF 贡献分。 */
        private double keywordRrfScore;
        /** 最终 RRF 分数。 */
        private double finalScore;

        private FusionCandidate(SearchResult result) {
            // 保存原始结果。
            this.result = result;
        }

        private double getFinalScore() {
            // 返回最终 RRF 分数，供 Comparator 排序使用。
            return finalScore;
        }
    }

    /**
     * 混合检索结果和 trace 的复合返回对象。
     */
    public static class SearchWithTrace {
        /** 最终 topK 检索结果。 */
        private final List<SearchResult> results;
        /** 混合检索 trace。 */
        private final RagTrace trace;
        /** Embedding 耗时。 */
        private final long embedCostMs;
        /** 向量检索耗时。 */
        private final long vectorSearchCostMs;
        /** 关键词检索耗时。 */
        private final long keywordSearchCostMs;
        /** 混合检索总耗时。 */
        private final long totalSearchCostMs;

        public SearchWithTrace(List<SearchResult> results, RagTrace trace,
                               long embedCostMs, long vectorSearchCostMs,
                               long keywordSearchCostMs, long totalSearchCostMs) {
            // 保存最终结果。
            this.results = results;
            // 保存 trace。
            this.trace = trace;
            // 保存 Embedding 耗时。
            this.embedCostMs = embedCostMs;
            // 保存向量检索耗时。
            this.vectorSearchCostMs = vectorSearchCostMs;
            // 保存关键词检索耗时。
            this.keywordSearchCostMs = keywordSearchCostMs;
            // 保存总耗时。
            this.totalSearchCostMs = totalSearchCostMs;
        }

        public List<SearchResult> getResults() { return results; }
        public RagTrace getTrace() { return trace; }
        public long getEmbedCostMs() { return embedCostMs; }
        public long getVectorSearchCostMs() { return vectorSearchCostMs; }
        public long getKeywordSearchCostMs() { return keywordSearchCostMs; }
        public long getTotalSearchCostMs() { return totalSearchCostMs; }
    }
}
