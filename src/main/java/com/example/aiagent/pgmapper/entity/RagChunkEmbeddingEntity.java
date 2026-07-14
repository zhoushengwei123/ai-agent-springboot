package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * RAG chunk 向量实体。
 *
 * <p>它对应 {@code rag_chunk_embedding} 表。这个实体主要用于普通查询；
 * 真正写入 halfvec 字段时不走 BaseMapper.insert，而是走
 * {@code RagChunkEmbeddingMapper#upsertEmbedding} 的自定义 SQL。</p>
 *
 * <p>原因是 pgvector 的 {@code halfvec} 是 PostgreSQL 扩展类型，
 * MyBatis-Plus 不认识它。如果直接把 Java String 塞进 halfvec 列，
 * PostgreSQL 会报类型不匹配；必须在 SQL 里显式写 {@code #{embedding}::halfvec}。</p>
 */
@TableName("rag_chunk_embedding")
public class RagChunkEmbeddingEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long chunkId;
    private String embeddingModel;
    private Integer embeddingDim;
    private String embedding;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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
