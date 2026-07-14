package com.example.aiagent.customer.rag.dto.retrieval;

import java.time.LocalDateTime;

/**
 * 客服知识库 chunk 索引投影。
 *
 * <p>这个 DTO 是从 PostgreSQL 查询出来、准备写入 Elasticsearch 的扁平化记录。
 * 它不是数据库实体，也不是接口响应；它存在的原因是 ES 索引需要同时包含 chunk、document、
 * document_version、knowledge_space 的字段，直接复用任一单表 Entity 都不够。</p>
 */
public class CsKnowledgeChunkIndexRecord {

    /** chunk 主键，也是 ES 文档 ID 的核心部分。 */
    private Long chunkId;

    /** 所属租户 ID，ES 查询必须过滤该字段，防止跨租户召回。 */
    private Long tenantId;

    /** 知识空间 ID，ES 查询必须过滤该字段，防止不同知识库混召回。 */
    private Long knowledgeSpaceId;

    /** 文档 ID，用于 citation 和索引重建时按文档定位。 */
    private Long documentId;

    /** 文档版本 ID，用于保证引用指向回答当时的版本。 */
    private Long documentVersionId;

    /** 文档业务 key，用于排查索引数据来自哪份业务文档。 */
    private String documentKey;

    /** 文档标题，参与 ES 关键词召回并用于 citation 展示。 */
    private String documentTitle;

    /** 文档版本号，便于排查同一文档多版本同步问题。 */
    private Integer versionNo;

    /** 稳定 chunk key，用于跨版本 diff 和索引幂等覆盖。 */
    private String stableChunkKey;

    /** chunk 类型，例如 policy_clause、faq、troubleshooting_step。 */
    private String chunkType;

    /** 章节标题，参与关键词召回并用于引用展示。 */
    private String sectionTitle;

    /** 完整章节路径，参与关键词召回。 */
    private String sectionPath;

    /** 来源起始页，文本导入场景可能为空。 */
    private Integer pageStart;

    /** 来源结束页，文本导入场景可能为空。 */
    private Integer pageEnd;

    /** chunk 正文，是 ES 中文分词和 RAG 上下文的主要内容。 */
    private String contentText;

    /** 内容 hash，用于判断 ES 文档是否和 PG chunk 内容一致。 */
    private String contentHash;

    /** chunk 最后更新时间，写入 ES 便于排查索引滞后。 */
    private LocalDateTime updatedAt;

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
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

    public Long getDocumentId() {
        return documentId;
    }

    public void setDocumentId(Long documentId) {
        this.documentId = documentId;
    }

    public Long getDocumentVersionId() {
        return documentVersionId;
    }

    public void setDocumentVersionId(Long documentVersionId) {
        this.documentVersionId = documentVersionId;
    }

    public String getDocumentKey() {
        return documentKey;
    }

    public void setDocumentKey(String documentKey) {
        this.documentKey = documentKey;
    }

    public String getDocumentTitle() {
        return documentTitle;
    }

    public void setDocumentTitle(String documentTitle) {
        this.documentTitle = documentTitle;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer versionNo) {
        this.versionNo = versionNo;
    }

    public String getStableChunkKey() {
        return stableChunkKey;
    }

    public void setStableChunkKey(String stableChunkKey) {
        this.stableChunkKey = stableChunkKey;
    }

    public String getChunkType() {
        return chunkType;
    }

    public void setChunkType(String chunkType) {
        this.chunkType = chunkType;
    }

    public String getSectionTitle() {
        return sectionTitle;
    }

    public void setSectionTitle(String sectionTitle) {
        this.sectionTitle = sectionTitle;
    }

    public String getSectionPath() {
        return sectionPath;
    }

    public void setSectionPath(String sectionPath) {
        this.sectionPath = sectionPath;
    }

    public Integer getPageStart() {
        return pageStart;
    }

    public void setPageStart(Integer pageStart) {
        this.pageStart = pageStart;
    }

    public Integer getPageEnd() {
        return pageEnd;
    }

    public void setPageEnd(Integer pageEnd) {
        this.pageEnd = pageEnd;
    }

    public String getContentText() {
        return contentText;
    }

    public void setContentText(String contentText) {
        this.contentText = contentText;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
