package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AgentGraph 全链路评估 run 实体，映射 {@code cs_agent_eval_run}。
 *
 * <p><b>职责</b>：记录一次批量评估任务。它保存本次使用的数据集、配置快照、整体指标、
 * baseline 对比和执行状态，让评估结果可追溯、可对比。</p>
 *
 * <p><b>为什么保存配置快照</b>：全链路评估不只受代码影响，也受意图模型版本、RAG 参数、
 * prompt 和工具配置影响。run 级别保存快照后，后续排查“为什么这次分数变低”才有依据。</p>
 */
@TableName("cs_agent_eval_run")
public class CsAgentEvalRunEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long datasetId;
    private String runName;
    private String runStatus;
    private String agentVersion;
    private String intentModelVersion;
    private String ragConfigSnapshotJson;
    private String evalConfigJson;
    private Integer itemCount;
    private Integer passedCount;
    private String overallMetricsJson;
    private Long baselineRunId;
    private String diffMetricsJson;
    private Long costMs;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public String getRunName() { return runName; }
    public void setRunName(String runName) { this.runName = runName; }
    public String getRunStatus() { return runStatus; }
    public void setRunStatus(String runStatus) { this.runStatus = runStatus; }
    public String getAgentVersion() { return agentVersion; }
    public void setAgentVersion(String agentVersion) { this.agentVersion = agentVersion; }
    public String getIntentModelVersion() { return intentModelVersion; }
    public void setIntentModelVersion(String intentModelVersion) { this.intentModelVersion = intentModelVersion; }
    public String getRagConfigSnapshotJson() { return ragConfigSnapshotJson; }
    public void setRagConfigSnapshotJson(String ragConfigSnapshotJson) { this.ragConfigSnapshotJson = ragConfigSnapshotJson; }
    public String getEvalConfigJson() { return evalConfigJson; }
    public void setEvalConfigJson(String evalConfigJson) { this.evalConfigJson = evalConfigJson; }
    public Integer getItemCount() { return itemCount; }
    public void setItemCount(Integer itemCount) { this.itemCount = itemCount; }
    public Integer getPassedCount() { return passedCount; }
    public void setPassedCount(Integer passedCount) { this.passedCount = passedCount; }
    public String getOverallMetricsJson() { return overallMetricsJson; }
    public void setOverallMetricsJson(String overallMetricsJson) { this.overallMetricsJson = overallMetricsJson; }
    public Long getBaselineRunId() { return baselineRunId; }
    public void setBaselineRunId(Long baselineRunId) { this.baselineRunId = baselineRunId; }
    public String getDiffMetricsJson() { return diffMetricsJson; }
    public void setDiffMetricsJson(String diffMetricsJson) { this.diffMetricsJson = diffMetricsJson; }
    public Long getCostMs() { return costMs; }
    public void setCostMs(Long costMs) { this.costMs = costMs; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
