package com.example.aiagent.customer.agent.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AgentGraph 全链路评估数据集实体，映射 {@code cs_agent_eval_dataset}。
 *
 * <p><b>职责</b>：表示一组可重复执行的 chatWithGraph 评测样本集合，例如
 * “售后退款回归集 v0.1”“投诉风险压力集 v0.1”。它只保存数据集元信息，具体 query
 * 和期望结果放在 {@link CsAgentEvalItemEntity}。</p>
 *
 * <p><b>为什么要有 version</b>：评估系统的核心价值是回归对比。只有数据集版本固定，
 * 才能回答“这次意图模型/RAG/工具改动后，系统是否比上一个版本退化”。</p>
 */
@TableName("cs_agent_eval_dataset")
public class CsAgentEvalDatasetEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String datasetCode;
    private String version;
    private String name;
    private String description;
    private String domain;
    private String status;
    private Integer itemCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getDatasetCode() { return datasetCode; }
    public void setDatasetCode(String datasetCode) { this.datasetCode = datasetCode; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getItemCount() { return itemCount; }
    public void setItemCount(Integer itemCount) { this.itemCount = itemCount; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
