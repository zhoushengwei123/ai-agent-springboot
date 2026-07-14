package com.example.aiagent.customer.memory.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客户长期记忆评测执行记录实体（阶段 I）。
 *
 * <p>映射 {@code cs_memory_eval_run} 表。一次 run = 对一个数据集跑一遍记忆召回，
 * 算出整体指标（Recall@K / Precision@K / MRR / NDCG / hitRate）+ 逐条明细。</p>
 *
 * <p><b>JSONB 字段语义</b>：</p>
 * <ul>
 *   <li>{@code dimensions}：本次跑了哪些维度快照，形如
 *       {@code {"topK":5,"weights":{"semantic":0.45,"importance":0.25,"recency":0.15,"sourceTrust":0.15}}}。
 *       存快照的目的是让历史 run 可复现——即使 yml 改了，旧 run 的维度仍可查。</li>
 *   <li>{@code overallMetrics}：整体指标 JSON，形如
 *       {@code {"recallAt5":0.8,"precisionAt5":0.6,"mrr":0.75,"ndcgAt5":0.78,"hitRate":0.9}}。</li>
 *   <li>{@code itemDetails}：逐条明细 JSON 数组，每条含
 *       {@code itemId/query/retrievedEventIds/expectedEventIds/hit/rankOfFirstHit/recall/mrr}，
 *       方便排查"哪条 query 召回失败"。</li>
 * </ul>
 *
 * <p><b>和 RAG evaluation_run 的区别</b>：字段结构一致（dimensions/overall_metrics/item_details），
 * 但表独立，避免和 RAG 的 run 混在一起。多租户字段 {@code tenantId} 是 RAG 没有的。</p>
 */
@TableName(value = "cs_memory_eval_run", autoResultMap = true)
public class CsMemoryEvalRunEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long datasetId;

    private Long tenantId;

    private String runName;

    /** 维度快照（topK + 权重等）。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String dimensions;

    private Integer topK;

    private Integer itemCount;

    /** 整体指标 JSON。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String overallMetrics;

    /** 逐条明细 JSON 数组。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String itemDetails;

    private Long costMs;

    /** RUNNING / DONE / FAILED。 */
    private String status;

    private String errorMessage;

    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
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
