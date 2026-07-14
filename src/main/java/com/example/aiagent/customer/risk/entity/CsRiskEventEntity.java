package com.example.aiagent.customer.risk.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 风险事件实体，映射 {@code cs_risk_event}。
 *
 * <p>这个表是阶段 7 投诉与舆情升级的「审计核心」。每当风险检测（规则或 LLM）识别到
 * HIGH/CRITICAL 风险时，都会追加一条记录，留下不可篡改的风险判断快照。</p>
 *
 * <p>关键字段：
 * {@code riskSource}（RULE/LLM/MANUAL）标注风险由谁判断的；
 * {@code riskType}（COMPLAINT/ABUSE/LEGAL_THREAT/REGULATORY/FINANCIAL/PRIVACY）标注风险类型；
 * {@code handledStatus}（OPEN/ESCALATED/RESOLVED/IGNORED）跟踪处理状态。</p>
 */
@TableName(value = "cs_risk_event", autoResultMap = true)
public class CsRiskEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long conversationId;
    private Long ticketId;
    private Long messageId;

    /** 风险类型：COMPLAINT、ABUSE、LEGAL_THREAT、REGULATORY、FINANCIAL、PRIVACY。 */
    private String riskType;

    /** 风险等级：LOW、MEDIUM、HIGH、CRITICAL。 */
    private String riskLevel;

    /** 风险来源：RULE、LLM、MANUAL。 */
    private String riskSource;

    /** 风险摘要。 */
    private String riskSummary;

    /** 风险判断详情 JSON。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String riskPayload;

    /** 处理状态：OPEN、ESCALATED、RESOLVED、IGNORED。 */
    private String handledStatus;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public Long getMessageId() { return messageId; }
    public void setMessageId(Long messageId) { this.messageId = messageId; }
    public String getRiskType() { return riskType; }
    public void setRiskType(String riskType) { this.riskType = riskType; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public String getRiskSource() { return riskSource; }
    public void setRiskSource(String riskSource) { this.riskSource = riskSource; }
    public String getRiskSummary() { return riskSummary; }
    public void setRiskSummary(String riskSummary) { this.riskSummary = riskSummary; }
    public String getRiskPayload() { return riskPayload; }
    public void setRiskPayload(String riskPayload) { this.riskPayload = riskPayload; }
    public String getHandledStatus() { return handledStatus; }
    public void setHandledStatus(String handledStatus) { this.handledStatus = handledStatus; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
