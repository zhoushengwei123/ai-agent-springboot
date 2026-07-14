package com.example.aiagent.customer.rag;

import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.customer.rag.config.CustomerRagElasticsearchProperties;
import com.example.aiagent.customer.rag.config.CustomerRagRetrievalProperties;
import com.example.aiagent.customer.rag.dto.CsKnowledgeChunkVectorResult;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRecallCandidate;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRetrievalResult;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRetrievalTrace;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkEmbeddingMapper;
import com.example.aiagent.dto.RerankCandidate;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.service.EmbeddingService;
import com.example.aiagent.service.rerank.RerankService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客服知识库混合检索服务。
 *
 * <p>这个类是阶段 3 RAG 增强的核心：负责执行 pgvector 向量召回、Elasticsearch 关键词召回、
 * Weighted RRF 融合、RerankService 精排，并输出最终可用于答案生成和 citation 的候选。
 * 它不负责保存会话消息、不负责写 retrieval_log、不负责调用 ChatClient 生成最终回答；
 * 这些由 {@code CustomerKnowledgeRagService} 和 {@code CustomerKnowledgeRagAnswerService} 完成。</p>
 *
 * <p>为什么设计成独立 Service：
 * {@code /api/v1/cs/rag/chat} 是 RAG 子系统调试入口；
 * 未来 {@code /api/v1/cs/agent/chat} 是业务 Agent 总入口。
 * 两者不应该通过 HTTP 互调，而应该共同复用这个 Java Service，保证检索链路只有一份实现。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerKnowledgeHybridRetrievalService {

    private static final String HIT_STATUS_HIT = "HIT";
    private static final String HIT_STATUS_LOW_CONFIDENCE = "LOW_CONFIDENCE";
    private static final String HIT_STATUS_NO_HIT = "NO_HIT";
    private static final String RETRIEVAL_STRATEGY_HYBRID_RERANK = "HYBRID_RERANK";

    private final CustomerRagRetrievalProperties retrievalProperties;
    private final CustomerRagElasticsearchProperties elasticsearchProperties;
    private final EmbeddingService embeddingService;
    private final EmbeddingModelProperties embeddingProperties;
    private final CsKnowledgeChunkEmbeddingMapper embeddingMapper;
    private final CustomerKnowledgeElasticKeywordSearchService keywordSearchService;
    private final RerankService rerankService;
    /** 第 9.6 阶段：集中决定 Exact/Multi-Query 是否启用，避免业务 Agent 各自实现检索策略。 */
    private final CustomerKnowledgeRetrievalRouter retrievalRouter;

    /**
     * 执行完整混合检索。
     *
     * @param request RAG chat 请求，包含 tenantId、knowledgeSpaceId、question、chunkTypes 等过滤条件。
     * @param topK 最终希望返回多少条候选。
     * @param minSimilarity 最低可信分数；用于最终命中状态判断。
     * @return 混合检索结果，包含最终候选、RRF 候选、hitStatus 和 trace。
     */
    public CustomerKnowledgeRetrievalResult retrieve(CustomerRagChatRequest request,
                                                    int topK,
                                                    double minSimilarity) {
        // 第 0 步：先由中心路由器给出有限的检索计划。
        // Agent 只能调用 KnowledgeAgent 工具，不能自行决定“再搜十次”；多路召回的放大成本必须在后端收口。
        CustomerKnowledgeRetrievalRouter.RetrievalRoutePlan routePlan = retrievalRouter.plan(request.question());

        // 第 1 步：执行 pgvector 向量召回。
        // 向量召回负责处理同义表达、语义相近问题，是 RAG 的语义召回主干。
        long vectorStart = System.currentTimeMillis();
        List<CustomerKnowledgeRecallCandidate> vectorCandidates = new ArrayList<>();
        boolean vectorAvailable = true;
        String vectorFallbackReason = null;
        try {
            vectorCandidates = vectorRecallAcrossQueries(request, routePlan.retrievalQueries());
        } catch (Exception exception) {
            // 第 2 步：向量召回异常时不立即失败。
            // 生产系统里可以只靠关键词召回临时兜底，同时 trace 必须记录异常原因。
            vectorAvailable = false;
            vectorFallbackReason = exception.getMessage();
            log.warn("客服 RAG 向量召回失败，降级到关键词/RRF 可用部分：{}", exception.getMessage());
        }
        long vectorCostMs = System.currentTimeMillis() - vectorStart;

        // 第 3 步：执行 Elasticsearch 关键词召回。
        // 关键词召回负责中文分词、短语、业务编号、错误码、政策关键词等精确命中。
        long keywordStart = System.currentTimeMillis();
        List<CustomerKnowledgeRecallCandidate> keywordCandidates = new ArrayList<>();
        boolean keywordAvailable = elasticsearchProperties.isEnabled();
        String keywordFallbackReason = null;
        try {
            keywordCandidates = keywordRecallAcrossQueries(request, routePlan.retrievalQueries());
            // 第 4.1 步：如果路由器识别到编号/条款号，再额外走 Exact Recall。
            // 结果仍合并到 Sparse 候选池，由同一套 RRF 去重，不会出现两份相同 citation。
            if (routePlan.usesExactRecall()) {
                List<CustomerKnowledgeRecallCandidate> exactCandidates = keywordSearchService.searchExact(
                        request.tenantId(), request.knowledgeSpaceId(), routePlan.exactToken(), request.chunkTypes(),
                        elasticsearchProperties.getKeywordCandidates());
                keywordCandidates = mergeRecallCandidates(List.of(keywordCandidates, exactCandidates), false);
            }
        } catch (Exception exception) {
            // 第 4 步：ES 不可用时降级。
            // 这一步不能让整个 RAG 失败，因为 PG 向量召回仍可用；但必须把原因写进 trace。
            keywordAvailable = false;
            keywordFallbackReason = exception.getMessage();
            log.warn("客服 RAG Elasticsearch 关键词召回失败，降级到向量召回：{}", exception.getMessage());
        }
        long keywordCostMs = System.currentTimeMillis() - keywordStart;

        // 第 5 步：Weighted RRF 融合两路候选。
        // 不能把向量相似度和 ES BM25 分数直接相加，因为两者量纲完全不同。
        long rrfStart = System.currentTimeMillis();
        List<CustomerKnowledgeRecallCandidate> rrfCandidates =
                fuseByWeightedRrf(vectorCandidates, keywordCandidates);
        long rrfCostMs = System.currentTimeMillis() - rrfStart;

        // 第 6 步：Rerank 精排。
        // RRF 解决“多路召回怎么合并”，Rerank 解决“问题和候选到底是否精确相关”。
        long rerankStart = System.currentTimeMillis();
        RerankApplication rerankApplication = applyRerank(request.question(), rrfCandidates, topK);
        long rerankCostMs = System.currentTimeMillis() - rerankStart;

        // 第 7 步：判断命中状态。
        // 用最终候选的 finalScore 判断，而不是只看向量 top1；这样关键词-only 命中也能成为 HIT。
        String hitStatus = determineHitStatus(
                rrfCandidates,
                rerankApplication.finalCandidates(),
                minSimilarity,
                rerankApplication
        );

        // 第 8 步：构造完整 trace。
        // trace 同时返回给接口和落库，用于排查“是向量没召回、ES 没召回、RRF 排错还是 Rerank 过滤”。
        CustomerKnowledgeRetrievalTrace trace = new CustomerKnowledgeRetrievalTrace(
                routePlan.retrievalQueries(),
                routePlan.usesExactRecall(),
                vectorAvailable,
                vectorFallbackReason,
                keywordAvailable,
                keywordFallbackReason,
                rerankApplication.rerankEnabled(),
                rerankApplication.rerankProvider(),
                vectorCostMs,
                keywordCostMs,
                rrfCostMs,
                rerankCostMs,
                toTrace(vectorCandidates, "vector"),
                toTrace(keywordCandidates, "keyword"),
                toTrace(rrfCandidates, "rrf"),
                toTrace(rerankApplication.finalCandidates(), "rerank")
        );

        // 第 9 步：返回完整检索结果。
        return new CustomerKnowledgeRetrievalResult(
                rerankApplication.finalCandidates(),
                rrfCandidates,
                hitStatus,
                buildRetrievalStrategy(routePlan),
                trace
        );
    }

    /**
     * 用原问题和受预算的 Multi-Query 变体执行 Dense Recall，并按 chunk 合并最佳排名。
     *
     * <p>合并而不是把所有候选直接拼接：同一个 chunk 被两条查询召回说明证据更强，但最终 citation
     * 仍只能有一份。RRF 只接受排名，因此这里保留该 chunk 的最优名次后重新编号，绝不直接比较距离。</p>
     */
    private List<CustomerKnowledgeRecallCandidate> vectorRecallAcrossQueries(CustomerRagChatRequest request,
                                                                               List<String> queries) {
        List<List<CustomerKnowledgeRecallCandidate>> recalls = new ArrayList<>();
        for (String query : queries) {
            recalls.add(vectorRecall(copyWithQuestion(request, query)));
        }
        return mergeRecallCandidates(recalls, true);
    }

    /** 与 Dense Recall 对称的 Sparse Recall；所有调用继续经过 ES 的租户、空间、状态过滤。 */
    private List<CustomerKnowledgeRecallCandidate> keywordRecallAcrossQueries(CustomerRagChatRequest request,
                                                                                List<String> queries) {
        List<List<CustomerKnowledgeRecallCandidate>> recalls = new ArrayList<>();
        for (String query : queries) {
            recalls.add(keywordSearchService.search(
                    request.tenantId(), request.knowledgeSpaceId(), query, request.chunkTypes(),
                    elasticsearchProperties.getKeywordCandidates()));
        }
        return mergeRecallCandidates(recalls, false);
    }

    /**
     * 合并同一召回通道的多查询结果。
     *
     * <p>注意这里不能把不同 query 的向量距离或 BM25 分数相加，它们依旧没有统一量纲；
     * 只以“该 chunk 在任一受控查询中的最佳 rank”做候选池排序，跨通道再由 Weighted RRF 融合。</p>
     */
    private List<CustomerKnowledgeRecallCandidate> mergeRecallCandidates(
            List<List<CustomerKnowledgeRecallCandidate>> recalls, boolean vectorChannel) {
        Map<Long, CustomerKnowledgeRecallCandidate> merged = new LinkedHashMap<>();
        for (List<CustomerKnowledgeRecallCandidate> recall : recalls) {
            for (CustomerKnowledgeRecallCandidate candidate : recall) {
                CustomerKnowledgeRecallCandidate existing = merged.computeIfAbsent(candidate.getChunkId(),
                        ignored -> copyBase(candidate));
                if (vectorChannel) {
                    if (existing.getVectorRank() == null || candidate.getVectorRank() < existing.getVectorRank()) {
                        existing.setVectorRank(candidate.getVectorRank());
                        existing.setVectorScore(candidate.getVectorScore());
                    }
                } else if (existing.getKeywordRank() == null || candidate.getKeywordRank() < existing.getKeywordRank()) {
                    existing.setKeywordRank(candidate.getKeywordRank());
                    existing.setKeywordScore(candidate.getKeywordScore());
                }
            }
        }
        List<CustomerKnowledgeRecallCandidate> result = new ArrayList<>(merged.values());
        result.sort(Comparator.comparingInt(candidate -> {
            Integer rank = vectorChannel ? candidate.getVectorRank() : candidate.getKeywordRank();
            return rank == null ? Integer.MAX_VALUE : rank;
        }));
        for (int i = 0; i < result.size(); i++) {
            if (vectorChannel) {
                result.get(i).setVectorRank(i + 1);
            } else {
                result.get(i).setKeywordRank(i + 1);
            }
        }
        return result;
    }

    /** 为每个查询变体构造不可变请求副本，避免修改原始请求导致日志与答案引用错位。 */
    private CustomerRagChatRequest copyWithQuestion(CustomerRagChatRequest request, String question) {
        return new CustomerRagChatRequest(request.tenantId(), request.knowledgeSpaceId(), request.conversationId(),
                question, request.topK(), request.minSimilarity(), request.chunkTypes());
    }

    /** 把实际启用的通道写进结果，便于线上排查“为什么这次成本较高”。 */
    private String buildRetrievalStrategy(CustomerKnowledgeRetrievalRouter.RetrievalRoutePlan routePlan) {
        String strategy = RETRIEVAL_STRATEGY_HYBRID_RERANK;
        if (routePlan.usesMultiQuery()) {
            strategy += "+MULTI_QUERY";
        }
        if (routePlan.usesExactRecall()) {
            strategy += "+EXACT_TOKEN";
        }
        return strategy;
    }

    private List<CustomerKnowledgeRecallCandidate> vectorRecall(CustomerRagChatRequest request) {
        // 第 1 步：把用户问题向量化。
        // 查询向量必须使用和入库 embedding 相同的模型和维度策略。
        float[] queryVector = embeddingService.embedQueryForSearch(request.question());

        // 第 2 步：调用 pgvector 检索 active chunk。
        // SQL 内部已经按 tenant、knowledgeSpace、active version、chunk status 做硬过滤。
        List<CsKnowledgeChunkVectorResult> vectorResults = embeddingMapper.searchActiveChunksByVector(
                HalfvecCodec.encode(queryVector),
                embeddingProperties.model(),
                request.tenantId(),
                request.knowledgeSpaceId(),
                request.chunkTypes(),
                retrievalProperties.getVectorCandidates()
        );

        // 第 3 步：转换成统一候选对象。
        List<CustomerKnowledgeRecallCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < vectorResults.size(); i++) {
            CsKnowledgeChunkVectorResult result = vectorResults.get(i);
            CustomerKnowledgeRecallCandidate candidate = new CustomerKnowledgeRecallCandidate();
            candidate.setChunkId(result.getChunkId());
            candidate.setDocumentId(result.getDocumentId());
            candidate.setDocumentVersionId(result.getDocumentVersionId());
            candidate.setDocumentTitle(result.getDocumentTitle());
            candidate.setChunkType(result.getChunkType());
            candidate.setStableChunkKey(result.getStableChunkKey());
            candidate.setSectionTitle(result.getSectionTitle());
            candidate.setSectionPath(result.getSectionPath());
            candidate.setPageStart(result.getPageStart());
            candidate.setPageEnd(result.getPageEnd());
            candidate.setContentText(result.getContentText());
            candidate.setVectorRank(i + 1);
            candidate.setVectorScore(similarity(result.getDistance()));
            candidates.add(candidate);
        }

        // 第 4 步：返回向量候选。
        return candidates;
    }

    /**
     * Weighted RRF（Reciprocal Rank Fusion，加权倒数排名融合）。
     *
     * <p>作用：把两路召回结果（向量召回 + 关键词召回）合并成一个统一的候选列表，
     * 并给每个候选算一个可比的融合分数，用于排序进入后续 Rerank。
     *
     * <p>为什么用 RRF 而不是直接把两路分数相加：
     * <ul>
     *   <li>向量相似度范围 0~1，而 ES BM25 分数可能是 0.x 也可能是几十，量纲完全不同。</li>
     *   <li>直接相加，BM25 的大数值会完全淹没向量分数，等于向量召回白做了。</li>
     *   <li>RRF 的解法：不看重原始分数，只看排名（rank）。
     *       排名是无量纲的（无论哪一路，“第 1 名”都代表“这一路里最相关”），
     *       所以两路可以公平相加。</li>
     * </ul>
     *
     * <p>核心公式（对每个候选）：
     * <pre>
     *   rrfScore = (向量命中? vectorWeight / (rrfK + vectorRank) : 0)
     *            + (关键词命中? keywordWeight / (rrfK + keywordRank) : 0)
     * </pre>
     *
     * <p>关键直觉（解决“两路数量不一致怎么办”的疑问）：
     * <ul>
     *   <li>RRF <b>不是</b>把“向量第 1 名”和“关键词第 1 名”配对比较。
     *       它是给每个候选独立打分：哪一路命中了，就加哪一路的分数；另一路没命中就加 0。</li>
     *   <li>两路数量不一致完全没关系。例如向量召回 10 个、关键词召回 80 个，
     *       最终 Map 里可能有 10~90 条，每条按自己命中的那(几)路算分。</li>
     *   <li>同一个 chunk 若两路都命中（语义相关 + 字面精确），分数相加，
     *       排名最靠前——这正是混合检索的价值。</li>
     *   <li>只被一路命中的 chunk 也能参与排序，只是少加一项分数。</li>
     * </ul>
     *
     * <p>举例（vectorWeight=1.0, keywordWeight=1.15, rrfK=60）：
     * <pre>
     *   chunkId | vecRank | kwRank | rrfScore
     *   --------+---------+--------+---------------------------
     *    500    |    3    |   7    | 1.0/(60+3) + 1.15/(60+7) = 0.0331  ← 两路都命中,最高
     *    888    |  null   |   1    | 0           + 1.15/(60+1) = 0.0189  ← 只有关键词
     *    777    |    1    |  null  | 1.0/(60+1) + 0          = 0.0164  ← 只有向量
     *    999    |  null   |   80   | 0           + 1.15/(60+80)= 0.0082 ← 关键词排名靠后
     * </pre>
     *
     * <p>参数含义（见 customer.rag.retrieval.* 配置）：
     * <ul>
     *   <li>rrfK：平滑常数，默认 60。让第 1 名和第 N 名的分差不要过大，
     *       否则第 1 名永远碾压，失去融合意义。来自 Cormack(2009) 论文经验值。</li>
     *   <li>vectorWeight / keywordWeight：两路权重。本项目 keywordWeight=1.15 略高，
     *       因为客服场景业务编号、产品名、专有名词的字面匹配特别重要。</li>
     * </ul>
     *
     * @param vectorCandidates  向量召回候选（已按相似度排序，vectorRank 从 1 开始）
     * @param keywordCandidates 关键词召回候选（已按 ES BM25 排序，keywordRank 从 1 开始）
     * @return 融合后的候选列表，按 rrfScore 降序，最多 rrfCandidates 条（默认 50）
     */
    private List<CustomerKnowledgeRecallCandidate> fuseByWeightedRrf(
            List<CustomerKnowledgeRecallCandidate> vectorCandidates,
            List<CustomerKnowledgeRecallCandidate> keywordCandidates) {
        // 第 1 步：用 chunkId 作为 key 建立去重 Map。
        // 关键点：RRF 合并的最小单位是“同一个 chunk”，不是“同一个排名”。
        // 一个 chunk 如果两路都召回，应该合并成一条记录，两路的 rank 都保留下来。
        // 用 LinkedHashMap 而不是 HashMap，是为了保持插入顺序（向量先、关键词后），
        // 这样最终顺序在分数相同时是稳定的、可预测的，便于调试和复现。
        Map<Long, CustomerKnowledgeRecallCandidate> merged = new LinkedHashMap<>();

        // 第 2 步：先把所有向量候选放进 Map。
        // 此时每个候选只有 vectorRank/vectorScore 有值，keywordRank/keywordScore 还是 null。
        for (CustomerKnowledgeRecallCandidate vectorCandidate : vectorCandidates) {
            // computeIfAbsent：chunkId 不存在就 copyBase 新建一条；已存在就返回已有那条。
            // 因为两路可能有重复 chunk，这里必须用“找已有 or 新建”，不能直接 put 覆盖，
            // 否则后续关键词候选的 rank 没法补到同一条记录上。
            CustomerKnowledgeRecallCandidate target = merged.computeIfAbsent(
                    vectorCandidate.getChunkId(),
                    ignored -> copyBase(vectorCandidate)
            );
            target.setVectorRank(vectorCandidate.getVectorRank());
            target.setVectorScore(vectorCandidate.getVectorScore());
        }

        // 第 3 步：再把关键词候选合并进来。
        // 如果某个 chunkId 已经在 Map 里（向量也召回了它），这里只补它的 keywordRank/keywordScore，
        // 不覆盖原有字段——这样它最终同时持有两路的 rank，可以两路分数都加。
        // 如果 chunkId 不在 Map 里（只有关键词召回了它），就新建一条，只有 keywordRank 有值。
        // 这就是“数量不一致不影响合并”的实现原因：每个候选独立存在，缺哪一路就在那一栏留 null。
        for (CustomerKnowledgeRecallCandidate keywordCandidate : keywordCandidates) {
            CustomerKnowledgeRecallCandidate target = merged.computeIfAbsent(
                    keywordCandidate.getChunkId(),
                    ignored -> copyBase(keywordCandidate)
            );
            target.setKeywordRank(keywordCandidate.getKeywordRank());
            target.setKeywordScore(keywordCandidate.getKeywordScore());
        }

        // 第 4 步：为 Map 里每个候选计算 Weighted RRF 分数。
        // 注意：这里遍历的是 merged.values()，包含了“只向量、只关键词、两路都命中”三类候选。
        // 一个候选缺哪一路的 rank，那一项就跳过（相当于加 0）。
        for (CustomerKnowledgeRecallCandidate candidate : merged.values()) {
            double score = 0.0;

            // 第 5 步：向量排名贡献。
            // 公式：vectorWeight / (rrfK + vectorRank)。
            // - rank 越小（第 1 名）贡献越大，随 rank 增大平滑衰减。
            // - rrfK 起平滑作用：没有它的话第 1 名贡献 = weight/1，第 2 名 = weight/2，
            //   差距悬殊，第 1 名永远碾压；加了 rrfK=60，第 1 名 = weight/61，第 2 名 = weight/62，
            //   差距被压平，让后续名次也有机会通过另一路分数反超。
            // - 权重由 customer.rag.retrieval.vector-weight 控制（默认 1.0）。
            if (candidate.getVectorRank() != null) {
                score += retrievalProperties.getVectorWeight()
                        / (retrievalProperties.getRrfK() + candidate.getVectorRank());
            }

            // 第 6 步：关键词排名贡献，原理同上。
            // 注意：这里用的是 keywordRank（排名），不是 keywordScore（ES BM25 原始分）。
            // 原因就是方法 JavaDoc 说的：BM25 分数量纲和向量相似度不一致，
            // 直接加会让 BM25 的大数值污染向量分数。换成 rank 就无量纲了，可以公平相加。
            // 这一句是整个 RRF 算法的核心取舍，不要改成用 keywordScore。
            if (candidate.getKeywordRank() != null) {
                score += retrievalProperties.getKeywordWeight()
                        / (retrievalProperties.getRrfK() + candidate.getKeywordRank());
            }

            // 第 7 步：写回 RRF 分数和最终占位分。
            // finalScore 这里先等于 rrfScore，作为 Rerank 未启用或失败时的兜底分数。
            // 如果 Rerank 成功执行，applyRerank 会把 finalScore 覆盖成真正的 Rerank 分。
            candidate.setRrfScore(score);
            candidate.setFinalScore(score);
        }

        // 第 8 步：按 RRF 分数降序排序，并截断到 rrfCandidates（默认 50）。
        // 漏斗：两路原始召回（向量 80 + 关键词 80）→ RRF 融合去重 → 50 条 → Rerank 30 条。
        // 截断是为了限制后续 Rerank 的成本（Rerank 比 RRF 贵得多）。
        List<CustomerKnowledgeRecallCandidate> fused = new ArrayList<>(merged.values());
        fused.sort(Comparator.comparingDouble(
                (CustomerKnowledgeRecallCandidate candidate) -> nullToZero(candidate.getRrfScore())
        ).reversed());
        int limit = Math.min(retrievalProperties.getRrfCandidates(), fused.size());
        List<CustomerKnowledgeRecallCandidate> top = new ArrayList<>(fused.subList(0, limit));

        // 第 9 步：回填 RRF 排名（从 1 开始）。
        // rrfRank 后面会写进 trace，方便复盘“融合后这个 chunk 排第几”。
        for (int i = 0; i < top.size(); i++) {
            top.get(i).setRrfRank(i + 1);
        }

        // 第 10 步：返回融合候选，交给 applyRerank 做精排。
        return top;
    }

    private RerankApplication applyRerank(String question,
                                          List<CustomerKnowledgeRecallCandidate> rrfCandidates,
                                          int topK) {
        // 第 1 步：如果 RRF 没有候选，直接返回空结果。
        if (rrfCandidates.isEmpty()) {
            return new RerankApplication(List.of(), false, "none");
        }

        // 第 2 步：限制进入 Rerank 的候选数量。
        // Rerank 成本远高于 RRF，不能把所有召回结果都交给 Cross-Encoder/LLM。
        int rerankLimit = Math.min(retrievalProperties.getRerankCandidates(), rrfCandidates.size());
        List<CustomerKnowledgeRecallCandidate> rerankInput = new ArrayList<>(rrfCandidates.subList(0, rerankLimit));

        // 第 3 步：转换为项目已有 RerankCandidate。
        // 复用旧 RerankService 能保留 TEI/LLM-as-judge、降级和 trace 能力。
        List<RerankCandidate> rerankCandidates = new ArrayList<>();
        for (int i = 0; i < rerankInput.size(); i++) {
            CustomerKnowledgeRecallCandidate candidate = rerankInput.get(i);
            rerankCandidates.add(new RerankCandidate(
                    candidate.getChunkId(),
                    candidate.getContentText(),
                    buildSource(candidate),
                    i,
                    nullToZero(candidate.getRrfScore()),
                    candidate.getRrfRank() == null ? i + 1 : candidate.getRrfRank()
            ));
        }

        // 第 4 步：调用已有 RerankService。
        // RerankService 内部会处理 provider=none、TEI 失败降级、min-score 过滤和 topK 截断。
        RerankService.RerankResult rerankResult = rerankService.rerank(
                question,
                rerankCandidates,
                topK
        );

        // 第 5 步：按 chunkId 建立 Rerank 结果映射。
        Map<Long, RerankCandidate> rerankByChunkId = new LinkedHashMap<>();
        for (RerankCandidate rerankCandidate : rerankResult.getKept()) {
            rerankByChunkId.put(rerankCandidate.getChunkId(), rerankCandidate);
        }

        // 第 6 步：把 Rerank 分数回填到客服候选。
        List<CustomerKnowledgeRecallCandidate> finalCandidates = new ArrayList<>();
        for (CustomerKnowledgeRecallCandidate candidate : rerankInput) {
            RerankCandidate reranked = rerankByChunkId.get(candidate.getChunkId());
            if (reranked == null) {
                continue;
            }
            candidate.setRerankScore(reranked.getRerankScore());
            candidate.setRerankRank(reranked.getRankAfter());
            candidate.setFinalScore(reranked.getFinalScore());
            finalCandidates.add(candidate);
        }

        // 第 7 步：按 Rerank 后排名排序。
        finalCandidates.sort(Comparator.comparingInt(
                candidate -> candidate.getRerankRank() == null ? Integer.MAX_VALUE : candidate.getRerankRank()
        ));

        // 第 8 步：返回 Rerank 应用结果。
        return new RerankApplication(
                finalCandidates,
                rerankResult.isRerankEnabled(),
                rerankResult.getUsedProvider()
        );
    }

    private String determineHitStatus(List<CustomerKnowledgeRecallCandidate> rrfCandidates,
                                      List<CustomerKnowledgeRecallCandidate> finalCandidates,
                                      double minSimilarity,
                                      RerankApplication rerankApplication) {
        // 第 1 步：RRF 候选为空，说明两路召回都没有找到资料。
        if (rrfCandidates.isEmpty()) {
            return HIT_STATUS_NO_HIT;
        }

        // 第 2 步：最终候选为空，说明 Rerank 或阈值过滤后没有可靠资料。
        if (finalCandidates.isEmpty()) {
            return HIT_STATUS_LOW_CONFIDENCE;
        }

        // 第 3 步：读取最终 top1 候选。
        // 增强版检索里 finalScore 的量纲不固定：
        //   - 真正 Rerank 成功时，finalScore 是 0~1 相关性分；
        //   - Rerank empty-fallback 或 provider=none 时，finalScore 是 RRF 分，通常只有 0.01~0.03；
        //   - 因此不能继续把旧的 minSimilarity 直接套在 finalScore 上。
        CustomerKnowledgeRecallCandidate top = finalCandidates.get(0);

        // 第 4 步：如果 Rerank 真正成功，直接信任 RerankService 的 min-score 过滤结果。
        // RerankService 已经按 llm.rag.rerank.min-score 过滤过候选；能留下来就代表精排认为可用。
        boolean realRerankSucceeded = rerankApplication.rerankEnabled()
                && rerankApplication.rerankProvider() != null
                && !rerankApplication.rerankProvider().contains("empty-fallback")
                && !rerankApplication.rerankProvider().startsWith("none");
        if (realRerankSucceeded) {
            return HIT_STATUS_HIT;
        }

        // 第 5 步：Rerank 降级或未启用时，回到召回证据判断。
        // 向量召回必须满足 minSimilarity；关键词召回只要进入 RRF topK，就说明 ES 已命中用户问题中的关键词。
        boolean vectorReliable = top.getVectorScore() != null && top.getVectorScore() >= minSimilarity;
        boolean keywordReliable = top.getKeywordRank() != null;
        if (!vectorReliable && !keywordReliable) {
            return HIT_STATUS_LOW_CONFIDENCE;
        }

        // 第 6 步：存在可靠向量或关键词证据，判定 HIT。
        return HIT_STATUS_HIT;
    }

    private CustomerKnowledgeRecallCandidate copyBase(CustomerKnowledgeRecallCandidate source) {
        CustomerKnowledgeRecallCandidate target = new CustomerKnowledgeRecallCandidate();
        target.setChunkId(source.getChunkId());
        target.setDocumentId(source.getDocumentId());
        target.setDocumentVersionId(source.getDocumentVersionId());
        target.setDocumentTitle(source.getDocumentTitle());
        target.setChunkType(source.getChunkType());
        target.setStableChunkKey(source.getStableChunkKey());
        target.setSectionTitle(source.getSectionTitle());
        target.setSectionPath(source.getSectionPath());
        target.setPageStart(source.getPageStart());
        target.setPageEnd(source.getPageEnd());
        target.setContentText(source.getContentText());
        return target;
    }

    private List<CustomerKnowledgeRetrievalTrace.CandidateTrace> toTrace(
            List<CustomerKnowledgeRecallCandidate> candidates,
            String stage) {
        // 第 1 步：trace 不需要保存完整正文，只保留前 120 字预览。
        // 这能降低 retrieval_log.trace_json 体积，也避免响应过长。
        return candidates.stream()
                .limit(20)
                .map(candidate -> new CustomerKnowledgeRetrievalTrace.CandidateTrace(
                        candidate.getChunkId(),
                        readRank(candidate, stage),
                        readScore(candidate, stage),
                        candidate.getDocumentTitle(),
                        candidate.getSectionTitle(),
                        truncate(candidate.getContentText(), 120)
                ))
                .toList();
    }

    private Integer readRank(CustomerKnowledgeRecallCandidate candidate, String stage) {
        return switch (stage) {
            case "vector" -> candidate.getVectorRank();
            case "keyword" -> candidate.getKeywordRank();
            case "rrf" -> candidate.getRrfRank();
            case "rerank" -> candidate.getRerankRank();
            default -> null;
        };
    }

    private Double readScore(CustomerKnowledgeRecallCandidate candidate, String stage) {
        return switch (stage) {
            case "vector" -> candidate.getVectorScore();
            case "keyword" -> candidate.getKeywordScore();
            case "rrf" -> candidate.getRrfScore();
            case "rerank" -> candidate.getFinalScore();
            default -> null;
        };
    }

    private double similarity(Double distance) {
        if (distance == null) {
            return 0.0;
        }
        return Math.max(0.0, 1 - distance);
    }

    private double nullToZero(Double value) {
        return value == null ? 0.0 : value;
    }

    private String buildSource(CustomerKnowledgeRecallCandidate candidate) {
        return nullToEmpty(candidate.getDocumentTitle()) + " / " + nullToEmpty(candidate.getSectionTitle());
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record RerankApplication(
            List<CustomerKnowledgeRecallCandidate> finalCandidates,
            boolean rerankEnabled,
            String rerankProvider
    ) {
    }
}
