package com.example.aiagent.dto;

/**
 * Rerank 精排候选对象（第五阶段步骤 6 新增）。
 *
 * <p>表示"召回阶段拿到的某个 chunk + 精排阶段给它打的分"。
 * 一个 {@link RerankCandidate} 就是一个 (chunkId, content, 原始分数, Rerank 分数, 排名变化) 的元组。
 *
 * <h3>为什么要记录"排名变化"</h3>
 * Rerank 的核心价值就是"重排"——把召回阶段排得靠后但实际更相关的 chunk 提上来。
 * {@code rankBefore} 是 RRF 融合后的名次，{@code rankAfter} 是 Rerank 后的名次。
 * 前端教学页面用这两个字段画"↑3 / ↓2"的名次升降箭头，直观展示精排的效果。
 *
 * <h3>三个分数的语义区别（重要）</h3>
 * <ul>
 *   <li>{@code originalScore} —— 召回阶段的分数（向量相似度 / 关键词分 / RRF 融合分）</li>
 *   <li>{@code rerankScore} —— 精排阶段 Cross-Encoder/LLM 给的相关性分（0~1）</li>
 *   <li>{@code finalScore} —— 最终用于排序的分。开 Rerank 时 = rerankScore，关 Rerank 时 = originalScore</li>
 * </ul>
 * 这套设计让"开/关 Rerank"在数据层完全统一，前端只用看 finalScore 排序即可。
 */
public class RerankCandidate {

    /** chunk 主键。 */
    private Long chunkId;

    /** chunk 原文（截断后存，避免 trace 太长；Rerank 时也是模型实际看到的文本）。 */
    private String content;

    /** 来源描述（如"员工手册 - 年假"）。 */
    private String source;

    /** chunk 在原文中的顺序。 */
    private int chunkIndex;

    /** 召回阶段的原始分数（向量相似度 / RRF 融合分等）。 */
    private double originalScore;

    /** Rerank 精排后的相关性分数（0~1）。未经过 Rerank 时和 originalScore 相同。 */
    private double rerankScore;

    /** 最终用于排序的分数。开 Rerank = rerankScore；关 Rerank = originalScore。 */
    private double finalScore;

    /** 召回阶段（RRF 融合后）的名次，从 1 开始。 */
    private int rankBefore;

    /** Rerank 后的名次，从 1 开始。 */
    private int rankAfter;

    public RerankCandidate() {}

    /**
     * 常用构造：从召回结果构造，rerankScore/finalScore 暂用 originalScore 占位，
     * RerankService 精排后会回填 rerankScore 并重算 finalScore/rankAfter。
     */
    public RerankCandidate(Long chunkId, String content, String source,
                           int chunkIndex, double originalScore, int rankBefore) {
        this.chunkId = chunkId;
        this.content = content;
        this.source = source;
        this.chunkIndex = chunkIndex;
        this.originalScore = originalScore;
        this.rerankScore = originalScore;   // 占位，精排后覆盖
        this.finalScore = originalScore;    // 占位
        this.rankBefore = rankBefore;
        this.rankAfter = rankBefore;        // 占位
    }

    public Long getChunkId() { return chunkId; }
    public void setChunkId(Long chunkId) { this.chunkId = chunkId; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public int getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(int chunkIndex) { this.chunkIndex = chunkIndex; }

    public double getOriginalScore() { return originalScore; }
    public void setOriginalScore(double originalScore) { this.originalScore = originalScore; }

    public double getRerankScore() { return rerankScore; }
    public void setRerankScore(double rerankScore) { this.rerankScore = rerankScore; }

    public double getFinalScore() { return finalScore; }
    public void setFinalScore(double finalScore) { this.finalScore = finalScore; }

    public int getRankBefore() { return rankBefore; }
    public void setRankBefore(int rankBefore) { this.rankBefore = rankBefore; }

    public int getRankAfter() { return rankAfter; }
    public void setRankAfter(int rankAfter) { this.rankAfter = rankAfter; }

    /**
     * 排名变化 = rankBefore - rankAfter。正值=上升，负值=下降，0=不变。
     * 前端用这个画"↑3 / ↓2"箭头。
     */
    public int getRankChange() {
        return rankBefore - rankAfter;
    }
}
