package com.example.aiagent.customer.rag.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 客服 RAG Elasticsearch 配置。
 *
 * <p>这个类负责承载 {@code customer.rag.elasticsearch} 下的本地 ES 连接、索引名称和检索参数。
 * 它不负责创建索引、不负责执行搜索、不负责决定 RAG 是否命中；这些分别由
 * {@code CustomerKnowledgeElasticsearchIndexService}、{@code CustomerKnowledgeHybridRetrievalService}
 * 和 {@code CustomerKnowledgeRagService} 完成。</p>
 *
 * <p>为什么把 ES 配置独立出来：
 * pgvector 解决语义召回，Elasticsearch 解决中文关键词、编号、专有名词和短语召回。
 * 两类参数的调优方式不同，放在独立配置类里可以避免把向量检索参数和 ES 参数混在一起。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.rag.elasticsearch")
public class CustomerRagElasticsearchProperties {

    /**
     * 是否启用 Elasticsearch 关键词召回。
     *
     * <p>本地没有启动 ES 时可以临时设为 false。生产环境建议保持 true；
     * 如果 ES 不可用，代码会在 trace 里标记降级，而不是让整个 rag/chat 失败。</p>
     */
    private boolean enabled = true;

    /**
     * Elasticsearch HTTP 基础地址。
     *
     * <p>本阶段本地 Docker 默认暴露为 {@code http://127.0.0.1:9200}。
     * 这里不包含索引名，具体索引名由 {@link #indexName} 控制。</p>
     */
    @NotBlank(message = "customer.rag.elasticsearch.base-url 不能为空")
    private String baseUrl = "http://127.0.0.1:9200";

    /**
     * 客服知识库 chunk 索引名称。
     *
     * <p>索引名带版本号 {@code v1}，是为了后续 mapping 调整时可以新建 v2，
     * 再通过别名平滑切换，避免直接在旧索引上做破坏性变更。</p>
     */
    @NotBlank(message = "customer.rag.elasticsearch.index-name 不能为空")
    private String indexName = "cs_knowledge_chunk_v1";

    /**
     * ES 关键词召回候选数。
     *
     * <p>这个值不是最终注入 Prompt 的数量，而是关键词检索这一路进入 RRF 的候选池大小。</p>
     */
    @Min(value = 1, message = "customer.rag.elasticsearch.keyword-candidates 不能小于 1")
    private int keywordCandidates = 80;

    /**
     * HTTP 请求超时时间，单位毫秒。
     *
     * <p>ES 是可降级检索组件，不能因为 ES 卡住拖垮整个 RAG 接口；
     * 超时后会走向量召回兜底，并在 trace 中记录 keywordAvailable=false。</p>
     */
    @Min(value = 100, message = "customer.rag.elasticsearch.timeout-ms 不能小于 100")
    private int timeoutMs = 3000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String indexName) {
        this.indexName = indexName;
    }

    public int getKeywordCandidates() {
        return keywordCandidates;
    }

    public void setKeywordCandidates(int keywordCandidates) {
        this.keywordCandidates = keywordCandidates;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }
}
