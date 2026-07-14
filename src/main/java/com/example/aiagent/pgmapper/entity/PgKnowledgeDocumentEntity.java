package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 知识库文档实体（PostgreSQL 版）。
 *
 * 对应 PostgreSQL 的 knowledge_document 表。
 * 在 pgmapper 包下，由 AiAgentApplication 的 @MapperScan 扫描，连到 PostgreSQL。
 */
@TableName(value = "knowledge_document", autoResultMap = true)
public class PgKnowledgeDocumentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String title;
    private String sourceType;
    private String fileHash;
    private String filePath;
    private Long fileSize;
    private String mimeType;
    private String status;
    private String errorMessage;
    private Integer chunkCount;

    /**
     * JSONB 元数据。
     *
     * PostgreSQL 的 jsonb 列类型严格，不接受普通 String。
     * 必须用 JsonbTypeHandler 把 String 转成 PGobject(type=jsonb)。
     * autoResultMap = true 让 MyBatis-Plus 在查询时也走 TypeHandler。
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public String getFileHash() { return fileHash; }
    public void setFileHash(String fileHash) { this.fileHash = fileHash; }
    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }
    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }
    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Integer getChunkCount() { return chunkCount; }
    public void setChunkCount(Integer chunkCount) { this.chunkCount = chunkCount; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
