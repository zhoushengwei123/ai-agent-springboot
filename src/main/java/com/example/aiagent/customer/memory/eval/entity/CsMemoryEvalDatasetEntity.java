package com.example.aiagent.customer.memory.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 客户长期记忆评测数据集实体（阶段 I）。
 *
 * <p>映射 {@code cs_memory_eval_dataset} 表。一个数据集 = 一组评测条目（query + 期望事件 id）的集合。
 * 数据集本身不存评测内容，只存元信息（名称、描述、来源、条目数），条目在
 * {@link CsMemoryEvalItemEntity}。</p>
 *
 * <p><b>和 RAG 的 evaluation_dataset 区别</b>：并行存在，不复用。RAG 的数据集是 chunkId 语义，
 * 记忆的数据集是 eventId 语义，字段含义不同；且「手写版只增不删」原则下不该动已上线的 RAG 表。</p>
 *
 * <p><b>source_type 取值</b>：</p>
 * <ul>
 *   <li>{@code manual}：人工写死；</li>
 *   <li>{@code llm-generated}：LLM 基于 seed 事件生成（阶段 I 主要方式）；</li>
 *   <li>{@code uploaded}：JSON 上传（未来扩展）。</li>
 * </ul>
 */
@TableName(value = "cs_memory_eval_dataset", autoResultMap = true)
public class CsMemoryEvalDatasetEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String name;

    private String description;

    /** manual / llm-generated / uploaded。 */
    private String sourceType;

    /** 条目数冗余字段（避免每次 count）。 */
    private Integer itemCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public Integer getItemCount() { return itemCount; }
    public void setItemCount(Integer itemCount) { this.itemCount = itemCount; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
