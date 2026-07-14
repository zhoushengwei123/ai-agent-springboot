# Stage 13 客服知识库 RAG 产品化代码阅读指南

> 阅读目标：读懂客服知识库如何从“文本文档导入”到“active 版本混合检索问答”，并保证回答必须带 citation、低置信度不编造、检索链路可 trace。

> 重要更新：2026-07-02 已完成增强版 RAG。本文后续保留基础版阅读内容，但实际代码以“pgvector + Elasticsearch + RRF + Rerank + Spring AI grounded answer”为准。

> 配套学习：如果对 Elasticsearch 不熟悉（倒排索引 / IK 中文分词 / Mapping / Query DSL / BM25 / filter vs should / RRF），先读 `docs/study-notes/elasticsearch-tutorial-for-rag.md`。那一份从零基础讲到本项目实战，和本文档的“增强版先读”章节一一对应。

---

## 0. 增强版先读

最终版 RAG 子系统入口仍然是：

```text
接口：http://localhost:18081/api/v1/cs/rag/chat
body：
{
  "tenantId": 1,
  "knowledgeSpaceId": 1,
  "question": "RAG召回引用知识缺口分析",
  "topK": 3,
  "minSimilarity": 0.45
}
```

完整执行链路：

```text
CustomerKnowledgeRagController#chat
  -> CustomerKnowledgeRagService#chat
     -> CustomerKnowledgeHybridRetrievalService#retrieve
        -> vectorRecall
        -> CustomerKnowledgeElasticKeywordSearchService#search
        -> fuseByWeightedRrf
        -> applyRerank
     -> CustomerKnowledgeRagAnswerService#generateAnswer
     -> saveRetrievalLog(trace_json)
     -> HIT 时 saveCitations
```

新增 ES 重建接口：

```text
接口：http://localhost:18081/api/v1/cs/rag/elasticsearch/rebuild
body：
{
  "tenantId": 1,
  "knowledgeSpaceId": 1
}
```

真实售后政策知识库调试入口：

```text
接口：http://localhost:18081/api/v1/cs/rag/spaces
body：
{
  "tenantId": 1,
  "spaceCode": "RETAIL_AFTER_SALES_POLICY",
  "spaceName": "电商售后服务政策库",
  "spaceType": "POLICY"
}
```

导入真实售后政策：

```text
接口：http://localhost:18081/api/v1/cs/rag/documents/import-text
body：
{
  "tenantId": 1,
  "knowledgeSpaceId": 12,
  "documentKey": "retail-after-sales-policy-2026",
  "title": "2026 电商售后服务政策与客服处理口径",
  "sourceType": "MARKDOWN",
  "sourceUri": "docs/knowledge-base/after-sales-refund-policy.md",
  "content": "这里填 docs/knowledge-base/after-sales-refund-policy.md 的完整 Markdown 内容",
  "activate": true
}
```

真实售后问答验证：

```text
接口：http://localhost:18081/api/v1/cs/rag/chat
body：
{
  "tenantId": 1,
  "knowledgeSpaceId": 12,
  "question": "物流三天没更新了，再不处理我就投诉到 12315，平台应该怎么处理？",
  "topK": 5,
  "minSimilarity": 0.1,
  "chunkTypes": ["policy_clause"]
}
```

预期结果：

```text
hitStatus = HIT
citations.size > 0
retrievedChunks.size = 35
answer 能回答物流异常工单、催查、优惠券安抚、丢件后补发/退款、12315 高风险升级。
```

调试顺序：

```text
1. docker ps，确认 ai-pgvector 和 ai-elasticsearch 都在运行。
2. GET http://127.0.0.1:9200，确认 ES 可访问。
3. POST http://127.0.0.1:9200/_analyze，确认 ik_smart / ik_max_word 可用。
4. POST /api/v1/cs/rag/elasticsearch/rebuild，确认 indexedCount > 0。
5. rebuild 后查 ES count，确认 tenantId + knowledgeSpaceId 的文档数等于当前 PG active chunk 数。
6. POST /api/v1/cs/rag/chat，确认 trace.keywordCandidates / rrfCandidates / rerankCandidates。
7. SQL 查询 cs_knowledge_retrieval_log.trace_json。
```

核心断点：

```text
CustomerKnowledgeHybridRetrievalService#retrieve
重点看 vectorCandidates、keywordCandidates、rrfCandidates、finalCandidates。

CustomerKnowledgeElasticKeywordSearchService#buildSearchJson
重点看 tenantId、knowledgeSpaceId、chunkTypes 是否进入 ES filter。

CustomerKnowledgeHybridRetrievalService#fuseByWeightedRrf
重点看同一 chunkId 是否去重合并，vectorRank / keywordRank 是否同时保留。

CustomerKnowledgeHybridRetrievalService#applyRerank
重点看 rerankProvider、empty-fallback、finalScore。

CustomerKnowledgeRagAnswerService#generateAnswer
重点看 hitStatus、finalCandidates、context、ChatClient 是否降级为模板。

CustomerKnowledgeRagService#saveRetrievalLog
重点看 retrievalStrategy=HYBRID_RERANK、traceJson 是否包含四阶段候选。

CustomerKnowledgeElasticsearchIndexService#deleteIndexedKnowledgeSpace
重点看 tenantId、knowledgeSpaceId 是否来自 rebuild 请求体；正常值示例为 tenantId=1、knowledgeSpaceId=12。
这个断点用于确认 rebuild 不是追加写入，而是先清理该知识空间旧 ES 文档，再按 PG 当前 ACTIVE chunk 重建。
```

预期响应字段：

