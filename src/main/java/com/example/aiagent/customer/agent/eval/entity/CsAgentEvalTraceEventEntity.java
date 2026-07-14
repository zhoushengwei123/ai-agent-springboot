package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AgentGraph 评估 trace 事件实体，映射 {@code cs_agent_eval_trace_event}。
 *
 * <p><b>职责</b>：把 {@code AgentGraphResponse.trace} 拆成可查询的节点事件。
 * 第一版 trace 仍消费现有 node/action/summary 结构，后续 Trace 标准化阶段可扩展为
 * input/output/metricsContext 三段式结构。</p>
 */
@TableName("cs_agent_eval_trace_event")
public class CsAgentEvalTraceEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long runId;
    private Long itemResultId;
    private Long agentRunId;
    private String nodeName;
    private String nodeStatus;
    private String inputSummaryJson;
    private String outputSummaryJson;
    private String metricsContextJson;
    private Long costMs;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getRunId() { return runId; }
    public void setRunId(Long runId) { this.runId = runId; }
    public Long getItemResultId() { return itemResultId; }
    public void setItemResultId(Long itemResultId) { this.itemResultId = itemResultId; }
    public Long getAgentRunId() { return agentRunId; }
    public void setAgentRunId(Long agentRunId) { this.agentRunId = agentRunId; }
    public String getNodeName() { return nodeName; }
    public void setNodeName(String nodeName) { this.nodeName = nodeName; }
    public String getNodeStatus() { return nodeStatus; }
    public void setNodeStatus(String nodeStatus) { this.nodeStatus = nodeStatus; }
    public String getInputSummaryJson() { return inputSummaryJson; }
    public void setInputSummaryJson(String inputSummaryJson) { this.inputSummaryJson = inputSummaryJson; }
    public String getOutputSummaryJson() { return outputSummaryJson; }
    public void setOutputSummaryJson(String outputSummaryJson) { this.outputSummaryJson = outputSummaryJson; }
    public String getMetricsContextJson() { return metricsContextJson; }
    public void setMetricsContextJson(String metricsContextJson) { this.metricsContextJson = metricsContextJson; }
    public Long getCostMs() { return costMs; }
    public void setCostMs(Long costMs) { this.costMs = costMs; }
    public String getErrorCode() { return errorCode; }
    public void setErrorCode(String errorCode) { this.errorCode = errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
