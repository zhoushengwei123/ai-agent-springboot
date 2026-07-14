package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客服知识库检索日志实体，映射 {@code cs_knowledge_retrieval_log}。
 *
 * <p>这个类负责记录每次 RAG 检索的输入、过滤条件、召回结果、耗时和命中状态。
 * 它不保存最终 AI 回复正文，回复正文在消息表；它保存的是“这次检索发生了什么”。</p>
 *
 * <p>为什么必须有检索日志：
 * 生产 RAG 排查问题时，不能只看最终答案。必须能回放当时 query、topK、resultChunkIds、hitStatus，
 * 才能判断是没召回、误召回、低置信度还是生成阶段出了问题。</p>
 */
@TableName(value = "cs_knowledge_retrieval_log", autoResultMap = true)
public class CsKnowledgeRetrievalLogEntity {

    /** 检索日志主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 一次检索请求 ID，用于关联 citation。 */
    private String queryId;

    /** 来源会话 ID，可为空。 */
    private Long conversationId;

    /** 来源用户消息 ID，可为空。 */
    private Long messageId;

    /** 知识空间 ID。 */
    private Long knowledgeSpaceId;

    /** 用户原始问题。 */
    private String userQuery;

    /** 改写后的问题，本阶段不改写，保存原问题。 */
    private String rewrittenQuery;

    /** 检索策略：VECTOR、KEYWORD、HYBRID、HYBRID_RERANK。 */
    private String retrievalStrategy;

    /** JSONB 过滤条件快照。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String filterJson;

    /** topK。 */
    private Integer topK;

    /** JSONB 召回 chunk ID 列表。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String resultChunkIds;

    /**
     * JSONB 检索链路 trace。
     *
     * <p>阶段 3 RAG 增强后，这个字段保存 vectorCandidates、keywordCandidates、
     * rrfCandidates、rerankCandidates、降级原因和各阶段耗时。
     * 它和 resultChunkIds 的区别是：resultChunkIds 只保存最终候选 ID；
     * traceJson 保存“这些候选是怎么一步步产生的”。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String traceJson;

    /** 检索耗时毫秒。 */
    private Integer latencyMs;

    /** 命中状态：HIT、LOW_CONFIDENCE、NO_HIT。 */
    private String hitStatus;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTenantId() {
        return tenantId;
    }

    public void setTenantId(Long tenantId) {
        this.tenantId = tenantId;
    }

    public String getQueryId() {
        return queryId;
    }

    public void setQueryId(String queryId) {
        this.queryId = queryId;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public void setConversationId(Long conversationId) {
        this.conversationId = conversationId;
    }

    public Long getMessageId() {
        return messageId;
    }

    public void setMessageId(Long messageId) {
        this.messageId = messageId;
    }

    public Long getKnowledgeSpaceId() {
        return knowledgeSpaceId;
    }

    public void setKnowledgeSpaceId(Long knowledgeSpaceId) {
        this.knowledgeSpaceId = knowledgeSpaceId;
    }

    public String getUserQuery() {
        return userQuery;
    }

    public void setUserQuery(String userQuery) {
        this.userQuery = userQuery;
    }

    public String getRewrittenQuery() {
        return rewrittenQuery;
    }

    public void setRewrittenQuery(String rewrittenQuery) {
        this.rewrittenQuery = rewrittenQuery;
    }

    public String getRetrievalStrategy() {
        return retrievalStrategy;
    }

    public void setRetrievalStrategy(String retrievalStrategy) {
        this.retrievalStrategy = retrievalStrategy;
    }

    public String getFilterJson() {
        return filterJson;
    }

    public void setFilterJson(String filterJson) {
        this.filterJson = filterJson;
    }

    public Integer getTopK() {
        return topK;
    }

    public void setTopK(Integer topK) {
        this.topK = topK;
    }

    public String getResultChunkIds() {
        return resultChunkIds;
    }

    public void setResultChunkIds(String resultChunkIds) {
        this.resultChunkIds = resultChunkIds;
    }

    public String getTraceJson() {
        return traceJson;
    }

    public void setTraceJson(String traceJson) {
        this.traceJson = traceJson;
    }

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(Integer latencyMs) {
        this.latencyMs = latencyMs;
    }

    public String getHitStatus() {
        return hitStatus;
    }

    public void setHitStatus(String hitStatus) {
        this.hitStatus = hitStatus;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
