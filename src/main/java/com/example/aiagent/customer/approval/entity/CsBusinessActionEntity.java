package com.example.aiagent.customer.approval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 业务动作主表实体，映射 {@code cs_business_action}。
 *
 * <p>这个类是阶段 5.6 Human Approval / pending_action 安全动作链路的「动作主体」。
 * 它记录一次 AI 想执行、但必须先经用户确认或人工审批的有副作用动作，
 * 例如退款、发券、开票、创建售后单。它不直接执行业务动作，
 * 真正的业务执行由 {@code BusinessActionService.execute(...)} 在审批通过后触发。</p>
 *
 * <p>职责边界：
 * 只承载动作的「元数据 + 状态 + 请求/响应快照」，不承载业务规则本身。
 * 业务规则（资格判断、金额上限、券有效期等）仍归各自的业务 Service，
 * 例如 {@code RetailAfterSalesService}。</p>
 *
 * <p>关键状态字段（参见 {@link #actionStatus}）：
 * DRAFT → PENDING_APPROVAL → APPROVED → EXECUTING → SUCCEEDED/FAILED；
 * 中途可能 REJECTED/CANCELLED/EXPIRED。这套状态机决定系统是否可审计、可恢复、可重放。</p>
 *
 * <p>协作对象：
 * {@link CsPendingActionEntity} 通过 {@code business_action_id} 关联到本表，
 * 表示「这个动作当前挂在哪个待审批单上」；
 * {@link CsActionAuditEntity} 同样通过 {@code business_action_id} 关联，
 * 记录动作从创建到执行全过程的不可篡改审计流水。</p>
 */
@TableName(value = "cs_business_action", autoResultMap = true)
public class CsBusinessActionEntity {

    /** 业务动作主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID，所有业务动作必须按租户隔离。 */
    private Long tenantId;

    /** 租户内业务动作编号，例如 ACT-1-20260702120000000。 */
    private String actionNo;

    /** 来源会话 ID，可为空（非会话发起的动作）。 */
    private Long conversationId;

    /** 关联工单 ID，可为空。 */
    private Long ticketId;

    /** 触发动作的 Agent Run ID，可为空（手动创建的动作）。 */
    private Long agentRunId;

    /**
     * 动作类型。
     * 阶段 5.6 支持：CREATE_AFTER_SALES、ISSUE_COUPON、CREATE_INVOICE。
     * DDL 预留：REFUND、RETURN_REQUEST、APPOINTMENT_CANCEL、CLAIM_SUBMIT、NOTIFICATION_SEND。
     */
    private String actionType;

    /**
     * 动作状态枚举：
     * DRAFT、PENDING_APPROVAL、APPROVED、EXECUTING、SUCCEEDED、FAILED、REJECTED、CANCELLED、EXPIRED。
     * 这个字段是 pending_action 链路的核心，每次推进都必须写审计。
     */
    private String actionStatus;

    /**
     * 动作风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。
     * 风险等级决定是否需要人工审批（见 BusinessActionService 的风险规则）。
     */
    private String riskLevel;

    /** 是否需要人工审批。true 时用户单次确认无效，必须走 supervisor approve。 */
    private Boolean requiresApproval;

    /** 动作请求快照（JSONB），保存创建时的入参，便于审计回放和恢复执行。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String requestPayload;

    /** 动作响应快照（JSONB），执行成功后写入业务返回值。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String responsePayload;

    /** 动作失败原因，FAILED 时写入。 */
    private String errorMessage;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
    private LocalDateTime updatedAt;

    /** 创建动作的操作人 ID，可为空（AI 创建时暂不记录）。 */
    private Long createdBy;

    /** 最后更新动作的操作人 ID。 */
    private Long updatedBy;

    /** 链路追踪 ID，串联日志和审计。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getActionNo() { return actionNo; }
    public void setActionNo(String actionNo) { this.actionNo = actionNo; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public Long getAgentRunId() { return agentRunId; }
    public void setAgentRunId(Long agentRunId) { this.agentRunId = agentRunId; }
    public String getActionType() { return actionType; }
    public void setActionType(String actionType) { this.actionType = actionType; }
    public String getActionStatus() { return actionStatus; }
    public void setActionStatus(String actionStatus) { this.actionStatus = actionStatus; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public Boolean getRequiresApproval() { return requiresApproval; }
    public void setRequiresApproval(Boolean requiresApproval) { this.requiresApproval = requiresApproval; }
    public String getRequestPayload() { return requestPayload; }
    public void setRequestPayload(String requestPayload) { this.requestPayload = requestPayload; }
    public String getResponsePayload() { return responsePayload; }
    public void setResponsePayload(String responsePayload) { this.responsePayload = responsePayload; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public Long getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(Long updatedBy) { this.updatedBy = updatedBy; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
