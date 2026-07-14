package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 工单 SLA 实体，映射 {@code cs_ticket_sla}。
 *
 * <p>这个类负责保存工单时效承诺，例如首次响应截止时间、解决截止时间、升级截止时间。
 * 它不负责计算目标队列；目标队列由分流服务决定，SLA 截止时间基于队列默认时长和工单风险等级生成。</p>
 *
 * <p>阶段 5 自动分流会至少创建 FIRST_RESPONSE 和 RESOLUTION 两类 SLA。
 * 这样后续客服工作台可以按 dueAt 排序，监控任务也能扫描 RUNNING 且超时的记录。</p>
 */
@TableName("cs_ticket_sla")
public class CsTicketSlaEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long ticketId;

    private String slaType;

    private String slaStatus;

    private LocalDateTime dueAt;

    private LocalDateTime metAt;

    private LocalDateTime breachedAt;

    private Integer breachMinutes;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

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

    public String getSlaType() {
        return slaType;
    }

    public void setSlaType(String slaType) {
        this.slaType = slaType;
    }

    public String getSlaStatus() {
        return slaStatus;
    }

    public void setSlaStatus(String slaStatus) {
        this.slaStatus = slaStatus;
    }

    public LocalDateTime getDueAt() {
        return dueAt;
    }

    public void setDueAt(LocalDateTime dueAt) {
        this.dueAt = dueAt;
    }

    public LocalDateTime getMetAt() {
        return metAt;
    }

    public void setMetAt(LocalDateTime metAt) {
        this.metAt = metAt;
    }

    public LocalDateTime getBreachedAt() {
        return breachedAt;
    }

    public void setBreachedAt(LocalDateTime breachedAt) {
        this.breachedAt = breachedAt;
    }

    public Integer getBreachMinutes() {
        return breachMinutes;
    }

    public void setBreachMinutes(Integer breachMinutes) {
        this.breachMinutes = breachMinutes;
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

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }
}
