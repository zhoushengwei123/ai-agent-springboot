package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagElasticsearchProperties;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRecallCandidate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 客服知识库 Elasticsearch 关键词召回服务。
 *
 * <p>这个类负责把用户问题交给 ES，用 IK 中文分词、BM25、短语匹配和标题字段加权召回 chunk。
 * 它不负责向量召回、不负责 RRF 融合、不负责答案生成；它只输出关键词一路的候选列表。</p>
 *
 * <p>为什么必须有关键词召回：
 * 向量召回擅长语义相近，但对订单规则编号、政策条款名、接口名、错误码、12315 这类精确词不稳定。
 * ES + IK 能把中文短词、专有名词、编号和短语召回补上，是生产 RAG 常见的第二路召回。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerKnowledgeElasticKeywordSearchService {

    private final CustomerRagElasticsearchProperties properties;
    private final CustomerKnowledgeElasticsearchClient elasticsearchClient;
    private final ObjectMapper objectMapper;

    /**
     * 执行关键词召回。
     *
     * @param tenantId 当前租户 ID，必须作为 ES filter，防止跨租户召回。
     * @param knowledgeSpaceId 当前知识空间 ID，必须作为 ES filter，防止跨知识库召回。
     * @param question 用户原始问题，会进入 ES multi_match 和 match_phrase。
     * @param chunkTypes 可选 chunk 类型过滤；为空表示不过滤类型。
     * @param limit 关键词召回候选数。
     * @return ES 关键词候选，按 ES score 降序排列。
     */
    public List<CustomerKnowledgeRecallCandidate> search(Long tenantId,
                                                         Long knowledgeSpaceId,
                                                         String question,
                                                         List<String> chunkTypes,
                                                         int limit) {
        // 第 1 步：如果 ES 开关关闭，直接返回空列表。
        // 上层会把 keywordAvailable=false 写入 trace，而不是让 RAG 接口失败。
        if (!properties.isEnabled()) {
            return List.of();
        }

        // 第 2 步：构造 ES 搜索 JSON。
        // query 中 filter 负责租户、空间、状态隔离；should 负责相关性打分。
        String searchJson = buildSearchJson(tenantId, knowledgeSpaceId, question, chunkTypes, limit, false);

        // 第 3 步：执行 ES 搜索。
        // 如果 ES 未启动、索引不存在或 IK 插件异常，这里会抛异常，由上层统一降级。
        JsonNode response = elasticsearchClient.search(properties.getIndexName(), searchJson);

        // 第 4 步：解析 hits.hits 成统一候选对象。
        // 统一候选对象后续可以直接进入 RRF，不需要再关心它来自 ES 还是 pgvector。
        return parseHits(response);
    }

    /**
     * 执行 Exact Recall。
     *
     * <p>该通道只用于路由器识别出的政策编号、错误码或条款号。它仍然应用与普通关键词检索完全相同的
     * tenant/知识空间/ACTIVE filter，但相关性条件收窄为标题、章节、稳定 key 和正文的短语精确匹配，
     * 不用泛化 multi_match 把“看起来像”编号的文本混进候选池。</p>
     */
    public List<CustomerKnowledgeRecallCandidate> searchExact(Long tenantId,
                                                              Long knowledgeSpaceId,
                                                              String exactToken,
                                                              List<String> chunkTypes,
                                                              int limit) {
        if (!properties.isEnabled()) {
            return List.of();
        }
        String searchJson = buildSearchJson(tenantId, knowledgeSpaceId, exactToken, chunkTypes, limit, true);
        JsonNode response = elasticsearchClient.search(properties.getIndexName(), searchJson);
        return parseHits(response);
    }

    private String buildSearchJson(Long tenantId,
                                   Long knowledgeSpaceId,
                                   String question,
                                   List<String> chunkTypes,
                                   int limit,
                                   boolean exactOnly) {
        try {
            // 第 1 步：手工构造 JSON 树而不是字符串拼接。
            // 这样可以避免用户问题中出现引号、换行时破坏 JSON。
            var root = objectMapper.createObjectNode();

            // 第 2 步：设置 size。
            // size 是 ES 关键词这一路的候选池大小，不是最终返回给用户的 topK。
            root.put("size", limit);

            // 第 3 步：只取 RAG 需要的字段。
            // 不返回无关字段可以降低 ES 响应体积，尤其是 chunk 正文较长时更明显。
            var source = root.putArray("_source");
            source.add("chunkId");
            source.add("documentId");
            source.add("documentVersionId");
            source.add("documentTitle");
            source.add("stableChunkKey");
            source.add("chunkType");
            source.add("sectionTitle");
            source.add("sectionPath");
            source.add("pageStart");
            source.add("pageEnd");
            source.add("contentText");

            // 第 4 步：创建 bool query。
            // filter 不参与分数，should 参与分数；这是 ES 查询里最重要的职责分离。
            var bool = root.putObject("query")
                    .putObject("bool");

            // 第 5 步：写入 filter。
            // 租户、知识空间、active 状态必须做硬过滤，不能作为 should 打分条件。
            var filter = bool.putArray("filter");
            filter.addObject().putObject("term").put("tenantId", tenantId);
            filter.addObject().putObject("term").put("knowledgeSpaceId", knowledgeSpaceId);
            filter.addObject().putObject("term").put("chunkStatus", "ACTIVE");
            filter.addObject().putObject("term").put("versionStatus", "ACTIVE");
            filter.addObject().putObject("term").put("documentStatus", "ACTIVE");

            // 第 6 步：如果调用方传了 chunkTypes，则追加 terms filter。
            // 这样 FAQ、policy_clause、troubleshooting_step 可以按业务场景定向检索。
            if (chunkTypes != null && !chunkTypes.isEmpty()) {
                var terms = filter.addObject().putObject("terms").putArray("chunkType");
                for (String chunkType : chunkTypes) {
                    if (StringUtils.hasText(chunkType)) {
                        terms.add(chunkType);
                    }
                }
            }

            // 第 7 步：写入 should 相关性条件。
            // 普通 Sparse 用 multi_match 覆盖正文、章节、标题；Exact Recall 则只放精确字段/短语，
            // 避免一个政策编号被分词后与大量相似文本混淆。
            var should = bool.putArray("should");
            if (!exactOnly) {
                var multiMatch = should.addObject().putObject("multi_match");
                multiMatch.put("query", question);
                multiMatch.put("type", "best_fields");
                var fields = multiMatch.putArray("fields");
                fields.add("contentText^3.0");
                fields.add("sectionTitle^2.0");
                fields.add("documentTitle^1.5");
                fields.add("sectionPath^1.2");
            }

            var phrase = should.addObject().putObject("match_phrase").putObject("contentText");
            phrase.put("query", question);
            phrase.put("boost", 2.0);

            var titlePhrase = should.addObject().putObject("match_phrase").putObject("sectionTitle");
            titlePhrase.put("query", question);
            titlePhrase.put("boost", exactOnly ? 5.0 : 1.5);

            if (exactOnly) {
                var documentPhrase = should.addObject().putObject("match_phrase").putObject("documentTitle");
                documentPhrase.put("query", question);
                documentPhrase.put("boost", 4.0);
                var stableKeyTerm = should.addObject().putObject("term").putObject("stableChunkKey.keyword");
                stableKeyTerm.put("value", question);
                stableKeyTerm.put("boost", 8.0);
            }

            // 第 8 步：至少命中一个 should。
            // 没有这个条件时，只满足 filter 的所有 active chunk 都可能返回。
            bool.put("minimum_should_match", 1);

            // 第 9 步：返回 JSON 字符串。
            return objectMapper.writeValueAsString(root);
        } catch (Exception exception) {
            throw new IllegalStateException("构造 Elasticsearch 关键词查询失败", exception);
        }
    }

    private List<CustomerKnowledgeRecallCandidate> parseHits(JsonNode response) {
        // 第 1 步：定位 hits.hits。
        // ES 响应结构固定为 { hits: { hits: [ ... ] } }。
        JsonNode hits = response.path("hits").path("hits");

        // 第 2 步：初始化结果列表。
        List<CustomerKnowledgeRecallCandidate> candidates = new ArrayList<>();

        // 第 3 步：按 ES 返回顺序逐条转换。
        // ES 默认已按 _score 降序排列，所以 i + 1 就是关键词召回排名。
        for (int i = 0; i < hits.size(); i++) {
            JsonNode hit = hits.get(i);
            JsonNode source = hit.path("_source");

            // 第 4 步：创建统一候选对象。
            CustomerKnowledgeRecallCandidate candidate = new CustomerKnowledgeRecallCandidate();
            candidate.setChunkId(source.path("chunkId").asLong());
            candidate.setDocumentId(source.path("documentId").asLong());
            candidate.setDocumentVersionId(source.path("documentVersionId").asLong());
            candidate.setDocumentTitle(source.path("documentTitle").asText(null));
            candidate.setStableChunkKey(source.path("stableChunkKey").asText(null));
            candidate.setChunkType(source.path("chunkType").asText(null));
            candidate.setSectionTitle(source.path("sectionTitle").asText(null));
            candidate.setSectionPath(source.path("sectionPath").asText(null));
            candidate.setPageStart(source.path("pageStart").isMissingNode() || source.path("pageStart").isNull()
                    ? null : source.path("pageStart").asInt());
            candidate.setPageEnd(source.path("pageEnd").isMissingNode() || source.path("pageEnd").isNull()
                    ? null : source.path("pageEnd").asInt());
            candidate.setContentText(source.path("contentText").asText(null));

            // 第 5 步：写入关键词排名和分数。
            // ES _score 是 BM25/phrase/field boost 的综合分，不能直接和向量相似度相加。
            candidate.setKeywordRank(i + 1);
            candidate.setKeywordScore(hit.path("_score").asDouble(0.0));

            // 第 6 步：加入结果列表。
            candidates.add(candidate);
        }

        // 第 7 步：返回关键词候选。
        return candidates;
    }
}
