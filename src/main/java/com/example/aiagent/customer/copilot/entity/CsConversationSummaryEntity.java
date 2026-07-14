package com.example.aiagent.customer.copilot.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 会话摘要实体，映射 {@code cs_conversation_summary}。
 *
 * <p>这个表保存 AI 或人工生成的阶段性会话总结，服务 Copilot、转人工、质检和复盘。
 * Copilot 生成的摘要用 {@code summaryType=AUTO}、{@code createdByType=AI}。</p>
 */
@TableName(value = "cs_conversation_summary", autoResultMap = true)
public class CsConversationSummaryEntity {

    /** 摘要主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 会话 ID。 */
    private Long conversationId;

    /** 摘要类型：AUTO、MANUAL、HANDOFF、CLOSING。 */
    private String summaryType;

    /** 摘要正文。 */
    private String summaryText;

    /** 关键意图 JSON 数组。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String keyIntents;

    /** 风险摘要。 */
    private String riskSummary;

    /** 创建者类型：AI、AGENT、SYSTEM。 */
    private String createdByType;

    /** 创建人 ID。 */
    private Long createdBy;

    /** 摘要创建时间。 */
    private LocalDateTime createdAt;

    /** 摘要生成链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public String getSummaryType() { return summaryType; }
    public void setSummaryType(String summaryType) { this.summaryType = summaryType; }
    public String getSummaryText() { return summaryText; }
    public void setSummaryText(String summaryText) { this.summaryText = summaryText; }
    public String getKeyIntents() { return keyIntents; }
    public void setKeyIntents(String keyIntents) { this.keyIntents = keyIntents; }
    public String getRiskSummary() { return riskSummary; }
    public void setRiskSummary(String riskSummary) { this.riskSummary = riskSummary; }
    public String getCreatedByType() { return createdByType; }
    public void setCreatedByType(String createdByType) { this.createdByType = createdByType; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