```text
citations：
只有 HIT 才返回。LOW_CONFIDENCE/NO_HIT 不返回 citation，避免把调试候选误标成答案依据。

retrievedChunks：
RRF 融合候选，用于调试召回池。

trace.vectorCandidates：
pgvector 向量召回候选。

trace.keywordCandidates：
Elasticsearch + IK 关键词召回候选。

trace.rrfCandidates：
Weighted RRF 融合候选。

trace.rerankCandidates：
Rerank 后最终候选。
```

## 1. 阅读前整体认知

本阶段代码有 5 条线：

```text
接口入口线：
CustomerKnowledgeRagController

业务编排线：
CustomerKnowledgeRagService

数据模型线：
customer.rag.entity.*

数据访问线：
customer.rag.mapper.*

向量复用线：
EmbeddingService + HalfvecCodec + pgvector halfvec SQL
```

推荐阅读顺序：

```text
1. 先看 SQL 表：cs_knowledge_space / document / version / chunk / embedding / retrieval_log / message_citation。
2. 再看 Entity，理解字段映射。
3. 再看 Mapper，重点看 halfvec upsert 和 active chunk 检索 SQL。
4. 再看 CustomerKnowledgeRagService#importTextDocument。
5. 再看 CustomerKnowledgeRagService#chat。
6. 最后看 Controller 和 Apifox 请求。
```

阶段总调用链：

```text
导入链路：
POST /api/v1/cs/rag/documents/import-text
  -> require tenant
  -> require active space
  -> findOrCreateDocument
  -> create document_version(STAGING)
  -> splitText
  -> insert cs_knowledge_chunk(STAGING)
  -> EmbeddingService.embedForStorage
  -> upsert cs_knowledge_chunk_embedding
  -> activateVersion
  -> document.activeVersionId = version.id
  -> version/chunk = ACTIVE

问答链路：
POST /api/v1/cs/rag/chat
  -> require tenant
  -> require active space
  -> optional conversation check
  -> optional insert user cs_message
  -> EmbeddingService.embedQueryForSearch
  -> search active chunks by pgvector
  -> save retrieval log
  -> build grounded answer or fallback
  -> optional insert AI cs_message
  -> save cs_message_citation
  -> return answer + citations + retrievedChunks
```

---

## 2. 基础知识

### 2.1 什么是 active version

文档更新不能直接覆盖线上数据。

正确流程：

```text
1. 新内容先导入成 STAGING version。
2. 生成 chunk 和 embedding。
3. 检查通过后切换成 ACTIVE。
4. 旧 ACTIVE 版本改成 ARCHIVED。
5. 旧 ACTIVE chunk 改成 DISABLED。
```

这样新版本失败时，旧版本仍然能继续回答。

### 2.2 什么是 stable_chunk_key

`stable_chunk_key` 不是内容 hash。

```text
stable_chunk_key：这个语义位置是谁，例如 after-sale-policy:chunk:1。
content_hash：这个语义位置的内容是否变化。
```

如果只用内容 hash，内容一变就找不到“同一个位置”的前后版本，无法做 diff。

### 2.3 什么是 citation

citation 是回答依据：

```text
AI 消息 -> 知识空间 -> 文档 -> 文档版本 -> chunk -> 页码/片段/分数
```

生产客服里，回答不能只有文本，还必须能追溯“根据哪份资料回答”。

---

## 3. 按执行顺序逐文件精读

### 3.1 启动类：`src/main/java/com/example/aiagent/AiAgentApplication.java`

关键代码：

```java
@MapperScan(basePackages = {
        "com.example.aiagent.mapper",
        "com.example.aiagent.pgmapper",
        "com.example.aiagent.customer.mapper",
        "com.example.aiagent.customer.rag.mapper"
})
```

讲解：

```text
第 1 步：新增 customer.rag.mapper 扫描。
第 2 步：CsKnowledgeSpaceMapper 等接口才会被注册为 Spring Bean。
第 3 步：如果漏掉，CustomerKnowledgeRagService 启动时会注入失败。
```

### 3.2 Entity：`src/main/java/com/example/aiagent/customer/rag/entity/*.java`

核心实体：

```text
CsKnowledgeSpaceEntity -> cs_knowledge_space
CsKnowledgeDocumentEntity -> cs_knowledge_document
CsKnowledgeDocumentVersionEntity -> cs_knowledge_document_version
CsKnowledgeChunkEntity -> cs_knowledge_chunk
CsKnowledgeChunkEmbeddingEntity -> cs_knowledge_chunk_embedding
CsKnowledgeRetrievalLogEntity -> cs_knowledge_retrieval_log
CsMessageCitationEntity -> cs_message_citation
```

阅读重点：

```text
tenantId：所有表都有租户边界。
knowledgeSpaceId：限制检索空间。
activeVersionId：文档当前线上版本。
stableChunkKey：跨版本稳定定位。
contentHash：判断内容是否变化。
chunkStatus：ACTIVE 才能被检索。
messageId：citation 关联 AI 回复消息。
```

### 3.3 向量 Mapper：`src/main/java/com/example/aiagent/customer/rag/mapper/CsKnowledgeChunkEmbeddingMapper.java`

#### 3.3.1 写入 halfvec

关键代码：

```java
@Insert("""
        INSERT INTO cs_knowledge_chunk_embedding (tenant_id, chunk_id, embedding_model, embedding_dim, embedding, created_at)
        VALUES (#{tenantId}, #{chunkId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
        ON CONFLICT (tenant_id, chunk_id, embedding_model)
        DO UPDATE SET
            embedding_dim = EXCLUDED.embedding_dim,
            embedding = EXCLUDED.embedding,
            created_at = now()
        """)
int upsertEmbedding(...);
```

逐步讲解：

