package com.example.aiagent.customer.proactive.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;
import java.time.LocalDateTime;

/**
 * 主动服务触发事件实体，映射 cs_proactive_event。
 * business_ref_type: ORDER / CLAIM / APPOINTMENT。event_status: PENDING / PROCESSED / IGNORED / FAILED。
 */
@TableName(value = "cs_proactive_event", autoResultMap = true)
public class CsProactiveEventEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long ruleId;
    private String eventType;
    private String businessRefType;
    private Long businessRefId;
    private String eventStatus;
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String eventPayload;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getBusinessRefType() { return businessRefType; }
    public void setBusinessRefType(String businessRefType) { this.businessRefType = businessRefType; }
    public Long getBusinessRefId() { return businessRefId; }
    public void setBusinessRefId(Long businessRefId) { this.businessRefId = businessRefId; }
    public String getEventStatus() { return eventStatus; }
    public void setEventStatus(String eventStatus) { this.eventStatus = eventStatus; }
    public String getEventPayload() { return eventPayload; }
    public void setEventPayload(String eventPayload) { this.eventPayload = eventPayload; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
