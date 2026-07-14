package com.example.aiagent.customer.approval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 业务动作审计实体，映射 {@code cs_action_audit}。
 *
 * <p>这个类是不可篡改的审计流水表，记录每个 business_action 从 CREATED、APPROVAL_REQUESTED、
 * APPROVED/REJECTED、EXECUTED 到 FAILED/CANCELLED 的全部状态变迁。
 * 它是阶段 5.6「可审计、可回放」目标的核心载体。</p>
 *
 * <p>职责边界：
 * 只追加不修改。任何一次状态推进都必须追加一条审计，而不是 UPDATE 已有记录。
 * 这样即使有人事后改了 business_action.actionStatus，审计流水也能还原真实历史。</p>
 *
 * <p>协作对象：
 * {@link CsBusinessActionEntity} 是它的父记录（ON DELETE CASCADE）；
 * {@code BusinessActionService} 在每个状态变迁点调用 {@code recordAudit(...)} 追加一条。</p>
 */
@TableName(value = "cs_action_audit", autoResultMap = true)
public class CsActionAuditEntity {

    /** 审计主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联业务动作 ID（外键，级联删除）。 */
    private Long businessActionId;

    /**
     * 审计类型枚举：
     * CREATED、APPROVAL_REQUESTED、APPROVED、REJECTED、EXECUTED、FAILED、CANCELLED、EXPIRED。
     */
    private String auditType;

    /**
     * 操作人类型枚举：AI、AGENT、SUPERVISOR、SYSTEM。
     * AI=模型发起，AGENT=人工客服，SUPERVISOR=主管审批，SYSTEM=超时扫描等系统任务。
     */
    private String operatorType;

    /** 操作人 ID，可为空（SYSTEM 时无具体操作人）。 */
    private Long operatorId;

    /** 审计摘要，人可读的一句话说明。 */
    private String auditSummary;

    /** 审计 JSON 快照，保存该次变迁发生时的关键上下文。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String auditPayload;

    /** 审计时间。 */
    private LocalDateTime createdAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getBusinessActionId() { return businessActionId; }
    public void setBusinessActionId(Long businessActionId) { this.businessActionId = businessActionId; }
    public String getAuditType() { return auditType; }
    public void setAuditType(String auditType) { this.auditType = auditType; }
    public String getOperatorType() { return operatorType; }
    public void setOperatorType(String operatorType) { this.operatorType = operatorType; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
    public String getAuditSummary() { return auditSummary; }
    public void setAuditSummary(String auditSummary) { this.auditSummary = auditSummary; }
    public String getAuditPayload() { return auditPayload; }
    public void setAuditPayload(String auditPayload) { this.auditPayload = auditPayload; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
