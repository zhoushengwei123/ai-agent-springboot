package com.example.aiagent.service.evaluation;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.dto.EvaluationReport;
import com.example.aiagent.dto.EvaluationRequest;
import com.example.aiagent.dto.MetricsResult;
import com.example.aiagent.dto.RagChatRequest;
import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.pgmapper.EvaluationDatasetMapper;
import com.example.aiagent.pgmapper.EvaluationItemMapper;
import com.example.aiagent.pgmapper.EvaluationRunMapper;
import com.example.aiagent.pgmapper.entity.EvaluationDatasetEntity;
import com.example.aiagent.pgmapper.entity.EvaluationItemEntity;
import com.example.aiagent.pgmapper.entity.EvaluationRunEntity;
import com.example.aiagent.service.HybridSearchService;
import com.example.aiagent.springai.rag.SpringAiRagChatService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * RAG 评测服务（第五阶段步骤 7 编排核心）。
 *
 * <h3>职责</h3>
 * <ol>
 *   <li>管理评测数据集（内置种子集初始化 + JSON 上传）</li>
 *   <li>执行评测：对每条问题跑检索 → 算 4 个指标 → 聚合成整体报告</li>
 *   <li>支持"开/关 Rerank"对比（证明 Rerank 的价值）</li>
 *   <li>持久化评测结果（evaluation_run 表），方便回溯对比</li>
 * </ol>
 *
 * <h3>评测执行流程</h3>
 * <pre>
 *   1. 加载评测数据集（datasetId 对应的所有评测条目）
 *   2. 对每条评测问题：
 *      a. 用 HybridSearchService 检索（topK）
 *      b. 把检索结果的 chunkId 列表 和 期望 chunkId 集合 喂给 EvaluationMetricsCalculator
 *      c. 算出该条的 Recall/Precision/RR/NDCG
 *   3. 聚合：对所有条目的指标取平均 → 整体指标
 *   4. （可选）对比：强制关 Rerank 重跑一遍 → 生成"开 vs 关"对比
 *   5. 持久化：整体指标 + 逐条明细存 evaluation_run 表
 * </pre>
 *
 * <h3>为什么不把指标计算也放这里</h3>
 * 指标计算是纯算法（EvaluationMetricsCalculator），和 Spring/DB/网络无关，
 * 单独抽出来方便单测、方便在文档里复用手算验证。
 * 这个 Service 只负责"编排"：调度检索、调度算法、调度持久化。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationService {

    private final EvaluationDatasetMapper datasetMapper;
    private final EvaluationItemMapper itemMapper;
    private final EvaluationRunMapper runMapper;
    private final HybridSearchService hybridSearchService;
    private final SpringAiRagChatService springAiRagChatService;
    private final ObjectMapper objectMapper;

    // ============================================================
    // 1. 数据集管理
    // ============================================================

    /**
     * 初始化内置种子评测集（公司制度 10 条 Q&A）。
     *
     * <p>种子集的设计原则：
     * <ul>
     *   <li>覆盖知识库里不同主题（年假/病假/报销/IT/考勤）</li>
     *   <li>包含"精确命中"和"语义近义"两种问题</li>
     *   <li>expected_chunkIds 用占位符标题匹配（运行时按 source 文本动态解析 chunkId）</li>
     * </ul>
     *
     * <p>为什么 expected_chunkIds 用 source 关键词而不是写死 ID：
     * 知识库重建后 chunkId 会变（delete 重新 init），写死 ID 会失效。
     * 用 source 文本里的关键词（如"年假"）动态匹配，更鲁棒。
     */
    @Transactional
    public Map<String, Object> initSeedDataset() {
        // 先删旧的种子集（幂等）
        LambdaQueryWrapper<EvaluationDatasetEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EvaluationDatasetEntity::getSourceType, "manual");
        List<EvaluationDatasetEntity> old = datasetMapper.selectList(wrapper);
        for (EvaluationDatasetEntity d : old) {
            datasetMapper.deleteById(d.getId()); // ON DELETE CASCADE 会连带删 item
        }

        // 创建数据集
        EvaluationDatasetEntity dataset = new EvaluationDatasetEntity();
        dataset.setName("公司制度评测集（内置种子）");
        dataset.setDescription("覆盖年假/病假/报销/IT/考勤/培训 6 大主题的 10 条 Q&A，用于验证 RAG 检索质量");
        dataset.setSourceType("manual");
        dataset.setItemCount(SEED_QUESTIONS.length);
        dataset.setCreatedAt(LocalDateTime.now());
        dataset.setUpdatedAt(LocalDateTime.now());
        datasetMapper.insert(dataset);

        // 插入评测条目
        for (String[] qa : SEED_QUESTIONS) {
            EvaluationItemEntity item = new EvaluationItemEntity();
            item.setDatasetId(dataset.getId());
            item.setQuestion(qa[0]);
            // qa[1] 是 source 关键词（如"年假"），运行时动态匹配 chunkId
            item.setExpectedChunkIds(new Long[0]); // 占位，评测执行时按 source 动态解析
            item.setNote("source关键词=" + qa[1] + "；运行时动态匹配 chunkId");
            item.setCreatedAt(LocalDateTime.now());
            itemMapper.insert(item);
        }

        log.info("内置种子评测集初始化完成：datasetId={}, 条目数={}", dataset.getId(), SEED_QUESTIONS.length);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("datasetId", dataset.getId());
        result.put("name", dataset.getName());
        result.put("itemCount", SEED_QUESTIONS.length);
        result.put("sourceType", "manual");
        return result;
    }

    /**
     * 上传 JSON 评测集。
     *
     * <p>JSON 格式：
     * <pre>
     *   [
     *     {"question":"年假有几天","expectedChunkIds":[5],"expectedDocumentIds":[1],"note":"测试"},
     *     ...
     *   ]
     * </pre>
     */
    @Transactional
    public Map<String, Object> uploadDataset(String name, String description, String json) throws Exception {
        List<SeedItem> items = objectMapper.readValue(json, new TypeReference<>() {});

        EvaluationDatasetEntity dataset = new EvaluationDatasetEntity();
        dataset.setName(name);
        dataset.setDescription(description);
        dataset.setSourceType("uploaded");
        dataset.setItemCount(items.size());
        dataset.setCreatedAt(LocalDateTime.now());
        dataset.setUpdatedAt(LocalDateTime.now());
        datasetMapper.insert(dataset);

        for (SeedItem it : items) {
            EvaluationItemEntity item = new EvaluationItemEntity();
            item.setDatasetId(dataset.getId());
            item.setQuestion(it.getQuestion());
            item.setExpectedChunkIds(it.getExpectedChunkIds() == null ? new Long[0] : it.getExpectedChunkIds());
            item.setExpectedDocumentIds(it.getExpectedDocumentIds() == null ? new Long[0] : it.getExpectedDocumentIds());
            item.setNote(it.getNote());
            item.setCreatedAt(LocalDateTime.now());
            itemMapper.insert(item);
        }

        log.info("JSON 评测集上传完成：datasetId={}, name={}, 条目数={}", dataset.getId(), name, items.size());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("datasetId", dataset.getId());
        result.put("name", name);
        result.put("itemCount", items.size());
        result.put("sourceType", "uploaded");
        return result;
    }

    /**
     * 列出所有评测数据集。
     */
    public List<EvaluationDatasetEntity> listDatasets() {
        LambdaQueryWrapper<EvaluationDatasetEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(EvaluationDatasetEntity::getCreatedAt);
        return datasetMapper.selectList(wrapper);
    }

    /**
     * 查看某个数据集的所有评测条目。
     */
    public List<EvaluationItemEntity> listItems(Long datasetId) {
        LambdaQueryWrapper<EvaluationItemEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EvaluationItemEntity::getDatasetId, datasetId)
               .orderByAsc(EvaluationItemEntity::getId);
        return itemMapper.selectList(wrapper);
    }

    // ============================================================
    // 2. 评测执行
    // ============================================================

    /**
     * 执行评测（核心方法）。
     */
    public EvaluationReport runEvaluation(EvaluationRequest request) throws Exception {
        long start = System.currentTimeMillis();

        // 1. 加载数据集和条目
        Long datasetId = request.getDatasetId();
        if (datasetId == null) {
            // 没指定就用第一条种子集
            LambdaQueryWrapper<EvaluationDatasetEntity> w = new LambdaQueryWrapper<>();
            w.eq(EvaluationDatasetEntity::getSourceType, "manual")
             .orderByDesc(EvaluationDatasetEntity::getCreatedAt)
             .last("LIMIT 1");
            EvaluationDatasetEntity d = datasetMapper.selectOne(w);
            if (d == null) {
                throw new IllegalStateException("没有可用的评测数据集，请先调用 /api/evaluation/datasets/seed/init");
            }
            datasetId = d.getId();
        }

        EvaluationDatasetEntity dataset = datasetMapper.selectById(datasetId);
        if (dataset == null) {
            throw new IllegalStateException("评测数据集不存在: datasetId=" + datasetId);
        }

        List<EvaluationItemEntity> items = listItems(datasetId);
        int topK = request.getTopK();
        EvaluationRequest.Dimensions dims = request.getDimensions();

        log.info("开始评测：datasetId={}, name={}, 条目数={}, topK={}, dims={}",
                datasetId, dataset.getName(), items.size(), topK,
                objectMapper.writeValueAsString(dims));

        // 2. 执行检索评测
        // 默认场景：按当前配置的 Rerank 状态跑（通常是开着）
        List<MetricsResult> defaultResults = runRetrievalForItems(items, topK, null, "default");

        // 第八阶段补充：如果开启 answer 维度，就在 retrieval 明细上继续补“最终答案门禁结果”。
        //
        // 这里刻意不新造一套完全独立的 itemDetails，而是直接增强同一份 MetricsResult：
        // - retrieval 维度负责“检索召回质量”
        // - answer 维度负责“最终回答是否通过输出门禁”
        //
        // 这样一条样本的检索表现和答案门禁表现能放在同一行看，学习价值更高。
        if (dims.isAnswer()) {
            enrichAnswerEvaluation(defaultResults, topK);
        }

        EvaluationReport.OverallMetrics overall = aggregate(defaultResults);

        EvaluationReport report = new EvaluationReport();
        report.setDatasetId(datasetId);
        report.setDatasetName(dataset.getName());
        report.setRunName(request.getRunName());
        report.setTopK(topK);
        report.setItemCount(items.size());
        report.setOverall(overall);
        report.setItemDetails(defaultResults);
        report.setScenario("default");

        // 3. （可选）对比"开 vs 关 Rerank"
        // 这是步骤 6+7 联动的关键：用数字证明 Rerank 的价值
        Map<String, EvaluationReport.OverallMetrics> comparison = null;
        if (dims.isRerank()) {
            comparison = new LinkedHashMap<>();
            List<MetricsResult> offResults = runRetrievalForItems(items, topK, false, "rerank-off");
            List<MetricsResult> onResults = runRetrievalForItems(items, topK, true, "rerank-on");
            comparison.put("rerank-off", aggregate(offResults));
            comparison.put("rerank-on", aggregate(onResults));
            report.setComparison(comparison);
            report.setItemDetails(onResults); // 默认展示开 Rerank 的明细
            report.setScenario("rerank-on");
            log.info("Rerank 对比：off MRR={}, on MRR={}",
                    comparison.get("rerank-off").getMrr(),
                    comparison.get("rerank-on").getMrr());
        }

        long cost = System.currentTimeMillis() - start;
        report.setCostMs(cost);

        // 4. 持久化
        Long runId = persistRun(datasetId, request, report, cost);
        report.setRunId(runId);

        log.info("评测完成：datasetId={}, MRR={}, NDCG@{}={}, cost={}ms",
                datasetId, overall.getMrr(), topK, overall.getAvgNdcgAtK(), cost);

        return report;
    }

    /**
     * 对一批评测条目逐一跑检索 + 算指标。
     *
     * @param rerankOverride null=用配置；true/false=强制开/关（Rerank 对比用）
     * @param scenario       场景标签，写入 MetricsResult.scenario
     */
    private List<MetricsResult> runRetrievalForItems(List<EvaluationItemEntity> items, int topK,
                                                     Boolean rerankOverride, String scenario) {
        List<MetricsResult> results = new ArrayList<>();
        for (EvaluationItemEntity item : items) {
            MetricsResult mr = evaluateOne(item, topK, rerankOverride, scenario);
            results.add(mr);
        }
        return results;
    }

    /**
     * 评测单条：检索 + 算指标。
     */
    private MetricsResult evaluateOne(EvaluationItemEntity item, int topK,
                                      Boolean rerankOverride, String scenario) {
        String question = item.getQuestion();

        // 跑检索（带 override 可强制开/关 Rerank）
        HybridSearchService.SearchWithTrace swt =
                hybridSearchService.searchWithTrace(question, topK, rerankOverride);
        List<SearchResult> retrieved = swt.getResults();

        // 检索到的 chunkId 有序列表
        List<Long> retrievedIds = retrieved.stream()
                .map(SearchResult::getChunkId)
                .collect(Collectors.toList());

        // 解析"期望命中"集合
        // 种子集的 expectedChunkIds 是占位空数组，按 note 里的 source 关键词动态匹配；
        // 上传集的 expectedChunkIds 是明确的 chunkId 数组。
        Set<Long> expected = resolveExpected(item, retrieved);

        // 算 4 个指标（纯算法调用）
        double recall = EvaluationMetricsCalculator.recallAtK(retrievedIds, expected, topK);
        double precision = EvaluationMetricsCalculator.precisionAtK(retrievedIds, expected, topK);
        double rr = EvaluationMetricsCalculator.reciprocalRank(retrievedIds, expected, topK);
        double ndcg = EvaluationMetricsCalculator.ndcgAtK(retrievedIds, expected, topK);

        // 找第一个命中的排名（用于明细展示）
        int rankOfFirstHit = 0;
        Set<Long> rel = new HashSet<>(expected);
        for (int i = 0; i < retrievedIds.size() && i < topK; i++) {
            if (rel.contains(retrievedIds.get(i))) {
                rankOfFirstHit = i + 1;
                break;
            }
        }

        MetricsResult mr = new MetricsResult();
        mr.setItemId(item.getId());
        mr.setQuestion(question);
        mr.setExpectedChunkIds(expected);
        mr.setRetrievedChunkIds(retrievedIds);
        mr.setHit(rankOfFirstHit > 0);
        mr.setRankOfFirstHit(rankOfFirstHit);
        mr.setRecallAtK(recall);
        mr.setPrecisionAtK(precision);
        mr.setReciprocalRank(rr);
        mr.setNdcgAtK(ndcg);
        mr.setScenario(scenario);
        return mr;
    }

    /**
     * 解析"期望命中"chunkId 集合。
     *
     * <p>种子集策略：expectedChunkIds 是占位空数组，从 note 里提取 source 关键词，
     * 在本次检索召回的结果里按 source 文本匹配（这样重建知识库后 chunkId 变了也能用）。
     * 上传集策略：直接用 expectedChunkIds 数组。
     */
    private Set<Long> resolveExpected(EvaluationItemEntity item, List<SearchResult> retrieved) {
        // 优先用明确的 chunkId 数组
        if (item.getExpectedChunkIds() != null && item.getExpectedChunkIds().length > 0) {
            return new HashSet<>(Arrays.asList(item.getExpectedChunkIds()));
        }
        // 种子集兜底：从 note 解析 source 关键词，匹配检索结果
        Set<Long> matched = new HashSet<>();
        String note = item.getNote();
        if (note != null && note.contains("source关键词=")) {
            String keyword = note.substring(note.indexOf("source关键词=") + "source关键词=".length());
            // 去掉可能的后续说明（分号或到结尾）
            int cut = keyword.indexOf('；');
            if (cut > 0) keyword = keyword.substring(0, cut);
            keyword = keyword.trim();
            // 在检索结果里按 source 包含关键词来匹配
            for (SearchResult r : retrieved) {
                if (r.getSource() != null && r.getSource().contains(keyword)) {
                    matched.add(r.getChunkId());
                }
            }
        }
        return matched;
    }

    /**
     * 聚合整体指标（对所有条目取平均）。
     */
    private EvaluationReport.OverallMetrics aggregate(List<MetricsResult> results) {
        EvaluationReport.OverallMetrics m = new EvaluationReport.OverallMetrics();
        if (results.isEmpty()) {
            return m;
        }
        double sumRecall = 0, sumPrecision = 0, sumRR = 0, sumNdcg = 0;
        int hitCount = 0;
        int answerPassCount = 0;
        int answerEvaluatedCount = 0;
        for (MetricsResult r : results) {
            sumRecall += r.getRecallAtK();
            sumPrecision += r.getPrecisionAtK();
            sumRR += r.getReciprocalRank();
            sumNdcg += r.getNdcgAtK();
            if (r.isHit()) hitCount++;
            if (r.getAnswerReviewPassed() != null) {
                answerEvaluatedCount++;
                if (Boolean.TRUE.equals(r.getAnswerReviewPassed())) {
                    answerPassCount++;
                }
            }
        }
        int n = results.size();
        m.setAvgRecallAtK(sumRecall / n);
        m.setAvgPrecisionAtK(sumPrecision / n);
        m.setMrr(sumRR / n);
        m.setAvgNdcgAtK(sumNdcg / n);
        m.setHitRate((double) hitCount / n);
        if (answerEvaluatedCount > 0) {
            m.setAnswerPassRate((double) answerPassCount / answerEvaluatedCount);
        }
        return m;
    }

    /**
     * 第八阶段答案维度评测。
     *
     * <p>执行方式：
     * 1. 对每条评测问题跑一次真实的 Spring AI RAG 链路；
     * 2. 读取 RAG 响应里第八阶段新增的 reviewPassed / reviewSummary；
     * 3. 回填到当前 MetricsResult。
     *
     * <p>为什么不在这里重新实现门禁规则：
     * Evaluation 的职责是“验证生产链路”，不是复制一份平行逻辑。
     * 直接调用 {@link SpringAiRagChatService} 才能证明：
     * 真正线上会跑的那条链路，是否已经把 ReviewAdvisor 挂对、跑通、产出正确结论。
     */
    private void enrichAnswerEvaluation(List<MetricsResult> results, int topK) {
        for (MetricsResult result : results) {
            RagChatRequest request = new RagChatRequest();
            request.setQuestion(result.getQuestion());
            request.setTopK(topK);
            request.setEnableLlmJudgeReview(false);

            RagChatResponse response = springAiRagChatService.chat(request);
            result.setAnswerReviewPassed(response.isReviewPassed());
            List<String> reviewSummary = response.getReviewSummary();
            result.setAnswerReviewSummary(
                    reviewSummary == null || reviewSummary.isEmpty()
                            ? (response.isReviewPassed() ? "PASS" : "REJECTED")
                            : String.join(" | ", reviewSummary)
            );
        }
    }

    /**
     * 持久化评测结果到 evaluation_run 表。
     */
    private Long persistRun(Long datasetId, EvaluationRequest request,
                            EvaluationReport report, long costMs) throws Exception {
        EvaluationRunEntity run = new EvaluationRunEntity();
        run.setDatasetId(datasetId);
        run.setRunName(request.getRunName());
        run.setTopK(request.getTopK());
        run.setItemCount(report.getItemCount());
        run.setCostMs(costMs);
        run.setStatus("DONE");
        run.setCreatedAt(LocalDateTime.now());

        // 维度开关 JSON
        EvaluationRequest.Dimensions dims = request.getDimensions();
        run.setDimensions(objectMapper.writeValueAsString(Map.of(
                "retrieval", dims.isRetrieval(),
                "rerank", dims.isRerank(),
                "answer", dims.isAnswer()
        )));

        // 整体指标 JSON
        EvaluationReport.OverallMetrics o = report.getOverall();
        Map<String, Object> overallJson = new LinkedHashMap<>();
        overallJson.put("recallAtK", o.getAvgRecallAtK());
        overallJson.put("precisionAtK", o.getAvgPrecisionAtK());
        overallJson.put("mrr", o.getMrr());
        overallJson.put("ndcgAtK", o.getAvgNdcgAtK());
        overallJson.put("hitRate", o.getHitRate());
        overallJson.put("answerPassRate", o.getAnswerPassRate());
        if (report.getComparison() != null) {
            Map<String, Object> cmp = new LinkedHashMap<>();
            report.getComparison().forEach((k, v) -> {
                Map<String, Object> mm = new LinkedHashMap<>();
                mm.put("mrr", v.getMrr());
                mm.put("ndcgAtK", v.getAvgNdcgAtK());
                mm.put("recallAtK", v.getAvgRecallAtK());
                cmp.put(k, mm);
            });
            overallJson.put("comparison", cmp);
        }
        run.setOverallMetrics(objectMapper.writeValueAsString(overallJson));

        // 逐条明细 JSON
        run.setItemDetails(objectMapper.writeValueAsString(report.getItemDetails()));

        runMapper.insert(run);
        return run.getId();
    }

    // ============================================================
    // 3. 历史评测查询
    // ============================================================

    public List<EvaluationRunEntity> listRuns(Long datasetId, int limit) {
        LambdaQueryWrapper<EvaluationRunEntity> wrapper = new LambdaQueryWrapper<>();
        if (datasetId != null) {
            wrapper.eq(EvaluationRunEntity::getDatasetId, datasetId);
        }
        wrapper.orderByDesc(EvaluationRunEntity::getCreatedAt);
        wrapper.last("LIMIT " + Math.max(1, Math.min(limit, 100)));
        return runMapper.selectList(wrapper);
    }

    public EvaluationRunEntity getRun(Long runId) {
        return runMapper.selectById(runId);
    }

    // ============================================================
    // 内置种子评测集（公司制度 10 条 Q&A）
    // ============================================================
    // 每条 = {问题, source关键词}
    // source关键词用于运行时在检索结果里按 source 文本动态匹配 chunkId（鲁棒于重建）
    private static final String[][] SEED_QUESTIONS = {
            {"年假有几天", "年假"},
            {"工作满五年年假多少天", "年假"},
            {"病假工资怎么发", "病假与事假"},
            {"事假最长能请几天", "病假与事假"},
            {"出差住宿报销标准是多少", "差旅报销"},
            {"报销审批流程是什么", "报销审批"},
            {"每月几号发工资", "工资发放"},
            {"公积金缴纳比例是多少", "社保公积金"},
            {"忘记打卡怎么补卡", "打卡要求"},
            {"迟到怎么扣钱", "迟到早退"},
    };

    /** JSON 上传的条目结构。 */
    public static class SeedItem {
        private String question;
        private Long[] expectedChunkIds;
        private Long[] expectedDocumentIds;
        private String note;

        public String getQuestion() { return question; }
        public void setQuestion(String question) { this.question = question; }
        public Long[] getExpectedChunkIds() { return expectedChunkIds; }
        public void setExpectedChunkIds(Long[] expectedChunkIds) { this.expectedChunkIds = expectedChunkIds; }
        public Long[] getExpectedDocumentIds() { return expectedDocumentIds; }
        public void setExpectedDocumentIds(Long[] expectedDocumentIds) { this.expectedDocumentIds = expectedDocumentIds; }
        public String getNote() { return note; }
        public void setNote(String note) { this.note = note; }
    }
}
