package com.example.aiagent.customer.memory.eval.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.MemoryRecallProperties;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalDatasetEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalItemEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalRunEntity;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalDatasetMapper;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalItemMapper;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalRunMapper;
import com.example.aiagent.customer.memory.service.CustomerAgentEventMemoryService;
import com.example.aiagent.service.evaluation.EvaluationMetricsCalculator;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 客户长期记忆评测服务（阶段 I 核心）。
 *
 * <p><b>职责</b>：对一个 eval 数据集跑一遍记忆召回，对每条 item 计算 Recall@K / Precision@K /
 * MRR / NDCG，聚合后持久化到 {@code cs_memory_eval_run}。</p>
 *
 * <h3>编排结构</h3>
 * <pre>
 *   runEvaluation(datasetId, topK, runName)
 *     1. 加载 dataset + items
 *     2. 逐 item：
 *        - 调 eventMemoryService.searchRelatedEvents(tenantId, customerId, query, topK)
 *        - 取 retrieved eventIds（有序）
 *        - 调 EvaluationMetricsCalculator 算 4 指标
 *        - 收集 itemDetail
 *     3. aggregate（4 指标平均 + hitRate）
 *     4. 持久化 run（dimensions 快照 + overall_metrics + item_details）
 * </pre>
 *
 * <h3>和 RAG EvaluationService 的关系</h3>
 * <p>镜像它的编排结构（load → retrieve → metric → aggregate → persist），但<b>不改 RAG 代码</b>：
 * <ul>
 *   <li>检索源不同：RAG 用 HybridSearchService，这里用 {@link CustomerAgentEventMemoryService}；</li>
 *   <li>ground truth 不同：RAG 是 chunkId，这里是 memory_event_id；</li>
 *   <li>持久化表不同：RAG 写 evaluation_run，这里写 cs_memory_eval_run。</li>
 * </ul>
 * 复用的是 {@link EvaluationMetricsCalculator}（纯算法，类型无关）和编排思路。</p>
 *
 * <h3>为什么算 hitRate</h3>
 * <p>hitRate = 有命中的 item 数 / 总 item 数，是最直观的"能不能召回"指标。
 * 即使某条 item 只命中 1 个（Recall 低），hitRate 仍计 1，反映"至少找对了"。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryEvalService {

    private final CsMemoryEvalDatasetMapper datasetMapper;
    private final CsMemoryEvalItemMapper itemMapper;
    private final CsMemoryEvalRunMapper runMapper;
    private final CustomerAgentEventMemoryService eventMemoryService;
    private final MemoryRecallProperties memoryRecallProperties;
    private final ObjectMapper objectMapper;

    /**
     * 跑一次记忆召回评测。
     *
     * @param tenantId   租户 ID
     * @param datasetId  数据集 ID
     * @param topK       每条 item 召回的 topK（通常 5）
     * @param runName    本次 run 的名称（如 "semantic-0.6 调参对比"）
     * @return 持久化后的 run 实体（含 id 和 overall_metrics）
     */
    public CsMemoryEvalRunEntity runEvaluation(Long tenantId, Long datasetId, int topK, String runName) {
        long start = System.currentTimeMillis();

        // 第 1 步：加载数据集 + 条目。
        CsMemoryEvalDatasetEntity dataset = datasetMapper.selectById(datasetId);
        if (dataset == null) {
            throw new IllegalArgumentException("数据集不存在：datasetId=" + datasetId);
        }
        // 第 1.5 步：校验数据集归属租户。
        // Eval Runner 虽然不是删除/归档类接口，但会读取 query、expected_event_ids、逐条召回明细。
        // 如果只按 datasetId 取数据集，不校验 tenantId，调用方拿到别的租户 datasetId 后就能触发
        // 空跑或侧信道观察 run 记录。这里在 service 层拦住，Controller / 单测 / 后续定时任务都共用同一条防线。
        if (!Objects.equals(dataset.getTenantId(), tenantId)) {
            throw new IllegalArgumentException("数据集不属于当前租户：tenantId=" + tenantId + ", datasetId=" + datasetId);
        }
        List<CsMemoryEvalItemEntity> items = itemMapper.selectList(new LambdaQueryWrapper<CsMemoryEvalItemEntity>()
                .eq(CsMemoryEvalItemEntity::getDatasetId, datasetId)
                .eq(CsMemoryEvalItemEntity::getTenantId, tenantId)
                .orderByAsc(CsMemoryEvalItemEntity::getId));

        // 第 2 步：逐条跑召回 + 算指标。
        List<Map<String, Object>> itemDetails = new ArrayList<>();
        // 4 指标累加器
        double sumRecall = 0, sumPrecision = 0, sumRR = 0, sumNdcg = 0;
        int hitCount = 0;
        int validCount = 0;
        for (CsMemoryEvalItemEntity item : items) {
            Map<String, Object> detail = evaluateOne(item, topK);
            itemDetails.add(detail);

            // 累加（跳过 expected 为空的 item，对齐 EvaluationMetricsCalculator 的语义）
            Long[] expected = item.getExpectedEventIds();
            if (expected != null && expected.length > 0) {
                validCount++;
                sumRecall += (double) detail.get("recall");
                sumPrecision += (double) detail.get("precision");
                sumRR += (double) detail.get("reciprocalRank");
                sumNdcg += (double) detail.get("ndcg");
                if (Boolean.TRUE.equals(detail.get("hit"))) {
                    hitCount++;
                }
            }
        }

        // 第 3 步：聚合（4 指标平均 + hitRate）。
        Map<String, Object> overall = new LinkedHashMap<>();
        int denominator = Math.max(validCount, 1);  // 防除零
        overall.put("recallAt" + topK, round(sumRecall / denominator));
        overall.put("precisionAt" + topK, round(sumPrecision / denominator));
        overall.put("mrr", round(sumRR / denominator));
        overall.put("ndcgAt" + topK, round(sumNdcg / denominator));
        overall.put("hitRate", round((double) hitCount / denominator));
        overall.put("itemCount", items.size());
        overall.put("validItemCount", validCount);

        // 第 4 步：持久化 run。
        CsMemoryEvalRunEntity run = new CsMemoryEvalRunEntity();
        run.setDatasetId(datasetId);
        run.setTenantId(tenantId);
        run.setRunName(runName);
        run.setTopK(topK);
        run.setItemCount(items.size());
        run.setDimensions(toJson(buildDimensionsSnapshot(topK)));
        run.setOverallMetrics(toJson(overall));
        run.setItemDetails(toJson(itemDetails));
        run.setCostMs(System.currentTimeMillis() - start);
        run.setStatus("DONE");
        run.setCreatedAt(java.time.LocalDateTime.now());
        runMapper.insert(run);

        log.info("记忆评测完成：datasetId={}, runId={}, items={}, hitRate={}, mrr={}, recall@{}={}",
                datasetId, run.getId(), items.size(),
                overall.get("hitRate"), overall.get("mrr"), topK, overall.get("recallAt" + topK));
        return run;
    }

    /**
     * 评测单条 item：召回 + 算 4 指标 + 组装 detail。
     */
    private Map<String, Object> evaluateOne(CsMemoryEvalItemEntity item, int topK) {
        // 第 1 步：调记忆召回（复用生产链路 searchRelatedEvents，保证评测和生产同一路径）。
        List<Map<String, Object>> recalled;
        try {
            recalled = eventMemoryService.searchRelatedEvents(
                    item.getTenantId(), item.getCustomerId(), item.getQueryText(), topK);
        } catch (Exception e) {
            log.warn("评测时召回失败：itemId={}, query={}", item.getId(), item.getQueryText(), e);
            recalled = List.of();
        }

        // 第 2 步：取 retrieved eventIds（有序，召回结果已按 finalScore 降序）。
        List<Long> retrievedIds = recalled.stream()
                .map(m -> (Long) m.get("eventId"))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        // 第 3 步：取 expected set（ground truth）。
        Set<Long> expected = item.getExpectedEventIds() == null
                ? new HashSet<>()
                : new HashSet<>(Arrays.asList(item.getExpectedEventIds()));

        // 第 4 步：算 4 指标（复用 RAG 的纯算法类）。
        double recall = EvaluationMetricsCalculator.recallAtK(retrievedIds, expected, topK);
        double precision = EvaluationMetricsCalculator.precisionAtK(retrievedIds, expected, topK);
        double rr = EvaluationMetricsCalculator.reciprocalRank(retrievedIds, expected, topK);
        double ndcg = EvaluationMetricsCalculator.ndcgAtK(retrievedIds, expected, topK);

        // 第 5 步：找首个命中位置（用于排查"命中但排很后"的情况）。
        int rankOfFirstHit = -1;
        for (int i = 0; i < retrievedIds.size() && i < topK; i++) {
            if (expected.contains(retrievedIds.get(i))) {
                rankOfFirstHit = i + 1;
                break;
            }
        }
        boolean hit = rankOfFirstHit > 0;

        // 第 6 步：组装 detail。
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("itemId", item.getId());
        detail.put("query", item.getQueryText());
        detail.put("scenario", item.getScenario());
        detail.put("customerId", item.getCustomerId());
        detail.put("retrievedEventIds", retrievedIds);
        detail.put("expectedEventIds", new ArrayList<>(expected));
        detail.put("hit", hit);
        detail.put("rankOfFirstHit", rankOfFirstHit);
        detail.put("recall", round(recall));
        detail.put("precision", round(precision));
        detail.put("reciprocalRank", round(rr));
        detail.put("ndcg", round(ndcg));
        return detail;
    }

    /**
     * 构建维度快照（topK + 权重），让历史 run 可复现。
     * 即使后续改了 yml，旧 run 的维度仍可查。
     */
    private Map<String, Object> buildDimensionsSnapshot(int topK) {
        Map<String, Object> dims = new LinkedHashMap<>();
        dims.put("topK", topK);
        Map<String, Object> weights = new LinkedHashMap<>();
        weights.put("semantic", memoryRecallProperties.getSemanticWeight());
        weights.put("importance", memoryRecallProperties.getImportanceWeight());
        weights.put("recency", memoryRecallProperties.getRecencyWeight());
        weights.put("sourceTrust", memoryRecallProperties.getSourceTrustWeight());
        dims.put("weights", weights);
        dims.put("recencyHalfLifeHours", memoryRecallProperties.getRecencyHalfLifeHours());
        dims.put("embeddingThreshold", memoryRecallProperties.getEmbeddingThreshold());
        return dims;
    }

    /** 列出指定租户最近 N 个 run（按时间倒序）。 */
    public List<CsMemoryEvalRunEntity> listRuns(Long tenantId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return runMapper.selectList(new LambdaQueryWrapper<CsMemoryEvalRunEntity>()
                .eq(CsMemoryEvalRunEntity::getTenantId, tenantId)
                .orderByDesc(CsMemoryEvalRunEntity::getCreatedAt)
                .last("LIMIT " + safeLimit));
    }

    /** 取单个 run（含完整 item_details 供排查）。 */
    public CsMemoryEvalRunEntity getRun(Long tenantId, Long runId) {
        return runMapper.selectOne(new LambdaQueryWrapper<CsMemoryEvalRunEntity>()
                .eq(CsMemoryEvalRunEntity::getTenantId, tenantId)
                .eq(CsMemoryEvalRunEntity::getId, runId));
    }

    /** 列出数据集的所有 item（人工抽检用）。 */
    public List<CsMemoryEvalItemEntity> listItems(Long tenantId, Long datasetId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return itemMapper.selectList(new LambdaQueryWrapper<CsMemoryEvalItemEntity>()
                .eq(CsMemoryEvalItemEntity::getTenantId, tenantId)
                .eq(CsMemoryEvalItemEntity::getDatasetId, datasetId)
                .orderByAsc(CsMemoryEvalItemEntity::getId)
                .last("LIMIT " + safeLimit));
    }

    /** 列出指定租户的所有数据集。 */
    public List<CsMemoryEvalDatasetEntity> listDatasets(Long tenantId) {
        return datasetMapper.selectList(new LambdaQueryWrapper<CsMemoryEvalDatasetEntity>()
                .eq(CsMemoryEvalDatasetEntity::getTenantId, tenantId)
                .orderByDesc(CsMemoryEvalDatasetEntity::getCreatedAt));
    }

    /** Map/List → JSON 字符串；失败降级为 "[]" 或 "{}"。 */
    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            log.warn("Eval JSON 序列化失败，降级为空：{}", obj, e);
            return obj instanceof List ? "[]" : "{}";
        }
    }

    /** 保留 4 位小数，对齐 recall log 的精度风格。 */
    private double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
