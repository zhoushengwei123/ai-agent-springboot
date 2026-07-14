package com.example.aiagent.customer.rag.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 客服 RAG 混合检索配置。
 *
 * <p>这个类负责承载阶段 3 增强后的检索链路参数：向量候选数、RRF 平滑常量、
 * 两路召回权重、进入精排的候选数和上下文打包大小。
 * 它不负责真正执行检索；真正编排在 {@code CustomerKnowledgeHybridRetrievalService}。</p>
 *
 * <p>为什么不用旧的 {@code llm.rag}：
 * 旧配置服务学习阶段通用 RAG，本阶段是客服产品化 RAG。独立前缀能避免两个系统互相影响，
 * 后续 agent/chat 只依赖这套 customer.rag 配置。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.rag.retrieval")
public class CustomerRagRetrievalProperties {

    /** pgvector 语义召回候选数，进入 RRF 前的向量候选池大小。 */
    @Min(value = 1, message = "customer.rag.retrieval.vector-candidates 不能小于 1")
    private int vectorCandidates = 80;

    /** RRF 融合后进入 rerank 前最多保留多少个候选。 */
    @Min(value = 1, message = "customer.rag.retrieval.rrf-candidates 不能小于 1")
    private int rrfCandidates = 50;

    /** Rerank 最终返回前先打分多少个候选。 */
    @Min(value = 1, message = "customer.rag.retrieval.rerank-candidates 不能小于 1")
    private int rerankCandidates = 30;

    /** RRF 平滑常量，常用默认值 60。 */
    @Min(value = 1, message = "customer.rag.retrieval.rrf-k 不能小于 1")
    private int rrfK = 60;

    /** 向量召回在 Weighted RRF 中的权重。 */
    @DecimalMin(value = "0.0", message = "customer.rag.retrieval.vector-weight 不能小于 0")
    private double vectorWeight = 1.0;

    /** 关键词召回在 Weighted RRF 中的权重；中文业务编号和专有名词场景通常略高。 */
    @DecimalMin(value = "0.0", message = "customer.rag.retrieval.keyword-weight 不能小于 0")
    private double keywordWeight = 1.15;

    /** 注入大模型上下文的最大字符数，防止 RAG prompt 过长。 */
    @Min(value = 500, message = "customer.rag.retrieval.max-context-chars 不能小于 500")
    private int maxContextChars = 4500;

    /** 是否允许 KnowledgeAgent 对少数短问题增加确定性 Multi-Query 变体。 */
    private boolean multiQueryEnabled = true;

    /** 单次检索最多保留多少条查询（包含原问题）；同时也是成本上限。 */
    @Min(value = 1, message = "customer.rag.retrieval.multi-query-max-queries 不能小于 1")
    private int multiQueryMaxQueries = 3;

    /** 只有不超过此长度的短问题才会产生 Multi-Query 变体，长问题直接使用原句。 */
    @Min(value = 1, message = "customer.rag.retrieval.multi-query-max-question-chars 不能小于 1")
    private int multiQueryMaxQuestionChars = 80;

    public int getVectorCandidates() {
        return vectorCandidates;
    }

    public void setVectorCandidates(int vectorCandidates) {
        this.vectorCandidates = vectorCandidates;
    }

    public int getRrfCandidates() {
        return rrfCandidates;
    }

    public void setRrfCandidates(int rrfCandidates) {
        this.rrfCandidates = rrfCandidates;
    }

    public int getRerankCandidates() {
        return rerankCandidates;
    }

    public void setRerankCandidates(int rerankCandidates) {
        this.rerankCandidates = rerankCandidates;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }

    public double getVectorWeight() {
        return vectorWeight;
    }

    public void setVectorWeight(double vectorWeight) {
        this.vectorWeight = vectorWeight;
    }

    public double getKeywordWeight() {
        return keywordWeight;
    }

    public void setKeywordWeight(double keywordWeight) {
        this.keywordWeight = keywordWeight;
    }

    public int getMaxContextChars() {
        return maxContextChars;
    }

    public void setMaxContextChars(int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }

    public boolean isMultiQueryEnabled() {
        return multiQueryEnabled;
    }

    public void setMultiQueryEnabled(boolean multiQueryEnabled) {
        this.multiQueryEnabled = multiQueryEnabled;
    }

    public int getMultiQueryMaxQueries() {
        return multiQueryMaxQueries;
    }

    public void setMultiQueryMaxQueries(int multiQueryMaxQueries) {
        this.multiQueryMaxQueries = multiQueryMaxQueries;
    }

    public int getMultiQueryMaxQuestionChars() {
        return multiQueryMaxQuestionChars;
    }

    public void setMultiQueryMaxQuestionChars(int multiQueryMaxQuestionChars) {
        this.multiQueryMaxQuestionChars = multiQueryMaxQuestionChars;
    }
}
