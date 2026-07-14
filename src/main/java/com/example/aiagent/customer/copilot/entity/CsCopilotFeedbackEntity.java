package com.example.aiagent.customer.copilot.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 客服 Copilot 反馈实体，映射 {@code cs_copilot_feedback}。
 *
 * <p>这个表记录客服对 Copilot 建议的反馈（ACCEPTED/EDITED/REJECTED）。
 * 反馈闭环的核心价值：EDITED 的 {@code editedText} 是后续优化 prompt 的金标准数据，
 * REJECTED 的 {@code feedbackReason} 帮助识别 Copilot 的系统性弱点。</p>
 */
@TableName(value = "cs_copilot_feedback")
public class CsCopilotFeedbackEntity {

    /** 反馈主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联的 Copilot 建议 ID。 */
    private Long suggestionId;

    /** 反馈客服 ID。 */
    private Long agentId;

    /** 反馈类型：ACCEPTED、EDITED、REJECTED。 */
    private String feedbackType;

    /** 客服编辑后的文本（EDITED 时有值）。 */
    private String editedText;

    /** 拒绝或修改原因。 */
    private String feedbackReason;

    /** 反馈时间。 */
    private LocalDateTime createdAt;

    /** 反馈链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getSuggestionId() { return suggestionId; }
    public void setSuggestionId(Long suggestionId) { this.suggestionId = suggestionId; }
    public Long getAgentId() { return agentId; }
    public void setAgentId(Long agentId) { this.agentId = agentId; }
    public String getFeedbackType() { return feedbackType; }
    public void setFeedbackType(String feedbackType) { this.feedbackType = feedbackType; }
    public String getEditedText() { return editedText; }
    public void setEditedText(String editedText) { this.editedText = editedText; }
    public String getFeedbackReason() { return feedbackReason; }
    public void setFeedbackReason(String feedbackReason) { this.feedbackReason = feedbackReason; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
