package com.example.aiagent.customer.agent.eval.controller;

import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalDatasetCreateRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalItemCreateRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalRunRequest;
import com.example.aiagent.customer.agent.eval.dto.AgentGraphEvalRunResponse;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalDatasetEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalItemEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalItemResultEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalRunEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentEvalTraceEventEntity;
import com.example.aiagent.customer.agent.eval.entity.CsAgentOnlineEvalEventEntity;
import com.example.aiagent.customer.agent.eval.service.AgentGraphEvalService;
import com.example.aiagent.customer.agent.eval.service.AgentGraphOnlineEvalService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * chatWithGraph 全链路评估 HTTP 入口。
 *
 * <p><b>定位</b>：这是企业级 AgentGraph Eval 的第一版 API，负责管理评估数据集、
 * 添加评估样本、启动评估 run、查看结果和 trace。它和业务对话接口分离，避免把评估能力混进
 * 用户真实会话入口。</p>
 *
 * <p><b>推荐调试顺序</b>：
 * <ol>
 *   <li>POST /datasets 创建数据集；</li>
 *   <li>POST /datasets/{id}/items 添加 1-3 条 golden case；</li>
 *   <li>POST /runs 启动评估；</li>
 *   <li>GET /runs/{id}/results 查看失败原因；</li>
 *   <li>GET /results/{id}/trace 查看节点 trace。</li>
 * </ol>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/agent-graph-eval", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class AgentGraphEvalController {

    private final AgentGraphEvalService evalService;
    private final AgentGraphOnlineEvalService onlineEvalService;

    /** 创建评估数据集。 */
    @PostMapping(value = "/datasets", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CsAgentEvalDatasetEntity createDataset(@Valid @RequestBody AgentGraphEvalDatasetCreateRequest request) {
        return evalService.createDataset(request);
    }

    /** 列出数据集。 */
    @GetMapping("/datasets")
    public List<CsAgentEvalDatasetEntity> listDatasets(@RequestParam("tenantId") Long tenantId) {
        return evalService.listDatasets(tenantId);
    }

    /** 添加评估样本。 */
    @PostMapping(value = "/datasets/{datasetId}/items", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CsAgentEvalItemEntity addItem(@PathVariable("datasetId") Long datasetId,
                                         @Valid @RequestBody AgentGraphEvalItemCreateRequest request) {
        return evalService.addItem(datasetId, request);
    }

    /** 列出数据集样本。 */
    @GetMapping("/datasets/{datasetId}/items")
    public List<CsAgentEvalItemEntity> listItems(@PathVariable("datasetId") Long datasetId,
                                                 @RequestParam("tenantId") Long tenantId,
                                                 @RequestParam(value = "limit", defaultValue = "100") int limit) {
        return evalService.listItems(tenantId, datasetId, limit);
    }

    /** 启动一次同步评估 run。 */
    @PostMapping(value = "/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentGraphEvalRunResponse run(@Valid @RequestBody AgentGraphEvalRunRequest request) {
        return evalService.runEvaluation(request);
    }

    /** 列出历史 run。 */
    @GetMapping("/runs")
    public List<CsAgentEvalRunEntity> listRuns(@RequestParam("tenantId") Long tenantId,
                                               @RequestParam(value = "datasetId", required = false) Long datasetId,
                                               @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return evalService.listRuns(tenantId, datasetId, limit);
    }

    /** 查看某个 run 的逐条结果。 */
    @GetMapping("/runs/{runId}/results")
    public List<CsAgentEvalItemResultEntity> listRunResults(@PathVariable("runId") Long runId,
                                                            @RequestParam("tenantId") Long tenantId,
                                                            @RequestParam(value = "limit", defaultValue = "100") int limit) {
        return evalService.listRunResults(tenantId, runId, limit);
    }

    /** 查看某条评估结果对应的 AgentGraph trace。 */
    @GetMapping("/results/{itemResultId}/trace")
    public List<CsAgentEvalTraceEventEntity> listTrace(@PathVariable("itemResultId") Long itemResultId,
                                                       @RequestParam("tenantId") Long tenantId) {
        return evalService.listTraceEvents(tenantId, itemResultId);
    }

    /**
     * 查询真实 chatWithGraph 流量自动生成的在线评估事件。
     *
     * <p>这个接口不是“触发评估”，而是查看已经自动记录的质量信号。
     * 生产环境下每次 chatWithGraph 完成后都会生成事件；这里用于排查和运营看板。</p>
     */
    @GetMapping("/online-events")
    public List<CsAgentOnlineEvalEventEntity> listOnlineEvents(
            @RequestParam("tenantId") Long tenantId,
            @RequestParam(value = "limit", defaultValue = "100") int limit,
            @RequestParam(value = "autoPassed", required = false) Boolean autoPassed) {
        return onlineEvalService.listEvents(tenantId, limit, autoPassed);
    }
}
