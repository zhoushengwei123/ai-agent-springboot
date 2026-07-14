package com.example.aiagent.pgmapper.dto;

/**
 * pgvector 相似度检索的单条结果（步骤 4 新增）。
 *
 * <h3>为什么单独建一个 DTO，而不是复用 PgKnowledgeChunkEntity</h3>
 * <ul>
 *   <li>检索结果多了一个 distance 字段（余弦距离），实体里没有</li>
 *   <li>检索 SQL 只 SELECT 了需要的几列（id/content/source/chunk_index/distance），
 *       不包含 embedding（向量太大，没必要在网络上传回来）</li>
 *   <li>职责清晰：实体对应"表的一行"，DTO 对应"一次查询的结果"</li>
 * </ul>
 *
 * <h3>字段说明</h3>
 * <ul>
 *   <li>distance：pgvector {@code <=>} 运算符的结果，余弦<b>距离</b>（0~2）。
 *       注意是距离不是相似度！相似度 = 1 - distance。
 *       转换放在 Java 层做（VectorSearchService），SQL 只返回原始 distance。</li>
 * </ul>
 */
public class ChunkVectorResult {

    private Long id;
    private String content;
    private String source;
    private Integer chunkIndex;

    /**
     * 余弦距离（pgvector {@code <=>} 运算符返回值）。
     * 0 = 完全相同方向，2 = 完全相反方向。
     * 相似度 = 1 - distance。
     */
    private double distance;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Integer getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(Integer chunkIndex) { this.chunkIndex = chunkIndex; }
    public double getDistance() { return distance; }
    public void setDistance(double distance) { this.distance = distance; }
}
