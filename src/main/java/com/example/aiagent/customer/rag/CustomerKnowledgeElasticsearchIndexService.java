package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagElasticsearchProperties;
import com.example.aiagent.customer.rag.dto.ElasticsearchRebuildResponse;
import com.example.aiagent.customer.rag.dto.retrieval.CsKnowledgeChunkIndexRecord;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客服知识库 Elasticsearch 索引服务。
 *
 * <p>这个类负责把 PostgreSQL 中当前 ACTIVE 的 {@code cs_knowledge_chunk}
 * 同步到 Elasticsearch，并确保索引 mapping 存在。它不负责向量召回，不负责 RRF 排序，
 * 也不负责回答生成；它只做“数据库事实数据 -> ES 可搜索索引”的同步。</p>
 *
 * <p>为什么 ES 只作为索引而不是主存储：
 * PostgreSQL 保存文档版本、chunk、embedding、citation 和审计日志，是强一致事实源；
 * Elasticsearch 只服务中文分词和 BM25 关键词召回，索引丢了可以从 PG 重建。
 * 这种设计能降低文档更新、版本回滚和审计一致性的复杂度。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerKnowledgeElasticsearchIndexService {

    private final CustomerRagElasticsearchProperties properties;
    private final CustomerKnowledgeElasticsearchClient elasticsearchClient;
    private final CsKnowledgeChunkMapper chunkMapper;

    /**
     * 重建某个租户、某个知识空间的 ACTIVE chunk 索引。
     *
     * @param tenantId 当前租户 ID，必须带入 PG 查询和 ES 文档字段。
     * @param knowledgeSpaceId 当前知识空间 ID，只同步这个知识库下的 active chunk。
     * @return 索引重建结果，包含索引名和写入数量。
     */
    public ElasticsearchRebuildResponse rebuildKnowledgeSpace(Long tenantId, Long knowledgeSpaceId) {
        // 第 1 步：确保 ES 功能已启用。
        // 如果本地还没有启动 ES，本方法应该明确失败，而不是静默成功造成“以为建了索引”的错觉。
        requireElasticsearchEnabled();

        // 第 2 步：确保索引存在。
        // 第一次运行本阶段时，ES 是空的；先建 mapping，后续才能写入带 IK 分词的字段。
        ensureIndex();

        // 第 3 步：先清理 ES 中该租户、该知识空间的旧索引文档。
        // rebuild 的生产语义不是“追加写入”，而是“让 ES 与 PG 当前 ACTIVE chunk 对齐”；
        // 如果不先删旧文档，同一知识文档导入 v2 后，v1 chunk 虽然在 PG 中已 DISABLED，
        // 但仍可能留在 ES 里被关键词召回，导致回答引用过期政策。
        deleteIndexedKnowledgeSpace(tenantId, knowledgeSpaceId);

        // 第 4 步：从 PostgreSQL 查询当前 active chunk。
        // PG 是事实源；ES 重建不能从旧 ES 数据推导，只能从 cs_knowledge_* 表重新同步。
        List<CsKnowledgeChunkIndexRecord> records =
                chunkMapper.selectActiveChunksForIndex(tenantId, knowledgeSpaceId);

        // 第 5 步：逐条写入 ES。
        // 本阶段用单条 PUT 保持教学清晰；生产高并发场景可替换成 _bulk。
        int indexedCount = indexRecords(records);

        // 第 6 步：刷新索引。
        // 本地接口验证希望 rebuild 后马上能用 rag/chat 搜到；生产可改成异步 refresh。
        elasticsearchClient.refresh(properties.getIndexName());

        // 第 7 步：返回重建结果。
        // keywordAnalyzer 明确告诉调用方当前中文分词器是 IK，不是 ES 默认 standard。
        return new ElasticsearchRebuildResponse(
                tenantId,
                knowledgeSpaceId,
                properties.getIndexName(),
                indexedCount,
                "ik_max_word / ik_smart"
        );
    }

    /**
     * 同步某份文档当前 active version 的 chunk 到 Elasticsearch。
     *
     * <p>调用时机：import-text 激活新版本后调用。
     * tenantId 是租户边界；documentId 是刚被激活的文档 ID。
     * 返回值是写入或覆盖的 ES 文档数量。
     * 关键副作用：会调用 Elasticsearch HTTP API 写入索引；不会修改 PostgreSQL 业务数据。</p>
     */
    public int syncActiveDocument(Long tenantId, Long documentId) {
        // 第 1 步：如果 ES 未启用，直接跳过同步。
        // 这让本地没有 ES 时文档导入仍能成功，后续可以手动 rebuildKnowledgeSpace 补索引。
        if (!properties.isEnabled()) {
            log.info("Elasticsearch 未启用，跳过文档索引同步：tenantId={}, documentId={}", tenantId, documentId);
            return 0;
        }

        // 第 2 步：确保索引存在。
        // 文档导入可能是系统第一次触发 ES 写入，所以这里不能假设索引已经建好。
        ensureIndex();

        // 第 3 步：只查询该文档当前 active version 的 chunk。
        // 这一步避免把同一文档旧版本 chunk 再次写入 ES。
        List<CsKnowledgeChunkIndexRecord> records =
                chunkMapper.selectActiveChunksForDocumentIndex(tenantId, documentId);

        // 第 4 步：写入 ES。
        // documentId 使用 tenantId_chunkId，重复导入同一 active chunk 时会覆盖旧索引。
        int indexedCount = indexRecords(records);

        // 第 5 步：刷新索引，保证导入后立即可搜索。
        elasticsearchClient.refresh(properties.getIndexName());

        // 第 6 步：返回同步数量。
        return indexedCount;
    }

    /**
     * 删除某个租户、某个知识空间在 ES 中的旧索引文档。
     *
     * <p>这个方法只在 rebuildKnowledgeSpace 中使用。
     * 它不删除 PostgreSQL 数据，也不判断哪些 chunk 是旧版本；因为重建的正确做法是：
     * 先按 tenantId + knowledgeSpaceId 清空 ES，再从 PostgreSQL 当前 ACTIVE 版本重新写入。
     * 这样可以避免旧版本 chunk、失败导入 chunk 或已经禁用的 chunk 继续参与关键词召回。</p>
     *
     * @param tenantId 当前租户 ID，来自 rebuild 请求体，是 ES 删除条件之一。
     * @param knowledgeSpaceId 当前知识空间 ID，来自 rebuild 请求体，是 ES 删除条件之一。
     */
    private void deleteIndexedKnowledgeSpace(Long tenantId, Long knowledgeSpaceId) {
        // 第 1 步：构造 delete_by_query 请求体。
        // bool.filter 不参与打分，只做精确过滤；tenantId + knowledgeSpaceId 是最小安全删除边界。
        String deleteQueryJson = """
                {
                  "query": {
                    "bool": {
                      "filter": [
                        { "term": { "tenantId": %d } },
                        { "term": { "knowledgeSpaceId": %d } }
                      ]
                    }
                  }
                }
                """.formatted(tenantId, knowledgeSpaceId);

        // 第 2 步：调用 ES 删除旧文档。
        // 即使该知识空间之前没有任何 ES 文档，delete_by_query 也会成功返回 0 删除数。
        elasticsearchClient.deleteByQuery(properties.getIndexName(), deleteQueryJson);
    }

    /**
     * 确保 Elasticsearch 索引存在。
     *
     * <p>这个方法会检查索引是否存在；不存在时创建包含 IK 分词器的 mapping。
     * 如果 ES 不可用，会抛异常，由调用方决定是失败还是降级。</p>
     */
    public void ensureIndex() {
        // 第 1 步：读取索引名。
        // 所有 ES 读写都必须使用同一个配置索引名，避免写入 v1 却查询 v2。
        String indexName = properties.getIndexName();

        // 第 2 步：如果索引已经存在，直接返回。
        // mapping 不在运行期动态修改，避免线上因为字段变更导致不兼容。
        if (elasticsearchClient.indexExists(indexName)) {
            return;
        }

        // 第 3 步：创建索引和 mapping。
        // contentText、sectionTitle、documentTitle 使用 ik_max_word 建索引、ik_smart 搜索。
        elasticsearchClient.createIndex(indexName, buildIndexMappingJson());

        // 第 4 步：记录索引创建日志。
        log.info("已创建客服 RAG Elasticsearch 索引：index={}", indexName);
    }

    private int indexRecords(List<CsKnowledgeChunkIndexRecord> records) {
        // 第 1 步：初始化写入计数。
        // 只有 ES PUT 成功后才递增，返回值才可信。
        int indexedCount = 0;

        // 第 2 步：按 PG 查询顺序逐条写入。
        // 本地教学阶段保留逐条写入，便于在日志或断点中观察每个 chunk 的字段。
        for (CsKnowledgeChunkIndexRecord record : records) {
            // 第 3 步：生成 ES 文档 ID。
            // tenantId_chunkId 可以保证跨租户不冲突，也方便根据 chunkId 反查。
            String documentId = record.getTenantId() + "_" + record.getChunkId();

            // 第 4 步：把 PG 投影转换成 ES 文档。
            // ES 里保留租户、空间、文档版本和状态字段，搜索时必须作为 filter 使用。
            Map<String, Object> document = toElasticsearchDocument(record);

            // 第 5 步：写入或覆盖 ES 文档。
            elasticsearchClient.indexDocument(properties.getIndexName(), documentId, document);

            // 第 6 步：写入成功后递增。
            indexedCount++;
        }

        // 第 7 步：返回成功写入数量。
        return indexedCount;
    }

    private Map<String, Object> toElasticsearchDocument(CsKnowledgeChunkIndexRecord record) {
        // 第 1 步：使用 LinkedHashMap 保持字段顺序稳定。
        // 这对调试 ES 文档 JSON 更友好，不影响 ES 查询能力。
        Map<String, Object> document = new LinkedHashMap<>();

        // 第 2 步：写入多租户和知识空间过滤字段。
        // 这些字段在 ES query 中走 filter，不参与相关性打分。
        document.put("tenantId", record.getTenantId());
        document.put("knowledgeSpaceId", record.getKnowledgeSpaceId());

        // 第 3 步：写入文档和版本定位字段。
        // citation 展示和索引排查都需要这些字段。
        document.put("chunkId", record.getChunkId());
        document.put("documentId", record.getDocumentId());
        document.put("documentVersionId", record.getDocumentVersionId());
        document.put("documentKey", record.getDocumentKey());
        document.put("documentTitle", record.getDocumentTitle());
        document.put("versionNo", record.getVersionNo());

        // 第 4 步：写入 chunk 元数据。
        // stableChunkKey 用于版本 diff；chunkType 用于用户请求中的类型过滤。
        document.put("stableChunkKey", record.getStableChunkKey());
        document.put("chunkType", record.getChunkType());
        document.put("sectionTitle", record.getSectionTitle());
        document.put("sectionPath", record.getSectionPath());
        document.put("pageStart", record.getPageStart());
        document.put("pageEnd", record.getPageEnd());

        // 第 5 步：写入正文和 hash。
        // contentText 使用 IK 分词，是 ES 关键词召回的主字段。
        document.put("contentText", record.getContentText());
        document.put("contentHash", record.getContentHash());

        // 第 6 步：写入状态快照。
        // 虽然 PG 查询已经只返回 ACTIVE，但 ES 保留状态字段方便后续排查和灰度过滤。
        document.put("chunkStatus", "ACTIVE");
        document.put("versionStatus", "ACTIVE");
        document.put("documentStatus", "ACTIVE");

        // 第 7 步：写入更新时间。
        // updatedAt 为空时不写，避免 ES date 字段解析 null 产生歧义。
        if (record.getUpdatedAt() != null) {
            document.put("updatedAt", record.getUpdatedAt().toString());
        }

        // 第 8 步：返回 ES 文档。
        return document;
    }

    private void requireElasticsearchEnabled() {
        // 第 1 步：读取配置开关。
        // 手动 rebuild 是显式操作，如果配置关闭还继续执行，会让调用方误判环境。
        if (!properties.isEnabled()) {
            throw new IllegalStateException("Elasticsearch 未启用：customer.rag.elasticsearch.enabled=false");
        }
    }

    private String buildIndexMappingJson() {
        // 第 1 步：返回 ES settings + mappings。
        // 这里用文本 JSON 而不是 Java DSL，是为了让 mapping 和 ES 原生 API 一一对应，便于学习和排查。
        return """
                {
                  "settings": {
                    "analysis": {
                      "analyzer": {
                        "cs_ik_index": {
                          "type": "custom",
                          "tokenizer": "ik_max_word"
                        },
                        "cs_ik_search": {
                          "type": "custom",
                          "tokenizer": "ik_smart"
                        }
                      }
                    }
                  },
                  "mappings": {
                    "properties": {
                      "tenantId": { "type": "long" },
                      "knowledgeSpaceId": { "type": "long" },
                      "chunkId": { "type": "long" },
                      "documentId": { "type": "long" },
                      "documentVersionId": { "type": "long" },
                      "versionNo": { "type": "integer" },
                      "documentKey": { "type": "keyword" },
                      "stableChunkKey": { "type": "keyword" },
                      "chunkType": { "type": "keyword" },
                      "chunkStatus": { "type": "keyword" },
                      "versionStatus": { "type": "keyword" },
                      "documentStatus": { "type": "keyword" },
                      "contentHash": { "type": "keyword" },
                      "pageStart": { "type": "integer" },
                      "pageEnd": { "type": "integer" },
                      "updatedAt": { "type": "date", "format": "strict_date_optional_time_nanos||yyyy-MM-dd'T'HH:mm:ss.SSSSSS||yyyy-MM-dd'T'HH:mm:ss" },
                      "documentTitle": {
                        "type": "text",
                        "analyzer": "cs_ik_index",
                        "search_analyzer": "cs_ik_search",
                        "fields": { "keyword": { "type": "keyword", "ignore_above": 256 } }
                      },
                      "sectionTitle": {
                        "type": "text",
                        "analyzer": "cs_ik_index",
                        "search_analyzer": "cs_ik_search",
                        "fields": { "keyword": { "type": "keyword", "ignore_above": 256 } }
                      },
                      "sectionPath": {
                        "type": "text",
                        "analyzer": "cs_ik_index",
                        "search_analyzer": "cs_ik_search"
                      },
                      "contentText": {
                        "type": "text",
                        "analyzer": "cs_ik_index",
                        "search_analyzer": "cs_ik_search"
                      }
                    }
                  }
                }
                """;
    }
}
