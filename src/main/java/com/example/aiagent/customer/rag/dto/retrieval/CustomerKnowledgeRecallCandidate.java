package com.example.aiagent.customer.rag.dto.retrieval;

/**
 * 客服 RAG 统一召回候选。
 *
 * <p>这个 DTO 把 pgvector 结果、Elasticsearch 结果、RRF 融合结果和 Rerank 结果统一成同一种结构。
 * 它不直接对应任何一张表；它是检索链路中的“候选标准格式”。</p>
 *
 * <p>为什么要统一候选格式：
 * 向量召回有 distance，ES 召回有 bm25 score，RRF 有融合分，Rerank 有精排分。
 * 如果每一步都使用不同 DTO，后续 citation、trace、答案生成会出现大量转换代码。
 * 统一格式后，后续 agent/chat 也能直接复用这套候选对象。</p>
 */
public class CustomerKnowledgeRecallCandidate {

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

    /** 向量召回排名，从 1 开始；未被向量召回时为空。 */
    private Integer vectorRank;

    /** 向量相似度，通常为 1 - cosine distance。 */
    private Double vectorScore;

    /** ES 关键词召回排名，从 1 开始；未被关键词召回时为空。 */
    private Integer keywordRank;

    /** ES BM25/phrase 综合分。 */
    private Double keywordScore;

    /** RRF 融合分，融合后排序使用。 */
    private Double rrfScore;

    /** RRF 排名，从 1 开始。 */
    private Integer rrfRank;

    /** Rerank 精排分。 */
    private Double rerankScore;

    /** Rerank 排名，从 1 开始。 */
    private Integer rerankRank;

    /** 最终分数；Rerank 启用时取 rerankScore，否则取 rrfScore。 */
    private Double finalScore;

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

    public Integer getVectorRank() {
        return vectorRank;
    }

    public void setVectorRank(Integer vectorRank) {
        this.vectorRank = vectorRank;
    }

    public Double getVectorScore() {
        return vectorScore;
    }

    public void setVectorScore(Double vectorScore) {
        this.vectorScore = vectorScore;
    }

    public Integer getKeywordRank() {
        return keywordRank;
    }

    public void setKeywordRank(Integer keywordRank) {
        this.keywordRank = keywordRank;
    }

    public Double getKeywordScore() {
        return keywordScore;
    }

    public void setKeywordScore(Double keywordScore) {
        this.keywordScore = keywordScore;
    }

    public Double getRrfScore() {
        return rrfScore;
    }

    public void setRrfScore(Double rrfScore) {
        this.rrfScore = rrfScore;
    }

    public Integer getRrfRank() {
        return rrfRank;
    }

    public void setRrfRank(Integer rrfRank) {
        this.rrfRank = rrfRank;
    }

    public Double getRerankScore() {
        return rerankScore;
    }

    public void setRerankScore(Double rerankScore) {
        this.rerankScore = rerankScore;
    }

    public Integer getRerankRank() {
        return rerankRank;
    }

    public void setRerankRank(Integer rerankRank) {
        this.rerankRank = rerankRank;
    }

    public Double getFinalScore() {
        return finalScore;
    }

    public void setFinalScore(Double finalScore) {
        this.finalScore = finalScore;
    }
}