```text
第 1 步：embedding 是 Java 字符串，例如 [0.1,-0.2,...]。
第 2 步：SQL 里用 ::halfvec 转成 PostgreSQL pgvector 类型。
第 3 步：ON CONFLICT 保证同一个 chunk + model 只有一条向量。
第 4 步：重复导入或重跑 embedding 时覆盖旧向量，不插重复数据。
```

#### 3.3.2 active 版本向量检索

关键代码：

```sql
FROM cs_knowledge_chunk_embedding e
JOIN cs_knowledge_chunk c ON c.id = e.chunk_id
JOIN cs_knowledge_document d ON d.id = c.document_id
JOIN cs_knowledge_document_version v ON v.id = c.document_version_id
WHERE e.tenant_id = #{tenantId}
  AND c.tenant_id = #{tenantId}
  AND d.tenant_id = #{tenantId}
  AND v.tenant_id = #{tenantId}
  AND d.knowledge_space_id = #{knowledgeSpaceId}
  AND d.active_version_id = v.id
  AND d.document_status = 'ACTIVE'
  AND v.version_status = 'ACTIVE'
  AND c.chunk_status = 'ACTIVE'
ORDER BY e.embedding <=> #{embedding}::halfvec
LIMIT #{limit}
```

逐步讲解：

```text
第 1 步：从 embedding 表开始，因为 HNSW 排序发生在 embedding 字段上。
第 2 步：JOIN chunk/document/version，拿到 citation 所需字段。
第 3 步：所有表都带 tenant_id，防止跨租户数据混入。
第 4 步：knowledge_space_id 限定知识空间，避免售后问题召回政务政策。
第 5 步：d.active_version_id = v.id 保证只查当前线上版本。
第 6 步：document/version/chunk 都必须 ACTIVE，避免召回草稿、失败或旧版本。
第 7 步：ORDER BY embedding <=> query LIMIT n 保持 pgvector HNSW 可识别的最近邻查询形态。
```

为什么不先全库召回再 Java 过滤：

```text
topK 可能被其它租户、其它空间或旧版本占满，Java 过滤后没有结果。
生产 RAG 的过滤必须尽量前置到 SQL。
```

### 3.4 Service：`src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRagService.java`

#### 3.4.1 创建知识空间

关键代码：

```java
public KnowledgeSpaceResponse createKnowledgeSpace(CreateKnowledgeSpaceRequest request) {
    requireTenantExists(request.tenantId());
    CsKnowledgeSpaceEntity existing = findSpaceByCode(request.tenantId(), request.spaceCode());
    if (existing != null) {
        return toSpaceResponse(existing);
    }
    ...
    spaceMapper.insert(space);
    return toSpaceResponse(space);
}
```

讲解：

```text
第 1 步：校验租户存在。
第 2 步：同租户同 spaceCode 已存在时直接返回，避免重复创建。
第 3 步：新空间默认 ACTIVE。
第 4 步：后续导入和检索都必须带 knowledgeSpaceId。
```

#### 3.4.2 导入文本文档

先给结论：

```text
/api/v1/cs/rag/documents/import-text 当前不是 PaddleOCR / PDF 结构化切片。
它接收的是已经解析好的纯文本 content，使用“段落优先 + 配置化字符上限”的文本切片规则：

1. 统一换行符。
2. 按空行拆成自然段。
3. 多个短段落合并成一个不超过 `customer.rag.importing.chunk-max-chars` 的 chunk。
4. 单个段落超过该上限时，按固定长度硬切。
5. 每个 chunk 写入 cs_knowledge_chunk，再生成 embedding 写入 cs_knowledge_chunk_embedding。
```

关键代码：

```java
CsKnowledgeDocumentVersionEntity version = new CsKnowledgeDocumentVersionEntity();
version.setVersionStatus(STATUS_STAGING);
versionMapper.insert(version);

int chunkMaxChars = importProperties.getChunkMaxChars();
List<String> chunks = splitText(request.content(), chunkMaxChars);

for (int i = 0; i < chunks.size(); i++) {
    CsKnowledgeChunkEntity chunk = buildChunk(request, document, version, text, i);
    chunkMapper.insert(chunk);

    float[] vector = embeddingService.embedForStorage(text);
    embeddingMapper.upsertEmbedding(... HalfvecCodec.encode(vector));
}

if (activate) {
    activateVersion(request.tenantId(), document, version);
}
```

逐步讲解：

```text
第 1 步：先创建 STAGING 版本，不直接影响线上检索。
第 2 步：从 CustomerRagImportProperties 读取 chunkMaxChars。
这个值来自 application.yml 的 customer.rag.importing.chunk-max-chars。
本地 embedding 服务输入上限较小，不能把 650 字硬编码在代码里。

第 3 步：把文本文档切成 chunk。
第 4 步：每个 chunk 先插入 cs_knowledge_chunk。
第 5 步：调用 EmbeddingService.embedForStorage 生成落库向量。
第 6 步：用 HalfvecCodec 编码成 pgvector 文本格式。
第 7 步：通过 upsertEmbedding 写入 halfvec。
第 8 步：activate=true 时才切换 active version。
```

完整切片流程：

