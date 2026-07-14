package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客户长期事件记忆向量索引实体，映射 {@code cs_customer_memory_embedding}（阶段 C）。
 *
 * <p><b>职责</b>：给 {@link CsCustomerMemoryEventEntity} 中 importance≥0.4 的事件
 * 建 halfvec(4000) 向量索引，支持跨会话语义召回。</p>
 *
 * <p><b>embedding 字段为什么用 String 占位（不真正承载向量）</b>：
 * 对齐项目 {@code CsKnowledgeChunkEmbeddingEntity} 的设计 ——
 * halfvec 的写入和检索都走自定义 SQL（{@code ::halfvec} 转型 + {@code <=>} 操作符），
 * 不通过 MyBatis-Plus 的 BaseMapper / TypeHandler。实体只用于「记录元数据存在性」，
 * 真正向量读写在 {@code CsCustomerMemoryEventEmbeddingMapper} 的注解 SQL 里。</p>
 *
 * <p><b>选择性 embedding（计划书 §8.6.1）</b>：本表只存 importance≥0.4 的事件的向量。
 * importance<0.4 的事件（如 ORDER_QUERIED=0.3）不进本表，走 SQL 结构化召回。
 * 这样避免高频低价值事件污染向量库、拉低召回质量。</p>
 *
 * <p>注意：本类没显式声明 {@code embedding} 字段（只在 SQL 注解里用），
 * 字段集只含元数据。{@link JsonbTypeHandler} 在本类用不上，import 留作风格统一。</p>
 */
@TableName(value = "cs_customer_memory_embedding", autoResultMap = true)
public class CsCustomerMemoryEventEmbeddingEntity {

    /** 向量索引主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID（多租户隔离边界）。 */
    private Long tenantId;

    /** 关联事件 ID；事件删除时级联删除本行。 */
    private Long memoryEventId;

    /** 生成向量的模型名（如 Qwen3.6-27B-Q3_K_M.gguf）。 */
    private String embeddingModel;

    /** 实际向量维度（4000）。 */
    private Integer embeddingDim;

    /**
     * 向量字符串占位字段。<b>不通过 MyBatis 读写</b>（halfvec 走自定义 SQL）。
     * 保留是为了让 BaseMapper.selectById 等通用方法不报错（实体字段集和表列对齐）。
     * 真正向量写入用 {@code CsCustomerMemoryEventEmbeddingMapper.upsertEmbedding}。
     */
    private String embedding;

    /** 向量首次写入时间。 */
    private LocalDateTime createdAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getMemoryEventId() { return memoryEventId; }
    public void setMemoryEventId(Long memoryEventId) { this.memoryEventId = memoryEventId; }
    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }
    public Integer getEmbeddingDim() { return embeddingDim; }
    public void setEmbeddingDim(Integer embeddingDim) { this.embeddingDim = embeddingDim; }
    public String getEmbedding() { return embedding; }
    public void setEmbedding(String embedding) { this.embedding = embedding; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
