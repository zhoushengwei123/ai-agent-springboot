package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagElasticsearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

/**
 * 客服 RAG Elasticsearch HTTP 客户端封装。
 *
 * <p>这个类负责用 Spring {@link RestClient} 调用 Elasticsearch HTTP API，包括创建索引、
 * 按条件删除旧索引文档、单条写入和搜索。它不负责生成 mapping、不负责把 PG chunk 转成 ES 文档、
 * 不负责 RRF 排序；这些业务语义由上层索引服务和混合检索服务完成。</p>
 *
 * <p>为什么这里不直接使用 Elasticsearch Java Client：
 * 本项目已经大量使用 Spring RestClient 调 OpenAI/TEI 等 HTTP 服务。阶段 3 的重点是讲清
 * RAG 检索链路，而不是引入一套很重的 ES Java DSL。HTTP JSON 对应 ES 原生 API，
 * 对学习和排查更直观；如果后续要生产化到高并发 bulk，可以再替换为官方 Java Client。</p>
 */
@Slf4j
@Component
public class CustomerKnowledgeElasticsearchClient {

    private final CustomerRagElasticsearchProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    /**
     * 构造 Elasticsearch HTTP 客户端。
     *
     * @param properties ES 连接和索引配置，来自 {@code customer.rag.elasticsearch}。
     * @param objectMapper 项目统一 JSON 序列化工具，用于把 ES 响应转成 JsonNode。
     */
    public CustomerKnowledgeElasticsearchClient(CustomerRagElasticsearchProperties properties,
                                                ObjectMapper objectMapper) {
        // 第 1 步：保存配置对象。
        // 后续每次请求都从 properties 读取 baseUrl/indexName，便于 yml 调整后重启生效。
        this.properties = properties;

        // 第 2 步：保存 ObjectMapper。
        // ES 搜索响应结构较深，用 JsonNode 读取 hits.hits 比定义大量响应 DTO 更直接。
        this.objectMapper = objectMapper;

        // 第 3 步：构造带超时控制的请求工厂。
        // Spring RestClient.Builder.requestFactory 需要一个 ClientHttpRequestFactory 实例；
        // 不能直接传 lambda。这里和项目已有 TEI Rerank 调用保持一致。
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(properties.getTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(properties.getTimeoutMs()));

        // 第 4 步：构造 Spring RestClient。
        // baseUrl 指向 ES 根地址，例如 http://127.0.0.1:9200；
        // 具体 URI 在每个方法中拼接，避免把索引名写死在客户端里。
        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    /**
     * 判断索引是否存在。
     *
     * @param indexName ES 索引名。
     * @return true 表示索引存在，false 表示不存在或 ES 不可用。
     */
    public boolean indexExists(String indexName) {
        try {
            // 第 1 步：调用 ES HEAD /{indexName}。
            // HEAD 是判断索引存在性的标准轻量请求，不需要拉取 mapping。
            restClient.head()
                    .uri("/{indexName}", indexName)
                    .retrieve()
                    .toBodilessEntity();

            // 第 2 步：没有异常说明索引存在。
            return true;
        } catch (Exception exception) {
            // 第 3 步：ES 不存在索引或 ES 未启动都会进这里。
            // 上层 ensureIndex 会在 false 时尝试创建索引；搜索链路会记录降级原因。
            log.debug("Elasticsearch 索引不存在或不可访问：index={}, reason={}", indexName, exception.getMessage());
            return false;
        }
    }

    /**
     * 创建索引。
     *
     * @param indexName ES 索引名。
     * @param mappingJson settings + mappings 的完整 JSON。
     */
    public void createIndex(String indexName, String mappingJson) {
        // 第 1 步：调用 ES PUT /{indexName}。
        // mappingJson 由索引服务生成，里面包含 IK analyzer 和字段类型。
        restClient.put()
                .uri("/{indexName}", indexName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mappingJson)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * 写入或覆盖单个 ES 文档。
     *
     * @param indexName ES 索引名。
     * @param documentId ES 文档 ID；本项目使用 tenantId_chunkId，确保多租户下唯一。
     * @param document ES 文档内容。
     */
    public void indexDocument(String indexName, String documentId, Map<String, Object> document) {
        // 第 1 步：调用 ES PUT /{indexName}/_doc/{documentId}。
        // PUT 是幂等覆盖：同一个 chunk 多次同步只会覆盖旧索引，不会产生重复文档。
        restClient.put()
                .uri("/{indexName}/_doc/{documentId}", indexName, documentId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(document)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * 按 ES Query DSL 删除索引中的旧文档。
     *
     * <p>调用时机：手动 rebuild 某个知识空间索引前调用。
     * indexName 是 ES 索引名；deleteQueryJson 是完整的 {@code _delete_by_query} 请求体。
     * 关键副作用：会删除 ES 中匹配条件的索引文档，但不会修改 PostgreSQL；
     * 因为 PostgreSQL 才是知识库事实源，ES 只是可以重建的关键词检索索引。</p>
     *
     * @param indexName ES 索引名。
     * @param deleteQueryJson Elasticsearch {@code _delete_by_query} 请求体 JSON。
     */
    public void deleteByQuery(String indexName, String deleteQueryJson) {
        // 第 1 步：调用 ES POST /{indexName}/_delete_by_query。
        // rebuild 的语义是“让 ES 等于 PG 当前 active chunk”，所以写入前必须清掉旧版本索引。
        restClient.post()
                .uri("/{indexName}/_delete_by_query?conflicts=proceed&refresh=true", indexName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(deleteQueryJson)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * 刷新索引，让刚写入的文档尽快可被搜索。
     *
     * @param indexName ES 索引名。
     */
    public void refresh(String indexName) {
        // 第 1 步：调用 ES POST /{indexName}/_refresh。
        // 本地学习和接口验证需要导入后立刻能搜到；生产环境可以改成异步 refresh 降低写入压力。
        restClient.post()
                .uri("/{indexName}/_refresh", indexName)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * 执行 ES 搜索。
     *
     * @param indexName ES 索引名。
     * @param searchJson ES search request JSON。
     * @return ES 原始响应 JsonNode。
     */
    public JsonNode search(String indexName, String searchJson) {
        // 第 1 步：发送 POST /{indexName}/_search。
        // 用 String 接收响应可以避免 RestClient 根据泛型做不必要的复杂反序列化。
        String response = restClient.post()
                .uri("/{indexName}/_search", indexName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(searchJson)
                .retrieve()
                .body(String.class);

        try {
            // 第 2 步：把 ES JSON 字符串解析为 JsonNode。
            // 上层关键词检索服务只需要 hits.hits，所以 JsonNode 足够。
            return objectMapper.readTree(response);
        } catch (Exception exception) {
            // 第 3 步：如果 ES 返回了非 JSON 或结构异常，直接抛出运行时异常。
            // 上层会捕获并把 keywordAvailable 标记为 false。
            throw new IllegalStateException("解析 Elasticsearch 搜索响应失败", exception);
        }
    }
}