```text
第 1 步：Controller 接收 JSON body。
content 字段必须已经是纯文本或 Markdown 文本。
这个接口不负责读取 PDF、Word、OCR JSON，也不识别表格、图片、页码坐标。

第 2 步：Service 校验 tenantId 和 knowledgeSpaceId。
切片前先确认租户和知识空间有效，避免生成无归属的 chunk。

第 3 步：创建 document_version，状态为 STAGING。
STAGING 表示“正在导入”，此时不会被线上检索命中。

第 4 步：读取 customer.rag.importing.chunk-max-chars，当前配置为 220。
这是当前阶段真正的切片方法。

第 5 步：splitText 先把 \r\n 和 \r 统一成 \n。
不同系统的换行符不同，不统一会导致同一文档在 Windows/Linux 上切片结果不一致。

第 6 步：splitText 使用 \n\s*\n 按空行拆自然段。
也就是说，两个换行之间即使有空格，也会被视为段落分隔。

第 7 步：短段落会进入 current 缓冲区。
如果 current + 新段落 + 两个换行不超过 chunkMaxChars，就合并到同一个 chunk。

第 8 步：如果加入新段落会超过 chunkMaxChars，先把 current 保存成一个 chunk。
然后清空 current，让新段落进入下一个 chunk。

第 9 步：如果某个段落本身超过 chunkMaxChars，就调用 splitLongParagraph。
splitLongParagraph 当前是固定长度硬切，不识别句号、标题或表格边界。

第 10 步：所有 chunk 按原文顺序返回。
后续 stableChunkKey 会按顺序生成 documentKey:chunk:1、documentKey:chunk:2。
```

举例：

```text
输入 content：

七天无理由退货政策：
用户签收商品后 7 天内可以申请退货。

以下商品不支持七天无理由：
1. 生鲜商品
2. 定制商品
3. 拆封后影响二次销售的商品

退款将在仓库验收通过后 1-3 个工作日原路退回。
```

如果总长度不超过 chunkMaxChars，切片结果是 1 个 chunk：

```text
chunk 1:
七天无理由退货政策：
用户签收商品后 7 天内可以申请退货。

以下商品不支持七天无理由：
1. 生鲜商品
2. 定制商品
3. 拆封后影响二次销售的商品

退款将在仓库验收通过后 1-3 个工作日原路退回。
```

如果每一段都较长，合并后超过 chunkMaxChars，结果会变成多个 chunk：

```text
chunk 1：前几个自然段，累计不超过 650 字。
chunk 2：后续自然段，累计不超过 650 字。
chunk 3：继续按顺序追加。
```

如果某一个自然段本身超过 chunkMaxChars：

```text
splitLongParagraph 会把它切成：
part 1：第 0 到 chunkMaxChars-1 个字符
part 2：继续从上一个结束位置往后切
part 3：剩余字符
```

当前规则的边界：

```text
1. 它不会识别标题层级。
2. 它不会识别表格结构。
3. 它不会识别图片上下文。
4. 它不会根据 OCR 坐标、页码、版面块做 layout-aware 切片。
5. 它适合阶段 13 客服知识库“纯文本政策/FAQ/Markdown”的最小闭环。
```

和 JTB / PaddleOCR 结构化切片的区别：

```text
stage-13 import-text：
纯文本 -> 空行段落 -> 650 字 chunk -> policy_clause

JTB / OCR layout-aware：
OCR JSON -> 标题/表格/接口说明/图片上下文 -> 多视图 chunk -> 不同 chunkType
```

因此面试时要明确说：

```text
客服知识库 import-text 当前是文本知识导入闭环，用段落优先切片。
如果接 PDF/OCR JSON，会先在解析层识别标题、表格、接口块、图片上下文，再复用 document/version/chunk/embedding/active 这套入库模型。
```

#### 3.4.3 激活版本

关键代码：

```java
oldVersion.setVersionStatus(STATUS_ARCHIVED);
oldChunk.setChunkStatus("DISABLED");

version.setVersionStatus(STATUS_ACTIVE);
newChunk.setChunkStatus(STATUS_ACTIVE);

document.setActiveVersionId(version.getId());
document.setDocumentStatus(DOCUMENT_STATUS_ACTIVE);
```

逐步讲解：

```text
第 1 步：旧 ACTIVE version 改成 ARCHIVED。
第 2 步：旧 ACTIVE chunk 改成 DISABLED。
第 3 步：新 version 改成 ACTIVE。
第 4 步：新 chunk 改成 ACTIVE。
第 5 步：document.activeVersionId 指向新版本。
```

为什么不是删除旧版本：

```text
旧版本要保留用于审计、回滚、diff 和问题复盘。
```

#### 3.4.4 问答主流程

先给结论：

```text
/api/v1/cs/rag/chat 做的是“可追溯客服 RAG 问答”，不是普通 chat。

它的核心顺序是：
1. 校验 tenantId。
2. 校验 knowledgeSpaceId 是否 ACTIVE。
3. 可选校验 conversationId。
4. 有会话时先写用户消息。
5. 问题向量化。
6. 只检索当前租户、当前知识空间、当前 active version、ACTIVE chunk。
7. Java 层按 minSimilarity 过滤。
8. 判断 HIT / LOW_CONFIDENCE / NO_HIT。
9. 写 retrieval_log。
10. HIT 时基于可靠 chunk 生成保守答案。
11. 低置信度或无命中时返回兜底答案。
12. 有会话时写 AI 消息和 citation。
13. 返回 answer、hitStatus、citations、retrievedChunks。
```

关键代码：

```java
float[] queryVector = embeddingService.embedQueryForSearch(request.question());
List<CsKnowledgeChunkVectorResult> rawResults = embeddingMapper.searchActiveChunksByVector(...);

List<CsKnowledgeChunkVectorResult> acceptedResults = rawResults.stream()
        .filter(result -> similarity(result) >= minSimilarity)
        .toList();
String hitStatus = determineHitStatus(rawResults, acceptedResults, minSimilarity);

saveRetrievalLog(...);
String answer = buildGroundedAnswer(request.question(), acceptedResults, hitStatus);
...
saveCitations(...);
```

逐步讲解：

