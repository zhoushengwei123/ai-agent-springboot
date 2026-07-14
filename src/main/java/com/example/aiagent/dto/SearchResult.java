package com.example.aiagent.dto;

/**
 * 向量检索结果。
 *
 * 表示一个 chunk 和用户问题的相似度。
 * 检索完成后，会把相似度最高的 topK 个结果注入 Prompt。
 */
public class SearchResult {

    private Long chunkId;
    private String content;
    private String source;
    private double similarity;
    private int chunkIndex;

    public SearchResult(Long chunkId, String content, String source, double similarity, int chunkIndex) {
        this.chunkId = chunkId;
        this.content = content;
        this.source = source;
        this.similarity = similarity;
        this.chunkIndex = chunkIndex;
    }

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public double getSimilarity() {
        return similarity;
    }

    public void setSimilarity(double similarity) {
        this.similarity = similarity;
    }

    public int getChunkIndex() {
        return chunkIndex;
    }

    public void setChunkIndex(int chunkIndex) {
        this.chunkIndex = chunkIndex;
    }
}
