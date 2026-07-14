package com.example.aiagent.customer.quality.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 客服绩效日统计实体，映射 {@code cs_agent_performance_daily}。
 *
 * <p>按客服和日期统计工单数、响应时间、解决时间、满意度、质检分数、AI 辅助次数。</p>
 */
@TableName(value = "cs_agent_performance_daily")
public class CsAgentPerformanceDailyEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private LocalDate statDate;
    private Long agentId;
    private Integer assignedTicketCount;
    private Integer resolvedTicketCount;
    private Integer avgFirstResponseSeconds;
    private Integer avgResolutionSeconds;
    private BigDecimal csatScore;
    private BigDecimal qualityScore;
    private Integer aiAssistCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public LocalDate getStatDate() { return statDate; }
    public void setStatDate(LocalDate statDate) { this.statDate = statDate; }
    public Long getAgentId() { return agentId; }
    public void setAgentId(Long agentId) { this.agentId = agentId; }
    public Integer getAssignedTicketCount() { return assignedTicketCount; }
    public void setAssignedTicketCount(Integer assignedTicketCount) { this.assignedTicketCount = assignedTicketCount; }
    public Integer getResolvedTicketCount() { return resolvedTicketCount; }
    public void setResolvedTicketCount(Integer resolvedTicketCount) { this.resolvedTicketCount = resolvedTicketCount; }
    public Integer getAvgFirstResponseSeconds() { return avgFirstResponseSeconds; }
    public void setAvgFirstResponseSeconds(Integer avgFirstResponseSeconds) { this.avgFirstResponseSeconds = avgFirstResponseSeconds; }
    public Integer getAvgResolutionSeconds() { return avgResolutionSeconds; }
    public void setAvgResolutionSeconds(Integer avgResolutionSeconds) { this.avgResolutionSeconds = avgResolutionSeconds; }
    public BigDecimal getCsatScore() { return csatScore; }
    public void setCsatScore(BigDecimal csatScore) { this.csatScore = csatScore; }
    public BigDecimal getQualityScore() { return qualityScore; }
    public void setQualityScore(BigDecimal qualityScore) { this.qualityScore = qualityScore; }
    public Integer getAiAssistCount() { return aiAssistCount; }
    public void setAiAssistCount(Integer aiAssistCount) { this.aiAssistCount = aiAssistCount; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