```text
第 1 步：问题向量化。
第 2 步：用 pgvector 检索 active chunk。
第 3 步：Java 层按 minSimilarity 过滤低分结果。
第 4 步：判断 HIT、LOW_CONFIDENCE 或 NO_HIT。
第 5 步：保存 retrieval_log。
第 6 步：HIT 时基于 citation 片段生成保守答案。
第 7 步：LOW_CONFIDENCE/NO_HIT 时返回兜底话术，不编造。
第 8 步：有 conversationId 时写用户消息、AI 消息和 citation。
```

逐行级执行说明：

```text
第 1 步：long start = System.currentTimeMillis()
记录请求开始时间，用于计算 retrieval_log.latency_ms。

第 2 步：requireTenantExists(request.tenantId())
确认租户存在；tenantId 是所有知识库、会话、消息、citation 的隔离边界。

第 3 步：requireActiveSpace(request.tenantId(), request.knowledgeSpaceId())
确认知识空间属于当前租户且状态为 ACTIVE。
如果空间不存在、跨租户或未启用，直接阻断。

第 4 步：requireConversationIfPresent(...)
conversationId 可选。
传了就校验会话归属，并在后续写 cs_message 和 cs_message_citation。
没传就只做临时 RAG 问答。

第 5 步：insertConversationMessage(... SENDER_TYPE_CUSTOMER ...)
如果绑定了会话，先把用户问题写入 cs_message。
这样 AI 回复和 citation 才能挂到同一条会话链路上。

第 6 步：normalizeTopK(request.topK())
topK 不传默认 3，最大限制 8，避免一次召回太多 chunk。

第 7 步：normalizeMinSimilarity(request.minSimilarity())
minSimilarity 是低置信度兜底阈值。
不传默认 0.45，最大限制 0.95。

第 8 步：String queryId = "cs-rag-" + UUID.randomUUID()
queryId 是一次 RAG 检索的链路 ID，会写入 retrieval_log 和 citation。

第 9 步：embeddingService.embedQueryForSearch(request.question())
把用户问题转成查询向量。
查询向量必须和导入时的 embedding 模型、维度策略一致。

第 10 步：embeddingMapper.searchActiveChunksByVector(...)
执行 pgvector 相似度检索。
SQL 层会限定 tenant、knowledgeSpace、activeVersion、ACTIVE chunk 和 embeddingModel。

第 11 步：acceptedResults = rawResults.stream().filter(similarity >= minSimilarity)
rawResults 是 SQL topK 原始召回。
acceptedResults 是真正允许进入答案和 citation 的可靠召回。

第 12 步：determineHitStatus(rawResults, acceptedResults, minSimilarity)
rawResults 为空 -> NO_HIT。
rawResults 不为空但 acceptedResults 为空 -> LOW_CONFIDENCE。
acceptedResults 不为空 -> HIT。

第 13 步：saveRetrievalLog(...)
不管 HIT 还是 LOW_CONFIDENCE / NO_HIT，都写检索日志。
这样才能复盘为什么没有回答或为什么低置信度。

第 14 步：buildGroundedAnswer(...)
HIT 时用 acceptedResults 拼保守答案。
LOW_CONFIDENCE / NO_HIT 时返回“未找到足够可靠来源，请转人工”的兜底答案。

第 15 步：insertConversationMessage(... SENDER_TYPE_AI ...)
如果绑定会话，把 AI 回复写入 cs_message。
llmGenerated=true 表示这是系统/AI 生成消息。

第 16 步：saveCitations(...)
只保存 acceptedResults 的 citation。
低于 minSimilarity 的 rawResults 不进入 citation，避免把不可靠资料标成回答依据。

第 17 步：return CustomerRagChatResponse(...)
citations 表示答案真正采用的来源。
retrievedChunks 表示 SQL 原始召回，用于调试召回质量。
```

三个命中状态：

```text
HIT：
rawResults 不为空，且至少一个结果 similarity >= minSimilarity。
结果：生成基于引用片段的答案；有 conversationId 时写 AI message 和 citation。

LOW_CONFIDENCE：
rawResults 不为空，但没有结果达到 minSimilarity。
结果：返回兜底话术；有 conversationId 时写 AI message，但 citation 为空。

NO_HIT：
rawResults 为空。
结果：返回兜底话术；retrievedChunks 为空；citation 为空。
```

为什么 response 同时返回 citations 和 retrievedChunks：

```text
citations：
只包含 acceptedResults，代表答案真正采用的可靠依据。

retrievedChunks：
包含 rawResults，代表 pgvector 原始召回。
即使某些结果低于 minSimilarity，也会出现在 retrievedChunks 中，方便调试阈值和召回质量。
```

### 3.5 Controller：`src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRagController.java`

关键代码：

```java
@RequestMapping(value = "/api/v1/cs/rag", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerKnowledgeRagController {
```

讲解：

```text
第 1 步：所有阶段 3 接口统一走 /api/v1/cs/rag。
第 2 步：和旧学习接口 /api/rag、/api/debug/rag/jtb 区分。
第 3 步：Controller 不写业务逻辑，只接收请求并调用 Service。
```

---

## 4. Apifox 调试指南

默认地址：

```text
http://localhost:8081
```

如果 8081 被占用，临时使用：

```text
http://localhost:18081
```

### 4.1 推荐调用顺序

```text
1. POST /api/v1/cs/rag/spaces
2. POST /api/v1/cs/rag/documents/import-text
3. POST /api/v1/cs/foundation/conversations
4. POST /api/v1/cs/rag/chat，传 conversationId，验证 HIT 和 citation
5. POST /api/v1/cs/rag/chat，提高 minSimilarity，验证 LOW_CONFIDENCE 兜底
6. POST /api/v1/cs/rag/chat，换错误 tenantId，验证租户隔离
7. SQL 查询 cs_message_citation 和 cs_knowledge_retrieval_log
```

