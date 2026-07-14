package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 客户长期事件记忆实体，映射 {@code cs_customer_memory_event}（阶段 B 核心）。
 *
 * <p><b>职责边界</b>：保存客户在客服过程中发生的「可验证重要业务事件」，
 * 包括业务动作执行（BUSINESS_ACTION_EXECUTED）、工单升级（HIGH_RISK_COMPLAINT）、
 * 订单查询（ORDER_QUERIED）、退款资格检查（RETURN_ELIGIBILITY_CHECKED）等。
 * 跨会话累积，作为客户长期记忆沉淀，服务阶段 C 的跨会话语义召回。</p>
 *
 * <p><b>和 {@link CsConversationMemoryEntity} 的区别</b>（最易混淆的两张记忆表）：</p>
 * <ul>
 *   <li>{@link CsConversationMemoryEntity}：会话级状态，一个会话一行 upsert，存当前槽位（activeOrderNo）。</li>
 *   <li>本表：事件流，append-only（每事件一行），存历史发生的业务事件，按时间累积。</li>
 * </ul>
 *
 * <p><b>写入门禁</b>（对齐计划书 §6）：只写「业务系统/工具/审批/工单的可验证产物」，
 * 不写模型猜测。本表所有写入点的数据来源都是确定性业务产物（BusinessActionExecutor 落库结果、
 * TicketEscalation 建单结果、ToolExecution 工具调用结果），不是模型生成的。</p>
 *
 * <p><b>治理字段</b>（区别于普通业务表的核心）：confidence/importance/pii_level/source_type/expires_at
 * 让每条记忆都可审计、可过滤、可衰减。confidence 按 source_type 默认（BUSINESS_ACTION=1.0、
 * TOOL_RESULT=0.95）；importance 决定阶段 C 是否生成 embedding（≥0.4 才向量化）。</p>
 *
 * <p><b>阶段 G PII 约定</b>：写入前由 {@code MemoryPiiSanitizer} 脱敏。若命中手机号、身份证、
 * 银行卡、详细地址等高敏 PII，{@code content} 存 masked 文本，{@code contentJson} 只存 masked/hash，
 * {@code piiLevel=HIGH}，并写入 {@code expiresAt} 供治理任务物理清理。</p>
 *
 * <p><b>持久化约定</b>（对齐项目其它实体）：</p>
 * <ul>
 *   <li>{@code @TableName(autoResultMap = true)} 必加，否则 {@link JsonbTypeHandler} 不生效。</li>
 *   <li>{@code contentJson} 用 String + {@link JsonbTypeHandler}，序列化交给 Service 层 ObjectMapper。</li>
 *   <li>{@code confidence}/{@code importance} 用 {@link BigDecimal}，对应 DECIMAL(5,4)，无需 TypeHandler。</li>
 *   <li>{@code customerId}/{@code conversationId} 可空（部分事件拿不到 customerId；PROFILE 行无会话）。</li>
 *   <li>{@code embeddingStatus}/{@code lastAccessedAt}/{@code archivedAt}/{@code version} 治理字段，
 *       分别服务阶段 H 的 Outbox、阶段 D 的归档与后续画像固化。</li>
 * </ul>
 */
@TableName(value = "cs_customer_memory_event", autoResultMap = true)
public class CsCustomerMemoryEventEntity {

    /** 事件主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID（多租户隔离边界）。 */
    private Long tenantId;

    /** 客户 ID；BUSINESS_ACTION 拿不到时为 NULL（CsBusinessActionEntity 无此字段）。 */
    private Long customerId;

    /** 来源会话 ID；跨会话聚合的 PROFILE 行为 NULL。 */
    private Long conversationId;

    /** 事件来源类型：BUSINESS_ACTION/TOOL_RESULT/TICKET/RISK_EVENT/HUMAN_AGENT/AGENT_SUMMARY。 */
    private String sourceType;

    /** 来源对象 ID，如 businessActionId/ticketId；可空。 */
    private Long sourceId;

    /** 事件类型：BUSINESS_ACTION_EXECUTED/ORDER_QUERIED/RETURN_ELIGIBILITY_CHECKED/HIGH_RISK_COMPLAINT 等。 */
    private String eventType;

    /** 记忆层级：EPISODIC（事件级）/CONVERSATION/PROFILE。 */
    private String memoryLevel;

    /** 人可读事件描述（自然语言一句话）。 */
    private String content;

    /**
     * 结构化内容 JSON 字符串。
     * <p>典型内容：{@code {"orderNo":"RO-000001","actionType":"CREATE_AFTER_SALES","success":true}}。</p>
     * <p>用 String + {@link JsonbTypeHandler} 持久化，业务层用 ObjectMapper 序列化/反序列化。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String contentJson;

    /** 置信度（0~1），按 source_type 默认：BUSINESS_ACTION=1.0、TOOL_RESULT=0.95、TICKET/RISK_EVENT=0.90。 */
    private BigDecimal confidence;

    /** 重要性（0~1），决定阶段 C 是否生成 embedding：≥0.4 才向量化（计划书 §8.6.1）。 */
    private BigDecimal importance;

    /** 风险等级：NONE/LOW/MEDIUM/HIGH/CRITICAL。 */
    private String riskLevel;

    /** PII 等级：NONE/LOW/MEDIUM/HIGH；阶段 G 起 HIGH 由 MemoryPiiSanitizer 识别并脱敏后入库。 */
    private String piiLevel;

    /** 过期时间；HIGH PII 必填，NULL 表示不过期（按 D 阶段主动遗忘规则归档）。 */
    private LocalDateTime expiresAt;

    /** embedding 状态：NULL=不需要 / PENDING / RETRYABLE / DONE / FAILED；阶段 H 起由 Outbox Worker 推进。 */
    private String embeddingStatus;

    /** 【预留】最近一次被召回的时间，D 阶段归档用。 */
    private LocalDateTime lastAccessedAt;

    /** 【预留】归档时间，NULL 表示在用，D 阶段用。 */
    private LocalDateTime archivedAt;

    /** 【预留】乐观锁版本号，PROFILE 行被固化任务覆盖时用。 */
    private Integer version;

    /** 首次写入时间。 */
    private LocalDateTime createdAt;

    /** 最近更新时间。 */
    private LocalDateTime updatedAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public Long getSourceId() { return sourceId; }
    public void setSourceId(Long sourceId) { this.sourceId = sourceId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getMemoryLevel() { return memoryLevel; }
    public void setMemoryLevel(String memoryLevel) { this.memoryLevel = memoryLevel; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getContentJson() { return contentJson; }
    public void setContentJson(String contentJson) { this.contentJson = contentJson; }
    public BigDecimal getConfidence() { return confidence; }
    public void setConfidence(BigDecimal confidence) { this.confidence = confidence; }
    public BigDecimal getImportance() { return importance; }
    public void setImportance(BigDecimal importance) { this.importance = importance; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public String getPiiLevel() { return piiLevel; }
    public void setPiiLevel(String piiLevel) { this.piiLevel = piiLevel; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public String getEmbeddingStatus() { return embeddingStatus; }
    public void setEmbeddingStatus(String embeddingStatus) { this.embeddingStatus = embeddingStatus; }
    public LocalDateTime getLastAccessedAt() { return lastAccessedAt; }
    public void setLastAccessedAt(LocalDateTime lastAccessedAt) { this.lastAccessedAt = lastAccessedAt; }
    public LocalDateTime getArchivedAt() { return archivedAt; }
    public void setArchivedAt(LocalDateTime archivedAt) { this.archivedAt = archivedAt; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
