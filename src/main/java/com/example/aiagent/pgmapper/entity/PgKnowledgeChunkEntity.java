package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 知识库文本块实体（PostgreSQL）。
 *
 * 对应 knowledge_chunk 表。
 * 每个文档切分后生成多个 chunk，每个 chunk 独立做 Embedding 后存入此表。
 *
 * 注意：embedding 字段是 halfvec(4000) 类型，
 *       当前步骤（步骤 3）只切分不做 Embedding，所以 embedding 暂时为 null。
 *       步骤 4 会做 Embedding 并填充这个字段。
 */
@TableName("knowledge_chunk")
public class PgKnowledgeChunkEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long documentId;
    private String content;
    private Integer chunkIndex;

    /**
     * 向量字段（pgvector halfvec）。
     * MyBatis-Plus 对 pgvector 原生类型不支持，步骤 4 会用自定义 SQL 处理。
     * 当前步骤（步骤 3）插入时不设置这个字段（保持 null）。
     */
    private String embedding;  // 实际是 halfvec，但 Java 侧先用 String 占位

    private String source;
    private String metadata;
    private Integer charCount;
    private String status;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDocumentId() { return documentId; }
    public void setDocumentId(Long documentId) { this.documentId = documentId; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Integer getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(Integer chunkIndex) { this.chunkIndex = chunkIndex; }
    public String getEmbedding() { return embedding; }
    public void setEmbedding(String embedding) { this.embedding = embedding; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public Integer getCharCount() { return charCount; }
    public void setCharCount(Integer charCount) { this.charCount = charCount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
