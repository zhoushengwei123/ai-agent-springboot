package com.example.aiagent.customer.approval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 待审批动作实体，映射 {@code cs_pending_action}。
 *
 * <p>这个类是 Human-in-the-loop 的「审批单」。当 AI 想执行一个有副作用的业务动作时，
 * 必须先在 {@link CsBusinessActionEntity} 上创建一个 PENDING_APPROVAL 动作，
 * 并在本表插入一条对应的 PENDING 审批记录，等待用户确认或人工审批。</p>
 *
 * <p>职责边界：
 * 只承载「审批生命周期」（PENDING → APPROVED/REJECTED/EXPIRED/CANCELLED），
 * 不承载业务参数本身。业务参数保存在 {@link CsBusinessActionEntity#requestPayload}，
 * 这样审批单可以聚焦「要不要放行」，业务表聚焦「放行后怎么做」。</p>
 *
 * <p>为什么 business_action 和 pending_action 拆成两张表：
 * 一个 business_action 在生命周期里可能产生多次审批（例如执行失败后重新挂审批），
 * 1:N 的关系让审计流水完整可回放；同时 {@code cs_pending_action} 带过期时间，
 * 让超时扫描器可以独立运行而不影响 business_action 主状态。</p>
 *
 * <p>协作对象：
 * {@link CsBusinessActionEntity} 是它的父记录（ON DELETE CASCADE）；
 * 确认/审批/拒绝接口通过 {@code businessActionId} 找到本表当前 PENDING 单，再推进状态。</p>
 */
@TableName(value = "cs_pending_action")
public class CsPendingActionEntity {

    /** 待审批主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联业务动作 ID（外键，级联删除）。 */
    private Long businessActionId;

    /** 触发审批的 Agent Run ID，可为空。 */
    private Long agentRunId;

    /**
     * 审批状态枚举：PENDING、APPROVED、REJECTED、EXPIRED、CANCELLED。
     * 一个 business_action 同一时刻只允许有一条 PENDING 单。
     */
    private String approvalStatus;

    /** 需要审批的原因，给审批人看的中文说明。 */
    private String approvalReason;

    /** 审批发起人 ID，通常等于发起动作的 customer 或 AI 标识。 */
    private Long requestedBy;

    /** 审批人 ID（用户自助确认时等于 requestedBy，人工审批时是 supervisor）。 */
    private Long approvedBy;

    /** 审批时间。 */
    private LocalDateTime approvedAt;

    /** 审批过期时间；超过该时间的 PENDING 单会被扫描器置为 EXPIRED。 */
    private LocalDateTime expiresAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
    private LocalDateTime updatedAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getBusinessActionId() { return businessActionId; }
    public void setBusinessActionId(Long businessActionId) { this.businessActionId = businessActionId; }
    public Long getAgentRunId() { return agentRunId; }
    public void setAgentRunId(Long agentRunId) { this.agentRunId = agentRunId; }
    public String getApprovalStatus() { return approvalStatus; }
    public void setApprovalStatus(String approvalStatus) { this.approvalStatus = approvalStatus; }
    public String getApprovalReason() { return approvalReason; }
    public void setApprovalReason(String approvalReason) { this.approvalReason = approvalReason; }
    public Long getRequestedBy() { return requestedBy; }
    public void setRequestedBy(Long requestedBy) { this.requestedBy = requestedBy; }
    public Long getApprovedBy() { return approvedBy; }
    public void setApprovedBy(Long approvedBy) { this.approvedBy = approvedBy; }
    public LocalDateTime getApprovedAt() { return approvedAt; }
    public void setApprovedAt(LocalDateTime approvedAt) { this.approvedAt = approvedAt; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
