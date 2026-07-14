package com.example.aiagent.customer.copilot.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 客服 Copilot 建议实体，映射 {@code cs_copilot_suggestion}。
 *
 * <p>这个表是阶段 6 Copilot 所有 AI 建议的统一落地点。
 * 通过 {@link #suggestionType} 区分建议类型（REPLY/SUMMARY/NEXT_ACTION/REWRITE/KNOWLEDGE_REFERENCE），
 * 通过 {@link #suggestionStatus} 跟踪建议生命周期（GENERATED→ACCEPTED/EDITED/REJECTED/EXPIRED）。</p>
 *
 * <p>它不负责生成建议的逻辑（那是 {@code CopilotService} 的职责），
 * 只承载建议的元数据、正文、引用来源和状态。</p>
 */
@TableName(value = "cs_copilot_suggestion", autoResultMap = true)
public class CsCopilotSuggestionEntity {

    /** 建议主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联会话 ID，可为空（纯工单场景）。 */
    private Long conversationId;

    /** 关联工单 ID，可为空（纯会话场景）。 */
    private Long ticketId;

    /** 接收建议的客服 ID，可为空。 */
    private Long agentId;

    /** 建议类型：REPLY、SUMMARY、NEXT_ACTION、REWRITE、KNOWLEDGE_REFERENCE。 */
    private String suggestionType;

    /** 建议正文。 */
    private String suggestionText;

    /** 建议引用来源 JSON（知识库 citation 等）。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String citationJson;

    /** 建议置信度，0-1。 */
    private BigDecimal confidence;

    /** 建议状态：GENERATED、ACCEPTED、EDITED、REJECTED、EXPIRED。 */
    private String suggestionStatus;

    /** 建议生成时间。 */
    private LocalDateTime createdAt;

    /** 建议生成链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public Long getAgentId() { return agentId; }
    public void setAgentId(Long agentId) { this.agentId = agentId; }
    public String getSuggestionType() { return suggestionType; }
    public void setSuggestionType(String suggestionType) { this.suggestionType = suggestionType; }
    public String getSuggestionText() { return suggestionText; }
    public void setSuggestionText(String suggestionText) { this.suggestionText = suggestionText; }
    public String getCitationJson() { return citationJson; }
    public void setCitationJson(String citationJson) { this.citationJson = citationJson; }
    public BigDecimal getConfidence() { return confidence; }
    public void setConfidence(BigDecimal confidence) { this.confidence = confidence; }
    public String getSuggestionStatus() { return suggestionStatus; }
    public void setSuggestionStatus(String suggestionStatus) { this.suggestionStatus = suggestionStatus; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
