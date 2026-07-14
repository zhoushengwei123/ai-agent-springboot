package com.example.aiagent.dto;

import java.util.List;

/**
 * 评测整体报告（步骤 7 新增）。
 *
 * <p>一次评测（一个 dataset + 一组维度开关）的完整产出：
 * <ul>
 *   <li>整体指标（对所有条目的指标取平均）</li>
 *   <li>逐条明细（每个问题的 MetricsResult）</li>
 *   <li>对比场景（如果开了 rerank 维度，会有"开 vs 关"两组指标）</li>
 * </ul>
 */
public class EvaluationReport {

    /** 本次评测执行记录 ID（evaluation_run.id）。 */
    private Long runId;

    /** 数据集 ID。 */
    private Long datasetId;

    /** 数据集名称。 */
    private String datasetName;

    /** 评测名称。 */
    private String runName;

    /** topK。 */
    private int topK;

    /** 评测条目数。 */
    private int itemCount;

    /** 整体指标（默认场景，通常是"开 Rerank"或纯检索）。 */
    private OverallMetrics overall;

    /**
     * 对比场景（当 dimensions.rerank=true 时填充）。
     * key = "rerank-off" / "rerank-on"，value = 该场景下的整体指标。
     * 前端用这个画"开/关 Rerank 的 MRR 对比柱状图"。
     */
    private java.util.Map<String, OverallMetrics> comparison;

    /** 逐条明细。 */
    private List<MetricsResult> itemDetails;

    /** 总耗时（毫秒）。 */
    private long costMs;

    /** 默认场景标签（如 "rerank-on" / "rerank-off" / "retrieval-only"）。 */
    private String scenario;

    /**
     * 整体指标（对所有条目取平均）。
     */
    public static class OverallMetrics {
        /** 平均 Recall@K。 */
        private double avgRecallAtK;
        /** 平均 Precision@K。 */
        private double avgPrecisionAtK;
        /** MRR（所有条目 RR 的平均）。 */
        private double mrr;
        /** 平均 NDCG@K。 */
        private double avgNdcgAtK;
        /** 命中率（hit 的条目数 / 总条目数）。 */
        private double hitRate;
        /** 第八阶段新增：最终答案通过输出门禁的比例。 */
        private double answerPassRate;

        public double getAvgRecallAtK() { return avgRecallAtK; }
        public void setAvgRecallAtK(double avgRecallAtK) { this.avgRecallAtK = avgRecallAtK; }
        public double getAvgPrecisionAtK() { return avgPrecisionAtK; }
        public void setAvgPrecisionAtK(double avgPrecisionAtK) { this.avgPrecisionAtK = avgPrecisionAtK; }
        public double getMrr() { return mrr; }
        public void setMrr(double mrr) { this.mrr = mrr; }
        public double getAvgNdcgAtK() { return avgNdcgAtK; }
        public void setAvgNdcgAtK(double avgNdcgAtK) { this.avgNdcgAtK = avgNdcgAtK; }
        public double getHitRate() { return hitRate; }
        public void setHitRate(double hitRate) { this.hitRate = hitRate; }
        public double getAnswerPassRate() { return answerPassRate; }
        public void setAnswerPassRate(double answerPassRate) { this.answerPassRate = answerPassRate; }
    }

    public Long getRunId() { return runId; }
    public void setRunId(Long runId) { this.runId = runId; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public String getDatasetName() { return datasetName; }
    public void setDatasetName(String datasetName) { this.datasetName = datasetName; }
    public String getRunName() { return runName; }
    public void setRunName(String runName) { this.runName = runName; }
    public int getTopK() { return topK; }
    public void setTopK(int topK) { this.topK = topK; }
    public int getItemCount() { return itemCount; }
    public void setItemCount(int itemCount) { this.itemCount = itemCount; }
    public OverallMetrics getOverall() { return overall; }
    public void setOverall(OverallMetrics overall) { this.overall = overall; }
    public java.util.Map<String, OverallMetrics> getComparison() { return comparison; }
    public void setComparison(java.util.Map<String, OverallMetrics> comparison) { this.comparison = comparison; }
    public List<MetricsResult> getItemDetails() { return itemDetails; }
    public void setItemDetails(List<MetricsResult> itemDetails) { this.itemDetails = itemDetails; }
    public long getCostMs() { return costMs; }
    public void setCostMs(long costMs) { this.costMs = costMs; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
}
