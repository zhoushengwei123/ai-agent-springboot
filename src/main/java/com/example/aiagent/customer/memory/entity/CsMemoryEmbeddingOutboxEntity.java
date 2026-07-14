package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 客户长期记忆 embedding Outbox 实体，映射 {@code cs_memory_embedding_outbox}（阶段 H 起）。
 *
 * <p><b>职责</b>：记录“某条长期记忆事件需要生成向量”这件事。阶段 H 之前，
 * {@code CustomerAgentEventMemoryService.insertEvent} 会同步调用 embedding 服务；阶段 H 之后，
 * 写入事件时只投递一条 outbox，真正生成向量交给异步处理。</p>
 *
 * <p><b>阶段 K 关键变化（双轨并存）</b>：</p>
 * <ul>
 *   <li><b>阶段 H</b>：写入只投递 outbox，{@code MemoryEmbeddingOutboxService.processDue}
 *       手动 worker 轮询表 + 手写指数退避状态机生成向量。代码保留作双轨对照。</li>
 *   <li><b>阶段 K</b>：投递链路升级为 Kafka。
 *       Polling Publisher 扫 PENDING+{@code kafka_published_at IS NULL} 投递到 Kafka topic，
 *       @KafkaListener 消费消息生成向量，失败由 Spring Kafka 的 DefaultErrorHandler
 *       + ExponentialBackOffWithMaxRetries + DLT 处理（语义对齐阶段 H）。</li>
 * </ul>
 *
 * <p><b>双阶段状态机（阶段 K）</b>：</p>
 * <ul>
 *   <li>{@code outbox_status}：embedding 构建阶段
 *       PENDING（待处理） → DONE（向量已完成） / FAILED（超过最大重试）。
 *       由 @KafkaListener（Consumer）推进。</li>
 *   <li>{@code kafka_published_at}：Kafka 投递阶段（与 outbox_status 正交）
 *       NULL（未投递） → 非 NULL（已投递）。
 *       由 Polling Publisher（Publisher）推进。</li>
 * </ul>
 * 两个阶段职责分离：Publisher 只关心 kafka_published_at，Consumer 只关心 outbox_status。
 */
@TableName(value = "cs_memory_embedding_outbox")
public class CsMemoryEmbeddingOutboxEntity {

    /** Outbox 主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联长期记忆事件 ID；事件删除时数据库会级联删除 outbox。 */
    private Long memoryEventId;

    /** 目标 embedding 模型名。 */
    private String embeddingModel;

    /** embedding 构建状态：PENDING、PROCESSING、RETRYABLE、DONE、FAILED。由 Consumer 推进。 */
    private String outboxStatus;

    /** 已重试次数。 */
    private Integer retryCount;

    /** 最大重试次数。 */
    private Integer maxRetries;

    /** 下次允许处理时间。 */
    private LocalDateTime nextRetryAt;

    /** Worker 领取任务时间。 */
    private LocalDateTime lockedAt;

    /** Worker 标识。 */
    private String lockedBy;

    /** 最近一次失败原因。 */
    private String lastError;

    /** 成功或最终失败时间。 */
    private LocalDateTime processedAt;

    /**
     * 阶段 K 新增：Polling Publisher 成功发送到 Kafka 的时间戳。
     * NULL=未投递；非 NULL=已投递。与 outboxStatus 正交（publish 阶段 vs consume 阶段）。
     */
    private LocalDateTime kafkaPublishedAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 更新时间。 */
    private LocalDateTime updatedAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getMemoryEventId() { return memoryEventId; }
    public void setMemoryEventId(Long memoryEventId) { this.memoryEventId = memoryEventId; }
    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }
    public String getOutboxStatus() { return outboxStatus; }
    public void setOutboxStatus(String outboxStatus) { this.outboxStatus = outboxStatus; }
    public Integer getRetryCount() { return retryCount; }
    public void setRetryCount(Integer retryCount) { this.retryCount = retryCount; }
    public Integer getMaxRetries() { return maxRetries; }
    public void setMaxRetries(Integer maxRetries) { this.maxRetries = maxRetries; }
    public LocalDateTime getNextRetryAt() { return nextRetryAt; }
    public void setNextRetryAt(LocalDateTime nextRetryAt) { this.nextRetryAt = nextRetryAt; }
    public LocalDateTime getLockedAt() { return lockedAt; }
    public void setLockedAt(LocalDateTime lockedAt) { this.lockedAt = lockedAt; }
    public String getLockedBy() { return lockedBy; }
    public void setLockedBy(String lockedBy) { this.lockedBy = lockedBy; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public LocalDateTime getProcessedAt() { return processedAt; }
    public void setProcessedAt(LocalDateTime processedAt) { this.processedAt = processedAt; }
    public LocalDateTime getKafkaPublishedAt() { return kafkaPublishedAt; }
    public void setKafkaPublishedAt(LocalDateTime kafkaPublishedAt) { this.kafkaPublishedAt = kafkaPublishedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
