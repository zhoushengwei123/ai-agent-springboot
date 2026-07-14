package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AgentGraph 全链路评估样本实体，映射 {@code cs_agent_eval_item}。
 *
 * <p><b>职责</b>：表示一条“用户 query + 期望链路行为”的评测样本。
 * 一条 item 不只期望最终 answer，还可以在 {@code expectedJson} 中声明意图、工具、
 * 审批、禁用话术等节点级期望。</p>
 *
 * <p><b>设计边界</b>：本实体不直接拆出 expected_intent / expected_tools 等列，
 * 而是统一存 JSON。原因是 AgentGraph 后续节点会持续演进，JSON 可以容纳 memory/rewrite/RAG
 * 等新维度，避免每扩一个评分器就改表。</p>
 */
@TableName("cs_agent_eval_item")
public class CsAgentEvalItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long datasetId;
    private Long tenantId;
    private Long customerId;
    private String conversationSeedJson;
    private String messageText;
    private String orderNo;
    private String scenario;
    private String expectedJson;
    private String tagsJson;
    private String sourceType;
    private String labelQuality;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getConversationSeedJson() { return conversationSeedJson; }
    public void setConversationSeedJson(String conversationSeedJson) { this.conversationSeedJson = conversationSeedJson; }
    public String getMessageText() { return messageText; }
    public void setMessageText(String messageText) { this.messageText = messageText; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public String getExpectedJson() { return expectedJson; }
    public void setExpectedJson(String expectedJson) { this.expectedJson = expectedJson; }
    public String getTagsJson() { return tagsJson; }
    public void setTagsJson(String tagsJson) { this.tagsJson = tagsJson; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public String getLabelQuality() { return labelQuality; }
    public void setLabelQuality(String labelQuality) { this.labelQuality = labelQuality; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
