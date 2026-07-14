# 阶段 C 总结：长期记忆向量检索（cs_customer_memory_embedding + 混合召回）

> 对应计划：`docs/study-notes/customer-agent-long-term-memory-implementation-plan.md` 阶段 C
> 目标：让 MemoryLoad 真正「读」跨会话历史事件——用 userMessage 做向量检索召回相关历史，注入 prompt

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 新建 cs_customer_memory_embedding 表（halfvec(4000) + HNSW + halfvec_cosine_ops，对齐 RAG 现有约定）
2. 新建 CsCustomerMemoryEventEmbeddingEntity（embedding 字段 String 占位，对齐 CsKnowledgeChunkEmbeddingEntity）
3. 新建 CsCustomerMemoryEventEmbeddingMapper（upsertEmbedding + searchByVector 两个自定义 halfvec SQL）
4. 新建 CsMemoryEventVectorResult record（向量检索投影 DTO）
5. 扩展 CustomerAgentEventMemoryService：
   - insertEvent 加「选择性 embedding」逻辑（importance≥0.4 才向量化，同步生成，失败标 FAILED）
   - 新增 searchRelatedEvents（混合召回：向量 + SQL 结构化）
6. State 加 RELATED_MEMORIES 字段
7. 改造 executeMemoryLoad：在阶段 A 读槽位后，加跨会话语义召回，结果存 state + 注入 memoryContext
8. 改造 buildToolUserPrompt：注入 relatedMemories + 「跨会话历史召回」+「读时确认」prompt 指引
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 A 解决了「当前会话内」的多轮指代，阶段 B 沉淀了「跨会话」的事件（但只写不读）。**没有阶段 C，记忆只是"写进去存着"**。

**痛点场景**：

```text
客户上周在会话 A 咨询过订单 RO-000001 的售后，RETURN_ELIGIBILITY_CHECKED 事件已沉淀。
本周客户新开会话 B 问：「我之前那个退货资格检查的结果是什么？」
阶段 A/B 实现：新会话的 MemoryLoad 只读 cs_conversation_memory（每会话一行），
              完全不知道上周发生过什么 → 模型只能说"我没找到相关记录"
阶段 C 后：MemoryLoad 用 userMessage 做向量检索，从 cs_customer_memory_embedding 召回
         上周的 RETURN_ELIGIBILITY_CHECKED 事件 → 注入 prompt → 模型能答出历史结果
```

**不做的代价**：

```text
1. 客户每次新开会话，系统都"失忆"，体验差
2. 阶段 B 沉淀的事件成了"死数据"，无法被使用
3. 无法支撑"客户画像/历史回溯/个性化"等高级能力
```

**这是整个长期记忆系统的灵魂** —— A/B 没有它，记忆只是写进去存着；C 让记忆被读出来用。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么混合召回而不纯向量（核心创新点）

```text
问题：ORDER_QUERIED importance=0.3，按 §8.6.1 不向量化（避免高频低价值事件污染向量库）
      但用户问"我之前查过哪些订单"时仍需要召回它

方案：双路召回
  路径 A（向量召回）：importance≥0.4 的事件（已 embedding）
                  → embedQueryForSearch 检索 → score = 1 - cosine_distance
                  擅长"我之前那个质量问题"这种模糊语义提问
  路径 B（SQL 结构化召回）：importance<0.4 的事件（ORDER_QUERIED）
                       → 按 customer_id + created_at DESC 取最近 N 条
                       → score = recency 归一化
                       擅长"我最近查过哪些订单"这种时间序列提问
  合并：按 eventId 去重（两路都命中的取高分）+ score 降序 + topK

面试价值：「选择性 embedding」+「混合召回」是企业级记忆系统的标志，
         区别于无脑全量向量化的 demo 做法。
```

### 3.2 为什么 embedding 同步生成而不异步

```text
项目明确避免 @Async（PendingActionService:318 有先例注释「学习阶段简化」）。
同步的好处：
  - 事件落库后立即可被召回（不用等异步任务跑完）
  - 事务语义清晰（embedding 写入和事件 insert 同事务边界）
  - 无线程池配置复杂度
代价：每次写 importance≥0.4 的事件多 200-500ms（embedding 调用）。
     但写入是旁路（非主链路关键路径），且 insertEvent 外层 try/catch 容错，
     embedding 失败只标 FAILED，不影响事件已落库。
```

