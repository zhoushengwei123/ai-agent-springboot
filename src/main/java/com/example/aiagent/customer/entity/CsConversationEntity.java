package com.example.aiagent.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 产品化客服会话实体，映射 {@code cs_conversation}。
 *
 * <p>这个类负责表示一次客服会话的主状态，例如渠道、当前意图、情绪、风险等级、分配队列和分配客服。
 * 它不负责保存每条消息内容；消息内容由 {@link CsMessageEntity} 承担。
 * 它也不直接调用大模型，后续意图识别、RAG、Copilot 会通过 Service/Workflow 修改该表的状态字段。</p>
 *
 * <p>会话表是阶段 1 的核心，因为后续电商售后、投诉升级、预约、理赔、SaaS 排障都要挂到会话上。
 * 当前先打通基础创建和查询，后续再逐步把 Agent Run、Tool Call、Ticket、Citation 串起来。</p>
 */
@TableName(value = "cs_conversation", autoResultMap = true)
public class CsConversationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String conversationNo;

    private Long customerId;

    private Long channelAccountId;

    private String channelType;

    private String conversationStatus;

    private String currentIntent;

    private String sentiment;

    private String riskLevel;

    private Long assignedQueueId;

    private Long assignedAgentId;

    private LocalDateTime firstResponseAt;

    private LocalDateTime lastMessageAt;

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

    public String getConversationNo() {
        return conversationNo;
    }

    public void setConversationNo(String conversationNo) {
        this.conversationNo = conversationNo;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public void setCustomerId(Long customerId) {
        this.customerId = customerId;
    }

    public Long getChannelAccountId() {
        return channelAccountId;
    }

    public void setChannelAccountId(Long channelAccountId) {
        this.channelAccountId = channelAccountId;
    }

    public String getChannelType() {
        return channelType;
    }

    public void setChannelType(String channelType) {
        this.channelType = channelType;
    }

    public String getConversationStatus() {
        return conversationStatus;
    }

    public void setConversationStatus(String conversationStatus) {
        this.conversationStatus = conversationStatus;
    }

    public String getCurrentIntent() {
        return currentIntent;
    }

    public void setCurrentIntent(String currentIntent) {
        this.currentIntent = currentIntent;
    }

    public String getSentiment() {
        return sentiment;
    }

    public void setSentiment(String sentiment) {
        this.sentiment = sentiment;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public void setRiskLevel(String riskLevel) {
        this.riskLevel = riskLevel;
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

    public LocalDateTime getFirstResponseAt() {
        return firstResponseAt;
    }

    public void setFirstResponseAt(LocalDateTime firstResponseAt) {
        this.firstResponseAt = firstResponseAt;
    }

    public LocalDateTime getLastMessageAt() {
        return lastMessageAt;
    }

    public void setLastMessageAt(LocalDateTime lastMessageAt) {
        this.lastMessageAt = lastMessageAt;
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
