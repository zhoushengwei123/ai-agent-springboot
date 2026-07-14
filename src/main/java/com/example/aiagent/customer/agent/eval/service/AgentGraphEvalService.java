package com.example.aiagent.customer.agent.eval.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalDatasetCreateRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalItemCreateRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalRunRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalRunResponse;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalDatasetEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalItemEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalItemResultEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalRunEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalTraceEventEntity;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentEvalDatasetMapper;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentEvalItemMapper;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentEvalItemResultMapper;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentEvalRunMapper;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentEvalTraceEventMapper;
import com.example.aiagent.customer.agent.eval.scorer.AgentGraphEvalScore;
import com.example.aiagent.customer.agent.eval.scorer.AgentGraphEvalScorer;
import com.example.aiagent.customer.agent.graph.CustomerServiceAgentGraphService;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphRequest;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * chatWithGraph 全链路评估服务。
 *
 * <p><b>职责</b>：
 * <ol>
 *   <li>管理 AgentGraph eval dataset 和 item；</li>
 *   <li>批量调用真实 {@link CustomerServiceAgentGraphService#start(AgentGraphRequest)}；</li>
 *   <li>用 {@link AgentGraphEvalScorer} 对 intent/tool/approval/answer 做规则评分；</li>
 *   <li>持久化 run、item result 和 trace event；</li>
 *   <li>聚合整体指标，供后续 baseline diff 和发布门禁使用。</li>
 * </ol>
 *
 * <p><b>为什么直接调用真实 AgentGraph</b>：评估系统的目标是验证生产链路，而不是复制一套模拟逻辑。
 * 只有跑真实 chatWithGraph，才能发现意图误判、工具未调用、审批未阻塞、最终回答动作幻觉这类跨节点问题。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentGraphEvalService {

    private static final String DATASET_STATUS_READY = "READY";
    private static final String RUN_STATUS_RUNNING = "RUNNING";
    private static final String RUN_STATUS_DONE = "DONE";
    private static final String RUN_STATUS_FAILED = "FAILED";
    private static final String ITEM_STATUS_PASS = "PASS";
    private static final String ITEM_STATUS_FAIL = "FAIL";
    private static final String ITEM_STATUS_ERROR = "ERROR";

    private final CsAgentEvalDatasetMapper datasetMapper;
    private final CsAgentEvalItemMapper itemMapper;
    private final CsAgentEvalRunMapper runMapper;
    private final CsAgentEvalItemResultMapper itemResultMapper;
    private final CsAgentEvalTraceEventMapper traceEventMapper;
    private final CustomerServiceAgentGraphService agentGraphService;
    private final AgentGraphEvalScorer scorer;
    private final AgentGraphEvalObservationExtractor observationExtractor;
    private final ObjectMapper objectMapper;

    /** 创建评估数据集。 */
    @Transactional
    public CsAgentEvalDatasetEntity createDataset(AgentGraphEvalDatasetCreateRequest request) {
        LocalDateTime now = LocalDateTime.now();
        CsAgentEvalDatasetEntity dataset = new CsAgentEvalDatasetEntity();
        dataset.setTenantId(request.tenantId());
        dataset.setDatasetCode(request.datasetCode());
        dataset.setVersion(request.version());
        dataset.setName(request.name());
        dataset.setDescription(request.description());
        dataset.setDomain(StringUtils.hasText(request.domain()) ? request.domain() : "ecommerce-customer-service");
        dataset.setStatus(DATASET_STATUS_READY);
        dataset.setItemCount(0);
        dataset.setCreatedAt(now);
        dataset.setUpdatedAt(now);
        datasetMapper.insert(dataset);
        return dataset;
    }

    /** 给数据集追加一条评估样本。 */
    @Transactional
    public CsAgentEvalItemEntity addItem(Long datasetId, AgentGraphEvalItemCreateRequest request) {
        CsAgentEvalDatasetEntity dataset = requireDataset(request.tenantId(), datasetId);
        validateJson(request.expectedJson(), "expectedJson");
        validateJsonIfPresent(request.conversationSeedJson(), "conversationSeedJson");
        validateJsonIfPresent(request.tagsJson(), "tagsJson");

        LocalDateTime now = LocalDateTime.now();
        CsAgentEvalItemEntity item = new CsAgentEvalItemEntity();
        item.setDatasetId(datasetId);
        item.setTenantId(request.tenantId());
        item.setCustomerId(request.customerId());
        item.setConversationSeedJson(request.conversationSeedJson());
        item.setMessageText(request.messageText());
        item.setOrderNo(request.orderNo());
        item.setScenario(request.scenario());
        item.setExpectedJson(request.expectedJson());
        item.setTagsJson(request.tagsJson());
        item.setSourceType(StringUtils.hasText(request.sourceType()) ? request.sourceType() : "manual");
        item.setLabelQuality(StringUtils.hasText(request.labelQuality()) ? request.labelQuality() : "gold");
        item.setCreatedAt(now);
        item.setUpdatedAt(now);
        itemMapper.insert(item);

        dataset.setItemCount((dataset.getItemCount() == null ? 0 : dataset.getItemCount()) + 1);
        dataset.setUpdatedAt(now);
        datasetMapper.updateById(dataset);
        return item;
    }

    /** 列出指定租户的数据集。 */
    public List<CsAgentEvalDatasetEntity> listDatasets(Long tenantId) {
        return datasetMapper.selectList(new LambdaQueryWrapper<CsAgentEvalDatasetEntity>()
                .eq(CsAgentEvalDatasetEntity::getTenantId, tenantId)
                .orderByDesc(CsAgentEvalDatasetEntity::getCreatedAt));
    }

    /** 列出数据集样本。 */
    public List<CsAgentEvalItemEntity> listItems(Long tenantId, Long datasetId, int limit) {
        requireDataset(tenantId, datasetId);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return itemMapper.selectList(new LambdaQueryWrapper<CsAgentEvalItemEntity>()
                .eq(CsAgentEvalItemEntity::getTenantId, tenantId)
                .eq(CsAgentEvalItemEntity::getDatasetId, datasetId)
                .orderByAsc(CsAgentEvalItemEntity::getId)
                .last("LIMIT " + safeLimit));
    }

    /**
     * 同步执行一次全链路评估。
     *
     * <p>第一版采用同步 run，适合 20-100 条 golden cases。后续数据集变大时，
     * 可以保留本方法内部协议，把执行方式替换成异步队列。</p>
     */
    public AgentGraphEvalRunResponse runEvaluation(AgentGraphEvalRunRequest request) {
        long start = System.currentTimeMillis();
        CsAgentEvalDatasetEntity dataset = requireDataset(request.tenantId(), request.datasetId());
        List<CsAgentEvalItemEntity> items = loadItems(request);

        CsAgentEvalRunEntity run = createRunningRun(request, items.size());
        int passedCount = 0;
        List<CsAgentEvalItemResultEntity> results = new ArrayList<>();
        try {
            for (CsAgentEvalItemEntity item : items) {
                CsAgentEvalItemResultEntity result = evaluateOne(run.getId(), item);
                results.add(result);
                if (ITEM_STATUS_PASS.equals(result.getStatus())) {
                    passedCount++;
                }
            }

            long costMs = System.currentTimeMillis() - start;
            Map<String, Object> overallMetrics = aggregate(results, passedCount, costMs);
            run.setRunStatus(RUN_STATUS_DONE);
            run.setPassedCount(passedCount);
            run.setOverallMetricsJson(toJson(overallMetrics));
            run.setCostMs(costMs);
            run.setUpdatedAt(LocalDateTime.now());
            runMapper.updateById(run);

            log.info("AgentGraph Eval 完成：datasetId={}, runId={}, items={}, passed={}, costMs={}",
                    dataset.getId(), run.getId(), items.size(), passedCount, costMs);
            return new AgentGraphEvalRunResponse(run.getId(), RUN_STATUS_DONE, items.size(), passedCount, overallMetrics, costMs);
        } catch (Exception exception) {
            run.setRunStatus(RUN_STATUS_FAILED);
            run.setErrorMessage(exception.getMessage());
            run.setCostMs(System.currentTimeMillis() - start);
            run.setUpdatedAt(LocalDateTime.now());
            runMapper.updateById(run);
            throw exception;
        }
    }

    /** 列出历史 run。 */
    public List<CsAgentEvalRunEntity> listRuns(Long tenantId, Long datasetId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        LambdaQueryWrapper<CsAgentEvalRunEntity> wrapper = new LambdaQueryWrapper<CsAgentEvalRunEntity>()
                .eq(CsAgentEvalRunEntity::getTenantId, tenantId)
                .orderByDesc(CsAgentEvalRunEntity::getCreatedAt)
                .last("LIMIT " + safeLimit);
        if (datasetId != null) {
            wrapper.eq(CsAgentEvalRunEntity::getDatasetId, datasetId);
        }
        return runMapper.selectList(wrapper);
    }

    /** 获取 run 下的 item 结果。 */
    public List<CsAgentEvalItemResultEntity> listRunResults(Long tenantId, Long runId, int limit) {
        CsAgentEvalRunEntity run = requireRun(tenantId, runId);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return itemResultMapper.selectList(new LambdaQueryWrapper<CsAgentEvalItemResultEntity>()
                .eq(CsAgentEvalItemResultEntity::getTenantId, tenantId)
                .eq(CsAgentEvalItemResultEntity::getRunId, run.getId())
                .orderByAsc(CsAgentEvalItemResultEntity::getId)
                .last("LIMIT " + safeLimit));
    }

    /** 获取某条 item result 对应的 trace event。 */
    public List<CsAgentEvalTraceEventEntity> listTraceEvents(Long tenantId, Long itemResultId) {
        CsAgentEvalItemResultEntity result = itemResultMapper.selectOne(new LambdaQueryWrapper<CsAgentEvalItemResultEntity>()
                .eq(CsAgentEvalItemResultEntity::getTenantId, tenantId)
                .eq(CsAgentEvalItemResultEntity::getId, itemResultId));
        if (result == null) {
            throw new IllegalArgumentException("评估结果不存在 itemResultId=" + itemResultId);
        }
        return traceEventMapper.selectList(new LambdaQueryWrapper<CsAgentEvalTraceEventEntity>()
                .eq(CsAgentEvalTraceEventEntity::getItemResultId, itemResultId)
                .orderByAsc(CsAgentEvalTraceEventEntity::getId));
    }

    private CsAgentEvalItemResultEntity evaluateOne(Long runId, CsAgentEvalItemEntity item) {
        long start = System.currentTimeMillis();
        try {
            AgentGraphRequest request = new AgentGraphRequest(
                    item.getTenantId(),
                    item.getCustomerId(),
                    null,
                    "EVAL",
                    item.getMessageText(),
                    null,
                    item.getOrderNo(),
                    null,
                    null
            );
            AgentGraphResponse response = agentGraphService.start(request);
            long latencyMs = System.currentTimeMillis() - start;
            Map<String, Object> runtimeMetrics = observationExtractor.extract(request, response, latencyMs);
            AgentGraphEvalScore score = scorer.score(item.getExpectedJson(), response, runtimeMetrics);

            CsAgentEvalItemResultEntity result = new CsAgentEvalItemResultEntity();
            result.setRunId(runId);
            result.setItemId(item.getId());
            result.setTenantId(item.getTenantId());
            result.setStatus(score.passed() ? ITEM_STATUS_PASS : ITEM_STATUS_FAIL);
            result.setScore(score.score());
            result.setNodeScoresJson(toJson(score.nodeScores()));
            result.setExpectedJson(item.getExpectedJson());
            result.setActualJson(toJson(score.actual()));
            result.setFindingsJson(toJson(score.findings()));
            result.setLatencyMs(latencyMs);
            result.setCreatedAt(LocalDateTime.now());
            itemResultMapper.insert(result);
            persistTraceEvents(runId, result.getId(), response);
            return result;
        } catch (Exception exception) {
            CsAgentEvalItemResultEntity result = new CsAgentEvalItemResultEntity();
            result.setRunId(runId);
            result.setItemId(item.getId());
            result.setTenantId(item.getTenantId());
            result.setStatus(ITEM_STATUS_ERROR);
            result.setScore(BigDecimal.ZERO);
            result.setExpectedJson(item.getExpectedJson());
            result.setFindingsJson(toJson(List.of("执行异常：" + exception.getMessage())));
            result.setLatencyMs(System.currentTimeMillis() - start);
            result.setErrorMessage(exception.getMessage());
            result.setCreatedAt(LocalDateTime.now());
            itemResultMapper.insert(result);
            return result;
        }
    }

    private void persistTraceEvents(Long runId, Long itemResultId, AgentGraphResponse response) {
        if (response.trace() == null || response.trace().isEmpty()) {
            return;
        }
        for (Map<String, Object> trace : response.trace()) {
            CsAgentEvalTraceEventEntity event = new CsAgentEvalTraceEventEntity();
            event.setRunId(runId);
            event.setItemResultId(itemResultId);
            event.setAgentRunId(response.runId());
            event.setNodeName(String.valueOf(trace.getOrDefault("node", "unknown")));
            event.setNodeStatus(String.valueOf(trace.getOrDefault("action", "UNKNOWN")));
            event.setOutputSummaryJson(toJson(trace));
            event.setMetricsContextJson("{}");
            event.setCreatedAt(LocalDateTime.now());
            traceEventMapper.insert(event);
        }
    }

    private CsAgentEvalRunEntity createRunningRun(AgentGraphEvalRunRequest request, int itemCount) {
        LocalDateTime now = LocalDateTime.now();
        CsAgentEvalRunEntity run = new CsAgentEvalRunEntity();
        run.setTenantId(request.tenantId());
        run.setDatasetId(request.datasetId());
        run.setRunName(StringUtils.hasText(request.runName()) ? request.runName() : "AgentGraph Eval " + now);
        run.setRunStatus(RUN_STATUS_RUNNING);
        run.setAgentVersion(request.agentVersion());
        run.setIntentModelVersion(request.intentModelVersion());
        run.setRagConfigSnapshotJson(request.ragConfigSnapshotJson());
        run.setEvalConfigJson(request.evalConfigJson());
        run.setItemCount(itemCount);
        run.setPassedCount(0);
        run.setBaselineRunId(request.baselineRunId());
        run.setCreatedAt(now);
        run.setUpdatedAt(now);
        runMapper.insert(run);
        return run;
    }

    private List<CsAgentEvalItemEntity> loadItems(AgentGraphEvalRunRequest request) {
        int safeLimit = request.limit() == null ? 100 : Math.max(1, Math.min(request.limit(), 500));
        return itemMapper.selectList(new LambdaQueryWrapper<CsAgentEvalItemEntity>()
                .eq(CsAgentEvalItemEntity::getTenantId, request.tenantId())
                .eq(CsAgentEvalItemEntity::getDatasetId, request.datasetId())
                .orderByAsc(CsAgentEvalItemEntity::getId)
                .last("LIMIT " + safeLimit));
    }

    private Map<String, Object> aggregate(List<CsAgentEvalItemResultEntity> results, int passedCount, long costMs) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        int itemCount = results.size();
        int failedCount = 0;
        int errorCount = 0;
        BigDecimal scoreSum = BigDecimal.ZERO;
        for (CsAgentEvalItemResultEntity result : results) {
            if (ITEM_STATUS_FAIL.equals(result.getStatus())) {
                failedCount++;
            }
            if (ITEM_STATUS_ERROR.equals(result.getStatus())) {
                errorCount++;
            }
            if (result.getScore() != null) {
                scoreSum = scoreSum.add(result.getScore());
            }
        }
        metrics.put("itemCount", itemCount);
        metrics.put("passedCount", passedCount);
        metrics.put("failedCount", failedCount);
        metrics.put("errorCount", errorCount);
        metrics.put("passRate", itemCount == 0 ? 0 : round((double) passedCount / itemCount));
        metrics.put("avgScore", itemCount == 0 ? 0 : scoreSum.divide(BigDecimal.valueOf(itemCount), 4, RoundingMode.HALF_UP));
        metrics.put("costMs", costMs);
        return metrics;
    }

    private CsAgentEvalDatasetEntity requireDataset(Long tenantId, Long datasetId) {
        CsAgentEvalDatasetEntity dataset = datasetMapper.selectOne(new LambdaQueryWrapper<CsAgentEvalDatasetEntity>()
                .eq(CsAgentEvalDatasetEntity::getTenantId, tenantId)
                .eq(CsAgentEvalDatasetEntity::getId, datasetId));
        if (dataset == null) {
            throw new IllegalArgumentException("评估数据集不存在 datasetId=" + datasetId);
        }
        return dataset;
    }

    private CsAgentEvalRunEntity requireRun(Long tenantId, Long runId) {
        CsAgentEvalRunEntity run = runMapper.selectOne(new LambdaQueryWrapper<CsAgentEvalRunEntity>()
                .eq(CsAgentEvalRunEntity::getTenantId, tenantId)
                .eq(CsAgentEvalRunEntity::getId, runId));
        if (run == null) {
            throw new IllegalArgumentException("评估 run 不存在 runId=" + runId);
        }
        return run;
    }

    private void validateJson(String json, String fieldName) {
        try {
            objectMapper.readTree(json);
        } catch (Exception exception) {
            throw new IllegalArgumentException(fieldName + " 不是合法 JSON：" + exception.getMessage(), exception);
        }
    }

    private void validateJsonIfPresent(String json, String fieldName) {
        if (StringUtils.hasText(json)) {
            validateJson(json, fieldName);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("JSON 序列化失败：" + exception.getMessage(), exception);
        }
    }

    private double round(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}
