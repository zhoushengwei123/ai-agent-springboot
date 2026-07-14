package com.example.aiagent.customer.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;
import com.example.aiagent.config.PgLongArrayTypeHandler;

import java.time.LocalDateTime;

/**
 * 客户长期记忆召回日志实体，映射 {@code cs_memory_recall_log}（阶段 E 核心）。
 *
 * <p><b>职责</b>：记录一次 {@code MemoryLoad} 节点到底用什么 query 做了长期记忆召回、
 * 召回了哪些 memory event、最终注入 prompt 几条、耗时多少。它不保存新的长期记忆事实，
 * 只保存「读取记忆」这件事的审计快照。</p>
 *
 * <p><b>为什么需要独立日志表</b>：阶段 C 已经能召回相关记忆，但没有日志时只能从 trace 里看到
 * “召回 N 条”，无法回答更关键的生产问题：为什么召回这几条？分数是多少？来自 VECTOR 还是 SQL？
 * 后续改排序权重后效果有没有变好？这张表就是记忆系统做 Eval 的数据来源，类比 RAG 的
 * {@code cs_knowledge_retrieval_log}。</p>
 *
 * <p><b>字段设计约定</b>：</p>
 * <ul>
 *   <li>{@code candidatesJson}：保存召回结果 JSON，每条包含 eventId/eventType/content/score/source 等。</li>
 *   <li>{@code adoptedIds}：保存最终注入 prompt 的 eventId 数组，方便离线直接计算 Recall@K。</li>
 *   <li>{@code agentRunId}：逻辑关联 {@code cs_agent_run.id}，schema 中不加外键，避免建表顺序依赖。</li>
 * </ul>
 */
@TableName(value = "cs_memory_recall_log", autoResultMap = true)
public class CsMemoryRecallLogEntity {

    /** 召回日志主键，自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 客户 ID。 */
    private Long customerId;

    /** 来源会话 ID。 */
    private Long conversationId;

    /** 来源 Agent Run ID，逻辑关联 cs_agent_run.id。 */
    private Long agentRunId;

    /** 本次召回使用的 query，通常就是用户本轮 messageText。 */
    private String queryText;

    /** 本次召回的 topK 上限。 */
    private Integer topK;

    /**
     * 召回候选 JSON。
     *
     * <p>第一版保存的就是最终合并排序后的候选；后续如果把 vector/sql 原始候选也展开，
     * 可以在这个 JSON 里新增 vectorCandidates/sqlCandidates/finalCandidates，不需要改表。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String candidatesJson;

    /** 最终注入 prompt 的数量。第一版没有 Token Budget 裁剪，所以等于 candidatesJson 中的条数。 */
    private Integer adoptedCount;

    /** 最终注入 prompt 的 memory_event_id 数组。 */
    @TableField(typeHandler = PgLongArrayTypeHandler.class)
    private Long[] adoptedIds;

    /** 召回耗时，单位毫秒。 */
    private Integer recallMs;

    /** 创建时间。 */
    private LocalDateTime createdAt;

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
    public Long getAgentRunId() { return agentRunId; }
    public void setAgentRunId(Long agentRunId) { this.agentRunId = agentRunId; }
    public String getQueryText() { return queryText; }
    public void setQueryText(String queryText) { this.queryText = queryText; }
    public Integer getTopK() { return topK; }
    public void setTopK(Integer topK) { this.topK = topK; }
    public String getCandidatesJson() { return candidatesJson; }
    public void setCandidatesJson(String candidatesJson) { this.candidatesJson = candidatesJson; }
    public Integer getAdoptedCount() { return adoptedCount; }
    public void setAdoptedCount(Integer adoptedCount) { this.adoptedCount = adoptedCount; }
    public Long[] getAdoptedIds() { return adoptedIds; }
    public void setAdoptedIds(Long[] adoptedIds) { this.adoptedIds = adoptedIds; }
    public Integer getRecallMs() { return recallMs; }
    public void setRecallMs(Integer recallMs) { this.recallMs = recallMs; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
