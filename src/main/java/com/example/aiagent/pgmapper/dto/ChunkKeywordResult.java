package com.example.aiagent.pgmapper.dto;

/**
 * PostgreSQL 全文检索返回的一条候选结果。
 */
public class ChunkKeywordResult {

    /** chunk 主键，用来和向量检索结果做去重融合。 */
    private Long id;

    /** chunk 原文，用来注入 RAG Prompt。 */
    private String content;

    /** 来源描述，用来展示引用来源。 */
    private String source;

    /** chunk 在原文中的顺序，用来辅助调试。 */
    private Integer chunkIndex;

    /** PostgreSQL ts_rank_cd 算出来的关键词相关性分数。 */
    private double keywordScore;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Integer getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(Integer chunkIndex) { this.chunkIndex = chunkIndex; }
    public double getKeywordScore() { return keywordScore; }
    public void setKeywordScore(double keywordScore) { this.keywordScore = keywordScore; }
}
