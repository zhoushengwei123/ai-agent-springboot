package com.example.aiagent.customer.quality.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 质检明细表实体，映射 cs_quality_check_item。issue_type: WRONG_ANSWER/NO_CITATION/BAD_ATTITUDE/UNRESOLVED/POLICY_VIOLATION。 */
@TableName(value = "cs_quality_check_item", autoResultMap = true)
public class CsQualityCheckItemEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long checkRunId;
    private Long conversationId;
    private Long ticketId;
    private Long agentId;
    private BigDecimal qualityScore;
    private String issueType;
    private String issueSummary;
    private String suggestion;
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String detailJson;
    private LocalDateTime createdAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCheckRunId() { return checkRunId; }
    public void setCheckRunId(Long checkRunId) { this.checkRunId = checkRunId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public Long getAgentId() { return agentId; }
    public void setAgentId(Long agentId) { this.agentId = agentId; }
    public BigDecimal getQualityScore() { return qualityScore; }
    public void setQualityScore(BigDecimal qualityScore) { this.qualityScore = qualityScore; }
    public String getIssueType() { return issueType; }
    public void setIssueType(String issueType) { this.issueType = issueType; }
    public String getIssueSummary() { return issueSummary; }
    public void setIssueSummary(String issueSummary) { this.issueSummary = issueSummary; }
    public String getSuggestion() { return suggestion; }
    public void setSuggestion(String suggestion) { this.suggestion = suggestion; }
    public String getDetailJson() { return detailJson; }
    public void setDetailJson(String detailJson) { this.detailJson = detailJson; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
