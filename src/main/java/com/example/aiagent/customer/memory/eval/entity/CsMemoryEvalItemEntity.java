package com.example.aiagent.customer.memory.eval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.PgLongArrayTypeHandler;

import java.time.LocalDateTime;

/**
 * 客户长期记忆评测条目实体（阶段 I）。
 *
 * <p>映射 {@code cs_memory_eval_item} 表。一条 = 一个评测 query + 它应该命中的
 * memory_event_id 集合（ground truth）。这是算 Recall@K / Precision@K / MRR / NDCG 的基准数据。</p>
 *
 * <p><b>expectedEventIds 用 BIGINT[] 的原因</b>：对齐 {@code cs_memory_recall_log.adopted_ids}
 * 的 TypeHandler 复用（{@link PgLongArrayTypeHandler}），且 Eval 最常用的运算是集合比较
 * （retrievedIds vs expectedIds），PG 原生数组 + GIN 索引比 JSON 存储高效。</p>
 *
 * <p><b>customerId 可空</b>：跨客户评测（如"全局召回质量"）时为 NULL，按 dataset 维度聚合。
 * 单客户评测（如 customer 4996 的召回）时填具体 ID，run 时按客户过滤。</p>
 */
@TableName(value = "cs_memory_eval_item", autoResultMap = true)
public class CsMemoryEvalItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long datasetId;

    private Long tenantId;

    /** 关联客户（可空：跨客户评测时为 NULL）。 */
    private Long customerId;

    /** 评测用自然语言 query（如"我之前那个退货结果怎么样了"）。 */
    private String queryText;

    /**
     * 期望命中的 memory_event_id 数组（基准 ground truth）。
     * 用 BIGINT[] + {@link PgLongArrayTypeHandler}，对齐 recall log 的 adopted_ids。
     */
    @TableField(typeHandler = PgLongArrayTypeHandler.class)
    private Long[] expectedEventIds;

    /** 场景标签（order-query / return-check / business-action / risk-complaint）。 */
    private String scenario;

    /** 备注（如"测试跨会话语义召回"）。 */
    private String note;

    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getQueryText() { return queryText; }
    public void setQueryText(String queryText) { this.queryText = queryText; }
    public Long[] getExpectedEventIds() { return expectedEventIds; }
    public void setExpectedEventIds(Long[] expectedEventIds) { this.expectedEventIds = expectedEventIds; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
