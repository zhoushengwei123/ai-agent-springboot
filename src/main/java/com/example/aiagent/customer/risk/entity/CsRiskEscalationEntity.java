package com.example.aiagent.customer.risk.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 风险升级记录实体，映射 {@code cs_risk_escalation}。
 *
 * <p>记录高风险会话/投诉/工单升级给主管/经理/法务的过程。
 * 生命周期：OPEN → ACCEPTED → RESOLVED/CANCELLED。</p>
 */
@TableName(value = "cs_risk_escalation")
public class CsRiskEscalationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private Long riskEventId;
    private Long complaintId;
    private Long ticketId;

    /** 升级别级：SUPERVISOR、MANAGER、LEGAL、REGULATORY。 */
    private String escalationLevel;

    /** 升级处理人 ID。 */
    private Long escalatedTo;

    /** 升级状态：OPEN、ACCEPTED、RESOLVED、CANCELLED。 */
    private String escalationStatus;

    /** 升级原因。 */
    private String escalationReason;

    private LocalDateTime resolvedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getRiskEventId() { return riskEventId; }
    public void setRiskEventId(Long riskEventId) { this.riskEventId = riskEventId; }
    public Long getComplaintId() { return complaintId; }
    public void setComplaintId(Long complaintId) { this.complaintId = complaintId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getEscalationLevel() { return escalationLevel; }
    public void setEscalationLevel(String escalationLevel) { this.escalationLevel = escalationLevel; }
    public Long getEscalatedTo() { return escalatedTo; }
    public void setEscalatedTo(Long escalatedTo) { this.escalatedTo = escalatedTo; }
    public String getEscalationStatus() { return escalationStatus; }
    public void setEscalationStatus(String escalationStatus) { this.escalationStatus = escalationStatus; }
    public String getEscalationReason() { return escalationReason; }
    public void setEscalationReason(String escalationReason) { this.escalationReason = escalationReason; }
    public LocalDateTime getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(LocalDateTime resolvedAt) { this.resolvedAt = resolvedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
