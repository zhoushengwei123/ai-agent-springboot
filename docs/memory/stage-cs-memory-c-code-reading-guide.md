# 客服 Agent 长期记忆向量检索代码阅读指南（阶段 C：混合召回）

> 配套总结文档：`stage-cs-memory-c-summary.md`
> 阅读对象：熟悉 Spring 但第一次接触「向量检索 + 混合召回」的工程师
> 建议先读阶段 A/B 的阅读指南，本指南在其基础上扩展

---

## 1. 阅读前整体认知

### 1.1 阶段 C 在记忆系统里的位置

```text
阶段 A：会话记忆槽位（cs_conversation_memory）  —— 当前会话内的多轮指代
阶段 B：事件型长期记忆（cs_customer_memory_event）—— 跨会话事件沉淀（只写不读）
阶段 C：向量检索（cs_customer_memory_embedding）—— ★ 让 B 沉淀的事件"被读出来用"
                                                 ★ 整个长期记忆系统的灵魂
```

### 1.2 阶段 C 的代码有几条线

```text
共 2 条主链路：

【写入链路】（扩展阶段 B 的 insertEvent）
  事件 insert 落库
    │
    ├─ importance ≥ 0.4？
    │   ├─ 是 → EmbeddingService.embedForStorage(content) → HalfvecCodec.encode → upsertEmbedding
    │   └─ 否 → 跳过（embedding_status 留 NULL，走 SQL 召回）

【读取链路】（改造阶段 A 的 executeMemoryLoad）
  userMessage
    │
    ├─ 路径 A（向量召回）：embedQueryForSearch → searchByVector（HNSW + <=>）→ score=1-distance
    ├─ 路径 B（SQL 召回）：selectList(customer_id + created_at DESC) → score=recency 归一化
    │
    └─ mergeAndRank：eventId 去重 + score 降序 + topK=5
         │
         ▼
  state.RELATED_MEMORIES → buildToolUserPrompt 注入 → 模型能看到历史事件
```

### 1.3 复用的现成基础设施（零新依赖）

| 组件 | 阶段 C 用途 |
|---|---|
| `EmbeddingService.embedForStorage/embedQueryForSearch` | 文本→4000维向量，5120→4000 截断内部做 |
| `HalfvecCodec.encode(float[])` | float[] → "[0.1,-0.2,...]" 字符串 |
| `::halfvec` SQL 转型 + `<=>` 操作符 | 写入和检索的 pgvector 语法 |
| `EmbeddingModelProperties.model()` | 模型名 Qwen3.6-27B-Q3_K_M.gguf |
| HNSW + halfvec_cosine_ops 索引范式 | 对齐 cs_knowledge_chunk_embedding_hnsw |

**关键认知**：阶段 C 没有造任何新基础设施，全部复用项目 RAG 知识库已经在用的 pgvector 链路。区别只是「向量化的对象」从知识库 chunk 变成了客户事件。

---

## 2. 基础知识

### 知识点 1：什么是「选择性 embedding」（计划书 §8.6.1）

```text
朴素做法：所有事件都向量化
问题：ORDER_QUERIED 这种"看了一眼订单"的低价值高频事件，每次查订单都写一条，
      全向量化会让向量库大占比是这种噪声，召回时挤掉真正相关的事件。

选择性 embedding：
  importance ≥ 0.4  → 向量化（BUSINESS_ACTION_EXECUTED=0.85、HIGH_RISK=0.9、RETURN_ELIGIBILITY=0.4）
  importance < 0.4  → 不向量化（ORDER_QUERIED=0.3），只走 SQL 结构化召回

代价：ORDER_QUERIED 不能做语义召回（但用 SQL 按 customer_id+时间 也能召回）
收益：向量库干净、召回质量高、embedding 调用成本砍掉一大半
```

类比：图书馆不会把每本杂志都做索引（太杂），只给"重要书籍"做索引，杂志按出版日期翻就行。

### 知识点 2：pgvector 的 `<=>` 操作符和 HNSW 索引

