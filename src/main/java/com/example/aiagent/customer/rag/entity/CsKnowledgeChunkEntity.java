package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客服知识库 chunk 实体，映射 {@code cs_knowledge_chunk}。
 *
 * <p>这个类负责保存可检索的最小知识单元，包括稳定 chunk key、章节信息、页码、正文、内容 hash 和状态。
 * 它不保存向量；向量单独放在 {@link CsKnowledgeChunkEmbeddingEntity}，因为同一 chunk 未来可能有多个 embedding 模型。</p>
 *
 * <p>stableChunkKey 和 contentHash 的区别：
 * stableChunkKey 描述“这个位置/语义单元是谁”，版本间应尽量稳定；
 * contentHash 描述“这段内容是否变化”。二者配合才能做文档更新 diff。</p>
 */
@TableName(value = "cs_knowledge_chunk", autoResultMap = true)
public class CsKnowledgeChunkEntity {

    /** chunk 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 文档 ID。 */
    private Long documentId;

    /** 文档版本 ID。 */
    private Long documentVersionId;

    /** 稳定 chunk key，不包含内容 hash，用于跨版本 diff。 */
    private String stableChunkKey;

    /** chunk 类型：faq、policy_clause、section_text、troubleshooting_step 等。 */
    private String chunkType;

    /** 章节编号。 */
    private String sectionNo;

    /** 章节标题。 */
    private String sectionTitle;

    /** 完整章节路径。 */
    private String sectionPath;

    /** 来源起始页，本阶段 inline text 可为空。 */
    private Integer pageStart;

    /** 来源结束页，本阶段 inline text 可为空。 */
    private Integer pageEnd;

    /** 给 embedding 和模型上下文使用的规范化文本。 */
    private String contentText;

    /** 原始结构化内容，本阶段保存导入行号、段落号等。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String contentRaw;

    /** chunk 内容 hash，用于判断同一 stable key 下内容是否变化。 */
    private String contentHash;

    /** chunk 状态：STAGING、ACTIVE、DISABLED、DELETED。 */
    private String chunkStatus;

    /** JSONB 扩展元数据，例如标签、权限、导入策略。 */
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

    public String getSectionNo() {
        return sectionNo;
    }

    public void setSectionNo(String sectionNo) {
        this.sectionNo = sectionNo;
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

    public String getContentRaw() {
        return contentRaw;
    }

    public void setContentRaw(String contentRaw) {
        this.contentRaw = contentRaw;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public String getChunkStatus() {
        return chunkStatus;
    }

    public void setChunkStatus(String chunkStatus) {
        this.chunkStatus = chunkStatus;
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
