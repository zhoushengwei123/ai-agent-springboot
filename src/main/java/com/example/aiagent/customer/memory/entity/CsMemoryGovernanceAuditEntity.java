package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客户长期记忆治理审计实体，映射 {@code cs_memory_governance_audit}（阶段 F 核心）。
 *
 * <p><b>职责</b>：记录长期记忆治理 API 的每一次访问与变更，包括查询、召回日志查看、
 * 软归档、物理删除、HIGH PII 清理、治理批处理、归档恢复等动作。它回答的不是
 * “这条记忆是什么”，而是“谁在什么时候、因为什么原因、对哪些记忆做了什么”。</p>
 *
 * <p><b>为什么需要独立审计表</b>：长期记忆往往包含客户偏好、售后历史、投诉线索甚至 PII。
 * 企业级系统不能只提供 DELETE / LIST 接口，还必须能在合规复盘时证明：
 * 操作人身份、操作原因、外部工单/requestId、请求快照、影响条数和失败/拒绝原因。
 * 因此这张表按“追加流水”设计，不更新历史记录。</p>
 *
 * <p><b>边界</b>：本实体只承载治理动作的审计流水，不参与 Agent 运行时召回；
 * 运行时召回日志由 {@link CsMemoryRecallLogEntity} 承载，长期记忆事实本身由
 * {@link CsCustomerMemoryEventEntity} 承载。</p>
 */
@TableName(value = "cs_memory_governance_audit", autoResultMap = true)
public class CsMemoryGovernanceAuditEntity {

    /** 审计主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID；所有治理审计都必须带租户，避免跨租户排查时混在一起。 */
    private Long tenantId;

    /** 治理动作类型：LIST、LIST_RECALL_LOG、ARCHIVE_OLD、DELETE_CUSTOMER、PURGE_HIGH_PII、RUN_GOVERNANCE、RESTORE 等。 */
    private String actionType;

    /** 动作状态：SUCCESS=执行成功，FAILED=执行中异常，DENIED=权限/参数校验拒绝。 */
    private String actionStatus;

    /** 治理目标类型：CUSTOMER、CONVERSATION、TENANT、AUDIT_LOG。 */
    private String targetType;

    /** 目标客户 ID；租户级批处理或审计日志查询时可为空，具体目标放入 requestJson。 */
    private Long targetCustomerId;

    /** 操作人 ID；当前阶段由请求参数传入，后续接 Spring Security 后可从登录态获取。 */
    private Long operatorId;

    /** 操作人角色；当前阶段是权限占位字段，Controller/Service 只做最小白名单校验。 */
    private String operatorRole;

    /** 操作原因；查询/删除/归档等动作都要求填写，保证“为什么看/为什么删”可追溯。 */
    private String reason;

    /** 外部请求 ID，可关联前端操作、工单、审批单或链路追踪。 */
    private String requestId;

    /**
     * 请求参数快照 JSON。
     *
     * <p>例如 delete 会记录 {@code confirm=true/customerId=...}，list 会记录 {@code limit=...}。
     * 使用 JSONB 是为了后续不用改表就能扩展 confirmationCode、ticketNo、ipAddress 等字段。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String requestJson;

    /** 影响条数：查询返回条数、归档条数、删除条数；DENIED/FAILED 通常为 0。 */
    private Integer affectedCount;

    /** 失败或拒绝原因；SUCCESS 时为空。 */
    private String errorMessage;

    /** 审计发生时间。 */
    private LocalDateTime createdAt;

    /** 链路追踪 ID；当前阶段复用 requestId，后续接入 Trace/MDC 后可填真实 traceId。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getActionType() { return actionType; }
    public void setActionType(String actionType) { this.actionType = actionType; }
    public String getActionStatus() { return actionStatus; }
    public void setActionStatus(String actionStatus) { this.actionStatus = actionStatus; }
    public String getTargetType() { return targetType; }
    public void setTargetType(String targetType) { this.targetType = targetType; }
    public Long getTargetCustomerId() { return targetCustomerId; }
    public void setTargetCustomerId(Long targetCustomerId) { this.targetCustomerId = targetCustomerId; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
    public String getOperatorRole() { return operatorRole; }
    public void setOperatorRole(String operatorRole) { this.operatorRole = operatorRole; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getRequestJson() { return requestJson; }
    public void setRequestJson(String requestJson) { this.requestJson = requestJson; }
    public Integer getAffectedCount() { return affectedCount; }
    public void setAffectedCount(Integer affectedCount) { this.affectedCount = affectedCount; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