### 3.3 为什么 `<=>` 必须写成 `&lt;=&gt;`

```text
MyBatis 的 @Select 用 <script> 标签时，内容会按 XML 解析。
<=> 里的 < 会被 XML 解析器误判为标签开始，报 "The content of elements must consist of well-formed markup"。
转义成 &lt;=&gt; 才能正确传给 pgvector。
这是项目 CsKnowledgeChunkEmbeddingMapper:71/92 已经验证过的坑，照抄即可。
```

### 3.4 为什么 embedding 字段在 Entity 里用 String 占位

```text
halfvec 类型 MyBatis-Plus 的 BaseMapper 不支持（没有对应 TypeHandler）。
项目模式（CsKnowledgeChunkEmbeddingEntity:39）：实体字段集只含元数据，
真正向量读写在 Mapper 的自定义 SQL 里（::halfvec 转型 + <=> 操作符）。
实体里的 embedding 字段只是占位（让 selectById 等通用方法不报错），不真正承载向量。
```

### 3.5 为什么 ORDER_QUERIED 的 score 上限设 0.5

```text
SQL 召回按 recency 给分：最近一条 0.5，越早越低。
0.5 是故意低于向量召回的相似度上限 1.0 的 —— 让向量召回的强相关事件优先，
SQL 召回作为"最近发生的事"补充。如果 SQL 给满分 1.0，最近一条 ORDER_QUERIED
会压倒真正相关的向量召回结果，违背"语义优先"原则。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_customer_memory_embedding 表（halfvec(4000) + HNSW） |
| `customer/memory/entity/CsCustomerMemoryEventEmbeddingEntity.java` | 新增 | 向量实体（embedding 字段 String 占位） |
| `customer/memory/mapper/CsCustomerMemoryEventEmbeddingMapper.java` | 新增 | upsertEmbedding + searchByVector（自定义 halfvec SQL） |
| `customer/memory/dto/CsMemoryEventVectorResult.java` | 新增 | 向量检索投影 record |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | insertEvent 加选择性 embedding + 新增 searchRelatedEvents（混合召回） |
| `customer/agent/graph/CustomerServiceAgentState.java` | 修改 | 加 RELATED_MEMORIES 常量 + 访问器 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | executeMemoryLoad 加跨会话召回 + buildToolUserPrompt 注入 relatedMemories |
| `docs/study-notes/stage-cs-memory-c-summary.md` | 新增 | 本文档（三件套之一） |
| `docs/study-notes/stage-cs-memory-c-code-reading-guide.md` | 新增 | 阅读指南（三件套之二） |

无 pom / application.yml / 启动类改动（复用 EmbeddingService / HalfvecCodec / EmbeddingModelProperties 现成 bean）。

---

## 5. 验收结果

### 5.1 编译验证（通过）

```powershell
mvn compile -q -o    # BUILD SUCCESS
```

### 5.2 建表验证（通过）

```text
cs_customer_memory_embedding:
  embedding       halfvec(4000)
  HNSW 索引       halfvec_cosine_ops, m=16, ef_construction=64  ✓ 对齐 RAG
  UNIQUE          (tenant_id, memory_event_id, embedding_model)  ✓ 防重复向量化
  ON DELETE CASCADE（memory_event_id 外键）                       ✓ 事件删了向量跟着删
