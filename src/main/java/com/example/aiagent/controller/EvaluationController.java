package com.example.aiagent.controller;

import com.example.aiagent.dto.EvaluationReport;
import com.example.aiagent.dto.EvaluationRequest;
import com.example.aiagent.pgmapper.entity.EvaluationDatasetEntity;
import com.example.aiagent.pgmapper.entity.EvaluationItemEntity;
import com.example.aiagent.pgmapper.entity.EvaluationRunEntity;
import com.example.aiagent.service.evaluation.EvaluationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RAG 评测接口（第五阶段步骤 7 新增）。
 *
 * <h3>接口分组</h3>
 * <ul>
 *   <li>数据集管理：初始化种子集 / 上传 JSON / 列表 / 查看条目</li>
 *   <li>评测执行：POST /run</li>
 *   <li>历史记录：列表 / 详情</li>
 * </ul>
 *
 * <h3>教学价值</h3>
 * 被 {@code static/evaluation.html} 前端页面调用，
 * 页面用返回的 MRR/NDCG 画指标卡片，用 itemDetails 画逐条通过/失败列表。
 */
@Slf4j
@RestController
@RequestMapping("/api/evaluation")
@RequiredArgsConstructor
public class EvaluationController {

    private final EvaluationService evaluationService;

    // ============================================================
    // 数据集管理
    // ============================================================

    /**
     * 初始化内置种子评测集（公司制度 10 条 Q&A）。
     *
     * <p>测试：POST /api/evaluation/datasets/seed/init
     */
    @PostMapping("/datasets/seed/init")
    public Map<String, Object> initSeed() {
        return evaluationService.initSeedDataset();
    }

    /**
     * 上传 JSON 评测集。
     *
     * <p>测试（Apifox，form-data）：
     * <pre>
     *   POST /api/evaluation/datasets/upload
     *   name=报销流程评测集
     *   description=测试报销相关检索
     *   file=[{"question":"住宿报销多少","expectedChunkIds":[9]}]
     * </pre>
     */
    @PostMapping("/datasets/upload")
    public Map<String, Object> upload(@RequestParam("name") String name,
                                      @RequestParam(value = "description", required = false) String description,
                                      @RequestParam("file") MultipartFile file) throws Exception {
        String json = new String(file.getBytes(), StandardCharsets.UTF_8);
        return evaluationService.uploadDataset(name, description, json);
    }

    /**
     * 列出所有评测数据集。
     */
    @GetMapping("/datasets")
    public List<EvaluationDatasetEntity> listDatasets() {
        return evaluationService.listDatasets();
    }

    /**
     * 查看某个数据集的所有评测条目。
     */
    @GetMapping("/datasets/{datasetId}/items")
    public List<EvaluationItemEntity> listItems(@PathVariable Long datasetId) {
        return evaluationService.listItems(datasetId);
    }

    // ============================================================
    // 评测执行
    // ============================================================

    /**
     * 执行评测（核心接口）。
     *
     * <p>测试（Apifox）：
     * <pre>
     *   POST /api/evaluation/run
     *   Content-Type: application/json
     *
     *   {
     *     "datasetId": 1,
     *     "dimensions": {"retrieval": true, "rerank": true, "answer": false},
     *     "topK": 3,
     *     "runName": "Rerank 开关对比"
     *   }
     * </pre>
     *
     * <p>重点看返回：
     * <ul>
     *   <li>{@code overall.mrr} —— 整体 MRR（RAG 最重要指标）</li>
     *   <li>{@code comparison.rerank-off.mrr} vs {@code comparison.rerank-on.mrr} —— Rerank 提升幅度</li>
     *   <li>{@code itemDetails} —— 逐条通过/失败明细</li>
     * </ul>
     */
    @PostMapping("/run")
    public EvaluationReport run(@RequestBody EvaluationRequest request) throws Exception {
        // 校验：至少开一个维度
        EvaluationRequest.Dimensions d = request.getDimensions();
        if (d == null || (!d.isRetrieval() && !d.isRerank() && !d.isAnswer())) {
            throw new IllegalArgumentException("至少要开启一个评测维度（retrieval/rerank/answer）");
        }
        return evaluationService.runEvaluation(request);
    }

    // ============================================================
    // 历史评测
    // ============================================================

    /**
     * 列出最近的评测记录。
     */
    @GetMapping("/runs")
    public List<EvaluationRunEntity> listRuns(
            @RequestParam(value = "datasetId", required = false) Long datasetId,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return evaluationService.listRuns(datasetId, limit);
    }

    /**
     * 查看某次评测详情（含完整 JSON 指标和明细）。
     */
    @GetMapping("/runs/{runId}")
    public EvaluationRunEntity getRun(@PathVariable Long runId) {
        return evaluationService.getRun(runId);
    }
}
