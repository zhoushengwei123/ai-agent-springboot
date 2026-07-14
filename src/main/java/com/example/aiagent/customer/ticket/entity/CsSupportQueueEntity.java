package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客服队列实体，映射 {@code cs_support_queue}。
 *
 * <p>这个类负责描述“工单应该交给哪一组人处理”，例如订单售后队列、风险升级队列、技术故障队列。
 * 它不负责保存某个工单当前是否分配到该队列；工单当前队列由 {@code cs_ticket.assigned_queue_id} 保存，
 * 分配历史由 {@code cs_ticket_assignment} 保存。</p>
 *
 * <p>阶段 5 自动分流会读取本实体的 {@code queueCode}、{@code queueType}、{@code slaMinutes}，
 * 用于决定目标队列和默认解决 SLA。把 SLA 默认值放到队列表，而不是硬编码在 Service 中，
 * 是为了后续不同租户可以配置不同客服承诺时间。</p>
 */
@TableName(value = "cs_support_queue", autoResultMap = true)
public class CsSupportQueueEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String queueCode;

    private String queueName;

    private String queueType;

    private String queueStatus;

    private Integer slaMinutes;

    private Integer maxConcurrentTickets;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String businessHoursJson;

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

    public String getQueueCode() {
        return queueCode;
    }

    public void setQueueCode(String queueCode) {
        this.queueCode = queueCode;
    }

    public String getQueueName() {
        return queueName;
    }

    public void setQueueName(String queueName) {
        this.queueName = queueName;
    }

    public String getQueueType() {
        return queueType;
    }

    public void setQueueType(String queueType) {
        this.queueType = queueType;
    }

    public String getQueueStatus() {
        return queueStatus;
    }

    public void setQueueStatus(String queueStatus) {
        this.queueStatus = queueStatus;
    }

    public Integer getSlaMinutes() {
        return slaMinutes;
    }

    public void setSlaMinutes(Integer slaMinutes) {
        this.slaMinutes = slaMinutes;
    }

    public Integer getMaxConcurrentTickets() {
        return maxConcurrentTickets;
    }

    public void setMaxConcurrentTickets(Integer maxConcurrentTickets) {
        this.maxConcurrentTickets = maxConcurrentTickets;
    }

    public String getBusinessHoursJson() {
        return businessHoursJson;
    }

    public void setBusinessHoursJson(String businessHoursJson) {
        this.businessHoursJson = businessHoursJson;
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