### 4.2 创建知识空间

```text
POST http://localhost:8081/api/v1/cs/rag/spaces
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "spaceCode": "RETAIL_POLICY_STAGE3",
  "spaceName": "阶段3电商售后政策库",
  "spaceType": "POLICY"
}
```

预期响应：

```json
{
  "id": 11,
  "tenantId": 1,
  "spaceCode": "RETAIL_POLICY_STAGE3",
  "spaceName": "阶段3电商售后政策库",
  "spaceType": "POLICY",
  "spaceStatus": "ACTIVE",
  "defaultLocale": "zh-CN"
}
```

### 4.3 导入文本文档

```text
POST http://localhost:8081/api/v1/cs/rag/documents/import-text
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 11,
  "documentKey": "after-sale-policy-stage3",
  "title": "阶段3售后政策",
  "sourceType": "TEXT",
  "sourceUri": "inline:text",
  "content": "七天无理由退货政策：用户签收商品次日起七天内，可以申请无理由退货。商品必须保持完好，不影响二次销售，附件、赠品、发票需要一并退回。定制商品、鲜活易腐商品、拆封后影响安全或卫生的商品不适用七天无理由退货。\n\n退款时效政策：退货商品仓库签收并质检通过后，系统将在一到三个工作日内原路退回货款。银行卡到账时间以银行处理为准，通常不超过七个工作日。\n\n物流异常处理：如果物流超过三天没有更新，客服应先查询承运商轨迹。如果确认丢件或长时间滞留，可以为用户创建物流异常工单，并根据订单金额和会员等级提供补偿券。\n\n发票补开规则：用户可以在订单完成后三十天内申请补开发票。补开发票需要提供订单号、发票抬头、税号和接收邮箱。已经开具纸质发票的订单不能重复开具电子发票。",
  "activate": true
}
```

预期响应：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 11,
  "documentId": 121,
  "documentVersionId": 121,
  "versionNo": 1,
  "chunkCount": 1,
  "embeddingCount": 1,
  "versionStatus": "ACTIVE",
  "activated": true
}
```

### 4.4 创建会话

```text
POST http://localhost:8081/api/v1/cs/foundation/conversations
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "firstMessage": "我想咨询售后政策"
}
```

预期响应重点字段：

```json
{
  "id": 3503,
  "tenantId": 1,
  "conversationStatus": "OPEN"
}
```

### 4.5 RAG HIT 问答

```text
POST http://localhost:8081/api/v1/cs/rag/chat
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 11,
  "conversationId": 3503,
  "question": "七天无理由退货需要满足什么条件？",
  "topK": 3,
  "minSimilarity": 0.1
}
```

预期响应重点字段：

```json
{
  "hitStatus": "HIT",
  "userMessageId": 7006,
  "aiMessageId": 7007,
  "citations": [
    {
      "chunkId": 961,
      "documentTitle": "阶段3售后政策",
      "sectionTitle": "阶段3售后政策 #1",
      "score": 0.8713720891271464,
      "citationText": "七天无理由退货政策..."
    }
  ],
  "retrievedChunks": [
    {
      "chunkId": 961,
      "stableChunkKey": "after-sale-policy-stage3:chunk:1",
      "chunkType": "policy_clause"
    }
  ]
}
```

### 4.6 低置信度兜底

```text
POST http://localhost:8081/api/v1/cs/rag/chat
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 11,
  "question": "火星基地入住资格是什么？",
  "topK": 3,
  "minSimilarity": 0.95
}
```

预期响应：

```json
{
  "answer": "根据现有客服知识库资料，未找到足够可靠的来源回答该问题。请转人工确认，避免误导用户。",
  "hitStatus": "LOW_CONFIDENCE",
  "citations": []
}
```

### 4.7 租户隔离反向测试

```text
POST http://localhost:8081/api/v1/cs/rag/chat
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 2,
  "knowledgeSpaceId": 11,
  "question": "七天无理由退货条件是什么？",
  "topK": 3,
  "minSimilarity": 0.1
}
```

预期响应：

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "知识空间不存在或不属于当前租户 knowledgeSpaceId=11"
}
```

### 4.8 数据库核验

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "select count(*) as citation_count from cs_message_citation where tenant_id=1 and message_id=7007;"
```

预期：

```text
citation_count = 1
```

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "select query_id, hit_status, top_k, jsonb_array_length(result_chunk_ids) as result_count from cs_knowledge_retrieval_log where tenant_id=1 order by created_at desc limit 2;"
```

预期：

```text
能看到 HIT 和 LOW_CONFIDENCE 两条检索日志。
```

---

## 5. 断点调试指南

### 5.1 导入文档

断点：

```text
CustomerKnowledgeRagController#importTextDocument
CustomerKnowledgeRagService#importTextDocument
CustomerKnowledgeRagService#splitText
CustomerKnowledgeRagService#buildChunk
CsKnowledgeChunkEmbeddingMapper#upsertEmbedding
CustomerKnowledgeRagService#activateVersion
```

重点观察变量：

```text
request.tenantId：应为 1。
space.id：应等于 knowledgeSpaceId。
sourceHash：同一 content 多次导入应一致。
version.versionStatus：开始是 STAGING，激活后是 ACTIVE。
chunks.size：取决于 content 长度和空行段落数量；短文档可能为 1，长文档应大于 1。
chunk.stableChunkKey：格式应为 documentKey:chunk:序号，例如 after-sale-policy-stage3:chunk:1。
vector.length：应等于 EmbeddingService.storageDimension。
document.activeVersionId：激活后等于 version.id。
```

切片断点重点看：

