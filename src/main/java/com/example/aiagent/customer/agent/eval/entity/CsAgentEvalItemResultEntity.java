package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AgentGraph 单条评估结果实体，映射 {@code cs_agent_eval_item_result}。
 *
 * <p><b>职责</b>：保存某个 eval item 在某次 run 中的实际执行结果、节点分数、
 * 失败原因和原始响应摘要。它是排查回归问题时最常看的表。</p>
 */
@TableName("cs_agent_eval_item_result")
public class CsAgentEvalItemResultEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long runId;
    private Long itemId;
    private Long tenantId;
    private String status;
    private BigDecimal score;
    private String nodeScoresJson;
    private String expectedJson;
    private String actualJson;
    private String findingsJson;
    private Long latencyMs;
    private String errorMessage;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getRunId() { return runId; }
    public void setRunId(Long runId) { this.runId = runId; }
    public Long getItemId() { return itemId; }
    public void setItemId(Long itemId) { this.itemId = itemId; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public BigDecimal getScore() { return score; }
    public void setScore(BigDecimal score) { this.score = score; }
    public String getNodeScoresJson() { return nodeScoresJson; }
    public void setNodeScoresJson(String nodeScoresJson) { this.nodeScoresJson = nodeScoresJson; }
    public String getExpectedJson() { return expectedJson; }
    public void setExpectedJson(String expectedJson) { this.expectedJson = expectedJson; }
    public String getActualJson() { return actualJson; }
    public void setActualJson(String actualJson) { this.actualJson = actualJson; }
    public String getFindingsJson() { return findingsJson; }
    public void setFindingsJson(String findingsJson) { this.findingsJson = findingsJson; }
    public Long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(Long latencyMs) { this.latencyMs = latencyMs; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
