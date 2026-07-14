package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 评测执行记录实体（对应 evaluation_run 表）。
 *
 * <p>一次评测的整体结果（指标 + 逐条明细）以 JSONB 存储，
 * 既能持久化又能灵活查询（PG 的 JSONB 支持 ->> 提取字段）。
 */
@TableName(value = "evaluation_run", autoResultMap = true)
public class EvaluationRunEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long datasetId;

    private String runName;

    /** 评测维度开关 JSON：{"retrieval":true,"rerank":true,"answer":false}。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String dimensions;

    private Integer topK;

    private Integer itemCount;

    /** 整体指标 JSON：{"recallAt3","precisionAt3","mrr","ndcgAt3"}。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String overallMetrics;

    /** 逐条明细 JSON 数组。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String itemDetails;

    private Long costMs;

    private String status;

    private String errorMessage;

    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public String getRunName() { return runName; }
    public void setRunName(String runName) { this.runName = runName; }
    public String getDimensions() { return dimensions; }
    public void setDimensions(String dimensions) { this.dimensions = dimensions; }
    public Integer getTopK() { return topK; }
    public void setTopK(Integer topK) { this.topK = topK; }
    public Integer getItemCount() { return itemCount; }
    public void setItemCount(Integer itemCount) { this.itemCount = itemCount; }
    public String getOverallMetrics() { return overallMetrics; }
    public void setOverallMetrics(String overallMetrics) { this.overallMetrics = overallMetrics; }
    public String getItemDetails() { return itemDetails; }
    public void setItemDetails(String itemDetails) { this.itemDetails = itemDetails; }
    public Long getCostMs() { return costMs; }
    public void setCostMs(Long costMs) { this.costMs = costMs; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
