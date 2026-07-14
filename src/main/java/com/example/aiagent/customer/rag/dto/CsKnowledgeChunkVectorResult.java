package com.example.aiagent.customer.rag.dto;

/**
 * 客服知识库向量检索结果 DTO。
 *
 * <p>这个 DTO 不是数据库实体，而是一次 pgvector 检索返回的投影结果。
 * 它不包含 4000 维 embedding 本身，因为检索后只需要 chunk 正文、来源信息、距离和 citation 所需字段。
 * 返回向量会造成无意义的网络和内存开销。</p>
 */
public class CsKnowledgeChunkVectorResult {

    /** chunk 主键。 */
    private Long chunkId;

    /** 文档主键。 */
    private Long documentId;

    /** 文档版本主键。 */
    private Long documentVersionId;

    /** 文档标题，用于 citation 展示。 */
    private String documentTitle;

    /** chunk 类型。 */
    private String chunkType;

    /** 稳定 chunk key。 */
    private String stableChunkKey;

    /** 章节标题。 */
    private String sectionTitle;

    /** 完整章节路径。 */
    private String sectionPath;

    /** 来源起始页。 */
    private Integer pageStart;

    /** 来源结束页。 */
    private Integer pageEnd;

    /** chunk 正文。 */
    private String contentText;

    /** pgvector 余弦距离；相似度 = 1 - distance。 */
    private Double distance;

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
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

    public String getDocumentTitle() {
        return documentTitle;
    }

    public void setDocumentTitle(String documentTitle) {
        this.documentTitle = documentTitle;
    }

    public String getChunkType() {
        return chunkType;
    }

    public void setChunkType(String chunkType) {
        this.chunkType = chunkType;
    }

    public String getStableChunkKey() {
        return stableChunkKey;
    }

    public void setStableChunkKey(String stableChunkKey) {
        this.stableChunkKey = stableChunkKey;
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

    public Double getDistance() {
        return distance;
    }

    public void setDistance(Double distance) {
        this.distance = distance;
    }
}
