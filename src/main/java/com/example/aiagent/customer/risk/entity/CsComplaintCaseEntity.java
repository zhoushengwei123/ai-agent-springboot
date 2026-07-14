package com.example.aiagent.customer.risk.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 投诉案件实体，映射 {@code cs_complaint_case}。
 *
 * <p>当风险检测识别到 HIGH/CRITICAL 风险时，自动创建一条投诉案件，
 * 承接投诉的完整生命周期：OPEN → INVESTIGATING → ESCALATED → RESOLVED → CLOSED。</p>
 */
@TableName(value = "cs_complaint_case", autoResultMap = true)
public class CsComplaintCaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 租户内投诉案件号。 */
    private String complaintNo;

    private Long customerId;
    private Long conversationId;
    private Long ticketId;

    /** 投诉渠道：CHAT、PHONE、REGULATOR、SOCIAL_MEDIA、LEGAL。 */
    private String complaintChannel;

    /** 投诉类型：SERVICE、REFUND、QUALITY、PRIVACY、LEGAL_THREAT、REGULATORY。 */
    private String complaintType;

    /** 投诉状态：OPEN、INVESTIGATING、ESCALATED、RESOLVED、CLOSED。 */
    private String complaintStatus;

    private String riskLevel;
    private String complaintSummary;
    private String resolutionSummary;
    private Long escalatedTo;
    private LocalDateTime escalatedAt;
    private LocalDateTime resolvedAt;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getComplaintNo() { return complaintNo; }
    public void setComplaintNo(String complaintNo) { this.complaintNo = complaintNo; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getComplaintChannel() { return complaintChannel; }
    public void setComplaintChannel(String complaintChannel) { this.complaintChannel = complaintChannel; }
    public String getComplaintType() { return complaintType; }
    public void setComplaintType(String complaintType) { this.complaintType = complaintType; }
    public String getComplaintStatus() { return complaintStatus; }
    public void setComplaintStatus(String complaintStatus) { this.complaintStatus = complaintStatus; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public String getComplaintSummary() { return complaintSummary; }
    public void setComplaintSummary(String complaintSummary) { this.complaintSummary = complaintSummary; }
    public String getResolutionSummary() { return resolutionSummary; }
    public void setResolutionSummary(String resolutionSummary) { this.resolutionSummary = resolutionSummary; }
    public Long getEscalatedTo() { return escalatedTo; }
    public void setEscalatedTo(Long escalatedTo) { this.escalatedTo = escalatedTo; }
    public LocalDateTime getEscalatedAt() { return escalatedAt; }
    public void setEscalatedAt(LocalDateTime escalatedAt) { this.escalatedAt = escalatedAt; }
    public LocalDateTime getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(LocalDateTime resolvedAt) { this.resolvedAt = resolvedAt; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
