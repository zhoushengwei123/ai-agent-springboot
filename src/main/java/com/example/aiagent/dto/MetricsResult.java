package com.example.aiagent.dto;

import java.util.List;
import java.util.Set;

/**
 * 单条评测条目的指标结果（步骤 7 新增）。
 *
 * <p>对应评测集里"一个问题"的评测输出：
 * 这个问题检索到了什么、命中了没有、各指标多少。
 * 多个 MetricsResult 聚合成整体评测报告（{@link EvaluationReport}）。
 */
public class MetricsResult {

    /** 对应评测条目 ID。 */
    private Long itemId;

    /** 评测问题。 */
    private String question;

    /** 期望命中的 chunkId 集合（标准答案）。 */
    private Set<Long> expectedChunkIds;

    /** 实际检索/精排返回的 chunkId 列表（有序）。 */
    private List<Long> retrievedChunkIds;

    /** 是否命中（前 topK 里至少有一个在 expected 里）。 */
    private boolean hit;

    /** 第一个命中的排名（从 1 开始，没命中为 0）。 */
    private int rankOfFirstHit;

    /** Recall@K。 */
    private double recallAtK;

    /** Precision@K。 */
    private double precisionAtK;

    /** RR（单条倒数排名）。 */
    private double reciprocalRank;

    /** NDCG@K。 */
    private double ndcgAtK;

    /** 备注（如"开 Rerank"/"关 Rerank"，用于对比场景）。 */
    private String scenario;

    /** 第八阶段新增：最终答案是否通过输出门禁。 */
    private Boolean answerReviewPassed;

    /** 第八阶段新增：答案门禁结论摘要。 */
    private String answerReviewSummary;

    public Long getItemId() { return itemId; }
    public void setItemId(Long itemId) { this.itemId = itemId; }
    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }
    public Set<Long> getExpectedChunkIds() { return expectedChunkIds; }
    public void setExpectedChunkIds(Set<Long> expectedChunkIds) { this.expectedChunkIds = expectedChunkIds; }
    public List<Long> getRetrievedChunkIds() { return retrievedChunkIds; }
    public void setRetrievedChunkIds(List<Long> retrievedChunkIds) { this.retrievedChunkIds = retrievedChunkIds; }
    public boolean isHit() { return hit; }
    public void setHit(boolean hit) { this.hit = hit; }
    public int getRankOfFirstHit() { return rankOfFirstHit; }
    public void setRankOfFirstHit(int rankOfFirstHit) { this.rankOfFirstHit = rankOfFirstHit; }
    public double getRecallAtK() { return recallAtK; }
    public void setRecallAtK(double recallAtK) { this.recallAtK = recallAtK; }
    public double getPrecisionAtK() { return precisionAtK; }
    public void setPrecisionAtK(double precisionAtK) { this.precisionAtK = precisionAtK; }
    public double getReciprocalRank() { return reciprocalRank; }
    public void setReciprocalRank(double reciprocalRank) { this.reciprocalRank = reciprocalRank; }
    public double getNdcgAtK() { return ndcgAtK; }
    public void setNdcgAtK(double ndcgAtK) { this.ndcgAtK = ndcgAtK; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public Boolean getAnswerReviewPassed() { return answerReviewPassed; }
    public void setAnswerReviewPassed(Boolean answerReviewPassed) { this.answerReviewPassed = answerReviewPassed; }
    public String getAnswerReviewSummary() { return answerReviewSummary; }
    public void setAnswerReviewSummary(String answerReviewSummary) { this.answerReviewSummary = answerReviewSummary; }
}
