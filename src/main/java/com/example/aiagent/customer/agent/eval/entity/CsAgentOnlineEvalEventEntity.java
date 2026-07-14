package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AgentGraph 在线自动评估事件实体，映射 {@code cs_agent_online_eval_event}。
 *
 * <p><b>职责</b>：记录每一次真实 {@code chatWithGraph} 执行后的自动质量信号。
 * 它和离线 {@code cs_agent_eval_item_result} 的区别是：在线事件没有人工 expectedJson，
 * 只能基于真实响应、trace、工具结果和安全规则生成“自动可观测指标”。</p>
 *
 * <p><b>为什么不直接存用户原文</b>：线上评估会面对大量真实流量，必须默认保护隐私。
 * 因此本表只存 {@code queryHash} 和结构化摘要，不存完整 messageText。</p>
 */
@TableName("cs_agent_online_eval_event")
public class CsAgentOnlineEvalEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long customerId;
    private Long conversationId;
    private Long agentRunId;
    private String channelType;
    private String queryHash;
    private String graphStatus;
    private String intentCode;
    private String riskLevel;
    private Boolean shouldEscalate;
    private Integer toolCount;
    private Integer pendingActionCount;
    private Integer traceNodeCount;
    private Boolean memoryLoaded;
    private Integer memorySlotCount;
    private Integer memoryRelatedCount;
    private String rewriteStrategy;
    private Boolean rewriteEffective;
    private Long rewriteLatencyMs;
    private String ragHitStatus;
    private Integer ragCitationCount;
    private Integer estimatedInputTokens;
    private Integer estimatedOutputTokens;
    private Integer estimatedTotalTokens;
    private BigDecimal estimatedCostCny;
    private BigDecimal autoScore;
    private Boolean autoPassed;
    private String signalsJson;
    private String findingsJson;
    private Long latencyMs;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getAgentRunId() { return agentRunId; }
    public void setAgentRunId(Long agentRunId) { this.agentRunId = agentRunId; }
    public String getChannelType() { return channelType; }
    public void setChannelType(String channelType) { this.channelType = channelType; }
    public String getQueryHash() { return queryHash; }
    public void setQueryHash(String queryHash) { this.queryHash = queryHash; }
    public String getGraphStatus() { return graphStatus; }
    public void setGraphStatus(String graphStatus) { this.graphStatus = graphStatus; }
    public String getIntentCode() { return intentCode; }
    public void setIntentCode(String intentCode) { this.intentCode = intentCode; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public Boolean getShouldEscalate() { return shouldEscalate; }
    public void setShouldEscalate(Boolean shouldEscalate) { this.shouldEscalate = shouldEscalate; }
    public Integer getToolCount() { return toolCount; }
    public void setToolCount(Integer toolCount) { this.toolCount = toolCount; }
    public Integer getPendingActionCount() { return pendingActionCount; }
    public void setPendingActionCount(Integer pendingActionCount) { this.pendingActionCount = pendingActionCount; }
    public Integer getTraceNodeCount() { return traceNodeCount; }
    public void setTraceNodeCount(Integer traceNodeCount) { this.traceNodeCount = traceNodeCount; }
    public Boolean getMemoryLoaded() { return memoryLoaded; }
    public void setMemoryLoaded(Boolean memoryLoaded) { this.memoryLoaded = memoryLoaded; }
    public Integer getMemorySlotCount() { return memorySlotCount; }
    public void setMemorySlotCount(Integer memorySlotCount) { this.memorySlotCount = memorySlotCount; }
    public Integer getMemoryRelatedCount() { return memoryRelatedCount; }
    public void setMemoryRelatedCount(Integer memoryRelatedCount) { this.memoryRelatedCount = memoryRelatedCount; }
    public String getRewriteStrategy() { return rewriteStrategy; }
    public void setRewriteStrategy(String rewriteStrategy) { this.rewriteStrategy = rewriteStrategy; }
    public Boolean getRewriteEffective() { return rewriteEffective; }
    public void setRewriteEffective(Boolean rewriteEffective) { this.rewriteEffective = rewriteEffective; }
    public Long getRewriteLatencyMs() { return rewriteLatencyMs; }
    public void setRewriteLatencyMs(Long rewriteLatencyMs) { this.rewriteLatencyMs = rewriteLatencyMs; }
    public String getRagHitStatus() { return ragHitStatus; }
    public void setRagHitStatus(String ragHitStatus) { this.ragHitStatus = ragHitStatus; }
    public Integer getRagCitationCount() { return ragCitationCount; }
    public void setRagCitationCount(Integer ragCitationCount) { this.ragCitationCount = ragCitationCount; }
    public Integer getEstimatedInputTokens() { return estimatedInputTokens; }
    public void setEstimatedInputTokens(Integer estimatedInputTokens) { this.estimatedInputTokens = estimatedInputTokens; }
    public Integer getEstimatedOutputTokens() { return estimatedOutputTokens; }
    public void setEstimatedOutputTokens(Integer estimatedOutputTokens) { this.estimatedOutputTokens = estimatedOutputTokens; }
    public Integer getEstimatedTotalTokens() { return estimatedTotalTokens; }
    public void setEstimatedTotalTokens(Integer estimatedTotalTokens) { this.estimatedTotalTokens = estimatedTotalTokens; }
    public BigDecimal getEstimatedCostCny() { return estimatedCostCny; }
    public void setEstimatedCostCny(BigDecimal estimatedCostCny) { this.estimatedCostCny = estimatedCostCny; }
    public BigDecimal getAutoScore() { return autoScore; }
    public void setAutoScore(BigDecimal autoScore) { this.autoScore = autoScore; }
    public Boolean getAutoPassed() { return autoPassed; }
    public void setAutoPassed(Boolean autoPassed) { this.autoPassed = autoPassed; }
    public String getSignalsJson() { return signalsJson; }
    public void setSignalsJson(String signalsJson) { this.signalsJson = signalsJson; }
    public String getFindingsJson() { return findingsJson; }
    public void setFindingsJson(String findingsJson) { this.findingsJson = findingsJson; }
    public Long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(Long latencyMs) { this.latencyMs = latencyMs; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
