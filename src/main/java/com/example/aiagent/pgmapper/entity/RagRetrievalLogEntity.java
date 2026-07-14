package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * RAG 召回日志实体。
 *
 * <p>它对应 {@code rag_retrieval_log} 表，用来保存一次 debug 检索的输入、
 * 过滤条件、策略、结果 chunk 列表和耗时。生产 RAG 排障时，真正有价值的不是
 * “模型最后说了什么”，而是“这次到底召回了哪些 chunk、为什么这些 chunk 排在前面”。</p>
 */
@TableName(value = "rag_retrieval_log", autoResultMap = true)
public class RagRetrievalLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String queryId;
    private String userQuery;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String docFilter;

    private String retrievalStrategy;
    private Integer topK;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String resultChunkIds;

    private Integer latencyMs;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getQueryId() {
        return queryId;
    }

    public void setQueryId(String queryId) {
        this.queryId = queryId;
    }

    public String getUserQuery() {
        return userQuery;
    }

    public void setUserQuery(String userQuery) {
        this.userQuery = userQuery;
    }

    public String getDocFilter() {
        return docFilter;
    }

    public void setDocFilter(String docFilter) {
        this.docFilter = docFilter;
    }

    public String getRetrievalStrategy() {
        return retrievalStrategy;
    }

    public void setRetrievalStrategy(String retrievalStrategy) {
        this.retrievalStrategy = retrievalStrategy;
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

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(Integer latencyMs) {
        this.latencyMs = latencyMs;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
