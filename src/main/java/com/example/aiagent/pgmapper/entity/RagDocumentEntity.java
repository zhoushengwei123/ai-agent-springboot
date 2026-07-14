package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * RAG 补强阶段的文档主表实体。
 *
 * <p>它对应 {@code rag_document} 表，专门服务于这次“PaddleOCR-VL JSON
 * 接口协议文档入库”链路。项目里已经存在 {@code knowledge_document}，
 * 但那张表承担历史通用知识库上传能力；这里单独建表，是为了把“接口协议类
 * OCR 文档”的字段语义、解析器版本、内容哈希和后续评测隔离出来，避免影响
 * 既有 RAG 功能。</p>
 *
 * <p>这个实体只保存文档级信息，不保存 chunk 文本，也不保存向量。chunk
 * 文本在 {@link RagChunkEntity}，向量在 {@link RagChunkEmbeddingEntity}。
 * 这样拆分的原因是：一个文档会产生多个 chunk，一个 chunk 又可能随 embedding
 * 模型升级生成多份向量，三者生命周期不同，不能混在一张表里。</p>
 */
@TableName("rag_document")
public class RagDocumentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String docKey;
    private String title;
    private String sourceType;
    private String sourcePath;
    private String parserName;
    private String parserVersion;
    private String contentHash;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDocKey() {
        return docKey;
    }

    public void setDocKey(String docKey) {
        this.docKey = docKey;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public void setSourcePath(String sourcePath) {
        this.sourcePath = sourcePath;
    }

    public String getParserName() {
        return parserName;
    }

    public void setParserName(String parserName) {
        this.parserName = parserName;
    }

    public String getParserVersion() {
        return parserVersion;
    }

    public void setParserVersion(String parserVersion) {
        this.parserVersion = parserVersion;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
