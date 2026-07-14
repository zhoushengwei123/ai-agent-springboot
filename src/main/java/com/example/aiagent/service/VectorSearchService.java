package com.example.aiagent.service;

import com.example.aiagent.config.RagProperties;
import com.example.aiagent.dto.RagTrace;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.dto.ChunkVectorResult;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 向量检索服务（pgvector + HNSW 版，步骤 4 重写）。
 *
 * <h3>这一版和第四阶段的本质区别</h3>
 * <pre>
 *   第四阶段：MySQL 存 embedding_json（LONGTEXT）→ 全部加载到 Java → 内存算余弦相似度
 *            规模瓶颈：1 万 chunk 就卡（网络传输 + JVM 内存）
 *
 *   第五阶段：PostgreSQL halfvec(4000) + HNSW 索引 → pgvector {@code <=>} 运算符检索
 *            规模能力：百万 chunk 毫秒级（HNSW 图索引 O(log n)）
 * </pre>
 *
 * <h3>检索流程（召回 → 过滤 → topK 三阶段）</h3>
 * <pre>
 *   1. 用户问题 → Embedding → 截断到 4000 维 → 拼成 halfvec 字符串
 *   2. 【召回】pgvector HNSW 索引返回 recallLimit 个最近邻候选（如 20 个）
 *      ── 这一步走 HNSW 索引，毫秒级
 *   3. 【过滤】在 Java 层把 distance 转成 similarity（=1-distance），按阈值过滤
 *      ── 为什么在 Java 层而不是 SQL：见 {@link PgKnowledgeChunkMapper#searchByVector} 注释
 *   4. 【topK】从过滤后的结果里取前 topK 个
 * </pre>
 * 这个"召回 → 过滤 → topK"是 RAG 检索的标准范式，
 * 步骤 6 加 Rerank 后会变成"召回 → 粗排 → Rerank 精排 → topK"四阶段。
 *
 * <h3>对外接口保持兼容</h3>
 * {@code search} 和 {@code searchWithTrace} 的签名不变，{@link SearchWithTrace} 结构不变，
 * 上游 {@link RagChatService} 和 KnowledgeBaseController 无需改动。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VectorSearchService {

    private final EmbeddingService embeddingService;
    private final PgKnowledgeChunkMapper chunkMapper;
    private final RagProperties ragProperties;

    /**
     * 在知识库中检索和 query 最相似的 topK 个 chunk。
     *
     * @param query 用户问题
     * @param topK  返回最相似的 K 个（默认 3）
     * @return 检索结果列表，按相似度从高到低排序
     */
    public List<SearchResult> search(String query, int topK) {
        return searchWithTrace(query, topK).getResults();
    }

    /**
     * 检索 + 返回链路追踪数据（pgvector HNSW 版）。
     *
     * <h3>这一版 trace 的语义变化（重要）</h3>
     * <ul>
     *   <li>{@code queryVectorDimension}：从 5120（模型原始维度）→ 4000（截断后存储维度）</li>
     *   <li>{@code totalChunksCompared}：从"知识库总 chunk 数"→ "HNSW 召回的候选数"
     *       （HNSW 不再全量比较，只比较召回的 recallLimit 个）</li>
     *   <li>{@code allChunkScores}：从"全库 N 个 chunk 排行"→ "召回候选的排行"
     *       （只展示召回的候选，不再有"全库相似度分布"）</li>
     * </ul>
     * 前端 rag.html 需要相应调整文案。
     *
     * <h3>事务说明</h3>
     * 标 {@code @Transactional(readOnly = true)} 的原因：
     * 查询前要 {@code SET LOCAL hnsw.ef_search} 调整 HNSW 检索精度，
     * 这个参数只在当前事务内生效，事务结束自动恢复（不影响其他连接）。
     * readOnly = true 让 PostgreSQL 知道这是只读事务，可以做查询优化。
     *
     * @return SearchWithTrace 包含 results（topK 结果）和 trace（召回明细）
     */
    @Transactional(readOnly = true)
    public SearchWithTrace searchWithTrace(String query, int topK) {
        double minSimilarity = ragProperties.getMinSimilarity();
        int recallLimit = ragProperties.getHnswCandidates();
        int efSearch = ragProperties.getHnswEfSearch();

        // ============================================================
        // 阶段 1：问题向量化（含维度截断）
        // ============================================================
        long startEmbed = System.currentTimeMillis();
        float[] queryVector = embeddingService.embedQueryForSearch(query);
        long embedCost = System.currentTimeMillis() - startEmbed;

        // 把 4000 维 float[] 编码成 pgvector halfvec 字符串格式 "[0.1,0.2,...]"
        String queryHalfvec = HalfvecCodec.encode(queryVector);

        // ============================================================
        // 阶段 2：HNSW 召回
        // ============================================================
        // searchByVector 走 HNSW 索引，返回 recallLimit 个最近邻候选（按距离升序）。
        // 注意：这里返回的是 distance（距离），还没做阈值过滤。
        long startSearch = System.currentTimeMillis();

        // 先设置 hnsw.ef_search（必须在同一事务内，且在查询前调用）。
        // SET LOCAL 让参数只在当前事务生效，事务结束自动恢复，不污染连接池里的其他请求。
        chunkMapper.setHnswEfSearch(efSearch);

        List<ChunkVectorResult> candidates = chunkMapper.searchByVector(queryHalfvec, recallLimit);

        long searchCost = System.currentTimeMillis() - startSearch;

        List<SearchResult> results = new ArrayList<>();
        List<RagTrace.ChunkScore> allScores = new ArrayList<>();

        if (candidates.isEmpty()) {
            // 知识库为空（没有 embedding 的 chunk），短路返回
            log.warn("pgvector 检索无结果，可能知识库还没向量化，请先上传文档或调用 /api/knowledge/init");

            RagTrace trace = buildBaseTrace(queryVector.length, 0, minSimilarity, topK,
                    recallLimit, efSearch, allScores);
            return new SearchWithTrace(results, trace, embedCost, searchCost);
        }

        // ============================================================
        // 阶段 3：distance → similarity 转换 + 阈值过滤
        // ============================================================
        // pgvector {@code <=>} 返回余弦距离（0=完全相同，2=完全相反）。
        // 相似度 = 1 - distance。这一步把召回的候选全部转成相似度，按阈值过滤。
        for (ChunkVectorResult c : candidates) {
            double distance = c.getDistance();
            double similarity = 1.0 - distance;
            boolean passed = similarity >= minSimilarity;

            allScores.add(new RagTrace.ChunkScore(
                    c.getId(),
                    c.getSource(),
                    similarity,
                    passed,
                    truncate(c.getContent(), 80)
            ));

            if (passed) {
                results.add(new SearchResult(
                        c.getId(),
                        c.getContent(),
                        c.getSource(),
                        similarity,
                        c.getChunkIndex() != null ? c.getChunkIndex() : 0
                ));
            }
        }

        // ============================================================
        // 阶段 4：按相似度降序 + 取 topK
        // ============================================================
        // 召回结果本身是按 distance 升序（= similarity 降序）排好的，
        // 但过滤后顺序可能不连续（被过滤掉的中间项），所以重新排序一次更稳妥。
        results.sort(Comparator.comparingDouble(SearchResult::getSimilarity).reversed());
        List<SearchResult> topResults = results.subList(0, Math.min(topK, results.size()));

        // 召回明细也按相似度降序排，前端画排行榜用
        allScores.sort(Comparator.comparingDouble(RagTrace.ChunkScore::getSimilarity).reversed());

        log.debug("pgvector 检索完成：召回 {} 候选，阈值 {} 过滤后命中 {}，返回 topK {}。" +
                        "向量化 {}ms，HNSW 检索 {}ms",
                candidates.size(), minSimilarity, results.size(), topResults.size(),
                embedCost, searchCost);

        RagTrace trace = buildBaseTrace(queryVector.length, candidates.size(), minSimilarity, topK,
                recallLimit, efSearch, allScores);

        return new SearchWithTrace(topResults, trace, embedCost, searchCost);
    }

    /**
     * 构造 trace 基础字段（步骤 4 新增 recallLimit / hnswEfSearch）。
     */
    private RagTrace buildBaseTrace(int queryDim, int recallCount, double minSimilarity,
                                    int topK, int recallLimit, int efSearch,
                                    List<RagTrace.ChunkScore> allScores) {
        RagTrace trace = new RagTrace();
        trace.setQueryVectorDimension(queryDim);          // 截断后维度（4000）
        trace.setTotalChunksCompared(recallCount);        // HNSW 召回候选数（语义已变）
        trace.setMinSimilarity(minSimilarity);
        trace.setTopK(topK);
        trace.setAllChunkScores(allScores);
        trace.setVectorScores(allScores);
        // 步骤 4 新增字段（在 RagTrace 里补，前端可选消费）
        trace.setRecallLimit(recallLimit);
        trace.setHnswEfSearch(efSearch);
        return trace;
    }

    /**
     * 截断字符串（前端预览用）。
     */
    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    /**
     * 检索结果 + 追踪数据的复合返回对象。
     *
     * 结构和第四阶段保持一致，保证 RagChatService 和 KnowledgeBaseController 不用改。
     */
    public static class SearchWithTrace {
        private final List<SearchResult> results;
        private final RagTrace trace;
        private final long embedCostMs;
        private final long calcCostMs;

        public SearchWithTrace(List<SearchResult> results, RagTrace trace,
                               long embedCostMs, long calcCostMs) {
            this.results = results;
            this.trace = trace;
            this.embedCostMs = embedCostMs;
            this.calcCostMs = calcCostMs;
        }

        public List<SearchResult> getResults() { return results; }
        public RagTrace getTrace() { return trace; }
        public long getEmbedCostMs() { return embedCostMs; }
        public long getCalcCostMs() { return calcCostMs; }
    }
}
