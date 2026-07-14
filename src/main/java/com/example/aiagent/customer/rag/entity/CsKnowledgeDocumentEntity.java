package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客服知识库文档实体，映射 {@code cs_knowledge_document}。
 *
 * <p>这个类负责文档级主数据：文档属于哪个租户、哪个知识空间、业务 key 是什么、当前 active 版本是谁。
 * 它不保存每个 chunk 的文本，也不保存向量；chunk 和向量分别由 {@link CsKnowledgeChunkEntity}
 * 与 {@link CsKnowledgeChunkEmbeddingEntity} 承担。</p>
 *
 * <p>为什么要分 document 和 document_version：
 * 文档会更新。生产 RAG 不能覆盖旧文档后立刻影响线上问答，而是先导入 STAGING 版本，
 * 等 chunk/embedding/评测通过后再激活为 ACTIVE，失败时可以保留旧版本继续服务。</p>
 */
@TableName(value = "cs_knowledge_document", autoResultMap = true)
public class CsKnowledgeDocumentEntity {

    /** 文档主键，只做内部关联。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 所属知识库空间 ID。 */
    private Long knowledgeSpaceId;

    /** 租户知识空间内稳定文档 key，例如 after_sale_policy_v1。 */
    private String documentKey;

    /** 文档标题，用于 citation 展示。 */
    private String title;

    /** 来源类型：TEXT、MARKDOWN、PDF、WORD、OCR_JSON 等。 */
    private String sourceType;

    /** 来源地址，可以是本地路径、对象存储 URL 或本阶段的 inline:text。 */
    private String sourceUri;

    /** 当前生效版本 ID；为避免循环外键，数据库不强制 FK。 */
    private Long activeVersionId;

    /** 文档状态：DRAFT、PROCESSING、ACTIVE、DISABLED、FAILED。 */
    private String documentStatus;

    /** JSONB 扩展元数据，例如标签、业务线、有效期。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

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

    public Long getKnowledgeSpaceId() {
        return knowledgeSpaceId;
    }

    public void setKnowledgeSpaceId(Long knowledgeSpaceId) {
        this.knowledgeSpaceId = knowledgeSpaceId;
    }

    public String getDocumentKey() {
        return documentKey;
    }

    public void setDocumentKey(String documentKey) {
        this.documentKey = documentKey;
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

    public String getSourceUri() {
        return sourceUri;
    }

    public void setSourceUri(String sourceUri) {
        this.sourceUri = sourceUri;
    }

    public Long getActiveVersionId() {
        return activeVersionId;
    }

    public void setActiveVersionId(Long activeVersionId) {
        this.activeVersionId = activeVersionId;
    }

    public String getDocumentStatus() {
        return documentStatus;
    }

    public void setDocumentStatus(String documentStatus) {
        this.documentStatus = documentStatus;
    }

    public String getMetadata() {
        return metadata;
    }

    public void setMetadata(String metadata) {
        this.metadata = metadata;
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
