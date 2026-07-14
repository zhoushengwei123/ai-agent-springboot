package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 工单分配记录实体，映射 {@code cs_ticket_assignment}。
 *
 * <p>这个类负责记录“某个工单在某个时间从哪里分配到哪里”。
 * 它不负责决定分配策略；分配策略由阶段 5 的 TicketRoutingService 完成。</p>
 *
 * <p>为什么需要单独分配表：{@code cs_ticket.assigned_queue_id} 只保存当前队列。
 * 如果工单后续从售后队列转到投诉队列，主表只能看到最后结果；
 * 分配表能保留每一次自动分流、人工转派和升级的完整历史。</p>
 */
@TableName("cs_ticket_assignment")
public class CsTicketAssignmentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long ticketId;

    private Long fromQueueId;

    private Long toQueueId;

    private Long fromAgentId;

    private Long toAgentId;

    private String assignmentType;

    private String assignmentReason;

    private Long assignedBy;

    private LocalDateTime assignedAt;

    private String traceId;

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

    public Long getTicketId() {
        return ticketId;
    }

    public void setTicketId(Long ticketId) {
        this.ticketId = ticketId;
    }

    public Long getFromQueueId() {
        return fromQueueId;
    }

    public void setFromQueueId(Long fromQueueId) {
        this.fromQueueId = fromQueueId;
    }

    public Long getToQueueId() {
        return toQueueId;
    }

    public void setToQueueId(Long toQueueId) {
        this.toQueueId = toQueueId;
    }

    public Long getFromAgentId() {
        return fromAgentId;
    }

    public void setFromAgentId(Long fromAgentId) {
        this.fromAgentId = fromAgentId;
    }

    public Long getToAgentId() {
        return toAgentId;
    }

    public void setToAgentId(Long toAgentId) {
        this.toAgentId = toAgentId;
    }

    public String getAssignmentType() {
        return assignmentType;
    }

    public void setAssignmentType(String assignmentType) {
        this.assignmentType = assignmentType;
    }

    public String getAssignmentReason() {
        return assignmentReason;
    }

    public void setAssignmentReason(String assignmentReason) {
        this.assignmentReason = assignmentReason;
    }

    public Long getAssignedBy() {
        return assignedBy;
    }

    public void setAssignedBy(Long assignedBy) {
        this.assignedBy = assignedBy;
    }

    public LocalDateTime getAssignedAt() {
        return assignedAt;
    }

    public void setAssignedAt(LocalDateTime assignedAt) {
        this.assignedAt = assignedAt;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }
}
