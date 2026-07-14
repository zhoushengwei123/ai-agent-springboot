package com.example.aiagent.customer.memory.eval.controller;

import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalDatasetEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalItemEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalRunEntity;
import com.example.aiagent.customer.memory.eval.service.LlmEvalCandidateGenerator;
import com.example.aiagent.customer.memory.eval.service.MemoryEvalService;
import com.example.aiagent.customer.memory.service.MemoryGovernanceAuditService;
import com.example.aiagent.customer.memory.service.MemoryGovernanceAuditService.GovernanceAuditCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户长期记忆评测 Controller（阶段 I）。
 *
 * <p><b>定位</b>：记忆召回质量的「调参 + 评测」入口。提供 LLM 生成数据集、跑评测、查历史 run
 * 对比等能力。区别于 {@code CustomerMemoryController}（治理/合规），本 Controller 专注 Eval。</p>
 *
 * <p><b>调度方式</b>：手动 POST/GET 触发（对齐项目风格）。调参流程：
 * <ol>
 *   <li>调 {@code POST /datasets/seed} 让 LLM 基于 seed 事件生成评测 query；</li>
 *   <li>调 {@code GET /datasets/{id}/items} 人工抽检 query 质量；</li>
 *   <li>调 {@code POST /runs} 跑一次评测，看整体指标；</li>
 *   <li>改 application.yml 的权重，重启；</li>
 *   <li>再调 {@code POST /runs} 跑第二次，对比 {@code GET /runs} 的两次 overall_metrics。</li>
 * </ol>
 *
 * <p><b>审计接入</b>：复用阶段 F 的 {@link MemoryGovernanceAuditService}，actionType 用
 * {@code EVAL_SEED} / {@code EVAL_RUN}（字符串传入，不改 Stage F 的常量类，遵循"只增不删"）。
 * Eval 虽非破坏性操作，但"谁触发了评测、跑了多少条"仍有审计价值（评测会调用 LLM 产生成本）。</p>
 *
 * <p><b>路径前缀</b>：{@code /api/v1/cs/memory/eval/...}，挂在 memory 治理 Controller 同级。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/memory/eval", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerMemoryEvalController {

    private final MemoryEvalService memoryEvalService;
    private final LlmEvalCandidateGenerator llmEvalCandidateGenerator;
    private final MemoryGovernanceAuditService memoryGovernanceAuditService;

    /**
     * 触发 LLM 生成评测数据集。
     *
     * <p>POST /api/v1/cs/memory/eval/datasets/seed?tenantId=1&customerId=xxx&limit=20&datasetName=...</p>
     *
     * @param customerId 限定客户（可空：null 时取租户内所有有 customerId 的事件）
     * @param limit      基于多少条事件生成（默认 20，上限 100）
     */
    @PostMapping("/datasets/seed")
    public Map<String, Object> seedDataset(@RequestParam("tenantId") Long tenantId,
                                           @RequestParam(value = "customerId", required = false) Long customerId,
                                           @RequestParam(value = "limit", defaultValue = "20") int limit,
                                           @RequestParam(value = "datasetName", required = false) String datasetName,
                                           @RequestParam(value = "operatorId", required = false) Long operatorId,
                                           @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                           @RequestParam(value = "reason", required = false) String reason,
                                           @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", customerId);
        payload.put("limit", limit);
        payload.put("datasetName", datasetName);
        GovernanceAuditCommand cmd = memoryGovernanceAuditService.command(
                tenantId, "EVAL_SEED", "TENANT", customerId,
                operatorId, operatorRole, reason, requestId, payload);
        try {
            memoryGovernanceAuditService.requireMutationAccess(cmd);
            int generated = llmEvalCandidateGenerator.generateDataset(tenantId, customerId, limit, datasetName);
            memoryGovernanceAuditService.recordSuccess(cmd, generated);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("generatedCount", generated);
            result.put("auditAction", "EVAL_SEED");
            return result;
        } catch (Exception e) {
            memoryGovernanceAuditService.recordFailure(cmd, e);
            throw e;
        }
    }

    /**
     * 列出数据集。
     *
     * <p>GET /api/v1/cs/memory/eval/datasets?tenantId=1</p>
     */
    @GetMapping("/datasets")
    public List<CsMemoryEvalDatasetEntity> listDatasets(@RequestParam("tenantId") Long tenantId) {
        return memoryEvalService.listDatasets(tenantId);
    }

    /**
     * 列出数据集的条目（人工抽检用）。
     *
     * <p>GET /api/v1/cs/memory/eval/datasets/{id}/items?tenantId=1&limit=50</p>
     */
    @GetMapping("/datasets/{datasetId}/items")
    public List<CsMemoryEvalItemEntity> listItems(@PathVariable("datasetId") Long datasetId,
                                                  @RequestParam("tenantId") Long tenantId,
                                                  @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return memoryEvalService.listItems(tenantId, datasetId, limit);
    }

    /**
     * 跑一次评测。
     *
     * <p>POST /api/v1/cs/memory/eval/runs?tenantId=1&datasetId=2&topK=5&runName=...</p>
     *
     * @return run 结果（含 overall_metrics）
     */
    @PostMapping("/runs")
    public CsMemoryEvalRunEntity runEvaluation(@RequestParam("tenantId") Long tenantId,
                                               @RequestParam("datasetId") Long datasetId,
                                               @RequestParam(value = "topK", defaultValue = "5") int topK,
                                               @RequestParam(value = "runName", required = false) String runName,
                                               @RequestParam(value = "operatorId", required = false) Long operatorId,
                                               @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                               @RequestParam(value = "reason", required = false) String reason,
                                               @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("datasetId", datasetId);
        payload.put("topK", topK);
        payload.put("runName", runName);
        GovernanceAuditCommand cmd = memoryGovernanceAuditService.command(
                tenantId, "EVAL_RUN", "TENANT", null,
                operatorId, operatorRole, reason, requestId, payload);
        try {
            memoryGovernanceAuditService.requireMutationAccess(cmd);
            CsMemoryEvalRunEntity run = memoryEvalService.runEvaluation(tenantId, datasetId, topK, runName);
            memoryGovernanceAuditService.recordSuccess(cmd, run.getItemCount());
            return run;
        } catch (Exception e) {
            memoryGovernanceAuditService.recordFailure(cmd, e);
            throw e;
        }
    }

    /**
     * 列出历史 run（调参对比用，按时间倒序）。
     *
     * <p>GET /api/v1/cs/memory/eval/runs?tenantId=1&limit=20</p>
     */
    @GetMapping("/runs")
    public List<CsMemoryEvalRunEntity> listRuns(@RequestParam("tenantId") Long tenantId,
                                                @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return memoryEvalService.listRuns(tenantId, limit);
    }

    /**
     * 取单个 run 的完整明细（含 item_details，用于排查"哪条 query 召回失败"）。
     *
     * <p>GET /api/v1/cs/memory/eval/runs/{id}?tenantId=1</p>
     */
    @GetMapping("/runs/{runId}")
    public CsMemoryEvalRunEntity getRun(@PathVariable("runId") Long runId,
                                        @RequestParam("tenantId") Long tenantId) {
        return memoryEvalService.getRun(tenantId, runId);
    }
}
