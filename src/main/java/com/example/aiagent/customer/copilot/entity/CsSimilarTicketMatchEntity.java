package com.example.aiagent.customer.copilot.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 相似工单匹配实体，映射 {@code cs_similar_ticket_match}。
 *
 * <p>这个表记录 Copilot 为当前工单找到的历史相似工单。
 * 匹配逻辑在 {@code CopilotService.findSimilarTickets} 里实现（规则匹配：ticketType + riskLevel），
 * 匹配结果落本表，供客服参考历史解决方案。</p>
 */
@TableName(value = "cs_similar_ticket_match")
public class CsSimilarTicketMatchEntity {

    /** 匹配记录主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 当前工单 ID（源）。 */
    private Long sourceTicketId;

    /** 匹配到的历史工单 ID（目标）。 */
    private Long matchedTicketId;

    /** 相似度分数。 */
    private BigDecimal matchScore;

    /** 匹配原因说明。 */
    private String matchReason;

    /** 匹配时间。 */
    private LocalDateTime createdAt;

    /** 匹配链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getSourceTicketId() { return sourceTicketId; }
    public void setSourceTicketId(Long sourceTicketId) { this.sourceTicketId = sourceTicketId; }
    public Long getMatchedTicketId() { return matchedTicketId; }
    public void setMatchedTicketId(Long matchedTicketId) { this.matchedTicketId = matchedTicketId; }
    public BigDecimal getMatchScore() { return matchScore; }
    public void setMatchScore(BigDecimal matchScore) { this.matchScore = matchScore; }
    public String getMatchReason() { return matchReason; }
    public void setMatchReason(String matchReason) { this.matchReason = matchReason; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