```text
<=> ：余弦距离操作符（halfvec_cosine_ops 索引对应）
      返回值 0~2，0=完全相同，2=完全相反
      similarity = 1 - distance（service 层转换）

HNSW 索引：Hierarchical Navigable Small World
      一种近似最近邻（ANN）索引，比暴力扫描快几个数量级
      m=16（每层连接数）、ef_construction=64（建索引时候选数）
      查询时可用 SET hnsw.ef_search = 40 调召回质量

为什么不用 ivfflat：HNSW 召回质量更高、无需预分桶、对小数据集友好
                   （ivfflat 需要数据量到位 + lists 参数调优）
```

### 知识点 3：为什么 MyBatis 里 `<=>` 要写成 `&lt;=&gt;`

```text
@Select("<script>...</script>") 的内容会被 XML 解析器解析。
<=> 里的 < 会被误判为标签开始，报 XML 解析错误。
转义成 &lt;=&gt; 才能正确传给 pgvector。

这是项目 CsKnowledgeChunkEmbeddingMapper:71/92 已经验证过的坑，
所有用 <=> 的 SQL 都必须这么写。
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：建表 SQL（cs_customer_memory_embedding）

### 关键设计

```sql
CREATE TABLE IF NOT EXISTS cs_customer_memory_embedding (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    memory_event_id BIGINT NOT NULL REFERENCES cs_customer_memory_event(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    embedding_dim   INT NOT NULL,
    embedding       halfvec(4000) NOT NULL,
    ...
    CONSTRAINT uk_cs_mem_event_embedding UNIQUE (tenant_id, memory_event_id, embedding_model)
);
CREATE INDEX idx_cs_mem_embedding_hnsw
    ON cs_customer_memory_embedding USING hnsw (embedding halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64);
```

### 和 cs_knowledge_chunk_embedding 的差异（仅 3 处）

| 维度 | cs_knowledge_chunk_embedding（RAG） | cs_customer_memory_embedding（记忆） |
|---|---|---|
| 外键 | chunk_id → cs_knowledge_chunk | memory_event_id → cs_customer_memory_event |
| 唯一键 | (tenant_id, chunk_id, embedding_model) | (tenant_id, memory_event_id, embedding_model) |
| 关联表 ON DELETE | CASCADE | CASCADE |

其它（halfvec(4000)、HNSW、halfvec_cosine_ops、m=16/ef_construction=64）完全照抄。

### 逐点讲解

- **ON DELETE CASCADE**：事件被删（D 阶段归档/物理删除）时，对应向量自动跟着删，不留孤儿向量。
- **UNIQUE 含 embedding_model**：换 embedding 模型时（如从 Qwen 换成 BGE），同一事件可以有多条不同模型的向量，互不冲突。
- **HNSW 参数对齐 RAG**：保证项目内向量索引行为一致，便于运维和问题排查。

---

## 文件 2：CsCustomerMemoryEventEmbeddingEntity（实体）

### 关键设计：embedding 字段 String 占位

```java
@TableName(value = "cs_customer_memory_embedding", autoResultMap = true)
public class CsCustomerMemoryEventEmbeddingEntity {
    private String embedding;   // ← 占位，不真正承载向量
}
```

**为什么不真的存向量**：halfvec 类型 MyBatis-Plus BaseMapper 不支持（没 TypeHandler）。项目模式（CsKnowledgeChunkEmbeddingEntity:39）—— 实体只存元数据，真正向量读写在 Mapper 的自定义 SQL（`::halfvec` + `<=>`）里。实体的 embedding 字段只是让 BaseMapper.selectById 等通用方法不报错。

---

## 文件 3：CsCustomerMemoryEventEmbeddingMapper（核心）

### 方法 1：upsertEmbedding（写入，幂等）

```java
@Insert("""
        INSERT INTO cs_customer_memory_embedding (tenant_id, memory_event_id, embedding_model, embedding_dim, embedding, created_at)
        VALUES (#{tenantId}, #{memoryEventId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
        ON CONFLICT (tenant_id, memory_event_id, embedding_model)
        DO UPDATE SET embedding_dim = EXCLUDED.embedding_dim, embedding = EXCLUDED.embedding, created_at = now()
        """)
int upsertEmbedding(...);
```

**关键点**：
- `#{embedding}::halfvec`：Java 传 `"[0.1,-0.2,...]"` 字符串，SQL 里转 halfvec 类型。
- `ON CONFLICT DO UPDATE`：幂等，重跑安全（换模型重新向量化时覆盖旧向量）。

### 方法 2：searchByVector（检索，JOIN 事件表）

```java
@Select("""
        <script>
        SELECT e.id AS event_id, e.event_type, e.content, e.source_type, e.confidence,
               e.importance, e.customer_id, e.conversation_id,
               emb.embedding &lt;=&gt; #{embedding}::halfvec AS distance
        FROM cs_customer_memory_embedding emb
        JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
        WHERE emb.tenant_id = #{tenantId}
          AND emb.embedding_model = #{embeddingModel}
          AND e.customer_id = #{customerId}
          AND e.archived_at IS NULL
        ORDER BY emb.embedding &lt;=&gt; #{embedding}::halfvec
        LIMIT #{limit}
        </script>
        """)
List<CsMemoryEventVectorResult> searchByVector(...);
```

**关键点**：
- `JOIN cs_customer_memory_event`：一次查询拿到「向量距离 + 事件元数据」，不用 service 层再查一次。
- `e.customer_id = #{customerId}`：**跨客户召回是数据泄露**，必须硬过滤。
- `e.archived_at IS NULL`：D 阶段归档的事件不召回（schema 已预留该字段）。
- `&lt;=&gt;`：XML 转义（见知识点 3）。
- **不在 SQL 里做 similarity 阈值过滤**：会破坏 HNSW 索引性能。项目范式是「SQL 召回 top-N → Java 过滤」（VectorSearchService:137 范例）。

---

## 文件 4：CustomerAgentEventMemoryService（核心扩展）

阶段 C 给这个 service 加了两大块：写入时的选择性 embedding + 读取时的混合召回。

### 代码块 1：insertEvent 加选择性 embedding

```java
eventMapper.insert(entity);
// 阶段 C 新增：选择性 embedding（§8.6.1）
if (importance != null && importance.compareTo(EMBEDDING_THRESHOLD) >= 0) {
    boolean embedded = generateAndStoreEmbedding(entity, content);  // try/catch 包
    entity.setEmbeddingStatus(embedded ? EMBEDDING_DONE : EMBEDDING_FAILED);
    eventMapper.updateById(entity);   // 更新 embedding_status
}
// importance<0.4 的 embedding_status 保持 NULL（表示"不需要向量化"，区别于 FAILED）
```

**EMBEDDING_THRESHOLD = 0.4**：ORDER_QUERIED(0.3) 不向量化，RETURN_ELIGIBILITY(0.4) 刚好达阈值向量化。

**generateAndStoreEmbedding 的三步**：

```java
float[] vector = embeddingService.embedForStorage(content);  // 5120→4000 截断内部做
String encoded = HalfvecCodec.encode(vector);                // float[] → "[0.1,...]"
embeddingMapper.upsertEmbedding(entity.getTenantId(), entity.getId(),
        embeddingProperties.model(), vector.length, encoded);
```

**为什么用 `embeddingService.embedForStorage` 而非 `embed`**：embed 返回原始 5120 维，embedForStorage 内部调 truncateDimensions 截断到 4000。写入和查询必须用同一截断策略（embedQueryForSearch 也截断），否则不在同一向量空间。

### 代码块 2：searchRelatedEvents（混合召回核心）

```java
public List<Map<String, Object>> searchRelatedEvents(Long tenantId, Long customerId,
                                                     String queryText, int topK) {
    List<Map<String, Object>> vectorHits = new ArrayList<>();
    List<Map<String, Object>> sqlHits = new ArrayList<>();
    try { vectorHits = vectorRecall(tenantId, customerId, queryText); }
    catch (Exception e) { log.warn("向量召回失败，降级只用 SQL", e); }
    try { sqlHits = sqlRecall(tenantId, customerId); }
    catch (Exception e) { log.warn("SQL 召回失败，降级只用向量", e); }
    return mergeAndRank(vectorHits, sqlHits, topK);
}
```

**双路独立 try/catch**：任一路径失败返回另一路径结果；全失败返回空 List。这是「混合召回的降级哲学」—— 向量服务挂了仍能走 SQL，DB 慢了仍能走向量。

### 代码块 3：vectorRecall（向量召回）

```java
float[] queryVector = embeddingService.embedQueryForSearch(queryText);   // 查询向量
List<CsMemoryEventVectorResult> results = embeddingMapper.searchByVector(
        HalfvecCodec.encode(queryVector), embeddingProperties.model(),
        tenantId, customerId, VECTOR_CANDIDATES);                        // 召回 10 条
for (CsMemoryEventVectorResult r : results) {
    double similarity = Math.max(0, 1.0 - r.distance());                 // distance→similarity
    if (similarity <= 0) continue;
    // 组装 Map：{eventType, content, score=similarity, sourceType, confidence, importance, source="VECTOR"}
}
```

**为什么召回 VECTOR_CANDIDATES=10 而非直接 topK=5**：HNSW 召回多一些候选，Java 层再过滤（similarity≤0 的丢弃）+ 排序 + topK。这是「召回→过滤→topK」三阶段范式。

### 代码块 4：sqlRecall（SQL 结构化召回）

```java
List<CsMemoryMemoryEventEntity> recent = eventMapper.selectList(new LambdaQueryWrapper<>()
        .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
        .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
        .isNull(CsCustomerMemoryEventEntity::getArchivedAt)
        .orderByDesc(CsCustomerMemoryEventEntity::getCreatedAt)
        .last("LIMIT " + SQL_CANDIDATES));                               // 最近 5 条
// 按 recency 给分：最近 0.5，越早越低
for (int i = 0; i < size; i++) {
    addEventToMap(recent.get(i), 0.5 * (1.0 - (double) i / size), hits);
}
```

**为什么 score 上限 0.5**：故意低于向量召回的相似度上限 1.0。让向量召回的强相关事件优先，SQL 召回作为"最近发生的事"补充。如果 SQL 给满分，最近一条 ORDER_QUERIED 会压倒真正相关的向量召回结果。

### 代码块 5：mergeAndRank（合并去重）

```java
Map<Long, Map<String, Object>> dedup = new LinkedHashMap<>();
for (hit : vectorHits) dedup.merge(eventId, hit, (a,b) -> 高分保留);
for (hit : sqlHits)    dedup.merge(eventId, hit, (a,b) -> 高分保留);
return dedup.values().stream()
        .sorted(by score desc)
        .limit(topK)
        .collect();
```

**为什么按 eventId 去重**：同一事件可能两路都召回到（如一条 RETURN_ELIGIBILITY 既向量化了又在最近 5 条里），去重保留 score 高的，避免 prompt 里重复出现。

---

## 文件 5：executeMemoryLoad 改造（GraphService）

阶段 A 的 MemoryLoad 只读会话槽位，阶段 C 在它之后加跨会话召回。

### 改造后骨架

```java
private Map<String, Object> executeMemoryLoad(CustomerServiceAgentState state) {
    // 第 1 步（阶段 A）：读会话槽位
    Map<String, Object> memoryContext = new LinkedHashMap<>(
            customerAgentMemoryService.loadMemoryContext(...));

    // 第 2 步（阶段 A）：拎出 activeSlots
    Map<String, Object> activeSlots = ...;

    // 第 3 步（阶段 C 新增）：跨会话语义召回
    List<Map<String, Object>> relatedMemories;
    try {
        relatedMemories = eventMemoryService.searchRelatedEvents(
                state.tenantId(), state.customerId(), state.userMessage(), MEMORY_RECALL_TOP_K);  // 5
    } catch (Exception e) {
        log.warn("召回失败不阻塞主链路", e);
        relatedMemories = List.of();
    }
    memoryContext.put("relatedMemories", relatedMemories);   // 也塞进 memoryContext 给 prompt

    // 第 4 步：返回 partial update
    return Map.of(
            MEMORY_CONTEXT, memoryContext,
            ACTIVE_SLOTS, activeSlots,
            RELATED_MEMORIES, relatedMemories,                // 新增独立 key
            TRACE, appendTrace(..., "召回 " + relatedMemories.size() + " 条相关事件"));
}
```

**为什么 memoryContext 和 RELATED_MEMORIES 都存**：memoryContext 是给 prompt 整体注入的（buildToolUserPrompt 读 memoryContext + relatedMemories 两个字段），RELATED_MEMORIES 是给消费侧各取所需（未来可能有节点只需要召回结果不要槽位）。有意的冗余。

**为什么 memoryContext 要包装成 LinkedHashMap**：loadMemoryContext 可能返回不可变 `Map.of()`（找不到记录时），后面 `memoryContext.put("relatedMemories", ...)` 会抛 UnsupportedOperationException。包装一层保证可变。

---

## 文件 6：buildToolUserPrompt 注入 relatedMemories

```java
promptContext.put("relatedMemories", state.relatedMemories());
```

模板补：

```
【跨会话历史召回】relatedMemories 是向量召回的跨会话历史事件（带 score/confidence/source）。
当用户用「我之前那个...」「上次那个问题」等模糊表达提到历史时，参考其中 score 高的事件理解客户意图。
同样适用「读时确认」：长期记忆只作为历史上下文，涉及订单/售后实时状态必须调工具确认（记忆可能过期）。
```

**为什么强调「读时确认」**：对应计划书 §7.4。记忆可能过期（写入时订单是"已发货"，召回时可能已"已退款"），所以记忆只解决"用户提到的历史是什么"，不解决"现在状态如何"。

---

## 4. 阶段总流程图（混合召回数据流）

### 4.1 写入链路（事件 → 选择性 embedding）

```text
事件触发（如 RETURN_ELIGIBILITY_CHECKED）
  │
  ▼
CustomerAgentEventMemoryService.insertEvent
  │
  ├─ eventMapper.insert(entity) ──► cs_customer_memory_event 落库
  │
  └─ importance ≥ 0.4？
       ├─ 是（0.4/0.85/0.9）
       │   ├─ EmbeddingService.embedForStorage(content) ──► float[4000]
       │   ├─ HalfvecCodec.encode ──► "[0.1,-0.2,...]"
       │   ├─ embeddingMapper.upsertEmbedding ──► cs_customer_memory_embedding
       │   └─ embedding_status = DONE
       │
       └─ 否（0.3，ORDER_QUERIED）
           └─ embedding_status = NULL（不向量化，走 SQL 召回）
```

### 4.2 读取链路（混合召回）

```text
用户新会话："我之前那个退货资格检查的结果"
  │
  ▼
executeMemoryLoad（MemoryLoad 节点）
  │
  ├─ 阶段 A：读 cs_conversation_memory（新会话为空）
  │
  └─ 阶段 C：eventMemoryService.searchRelatedEvents
       │
       ├─ 路径 A（向量召回）
       │   ├─ embedQueryForSearch("我之前那个退货...") ──► float[4000]
       │   ├─ searchByVector（HNSW + <=> + JOIN event）──► 10 条候选
       │   ├─ similarity = 1 - distance
       │   └─ 过滤 similarity>0，组装 score=similarity, source="VECTOR"
       │
       ├─ 路径 B（SQL 召回）
       │   ├─ selectList(customer_id + created_at DESC LIMIT 5)
       │   └─ 组装 score=recency(0~0.5), source="SQL"
       │
       └─ mergeAndRank：eventId 去重 + score 降序 + topK=5
            │
            ▼
       state.RELATED_MEMORIES（含 source 标记，可追溯哪条是哪路召回的）
            │
            ▼
       buildToolUserPrompt 注入 ──► 模型看到历史事件 ──► 回答跨会话问题
```

---

## 5. 阅读完成自测题（带答案）

### 题 1：为什么 ORDER_QUERIED 不向量化？它怎么被召回？

**答**：ORDER_QUERIED importance=0.3 < 0.4 阈值，按计划书 §8.6.1 选择性 embedding 不向量化（避免高频低价值事件污染向量库）。它的召回走 SQL 结构化路径：按 customer_id + created_at DESC 取最近 N 条，service 层按 recency 给 score（最近 0.5，越早越低）。这条路径擅长"我最近查过哪些订单"这种时间序列提问。

### 题 2：向量召回和 SQL 召回的 score 怎么归一化到同一尺度？

**答**：向量召回 score = 1 - cosine_distance（0~1，越大越相似）；SQL 召回 score = 0.5 * (1 - i/size)（最近 0.5）。两者都在 0~1，但 SQL 上限 0.5 故意低于向量上限 1.0，保证向量召回的强相关事件优先，SQL 召回作为补充。生产可换成 finalScore 公式（§7.3）。

### 题 3：`<=>` 操作符在 MyBatis SQL 里为什么要写成 `&lt;=&gt;`？

**答**：@Select 的 `<script>` 内容会被 XML 解析器解析，`<=>` 里的 `<` 会被误判为标签开始报错。转义成 `&lt;=&gt;` 才能正确传给 pgvector。这是项目 CsKnowledgeChunkEmbeddingMapper 已验证的坑。

### 题 4：selectByVector 为什么不在 SQL 里做 similarity 阈值过滤？

**答**：会破坏 HNSW 索引性能。项目范式是「SQL 召回 top-N → Java 层算 similarity → 阈值过滤 → topK」三阶段。SQL 先用 ORDER BY + LIMIT 召回候选（用上 HNSW 索引），Java 层再过滤 similarity≤0 的，保证索引高效利用。

### 题 5：generateAndStoreEmbedding 用 embedForStorage 还是 embed？区别是什么？

**答**：用 embedForStorage。embed 返回原始 5120 维向量，embedForStorage 内部调 truncateDimensions 截断到 4000 维。写入（embedForStorage）和查询（embedQueryForSearch）必须用同一截断策略，否则不在同一向量空间，召回结果全乱。

### 题 6：searchRelatedEvents 的双路为什么各自独立 try/catch？

**答**：让一路失败不影响另一路。向量服务挂了（embedding 调用失败）仍能走 SQL 召回；DB 慢了仍能走向量召回。这是混合召回的降级哲学——任一路径可用就能返回部分结果，比"全有或全无"更鲁棒。

### 题 7：mergeAndRank 为什么按 eventId 去重？

**答**：同一事件可能两路都召回到。例如一条 RETURN_ELIGIBILITY_CHECKED 既向量化了（被向量召回），又在最近 5 条里（被 SQL 召回）。不去重会让 prompt 里重复出现同一事件，浪费 token 且干扰模型。去重时保留 score 高的那条。

### 题 8：executeMemoryLoad 里 memoryContext 为什么要包装成 LinkedHashMap？

**答**：customerAgentMemoryService.loadMemoryContext 找不到记录时返回 `Map.of()`（不可变）。阶段 C 要往 memoryContext 里 put relatedMemories，不可变 Map 会抛 UnsupportedOperationException。包装成 LinkedHashMap 保证可变。这是阶段 C 改造时新发现的点（阶段 A 代码没考虑后续 put）。

### 题 9：CsCustomerMemoryEventEmbeddingEntity 的 embedding 字段为什么用 String 占位？

**答**：halfvec 类型 MyBatis-Plus BaseMapper 不支持（没 TypeHandler）。项目模式（CsKnowledgeChunkEmbeddingEntity:39）—— 实体只存元数据，真正向量读写在 Mapper 自定义 SQL（`::halfvec` + `<=>`）里。实体的 embedding 字段只是占位（让 BaseMapper.selectById 不报错），不真正承载向量。

### 题 10：跨客户召回会不会数据泄露？

**答**：不会。检索 SQL 硬过滤 `e.customer_id = #{customerId}`，pgvector 的 HNSW 索引虽然全局，但 WHERE 在 ANN 搜索后过滤候选集。本学习项目用 SQL 过滤足够。生产级严格隔离需要分区表或 partial index（计划书"多租户向量隔离方案"节有讨论），因为 WHERE 是后过滤，候选集里仍可能含其它租户数据（理论上信息泄露风险），分区表才是真隔离。