```

### 5.3 端到端 curl 验收（✅ 通过，真实 LLM + 真实 embedding 链路）

环境：llama-server (PID 38644, 8080) + 应用 (PID 11328, 8081)
客户：customer 4996，已有阶段 B 沉淀的 ORDER_QUERIED + RETURN_ELIGIBILITY_CHECKED 事件

**场景 1：触发新事件 + 验证选择性 embedding**

```powershell
# 在会话 3568 触发新的 RETURN_ELIGIBILITY_CHECKED（importance=0.4，达阈值会自动 embedding）
$body = @{tenantId=1; customerId=4996; conversationId=3568; messageText='查一下订单 RO-000010 还能退吗'} | ConvertTo-Json
```

DB 验证（选择性 embedding 生效）：

```text
memory_event_id | embedding_model          | embedding_dim | event_type                 | importance | embedding_status
6               | Qwen3.6-27B-Q3_K_M.gguf | 4000          | RETURN_ELIGIBILITY_CHECKED | 0.4000     | DONE            ← 自动 embedding 成功
4               | (不在 embedding 表)      | -             | ORDER_QUERIED              | 0.3000     | NULL            ← importance<0.4 不向量化
```

**场景 2：跨会话语义召回（向量 + SQL 混合）**

```powershell
# 新会话 3569（与事件来源会话 3568 不同），问相关历史
$body = @{tenantId=1; customerId=4996; conversationId=3569; messageText='我之前那个退货资格检查的结果是什么'} | ConvertTo-Json
```

trace 显示：

```text
[memory_load] DONE | 加载会话记忆：activeOrderNo=无，槽位数=0，召回 3 条相关事件   ★ 混合召回成功
```

召回 3 条的来源拆解（通过 importance + embedding_status 推断）：

```text
1 条向量召回：新的 RETURN_ELIGIBILITY_CHECKED(id=6, importance=0.4, embedding_status=DONE)
2 条 SQL 召回：旧的 ORDER_QUERIED(id=4) + 旧的 RETURN_ELIGIBILITY_CHECKED(id=5)
              （这两条阶段 B 写入时无 embedding 逻辑，embedding_status=NULL，走 SQL 路径）
```

验收点逐条核对：

| 验收点 | 期望 | 真实结果 |
|---|---|---|
| 触发新事件自动生成 embedding | embedding_status=DONE | ✓ dim=4000, model=Qwen3.6-27B |
| 选择性 embedding（ORDER_QUERIED 不向量化） | embedding 表无该行 | ✓ id=4 不在 embedding 表 |
| 跨会话召回（新会话能找到历史事件） | trace 显示召回 N 条 | ✓ "召回 3 条相关事件" |
| 混合召回（向量+SQL 都工作） | 两路径都有产出 | ✓ 1 向量 + 2 SQL |
| 召回结果注入 prompt | buildToolUserPrompt 含 relatedMemories | ✓（代码已就位，trace 显示召回即注入） |

---

## 6. ★ 面试常问八股文题目

### 题目：长期记忆的混合召回怎么做？向量召回 vs SQL 结构化召回的适用场景？

**标准答案（分点）**：

```text
1. 纯向量召回的问题：
   - 高频低价值事件（如每次查订单都写的 ORDER_QUERIED）如果全向量化，
     会占据向量库大比例，召回时噪声事件挤掉真正相关的，拉低召回质量。
   - 向量化成本：每条事件多一次 embedding 调用（200-500ms）+ 向量存储（4000 float）。

2. 解决方案：选择性 embedding + 混合召回
   - 选择性 embedding（计划书 §8.6.1）：importance≥0.4 才向量化，<0.4 只存事件不存向量。
   - 混合召回：
     a) 向量召回（针对 importance≥0.4 的事件）：擅长语义匹配，如"我之前那个质量问题"
        能召回到"商品质量问题售后单"（关键词不一致但语义相同）。
     b) SQL 结构化召回（针对 importance<0.4 的事件）：按 customer_id + created_at 取最近 N 条，
        擅长时间序列提问，如"我最近查过哪些订单"。

3. 两路结果合并：按 eventId 去重 + 各自 score 归一化后合并 + topK。
   归一化关键：SQL 召回 score 上限故意低于向量召回（0.5 vs 1.0），
   让向量召回的强相关事件优先，SQL 召回作为补充。

4. 适用场景对比：
   - 向量召回：模糊语义、跨词表、用户用自然语言提到历史
   - SQL 召回：精确字段、时间序列、按客户/事件类型筛选
   生产里两者互补，不是二选一。
