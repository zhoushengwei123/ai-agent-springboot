package com.example.aiagent.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 评测执行请求（步骤 7 新增）。
 *
 * <p>指定"对哪个数据集、跑哪些维度、用多大 topK"来执行评测。
 */
public class EvaluationRequest {

    /**
     * 数据集 ID（必填）。
     * null 表示用内置种子集（source_type=manual 的第一条）。
     */
    private Long datasetId;

    /**
     * 评测维度开关。
     * <ul>
     *   <li>{@code retrieval} —— 跑检索（向量+混合），算 Recall/Precision/MRR/NDCG</li>
     *   <li>{@code rerank} —— 额外对比"开 Rerank"的指标（临时关掉 Rerank 跑一遍，再开着跑一遍）</li>
     *   <li>{@code answer} —— 跑完整 RAG（含 LLM 生成），用 LLM-as-judge 判断答案对错</li>
     * </ul>
     * 至少要开一个，否则无意义。
     */
    private Dimensions dimensions = new Dimensions();

    /**
     * 评测用的 topK（默认 3，和 RAG 实际注入的 topK 一致）。
     */
    @Min(value = 1, message = "topK 不能小于 1")
    private int topK = 3;

    /**
     * 本次评测名称（可选，便于在历史记录里区分）。
     */
    private String runName;

    /**
     * 评测维度配置。
     */
    public static class Dimensions {
        /** 是否评测检索阶段指标。 */
        private boolean retrieval = true;
        /** 是否额外对比"开/关 Rerank"。 */
        private boolean rerank = false;
        /** 是否评测完整 RAG 答案（含 LLM 生成）。 */
        private boolean answer = false;

        public boolean isRetrieval() { return retrieval; }
        public void setRetrieval(boolean retrieval) { this.retrieval = retrieval; }
        public boolean isRerank() { return rerank; }
        public void setRerank(boolean rerank) { this.rerank = rerank; }
        public boolean isAnswer() { return answer; }
        public void setAnswer(boolean answer) { this.answer = answer; }
    }

    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }

    public Dimensions getDimensions() { return dimensions; }
    public void setDimensions(Dimensions dimensions) { this.dimensions = dimensions; }

    public int getTopK() { return topK; }
    public void setTopK(int topK) { this.topK = topK; }

    public String getRunName() { return runName; }
    public void setRunName(String runName) { this.runName = runName; }

    @NotNull
    public List<Long> getDatasetIdAsList() { return datasetId == null ? List.of() : List.of(datasetId); }
}