```text
CustomerKnowledgeRagService#splitText

content：HTTP body 中传入的原始正文。
maxChars：来自 customer.rag.importing.chunk-max-chars，当前真实售后政策验证使用 220。
normalized：应把 \r\n / \r 统一成 \n，并去掉首尾空白。
paragraphs.length：按空行拆出来的自然段数量。
paragraph：当前循环处理的原始段落。
cleaned：trim 后的段落文本，空白段落会被跳过。
current.length()：当前正在合并的 chunk 长度。
current.length() + cleaned.length() + 2 > maxChars：为 true 时会先把 current 固化成一个 chunk。
chunks：最终切片列表，顺序必须和原文顺序一致。

正常现象：
1. 如果 content 很短，paragraphs 可能有多段，但 chunks.size 仍然可能是 1，因为短段落会合并。
2. 如果某个段落本身超过 chunkMaxChars，会进入 splitLongParagraph。
3. 如果 content 只有空白，chunks 为空并抛出 content 切分后为空。
```

长段落断点重点看：

```text
CustomerKnowledgeRagService#splitLongParagraph

paragraph.length()：必须大于 maxChars 才应该进入这个方法。
start：当前片段起始下标。
end：当前片段结束下标，最后一段通常小于 start + maxChars。
parts.size：超长段落会被拆成几个固定长度片段。

正常现象：
1. 每个 part 的长度不超过 chunkMaxChars。
2. start 每轮等于上一轮 end，不应该重叠或跳跃。
3. 这是硬切，可能切断句子；这是当前 import-text 的已知边界。
```

chunk 构造断点重点看：

```text
CustomerKnowledgeRagService#buildChunk

text：当前 chunk 正文。
index：从 0 开始的 chunk 顺序号。
contentHash：当前 chunk 自己的 SHA-256，不是整份文档的 sourceHash。
chunk.stableChunkKey：由 documentKey + chunk 序号生成，不包含 contentHash。
chunk.chunkType：当前固定为 policy_clause。
chunk.sectionNo：index + 1。
chunk.sectionTitle：文档标题 + #序号。
chunk.chunkStatus：insert 前必须是 STAGING。

正常现象：
1. 同一个 documentKey 的同一次导入中，stableChunkKey 按 chunk:1、chunk:2 递增。
2. 同一位置内容变化时，stableChunkKey 可能不变，但 contentHash 会变化。
3. activateVersion 执行前，chunkStatus 不应该是 ACTIVE。
```

异常判断：

```text
embedding upsert 报类型错误：检查 SQL 是否使用 #{embedding}::halfvec。
Mapper 注入失败：检查 AiAgentApplication 是否扫描 customer.rag.mapper。
version ACTIVE 但 chunk 不是 ACTIVE：检索不会命中。
```

### 5.2 RAG 问答

断点：

```text
CustomerKnowledgeRagController#chat
CustomerKnowledgeRagService#chat
CsKnowledgeChunkEmbeddingMapper#searchActiveChunksByVector
CustomerKnowledgeRagService#determineHitStatus
CustomerKnowledgeRagService#buildGroundedAnswer
CustomerKnowledgeRagService#saveRetrievalLog
CustomerKnowledgeRagService#saveCitations
```

重点观察变量：

```text
request.question：用户问题。
request.tenantId：应为当前租户，例如 1。
request.knowledgeSpaceId：应为已创建且 ACTIVE 的知识空间 ID。
request.conversationId：可为空；不为空时必须属于当前租户。
topK：normalize 后默认 3，最大 8。
minSimilarity：normalize 后默认 0.45，最大 0.95。
queryVector.length：查询向量维度，应和 embedding 存储维度策略一致。
rawResults：pgvector 原始召回，最多 topK 条。
acceptedResults：相似度过滤后的结果，只包含 similarity >= minSimilarity 的 chunk。
hitStatus：HIT / LOW_CONFIDENCE / NO_HIT。
queryId：应以 cs-rag- 开头，同一次请求内 retrieval_log 和 citation 使用同一个值。
userMessageId：只有 conversationId 不为空时才有值。
aiMessageId：只有 conversationId 不为空时才有值。
citations：接口响应中的 citations 来自 acceptedResults，不来自 rawResults。
retrievedChunks：接口响应中的 retrievedChunks 来自 rawResults，用于调试召回质量。
```

chat 主流程断点细看：

```text
第 1 个断点：CustomerKnowledgeRagService#chat 方法开头。
看 request.tenantId / knowledgeSpaceId / conversationId / question 是否来自 HTTP body。

第 2 个断点：requireActiveSpace 之后。
看知识空间是否属于当前租户，spaceStatus 是否为 ACTIVE。

第 3 个断点：insertConversationMessage 写用户消息之后。
如果传了 conversationId，userMessageId 应该不是 null。
如果没传 conversationId，userMessageId 应该保持 null。

第 4 个断点：queryVector 生成之后。
queryVector.length 应该大于 0。
如果这里失败，通常是 embedding 服务不可用或模型配置错误。

第 5 个断点：searchActiveChunksByVector 返回之后。
rawResults.size 应该小于等于 topK。
rawResults 中每条结果应包含 chunkId、documentId、documentVersionId、contentText、distance。

第 6 个断点：acceptedResults 生成之后。
对比 rawResults 和 acceptedResults：
rawResults 是数据库原始召回。
acceptedResults 是通过 minSimilarity 过滤后的可靠依据。

第 7 个断点：determineHitStatus 返回之后。
rawResults 为空 -> NO_HIT。
rawResults 不为空但 acceptedResults 为空 -> LOW_CONFIDENCE。
acceptedResults 不为空 -> HIT。

第 8 个断点：saveRetrievalLog。
看 log.queryId、log.resultChunkIds、log.hitStatus、log.latencyMs。
无论 HIT / LOW_CONFIDENCE / NO_HIT，都应该写日志。

第 9 个断点：buildGroundedAnswer。
HIT 时 answer 应包含命中的知识片段和来源。
LOW_CONFIDENCE / NO_HIT 时 answer 应是兜底话术。

第 10 个断点：saveCitations。
只有 conversationId 不为空，并且 acceptedResults 不为空时，才会写 citation。
citation.messageId 应等于 aiMessageId，不是 userMessageId。
```

