package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 工单分流日志实体，映射 {@code cs_ticket_routing_log}。
 *
 * <p>这个类负责保存每次自动分流的输入和输出。
 * 它不替代 {@code cs_ticket_event}：routing_log 偏“算法/规则解释”，ticket_event 偏“业务生命周期审计”。</p>
 *
 * <p>阶段 5 分流完成后会写入 inputJson、routingResult、matchedRuleId、routedQueueId、routedAgentId。
 * 后续面试或排障时可以直接解释：为什么这个工单进入投诉队列、为什么分给某个客服。</p>
 */
@TableName(value = "cs_ticket_routing_log", autoResultMap = true)
public class CsTicketRoutingLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long ticketId;

    private Long conversationId;

    private Long matchedRuleId;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String inputJson;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String routingResult;

    private Long routedQueueId;

    private Long routedAgentId;

    private String routingStatus;

    private LocalDateTime createdAt;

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

    public Long getConversationId() {
        return conversationId;
    }

    public void setConversationId(Long conversationId) {
        this.conversationId = conversationId;
    }

    public Long getMatchedRuleId() {
        return matchedRuleId;
    }

    public void setMatchedRuleId(Long matchedRuleId) {
        this.matchedRuleId = matchedRuleId;
    }

    public String getInputJson() {
        return inputJson;
    }

    public void setInputJson(String inputJson) {
        this.inputJson = inputJson;
    }

    public String getRoutingResult() {
        return routingResult;
    }

    public void setRoutingResult(String routingResult) {
        this.routingResult = routingResult;
    }

    public Long getRoutedQueueId() {
        return routedQueueId;
    }

    public void setRoutedQueueId(Long routedQueueId) {
        this.routedQueueId = routedQueueId;
    }

    public Long getRoutedAgentId() {
        return routedAgentId;
    }

    public void setRoutedAgentId(Long routedAgentId) {
        this.routedAgentId = routedAgentId;
    }

    public String getRoutingStatus() {
        return routingStatus;
    }

    public void setRoutingStatus(String routingStatus) {
        this.routingStatus = routingStatus;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }
}
