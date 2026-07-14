package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 客服知识库 chunk 向量实体，映射 {@code cs_knowledge_chunk_embedding}。
 *
 * <p>这个类只用于普通字段映射。真正写入 halfvec 和向量检索必须使用 Mapper 自定义 SQL，
 * 因为 MyBatis-Plus 不认识 PostgreSQL pgvector 的 {@code halfvec} 类型和 {@code <=>} 运算符。</p>
 *
 * <p>为什么向量单独建表：
 * 同一 chunk 未来可能用多个 embedding 模型重新向量化。单独建表可以保留不同模型版本，
 * 也避免每次查询 chunk 正文时都把 4000 维向量带回 Java。</p>
 */
@TableName("cs_knowledge_chunk_embedding")
public class CsKnowledgeChunkEmbeddingEntity {

    /** 向量记录主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联 chunk ID。 */
    private Long chunkId;

    /** embedding 模型名。 */
    private String embeddingModel;

    /** 向量维度。 */
    private Integer embeddingDim;

    /** Java 侧占位字段；写入和检索通过自定义 SQL 转成 halfvec。 */
    private String embedding;

    /** 创建时间。 */
    private LocalDateTime createdAt;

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

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public Integer getEmbeddingDim() {
        return embeddingDim;
    }

    public void setEmbeddingDim(Integer embeddingDim) {
        this.embeddingDim = embeddingDim;
    }

    public String getEmbedding() {
        return embedding;
    }

    public void setEmbedding(String embedding) {
        this.embedding = embedding;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
