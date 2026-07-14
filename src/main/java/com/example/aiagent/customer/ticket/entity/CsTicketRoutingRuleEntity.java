package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 工单分流规则实体，映射 {@code cs_ticket_routing_rule}。
 *
 * <p>这个类负责保存租户级自动分流规则，例如高风险投诉进入风险升级队列、售后退款进入订单售后队列。
 * 它不直接执行分流；执行逻辑由 TicketRoutingService 根据规则优先级和工单上下文完成。</p>
 *
 * <p>matchCondition 当前用 JSONB 保存，是为了兼容后续更多条件：intent、riskLevel、sentiment、channelType、
 * customerLevel、businessType 等。阶段 5 先使用规则表的 targetQueueId、targetPriority、targetRiskLevel，
 * 并在 Service 中做确定性匹配。</p>
 */
@TableName(value = "cs_ticket_routing_rule", autoResultMap = true)
public class CsTicketRoutingRuleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String ruleCode;

    private String ruleName;

    private String ruleStatus;

    private Integer priority;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String matchCondition;

    private Long targetQueueId;

    private String targetPriority;

    private String targetRiskLevel;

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

    public String getRuleCode() {
        return ruleCode;
    }

    public void setRuleCode(String ruleCode) {
        this.ruleCode = ruleCode;
    }

    public String getRuleName() {
        return ruleName;
    }

    public void setRuleName(String ruleName) {
        this.ruleName = ruleName;
    }

    public String getRuleStatus() {
        return ruleStatus;
    }

    public void setRuleStatus(String ruleStatus) {
        this.ruleStatus = ruleStatus;
    }

    public Integer getPriority() {
        return priority;
    }

    public void setPriority(Integer priority) {
        this.priority = priority;
    }

    public String getMatchCondition() {
        return matchCondition;
    }

    public void setMatchCondition(String matchCondition) {
        this.matchCondition = matchCondition;
    }

    public Long getTargetQueueId() {
        return targetQueueId;
    }

    public void setTargetQueueId(Long targetQueueId) {
        this.targetQueueId = targetQueueId;
    }

    public String getTargetPriority() {
        return targetPriority;
    }

    public void setTargetPriority(String targetPriority) {
        this.targetPriority = targetPriority;
    }

    public String getTargetRiskLevel() {
        return targetRiskLevel;
    }

    public void setTargetRiskLevel(String targetRiskLevel) {
        this.targetRiskLevel = targetRiskLevel;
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
