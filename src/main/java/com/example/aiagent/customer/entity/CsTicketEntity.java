package com.example.aiagent.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 产品化工单实体，映射 {@code cs_ticket}。
 *
 * <p>这个类负责表示客服问题被沉淀为可跟进工单后的“主状态快照”，例如工单类型、当前状态、
 * 当前优先级、当前风险等级、当前分配队列、当前分配客服和 SLA 截止时间。</p>
 *
 * <p>它不负责保存完整处理过程。生产级工单不能只靠主表覆盖更新，否则无法审计“谁在什么时间把工单从
 * OPEN 分配到 ASSIGNED”。因此阶段 5 会让它与 {@code cs_ticket_event}、{@code cs_ticket_assignment}
 * 和 {@code cs_ticket_sla} 协作：主表保存当前快照，事件表保存历史流水，分配表保存每次分派，SLA 表保存时限。</p>
 *
 * <p>为什么设计成主表 + 流水表：客服工作台列表查询需要快照字段，审计回放需要事件流水。
 * 如果所有内容都塞进主表，审计不可追；如果所有内容都只放事件表，列表查询又会非常低效。</p>
 */
@TableName(value = "cs_ticket", autoResultMap = true)
public class CsTicketEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String ticketNo;

    private Long customerId;

    private Long conversationId;

    private String ticketType;

    private String ticketStatus;

    private String priority;

    private String riskLevel;

    private String sentiment;

    private Long assignedQueueId;

    private Long assignedAgentId;

    private String title;

    private String description;

    private LocalDateTime slaDueAt;

    private LocalDateTime firstResponseDueAt;

    private LocalDateTime firstResponseAt;

    private Boolean escalated;

    private LocalDateTime escalatedAt;

    private LocalDateTime resolvedAt;

    private LocalDateTime closedAt;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTenantId() {
        return tenantId;
    }

    public void setTenantId(Long tenantId) {
        this.tenantId = tenantId;
    }

    public String getTicketNo() {
        return ticketNo;
    }

    public void setTicketNo(String ticketNo) {
        this.ticketNo = ticketNo;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public void setCustomerId(Long customerId) {
        this.customerId = customerId;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public void setConversationId(Long conversationId) {
        this.conversationId = conversationId;
    }

    public String getTicketType() {
        return ticketType;
    }

    public void setTicketType(String ticketType) {
        this.ticketType = ticketType;
    }

    public String getTicketStatus() {
        return ticketStatus;
    }

    public void setTicketStatus(String ticketStatus) {
        this.ticketStatus = ticketStatus;
    }

    public String getPriority() {
        return priority;
    }

    public void setPriority(String priority) {
        this.priority = priority;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public void setRiskLevel(String riskLevel) {
        this.riskLevel = riskLevel;
    }

    public String getSentiment() {
        return sentiment;
    }

    public void setSentiment(String sentiment) {
        this.sentiment = sentiment;
    }

    public Long getAssignedQueueId() {
        return assignedQueueId;
    }

    public void setAssignedQueueId(Long assignedQueueId) {
        this.assignedQueueId = assignedQueueId;
    }

    public Long getAssignedAgentId() {
        return assignedAgentId;
    }

    public void setAssignedAgentId(Long assignedAgentId) {
        this.assignedAgentId = assignedAgentId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public LocalDateTime getSlaDueAt() {
        return slaDueAt;
    }

    public void setSlaDueAt(LocalDateTime slaDueAt) {
        this.slaDueAt = slaDueAt;
    }

    public LocalDateTime getFirstResponseDueAt() {
        return firstResponseDueAt;
    }

    public void setFirstResponseDueAt(LocalDateTime firstResponseDueAt) {
        this.firstResponseDueAt = firstResponseDueAt;
    }

    public LocalDateTime getFirstResponseAt() {
        return firstResponseAt;
    }

    public void setFirstResponseAt(LocalDateTime firstResponseAt) {
        this.firstResponseAt = firstResponseAt;
    }

    public Boolean getEscalated() {
        return escalated;
    }

    public void setEscalated(Boolean escalated) {
        this.escalated = escalated;
    }

    public LocalDateTime getEscalatedAt() {
        return escalatedAt;
    }

    public void setEscalatedAt(LocalDateTime escalatedAt) {
        this.escalatedAt = escalatedAt;
    }

    public LocalDateTime getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(LocalDateTime resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public LocalDateTime getClosedAt() {
        return closedAt;
    }

    public void setClosedAt(LocalDateTime closedAt) {
        this.closedAt = closedAt;
    }

    public String getMetadata() {
        return metadata;
    }

    public void setMetadata(String metadata) {
        this.metadata = metadata;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
