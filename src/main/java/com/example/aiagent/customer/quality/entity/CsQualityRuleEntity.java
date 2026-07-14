package com.example.aiagent.customer.quality.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 质检规则实体，映射 {@code cs_quality_rule}。
 *
 * <p>定义违规话术、无引用、未解决、态度差等质检规则。
 * rule_type：WRONG_ANSWER/NO_CITATION/BAD_ATTITUDE/UNRESOLVED/POLICY_VIOLATION（+ RAG_CITATION/RESOLUTION/RISK）。
 * severity：LOW/MEDIUM/HIGH/CRITICAL。score_penalty：命中时扣分。</p>
 */
@TableName(value = "cs_quality_rule", autoResultMap = true)
public class CsQualityRuleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    private String ruleCode;
    private String ruleName;
    private String ruleType;
    private String ruleStatus;
    private String severity;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String conditionJson;

    private BigDecimal scorePenalty;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getRuleCode() { return ruleCode; }
    public void setRuleCode(String ruleCode) { this.ruleCode = ruleCode; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }
    public String getRuleType() { return ruleType; }
    public void setRuleType(String ruleType) { this.ruleType = ruleType; }
    public String getRuleStatus() { return ruleStatus; }
    public void setRuleStatus(String ruleStatus) { this.ruleStatus = ruleStatus; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getConditionJson() { return conditionJson; }
    public void setConditionJson(String conditionJson) { this.conditionJson = conditionJson; }
    public BigDecimal getScorePenalty() { return scorePenalty; }
    public void setScorePenalty(BigDecimal scorePenalty) { this.scorePenalty = scorePenalty; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
