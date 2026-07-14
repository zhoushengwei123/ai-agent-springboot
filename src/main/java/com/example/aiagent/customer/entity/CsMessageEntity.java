package com.example.aiagent.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 产品化客服消息实体，映射 {@code cs_message}。
 *
 * <p>这个类负责保存会话中的一条消息，包括用户消息、AI 消息、人工客服消息和系统事件。
 * 它不负责判断消息是否命中风险，也不负责生成回复；这些逻辑后续由意图识别、RAG、Copilot 或 Workflow 完成。
 * 它与 {@link CsConversationEntity} 协作：消息写入后需要同步会话的 {@code lastMessageAt}，保证会话列表排序正确。</p>
 */
@TableName(value = "cs_message", autoResultMap = true)
public class CsMessageEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long conversationId;

    private String senderType;

    private Long senderId;

    private String messageType;

    private String contentText;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String contentJson;

    private Boolean llmGenerated;

    private String riskLevel;

    private String intentCode;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    private LocalDateTime createdAt;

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

    public Long getConversationId() {
        return conversationId;
    }

    public void setConversationId(Long conversationId) {
        this.conversationId = conversationId;
    }

    public String getSenderType() {
        return senderType;
    }

    public void setSenderType(String senderType) {
        this.senderType = senderType;
    }

    public Long getSenderId() {
        return senderId;
    }

    public void setSenderId(Long senderId) {
        this.senderId = senderId;
    }

    public String getMessageType() {
        return messageType;
    }

    public void setMessageType(String messageType) {
        this.messageType = messageType;
    }

    public String getContentText() {
        return contentText;
    }

    public void setContentText(String contentText) {
        this.contentText = contentText;
    }

    public String getContentJson() {
        return contentJson;
    }

    public void setContentJson(String contentJson) {
        this.contentJson = contentJson;
    }

    public Boolean getLlmGenerated() {
        return llmGenerated;
    }

    public void setLlmGenerated(Boolean llmGenerated) {
        this.llmGenerated = llmGenerated;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public void setRiskLevel(String riskLevel) {
        this.riskLevel = riskLevel;
    }

    public String getIntentCode() {
        return intentCode;
    }

    public void setIntentCode(String intentCode) {
        this.intentCode = intentCode;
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
}
