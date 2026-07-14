package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 会话记忆槽位实体，映射 {@code cs_conversation_memory}。
 *
 * <p><b>职责边界</b>：保存「单个会话内」的结构化槽位（activeOrderNo 等）和滚动摘要，
 * 解决多轮对话里的指代消解问题（例如「这个订单」「刚才那个售后」）。
 * 一个会话对应一行（UNIQUE tenant_id + conversation_id）。</p>
 *
 * <p><b>和 {@link CsConversationSummaryEntity} 的区别</b>（这是最容易混淆的两张表）：</p>
 * <ul>
 *   <li>本表：实时滚动 —— AgentGraph 每轮 FinalAnswer 后覆盖式更新，槽位随对话推进实时变化。</li>
 *   <li>{@code cs_conversation_summary}：阶段快照 —— 转人工/结案时一次性生成，给人工客服看。</li>
 * </ul>
 *
 * <p><b>和 cs_message 的区别</b>：cs_message 是逐条原始消息（按时间排序的对话流水），
 * 本表是「提炼出来的结构化状态」—— 模型不用从一堆消息里推断订单号，而是直接读 slots_json。</p>
 *
 * <p><b>设计取舍</b>：slots 用 JSONB 而非多列，原因：槽位字段会随业务演进（阶段 B 会加 lastPendingActionId、
 * lastBusinessActionId 等），JSONB 加字段不用 ALTER TABLE，且 PostgreSQL JSONB 支持 GIN 索引。
 * 代价是失去强类型校验，但槽位本来就是「可选/动态」的，强类型反而是负担。</p>
 *
 * <p><b>持久化约定</b>（对齐项目其它实体）：</p>
 * <ul>
 *   <li>{@code @TableName(autoResultMap = true)} 必加，否则 {@link JsonbTypeHandler} 不生效。</li>
 *   <li>主键 {@code @TableId(type = AUTO)} 自增，不用雪花 ID（对齐 cs_convention）。</li>
 *   <li>{@code slotsJson} 用 String + {@link JsonbTypeHandler}，序列化/反序列化交给 Service 层的 ObjectMapper。</li>
 *   <li>created_at / updated_at 手动 set（项目无 MetaObjectHandler 自动填充）。</li>
 *   <li>tenant_id 是普通字段，无 MyBatis-Plus 多租户插件，隔离靠业务代码 WHERE tenant_id = ?。</li>
 * </ul>
 */
@TableName(value = "cs_conversation_memory", autoResultMap = true)
public class CsConversationMemoryEntity {

    /** 记忆主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID（多租户隔离边界）。 */
    private Long tenantId;

    /** 关联会话 ID；会话删除时级联删除本行。 */
    private Long conversationId;

    /** 客户 ID，用于跨会话按客户检索（阶段 B 长期记忆会用）。 */
    private Long customerId;

    /** 当前售后主题，例如 AFTER_SALES_REFUND、LOGISTICS_CONSULT。 */
    private String currentTopic;

    /** 最近一次意图 code（来自 IntentRisk 节点）。 */
    private String lastIntent;

    /** 最近一次风险等级：NONE/LOW/MEDIUM/HIGH/CRITICAL。 */
    private String lastRiskLevel;

    /** LLM 每轮覆盖式滚动摘要（一句话总结本轮对话）。 */
    private String summary;

    /**
     * 结构化槽位 JSON 字符串。
     * <p>典型内容：{@code {"activeOrderNo":"RO-000001","lastPendingActionId":121,"lastActionType":"CREATE_AFTER_SALES"}。</p>
     * <p>用 String + {@link JsonbTypeHandler} 持久化，业务层用 ObjectMapper 序列化/反序列化。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String slotsJson;

    /** 【预留】最近一次被 MemoryLoad 召回的时间，阶段 D 主动遗忘归档用。本阶段不读写。 */
    private LocalDateTime lastAccessedAt;

    /** 【预留】乐观锁版本号，§8.7 同会话并发写用。本阶段不实现逻辑，DB 默认 0。 */
    private Integer version;

    /** 首次写入时间。 */
    private LocalDateTime createdAt;

    /** 最近一次更新时间。 */
    private LocalDateTime updatedAt;

    /** 链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long conversationId) { this.conversationId = conversationId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getCurrentTopic() { return currentTopic; }
    public void setCurrentTopic(String currentTopic) { this.currentTopic = currentTopic; }
    public String getLastIntent() { return lastIntent; }
    public void setLastIntent(String lastIntent) { this.lastIntent = lastIntent; }
    public String getLastRiskLevel() { return lastRiskLevel; }
    public void setLastRiskLevel(String lastRiskLevel) { this.lastRiskLevel = lastRiskLevel; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getSlotsJson() { return slotsJson; }
    public void setSlotsJson(String slotsJson) { this.slotsJson = slotsJson; }
    public LocalDateTime getLastAccessedAt() { return lastAccessedAt; }
    public void setLastAccessedAt(LocalDateTime lastAccessedAt) { this.lastAccessedAt = lastAccessedAt; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
