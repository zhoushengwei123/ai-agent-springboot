package com.example.aiagent.customer.risk.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 风险规则实体，映射 {@code cs_risk_rule}。
 *
 * <p>这个表定义租户级风险识别规则（关键词或正则模式）。
 * 阶段 7 的 RiskAssessmentService 会加载 ACTIVE 规则补充 RuleBasedIntentRouter 的硬编码关键词。</p>
 */
@TableName(value = "cs_risk_rule", autoResultMap = true)
public class CsRiskRuleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 租户内规则编码。 */
    private String ruleCode;

    /** 规则名称。 */
    private String ruleName;

    /** 规则状态：ACTIVE、DISABLED。 */
    private String ruleStatus;

    /** 风险类型。 */
    private String riskType;

    /** 命中后的风险等级。 */
    private String riskLevel;

    /** 文本匹配模式（关键词管道分隔，或正则）。 */
    private String matchPattern;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String matchJson;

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
    public String getRuleStatus() { return ruleStatus; }
    public void setRuleStatus(String ruleStatus) { this.ruleStatus = ruleStatus; }
    public String getRiskType() { return riskType; }
    public void setRiskType(String riskType) { this.riskType = riskType; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public String getMatchPattern() { return matchPattern; }
    public void setMatchPattern(String matchPattern) { this.matchPattern = matchPattern; }
    public String getMatchJson() { return matchJson; }
    public void setMatchJson(String matchJson) { this.matchJson = matchJson; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
