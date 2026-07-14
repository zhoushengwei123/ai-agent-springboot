package com.example.aiagent.customer.quality.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 知识库缺口实体，映射 {@code cs_knowledge_gap}。
 *
 * <p>记录 RAG 无答案、低置信度、答案错误等需要补知识的问题。
 * gap_type：NO_HIT/LOW_CONFIDENCE/WRONG_ANSWER/NO_CITATION。
 * gap_status：OPEN/ASSIGNED/RESOLVED/IGNORED。</p>
 */
@TableName(value = "cs_knowledge_gap")
public class CsKnowledgeGapEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String gapNo;
    private Long conversationId;
    private Long ticketId;
    private String userQuery;
    private String gapType;
    private String gapStatus;
    private String suggestedTopic;
    private Long assignedTo;
    private LocalDateTime resolvedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getGapNo() { return gapNo; }
    public void setGapNo(String gapNo) { this.gapNo = gapNo; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getUserQuery() { return userQuery; }
    public void setUserQuery(String userQuery) { this.userQuery = userQuery; }
    public String getGapType() { return gapType; }
    public void setGapType(String gapType) { this.gapType = gapType; }
    public String getGapStatus() { return gapStatus; }
    public void setGapStatus(String gapStatus) { this.gapStatus = gapStatus; }
    public String getSuggestedTopic() { return suggestedTopic; }
    public void setSuggestedTopic(String suggestedTopic) { this.suggestedTopic = suggestedTopic; }
    public Long getAssignedTo() { return assignedTo; }
    public void setAssignedTo(Long assignedTo) { this.assignedTo = assignedTo; }
    public LocalDateTime getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(LocalDateTime resolvedAt) { this.resolvedAt = resolvedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
