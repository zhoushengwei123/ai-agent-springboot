package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 客服知识库文档版本实体，映射 {@code cs_knowledge_document_version}。
 *
 * <p>这个类负责记录一次文档导入版本，包括源内容 hash、解析器、状态、chunk 数和 embedding 数。
 * 它不保存 chunk 正文；chunk 正文放在 {@link CsKnowledgeChunkEntity}。
 * 它和 {@link CsKnowledgeDocumentEntity} 协作，通过 document.activeVersionId 指向当前线上版本。</p>
 *
 * <p>为什么版本状态必须存在：
 * 文档导入可能失败，embedding 也可能部分失败。生产系统不能让失败版本直接影响线上问答，
 * 所以先进入 STAGING，全部处理完成后再切 ACTIVE。</p>
 */
@TableName("cs_knowledge_document_version")
public class CsKnowledgeDocumentVersionEntity {

    /** 版本主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 文档 ID。 */
    private Long documentId;

    /** 文档版本号，从 1 递增。 */
    private Integer versionNo;

    /** 源内容 SHA-256，用于判断文档内容是否变化。 */
    private String sourceHash;

    /** 解析器名称，例如 INLINE_TEXT、Tika、PaddleOCR-VL。 */
    private String parserName;

    /** 解析器版本。 */
    private String parserVersion;

    /** 版本状态：STAGING、ACTIVE、FAILED、ARCHIVED。 */
    private String versionStatus;

    /** 当前版本 chunk 数。 */
    private Integer chunkCount;

    /** 当前版本成功生成向量的 chunk 数。 */
    private Integer embeddingCount;

    /** 激活时间。 */
    private LocalDateTime activatedAt;

    /** 导入失败原因。 */
    private String errorMessage;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
    private LocalDateTime updatedAt;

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

    public Long getDocumentId() {
        return documentId;
    }

    public void setDocumentId(Long documentId) {
        this.documentId = documentId;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer versionNo) {
        this.versionNo = versionNo;
    }

    public String getSourceHash() {
        return sourceHash;
    }

    public void setSourceHash(String sourceHash) {
        this.sourceHash = sourceHash;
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

    public String getVersionStatus() {
        return versionStatus;
    }

    public void setVersionStatus(String versionStatus) {
        this.versionStatus = versionStatus;
    }

    public Integer getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(Integer chunkCount) {
        this.chunkCount = chunkCount;
    }

    public Integer getEmbeddingCount() {
        return embeddingCount;
    }

    public void setEmbeddingCount(Integer embeddingCount) {
        this.embeddingCount = embeddingCount;
    }

    public LocalDateTime getActivatedAt() {
        return activatedAt;
    }

    public void setActivatedAt(LocalDateTime activatedAt) {
        this.activatedAt = activatedAt;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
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