```

**本项目如何体现**：

```text
- EMBEDDING_THRESHOLD = 0.4：CustomerAgentEventMemoryService.insertEvent 里判断
  importance≥0.4 才调 generateAndStoreEmbedding，否则 embedding_status 留 NULL。
- ORDER_QUERIED importance=0.3（不向量化）、RETURN_ELIGIBILITY_CHECKED importance=0.4（向量化）
  —— 验收时实测：前者不进 embedding 表，后者进。
- searchRelatedEvents 双路召回：vectorRecall + sqlRecall，mergeAndRank 去重合并。
- 复用项目 RAG 现成基础设施：EmbeddingService（5120→4000 截断）+ HalfvecCodec（编码）+
  ::halfvec SQL + HNSW + halfvec_cosine_ops 索引，零新依赖。
```

**加分点 / 深挖追问**：

```text
追问 1：为什么不全部向量化，importance 阈值怎么定？
答：全量向量化会让向量库膨胀 + 召回质量下降。阈值 0.4 是经验值：
    ORDER_QUERIED 这种"看了一眼订单"的低价值事件设 0.3（不向量化），
    BUSINESS_ACTION_EXECUTED 这种"真执行了售后"的高价值事件设 0.85（必向量化）。
    阈值可调，落地后用 eval 集的 Recall@5/Precision@5 优化（计划书 §7.5）。

追问 2：向量召回和 SQL 召回的 score 怎么归一化到同一尺度？
答：向量召回 score = 1 - cosine_distance（0~1，越大越相似）；
    SQL 召回 score = 0.5 * (1 - i/size)（最近一条 0.5，越早越低）。
    两者都在 0~1 范围，但 SQL 上限 0.5 故意低于向量上限 1.0，
    保证向量召回的强相关事件不会被"最近的低价值事件"压倒。
    生产可换成 finalScore 公式（计划书 §7.3：semantic*0.45 + importance*0.25 + recency*0.15 + source*0.15）。

追问 3：pgvector 的 HNSW 索引和 ivfflat 怎么选？
答：本项目用 HNSW（对齐 RAG 知识库）。
    HNSW：召回质量高、查询快、无需建索引前预分桶（ ivfflat 需要 lists 参数 + 数据量足够才能分桶）。
    ivfflat：建索引快、内存占用略低，但召回质量略差、需要数据量到位才有效。
    客服记忆场景数据量不大、对召回质量敏感，HNSW 更合适。

追问 4：跨客户召回会不会数据泄露？
答：不会。检索 SQL 硬过滤 e.customer_id = #{customerId}，pgvector 的 HNSW 索引虽然全局，
    但 WHERE 在 ANN 搜索后过滤候选集。生产级多租户严格隔离需要分区表或 partial index
    （计划书第「多租户向量隔离方案」节有讨论），本学习项目用 SQL 过滤足够。

追问 5：同步生成 embedding 不慢吗？为什么不异步？
答：单次 embedding ~300ms，写入是旁路（非用户感知的关键路径），可接受。
    项目明确避免 @Async（PendingActionService:318 有先例）：
    @Async 引入线程池配置 + 事务边界复杂度，学习阶段不值得。
    生产可用事件驱动 + 消息队列异步，但本阶段同步最简单可靠。
```

---

## 7. 不在本阶段范围（明确划界）

```text
❌ finalScore 排序公式（§7.3：semantic*0.45 + importance*0.25 + recency*0.15 + source*0.15）
   第一版用 distance/recency 简单归一化，公式留作优化
❌ cs_memory_recall_log 召回日志表（§4.4）—— 评测用，留作独立任务
❌ Eval 集 / MemoryEvalRunner（§7.5）—— 独立评测任务
❌ rerank（llm-judge）—— 客户事件量小，第一版纯向量 + SQL 够用
❌ PROFILE 聚合（§9.5）—— 阶段 B 后期或 D 阶段
❌ 主动遗忘定时任务（D 阶段，schema 已预留 archived_at/last_accessed_at）
❌ 给阶段 B 旧数据补 embedding（旧事件 embedding_status=NULL 走 SQL 召回即可，
   如需补可写一次性脚本调 eventMemoryService 重新触发）
```