三种场景的预期变量：

```text
HIT：
rawResults.size > 0
acceptedResults.size > 0
hitStatus = HIT
response.citations.size > 0
response.retrievedChunks.size > 0

LOW_CONFIDENCE：
rawResults.size > 0
acceptedResults.size = 0
hitStatus = LOW_CONFIDENCE
response.citations.size = 0
response.retrievedChunks.size > 0

NO_HIT：
rawResults.size = 0
acceptedResults.size = 0
hitStatus = NO_HIT
response.citations.size = 0
response.retrievedChunks.size = 0
```

正常值示例：

```text
question = 七天无理由退货需要满足什么条件？
rawResults[0].chunkId = 961
similarity = 0.8713720891271464
hitStatus = HIT
aiMessageId = 7007
```

### 5.3 低置信度兜底

断点：

```text
CustomerKnowledgeRagService#determineHitStatus
CustomerKnowledgeRagService#buildGroundedAnswer
```

请求：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 11,
  "question": "火星基地入住资格是什么？",
  "topK": 3,
  "minSimilarity": 0.95
}
```

重点观察变量：

```text
rawResults：可能有召回。
acceptedResults：应为空。
hitStatus：LOW_CONFIDENCE。
answer：必须是兜底话术。
citations：必须为空。
```

### 5.4 租户隔离

断点：

```text
CustomerKnowledgeRagService#requireActiveSpace
GlobalExceptionHandler#handleIllegalArgument
```

请求：

```json
{
  "tenantId": 2,
  "knowledgeSpaceId": 11,
  "question": "七天无理由退货条件是什么？"
}
```

重点观察变量：

```text
space.tenantId = 1
tenantId = 2
```

预期：

```text
抛 IllegalArgumentException。
不会执行向量检索。
不会写 retrieval_log。
```

---

## 6. 阶段总流程图

```text
创建空间：
POST /api/v1/cs/rag/spaces
  -> requireTenantExists
  -> findSpaceByCode
  -> insert cs_knowledge_space

导入文本：
POST /api/v1/cs/rag/documents/import-text
  -> requireTenantExists
  -> requireActiveSpace
  -> findOrCreateDocument
  -> insert document_version(STAGING)
  -> splitText
  -> insert chunk(STAGING)
  -> embedForStorage
  -> upsert embedding::halfvec
  -> activateVersion
     -> old version ARCHIVED
     -> old chunk DISABLED
     -> new version ACTIVE
     -> new chunk ACTIVE
     -> document.activeVersionId = new version

问答：
POST /api/v1/cs/rag/chat
  -> requireTenantExists
  -> requireActiveSpace
  -> optional insert user message
  -> embedQueryForSearch
  -> searchActiveChunksByVector
  -> acceptedResults by minSimilarity
  -> save retrieval_log
  -> HIT: build answer with citation
  -> LOW_CONFIDENCE/NO_HIT: fallback
  -> optional insert AI message
  -> save message citations
```

---

## 7. 阅读完成自测题

### 题 1：为什么检索 SQL 必须过滤 `d.active_version_id = v.id`？

答案：

```text
为了保证只召回当前线上版本。如果不加这个条件，旧版本、STAGING 版本或失败版本都可能被召回，导致答案引用过期资料。
```

### 题 2：为什么 citation 要写入 `cs_message_citation`，不能只在接口响应返回？

答案：

```text
接口响应只存在当前请求里。citation 落库后，会话回放、质检、主管复核、审计才能追溯 AI 回答依据。
```

### 题 3：为什么向量写入要自定义 SQL？

答案：

```text
MyBatis-Plus 不认识 PostgreSQL pgvector 的 halfvec 类型。必须在 SQL 里使用 #{embedding}::halfvec，把 Java 字符串转成数据库向量类型。
```

### 题 4：为什么低置信度时不调用模型自由回答？

答案：

```text
RAG 的核心是基于资料回答。低置信度说明没有可靠来源，继续生成容易幻觉。生产客服应兜底转人工或提示补充知识库。
```

### 题 5：`stableChunkKey` 和 `contentHash` 有什么区别？

答案：

```text
stableChunkKey 表示稳定位置，跨版本尽量不变；contentHash 表示内容是否变化。二者配合才能做版本 diff。
```

### 题 6：为什么阶段 13 只支持文本导入，没有直接做 PDF/Word/OCR？

答案：

```text
本阶段目标是先打通产品化 RAG 核心闭环：space、version、chunk、embedding、active、citation、fallback。PDF/Word/OCR 解析只是上游输入形式，后续可复用同一导入模型。
```

### 题 7：如何证明租户隔离在客服 RAG 中生效？

答案：

```text
用 tenantId=1 创建知识空间 knowledgeSpaceId=11，再用 tenantId=2 调用 chat。系统返回 400，提示知识空间不属于当前租户，且不会执行向量检索。
```

### 题 8：如果文档更新失败，为什么旧版本还能继续服务？

答案：

```text
新版本先进入 STAGING。只有 activateVersion 成功后，document.activeVersionId 才切到新版本。失败时旧 ACTIVE 版本和旧 ACTIVE chunk 仍然存在并可被检索。
```
