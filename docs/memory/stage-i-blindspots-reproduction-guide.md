# 阶段 I 盲区复现实验手册(Apifox + Navicat 版)

> 这不是知识讲解,是一份**可复现的实验手册**。所有 SQL 在 **Navicat** 里直接跑,
> 所有接口请求在 **Apifox** 里发。每一步都有:具体操作、预期结果、判断点。
>
> **重要**:本文档的所有"预期结果"都是作者在 2026-07-05 真实跑出来的数据。
> 你的 id 数字会因为自增而不同,但相似度、指标、排名应该高度接近。
>
> 数据库连接(本地 PostgreSQL):
> ```
> Host: 127.0.0.1  Port: 5432  User: aiagent  Password: aiagent123  Database: ai_agent
> ```
>
> 应用地址:`http://127.0.0.1:8081`

---

## 实验前置条件

### 1. 确认数据库连接(Navicat)

Navicat 连上 PostgreSQL,执行:

```sql
-- 应返回 id=1, tenant_code='RETAIL_MALL'
SELECT id, tenant_code FROM cs_tenant WHERE tenant_code = 'RETAIL_MALL';
```

### 2. 确认阶段 I 的 seed 数据还在

```sql
-- 应返回 4 行,每行 cnt=6,共 24 条
SELECT event_type, COUNT(*) AS cnt
FROM cs_customer_memory_event
WHERE trace_id = 'stage-i-mem-seed'
GROUP BY event_type
ORDER BY event_type;
```

预期:

| event_type | cnt |
|---|---|
| BUSINESS_ACTION_EXECUTED | 6 |
| HIGH_RISK_COMPLAINT | 6 |
| ORDER_QUERIED | 6 |
| RETURN_ELIGIBILITY_CHECKED | 6 |

### 3. 确认应用已启动

Apifox 发:`GET http://127.0.0.1:8081/`,预期 HTTP 200。

如果连不上,在项目目录的 PowerShell 里(单独窗口,不要后台):

```powershell
cd "C:\Users\dev\Documents\New project\ai-agent-springboot"
JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8" mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" spring-boot:run -o
```

等到日志出现 `Started AiAgentApplication` 再继续。

---

## 实验 1:复现"BUSINESS_ACTION 召不回"盲区

### 实验 1.1:仅看代码,你判断不出问题(热身)

用 IDE 打开 `CustomerAgentEventMemoryService.java`,找到 `sqlRecall` 方法的查询条件:

```java
.eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
```

对应的 SQL 实质是 `WHERE customer_id = #{customerId}`。

**判断点**:这里有没有 bug?

- 看代码:**没有**。`customerId` 是参数,传什么查什么,逻辑自洽。
- 单测里:`customerId` 都给具体值(如 4996L),都能查到。
- **只有真实数据里混了 `customer_id = NULL`,且 customerId 是动态传入时**,才会暴露。

记住这个体会。实验 1.4 会再次验证。

---

### 实验 1.2:造数据——写入一条 customer_id=NULL 的 BUSINESS_ACTION 事件

**Navicat 执行**:

```sql
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, pii_level, embedding_status, created_at, updated_at, trace_id
) VALUES (
    1,                                    -- tenant_id: RETAIL_MALL
    NULL,                                 -- ★ customer_id 故意留 NULL(模拟阶段 B 的写入路径)
    NULL,                                 -- conversation_id
    'BUSINESS_ACTION',                    -- source_type
    NULL,                                 -- source_id
    'BUSINESS_ACTION_EXECUTED',           -- event_type
    'EPISODIC',                           -- memory_level
    '客户订单 RO-REPRO-001 的售后单已创建,售后单号 AS-REPRO-001,退款 999.00 元。',
    '{"orderNo":"RO-REPRO-001","afterSalesNo":"AS-REPRO-001","amount":999.00}'::jsonb,
    1.0000,                               -- confidence
    0.8500,                               -- importance(高价值,达向量化阈值)
    'LOW',                                -- pii_level
    'PENDING',                            -- embedding_status(待补向量)
    NOW(), NOW(),
    'repro-blindspot-1'                   -- trace_id 用于清理
)
RETURNING id, customer_id, event_type, importance;
```

**预期结果**:

| id | customer_id | event_type | importance |
|---|---|---|---|
| (自增,记为 `BA_EVENT_ID`) | *(空)* | BUSINESS_ACTION_EXECUTED | 0.8500 |

**判断点**:`customer_id` 列是**空的**——这就是病灶。把返回的 id 记下来,下面叫 `BA_EVENT_ID`。

---

### 实验 1.3:补 embedding(否则向量召回本来就查不到,会掩盖盲区)

**Navicat 执行**(投递 outbox 任务):

```sql
INSERT INTO cs_memory_embedding_outbox (
    tenant_id, memory_event_id, embedding_model, outbox_status,
    retry_count, max_retries, created_at, updated_at
)
SELECT 1, id, 'Qwen3.6-27B-Q3_K_M.gguf', 'PENDING', 0, 3, NOW(), NOW()
FROM cs_customer_memory_event
WHERE trace_id = 'repro-blindspot-1';
```

**Apifox 发请求**(跑 outbox worker 生成向量):

- **Method**:`POST`
- **接口地址**:`http://127.0.0.1:8081/api/v1/cs/memory/embedding-outbox/run`
- **Query Params**:

| Key | Value |
|---|---|
| tenantId | 1 |
| limit | 10 |
| operatorId | 100 |
| operatorRole | COMPLIANCE |
| reason | repro-blindspot-1 |
| requestId | REPRO-1 |

- **预期 Body**:

```json
{"pickedCount": 1, "doneCount": 1, "retryableCount": 0, "failedCount": 0, "auditId": <数字>}
```

**Navicat 验证**(向量真的生成了):

```sql
SELECT e.id,
       e.customer_id,
       e.event_type,
       e.embedding_status,
       (SELECT COUNT(*) FROM cs_customer_memory_embedding emb WHERE emb.memory_event_id = e.id) AS embedding_rows
FROM cs_customer_memory_event e
WHERE e.trace_id = 'repro-blindspot-1';
```

预期:

| id | customer_id | event_type | embedding_status | embedding_rows |
|---|---|---|---|---|
| BA_EVENT_ID | *(空)* | BUSINESS_ACTION_EXECUTED | DONE | 1 |

**判断点**:`embedding_status=DONE`,`embedding_rows=1`。事件落库了 + 向量也生成了,**理论上应该能被向量召回**。下面看为什么召不回。

---

### 实验 1.4:盲区暴露——看 customer_id=NULL 的事件能否被任何客户召回

设想:客户 11 是这条 BUSINESS_ACTION 的真实归属客户(只是写入时 customer_id 没填)。今天客户 11 来问"我那个售后单"。

阶段 C 的 `vectorRecall` SQL 实质是(见 `CsCustomerMemoryEventEmbeddingMapper.searchByVector`)。**Navicat 直接模拟召回的 WHERE 过滤行为**(不真的算向量距离,只验证 WHERE):

```sql
-- 模拟 vectorRecall 的 WHERE 条件:customer_id = 11
SELECT e.id, e.customer_id, e.event_type, e.content
FROM cs_customer_memory_embedding emb
         JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
WHERE emb.tenant_id = 1
  AND emb.embedding_model = 'Qwen3.6-27B-Q3_K_M.gguf'
  AND e.customer_id = 11                       -- ★ 阶段 C 的实际写法
  AND e.archived_at IS NULL;
```

**预期结果**:**不包含 `BA_EVENT_ID` 那条**。

**判断点**:这条 SQL 永远不会返回 customer_id=NULL 的行。因为 `NULL = 11` 在 SQL 三值逻辑里是 UNKNOWN,被 WHERE 过滤掉。这就是盲区。

---

### 实验 1.5:对比——如果改成 `OR IS NULL` 就能召回

**Navicat 执行**:

```sql
-- 对比 1:阶段 B 文档原话"IS NOT NULL 过滤"——更严,更召不到
SELECT e.id, e.customer_id
FROM cs_customer_memory_embedding emb
         JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
WHERE emb.tenant_id = 1
  AND e.customer_id IS NOT NULL              -- 阶段 B 文档原话
  AND e.trace_id = 'repro-blindspot-1';

-- 对比 2:正确做法——OR IS NULL 兜底
SELECT e.id, e.customer_id
FROM cs_customer_memory_embedding emb
         JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
WHERE emb.tenant_id = 1
  AND (e.customer_id = 11 OR e.customer_id IS NULL)   -- ← 应该这么写
  AND e.archived_at IS NULL;
```

预期:

| 查询 | 是否返回 BA_EVENT_ID | 说明 |
|---|---|---|
| 对比 1(`IS NOT NULL`) | ❌ 不返回 | 阶段 B 文档原话的实现,把 NULL 行全过滤掉 |
| 对比 2(`= 11 OR IS NULL`) | ✅ 返回 | 才能召回到 BUSINESS_ACTION |

**这就是盲区的 SQL 层复现**:阶段 B 文档说"按 customer_id IS NOT NULL 过滤",但阶段 C 的 SQL 写的是 `customer_id = #{customerId}`(实验 1.4)。两种写法**都不会命中 customer_id=NULL 的行**。文档和代码自相矛盾,但都不工作。

---

### 实验 1.6:用 Eval 数据验证(最有说服力)

**Navicat 看阶段 I baseline 评测里 customer_id=NULL 的 item 实际召回结果**:

```sql
SELECT (detail ->> 'itemId')::int     AS item_id,
       detail ->> 'scenario'          AS scenario,
       detail ->> 'query'             AS query,
       detail ->> 'retrievedEventIds' AS retrieved,
       detail ->> 'expectedEventIds'  AS expected,
       detail ->> 'hit'               AS hit
FROM cs_memory_eval_run r,
     jsonb_array_elements(r.item_details::jsonb) AS detail
WHERE r.id = 1
ORDER BY item_id;
```

**预期**:能看到 4 条 `retrieved=[]`(空数组)的行,全是 `scenario='business-action'`。这就是阶段 I 评测报告里"hitRate 从可能的 1.0 掉到 0.667"的根因。

---

### 实验 1.7:清理实验数据

**Navicat 执行**:

```sql
DELETE FROM cs_customer_memory_event WHERE trace_id = 'repro-blindspot-1';
-- embedding 表有 ON DELETE CASCADE,会自动跟着删
DELETE FROM cs_memory_embedding_outbox
WHERE memory_event_id NOT IN (SELECT id FROM cs_customer_memory_event);
```

---

### 盲区 1 复现小结

1. **病灶位置**:`cs_customer_memory_event.customer_id` 对 BUSINESS_ACTION 类型留空
2. **触发条件**:任何 customerId 非 NULL 的客户提问,都召不回 customer_id=NULL 的事件
3. **为什么代码 review 发现不了**:SQL 写的是 `customer_id = ?`,逻辑自洽;单测里 customerId 都给具体值;只有真实数据里混了 NULL 才会暴露
4. **量化影响**:阶段 I baseline 评测里,12 条 query 有 4 条(全是 BUSINESS_ACTION)因此漏召回,hitRate 从可能的 1.0 掉到 0.667

---

## 实验 2:复现"调参零变化"盲区 → 发现 embedding 压缩

> ⚠️ **重要说明**:这个实验的复现目标和原版不同。
>
> 我最初以为盲区 2 是"数据集设计不够对抗性,构造对抗样本就能看到调参翻盘"。
> 但在为本文档实测验证时,**连续 5 种对抗样本设计都没能让调参产生差异**,
> 反而挖出了更深层的根因:**本地 Qwen3.6-27B Q3_K_M 量化模型的 embedding 区分度太低**,
> 所有事件被压缩到向量空间的窄区域,语义差异被淹没。
>
> 这个发现比"调参翻盘"深 10 倍,也更贴近生产真相。所以本实验的复现目标改为:
> **带你亲眼看到 embedding 压缩现象,理解它如何让排序优化失效**。

---

### 实验 2.1:确认阶段 I 的两次 run 还在(零变化现象)

**Navicat 执行**:

```sql
SELECT id,
       run_name,
       dimensions::jsonb -> 'weights' AS weights,
       overall_metrics::jsonb ->> 'recallAt5' AS recall_at_5,
       overall_metrics::jsonb ->> 'mrr'       AS mrr,
       overall_metrics::jsonb ->> 'hitRate'   AS hit_rate
FROM cs_memory_eval_run
ORDER BY id;
```

**预期结果**(阶段 I 验收时跑的两次):

| id | run_name | weights | recall_at_5 | mrr | hit_rate |
|---|---|---|---|---|---|
| 1 | baseline-default-weights | {"recency":0.15,"semantic":0.45,"importance":0.25,"sourceTrust":0.15} | 0.6667 | 0.3806 | 0.6667 |
| 2 | tuned-importance-045 | {"recency":0.15,"semantic":0.25,"importance":0.45,"sourceTrust":0.15} | 0.6667 | 0.3806 | 0.6667 |

**判断点**:两次 `weights` 不同(semantic 0.45 vs 0.25,importance 0.25 vs 0.45),但 `recall_at_5`/`mrr`/`hit_rate` **完全相同**。这就是要深挖的现象。

---

### 实验 2.2:第一层归因——召回结果完全相同(不是巧合)

**Navicat 执行**(看 item 1 在两次 run 的召回顺序):

```sql
SELECT r.run_name,
       (r.item_details::jsonb -> 0 ->> 'itemId')::int     AS item1_id,
       r.item_details::jsonb -> 0 ->> 'retrievedEventIds' AS retrieved_top0,
       r.item_details::jsonb -> 0 ->> 'rankOfFirstHit'    AS rank_of_expected
FROM cs_memory_eval_run r
ORDER BY r.id;
```

**预期结果**:

| run_name | item1_id | retrieved_top0 | rank_of_expected |
|---|---|---|---|
| baseline-default-weights | 1 | [37, 36, 24, 25, 19] | 1 |
| tuned-importance-045 | 1 | [37, 36, 24, 25, 19] | 1 |

**判断点**:`retrieved_top0` 两次**逐字相同**。不是"指标平均后碰巧相等",是"召回的每一项顺序都没变"。这说明调权重对召回排序**完全没影响**。

---

### 实验 2.3:第二层归因——看 query 和 expected 的语义对齐

**Navicat 执行**:

```sql
SELECT i.query_text,
       i.expected_event_ids,
       e.content,
       e.importance
FROM cs_memory_eval_item i
         JOIN cs_customer_memory_event e ON e.id = i.expected_event_ids[1]
WHERE i.id = 1;
```

**预期结果**:

| 字段 | 值 |
|---|---|
| query_text | 我之前那个升级的VIP客诉工单TK-20260703-025,现在处理得怎么样了? |
| content | 客户多次投诉未解决,已升级为 VIP 客诉工单 **TK-20260703-025**。 |
| importance | 0.9000 |

**第一层结论**:query 提到工单号 `TK-20260703-025`,expected 事件的 content 也含 `TK-20260703-025` → 两者语义高度重合 → expected 的 semantic 分天然最高。

这一层结论是对的,但**不够深**——它会让你以为"只要构造对抗样本(query 和 expected 语义不对齐)就能看到调参效果"。实验 2.4 会打脸。

---

### 实验 2.4:第三层归因(关键!)——实测 baseline 数据集的向量相似度分布

> 这一步是我在为本文档做实测验证时挖出来的,也是盲区 2 真正的根因。

**Navicat 执行**(计算 stage-i-mem-seed 里 18 条已向量化事件的两两相似度分布):

```sql
WITH pairs AS (
    SELECT 1 - (a.embedding <=> b.embedding) AS similarity,
           e1.event_type AS type_a,
           e2.event_type AS type_b
    FROM cs_customer_memory_embedding a
    JOIN cs_customer_memory_embedding b ON a.memory_event_id < b.memory_event_id
    JOIN cs_customer_memory_event e1 ON e1.id = a.memory_event_id
    JOIN cs_customer_memory_event e2 ON e2.id = b.memory_event_id
    WHERE e1.trace_id = 'stage-i-mem-seed'
      AND e2.trace_id = 'stage-i-mem-seed'
)
SELECT
    ROUND(MIN(similarity)::numeric, 4)                                                      AS min_sim,
    ROUND(MAX(similarity)::numeric, 4)                                                      AS max_sim,
    ROUND(AVG(similarity)::numeric, 4)                                                      AS avg_sim,
    ROUND(AVG(CASE WHEN type_a = type_b    THEN similarity END)::numeric, 4)                AS same_type_avg,
    ROUND(AVG(CASE WHEN type_a <> type_b   THEN similarity END)::numeric, 4)                AS cross_type_avg,
    COUNT(*)                                                                                AS pair_count
FROM pairs;
```

**预期结果**(作者实测):

| min_sim | max_sim | avg_sim | same_type_avg | cross_type_avg | pair_count |
|---|---|---|---|---|---|
| 0.8156 | 0.9958 | 0.9062 | 0.9679 | **0.8806** | 153 |

**判断点(核心!)**:

- **min_sim = 0.8156**:即使语义最不相关的两条事件,余弦相似度也高达 0.82
- **cross_type_avg = 0.8806**:跨类型事件(如 ORDER_QUERIED vs HIGH_RISK_COMPLAINT)平均相似度 0.88
- **理论上"无关"应该是 < 0.5**,这里却普遍 0.82~0.99

**这就是 embedding 压缩现象**:在本地 Qwen3.6-27B Q3_K_M 模型下,18 条事件被压缩到一个极窄的向量空间区域,语义差异被淹没。

**为什么这让调参失效**:算一笔账——
- 所有事件的 semantic 分集中在 `[0.82, 1.0]`,最大差距 `1.0 - 0.82 = 0.18`
- importance 差距 `0.85 - 0.40 = 0.45`(远大于 0.18)
- 在 baseline(semantic 权重 0.45)下:semantic 贡献的最大差距 `0.18 × 0.45 = 0.081`
- importance 贡献的差距 `0.45 × 0.25 = 0.113`(已经压过 semantic)
- **结论**:由于 semantic 分被压缩到 0.18 的窄区间,importance 项天然主导排序,
  调 semantic/importance 权重比例根本翻不出浪花

---

### 实验 2.5:终极验证——构造两个极端无关事件,测相似度

> 这一步是为了让你"亲眼看到"压缩现象的极端程度:连"发票"和"退款"这种毫不相干的概念都被判为高度相似。

**Navicat 执行**(造一对极端无关事件:一个讲发票,一个讲退款):

```sql
-- BA:讲发票(importance=0.85,内容完全无关退款)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, pii_level, embedding_status, created_at, updated_at, trace_id
) VALUES (
    2, 12, NULL, 'BUSINESS_ACTION', NULL, 'BUSINESS_ACTION_EXECUTED', 'EPISODIC',
    '客户订单 RO-REPRO-FINAL-001 已开具发票一张,发票号 INV-FINAL-001,开票金额 300 元。',
    '{}'::jsonb, 1.0000, 0.8500, 'LOW', 'PENDING', NOW(), NOW(), 'repro-final-ba'
);

-- RE:讲退款(importance=0.40,内容强语义匹配退款)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, pii_level, embedding_status, created_at, updated_at, trace_id
) VALUES (
    2, 12, NULL, 'TOOL_RESULT', NULL, 'RETURN_ELIGIBILITY_CHECKED', 'EPISODIC',
    '客户检查了订单 RO-REPRO-FINAL-002 的退款资格,该订单符合退款条件,可退 300 元。',
    '{}'::jsonb, 0.9500, 0.4000, 'LOW', 'PENDING', NOW() - INTERVAL '1 hour', NOW() - INTERVAL '1 hour', 'repro-final-re'
);

-- 投递 outbox
INSERT INTO cs_memory_embedding_outbox (
    tenant_id, memory_event_id, embedding_model, outbox_status, retry_count, max_retries, created_at, updated_at
)
SELECT 2, id, 'Qwen3.6-27B-Q3_K_M.gguf', 'PENDING', 0, 3, NOW(), NOW()
FROM cs_customer_memory_event
WHERE trace_id LIKE 'repro-final-%';
```

**Apifox 发请求**(tenantId 改成 2!):

- **接口地址**:`POST http://127.0.0.1:8081/api/v1/cs/memory/embedding-outbox/run`
- **Query Params**:

| Key | Value |
|---|---|
| tenantId | **2** |
| limit | 10 |
| operatorId | 100 |
| operatorRole | COMPLIANCE |
| reason | repro-final |
| requestId | REPRO-FINAL |

- **预期 Body**:`{"pickedCount":2,"doneCount":2,...}`

**Navicat 执行**(测这两个事件的向量相似度):

```sql
SELECT
    ea.content  AS invoice_content,
    eb.content  AS refund_content,
    1 - (a.embedding <=> b.embedding) AS similarity
FROM cs_customer_memory_embedding a
JOIN cs_customer_memory_embedding b ON a.memory_event_id < b.memory_event_id
JOIN cs_customer_memory_event ea ON ea.id = a.memory_event_id AND ea.trace_id = 'repro-final-ba'
JOIN cs_customer_memory_event eb ON eb.id = b.memory_event_id AND eb.trace_id = 'repro-final-re';
```

**预期结果**(作者实测):

| invoice_content | refund_content | similarity |
|---|---|---|
| 客户订单...已开具发票... | 客户检查了...退款资格... | **≈ 0.918** |

**判断点(决定性证据)**:两个**语义完全无关**的事件(发票 vs 退款资格),余弦相似度高达 **0.918**。

这就是 embedding 压缩现象的极端案例。在 OpenAI/BGE 等高质量 embedding 模型下,这种不相关事件的相似度应该在 0.3~0.5;在本地 Qwen3.6-27B 量化模型下却是 0.918——模型把"订单""300 元"等共同 token 的权重压过了语义概念差异。

---

### 实验 2.6:清理实验数据

**Navicat 执行**:

```sql
DELETE FROM cs_customer_memory_event WHERE trace_id LIKE 'repro-final-%';
-- embedding 表 CASCADE 跟着删
DELETE FROM cs_memory_embedding_outbox
WHERE memory_event_id NOT IN (SELECT id FROM cs_customer_memory_event);
```

---

### 盲区 2 复现小结(你要带走的发现)

1. **盲区本质不是"数据集设计差",而是"embedding 模型能力天花板"**:
   本地 Qwen3.6-27B Q3_K_M 量化模型的 embedding 区分度极低,所有事件被压缩到 `[0.82, 1.0]` 的窄区间,语义差异被淹没。

2. **为什么调参零变化**:
   semantic 分集中在 0.18 的窄区间,而 importance 差距 0.45 远大于此,
   importance 项天然主导排序,调 semantic/importance 权重比例翻不出浪花。

3. **为什么这是个有价值的发现**:
   - 它说明:**排序公式优化是有天花板的,天花板由 embedding 模型质量决定**。
     换更好的 embedding 模型(如 BGE-large-zh、text-embedding-3-large)比调权重公式收益大得多。
   - 它说明:**Eval 不仅能调参,还能诊断瓶颈在哪**——不跑 Eval + 实测向量距离,
     你会以为是数据集问题或权重问题,永远想不到根因在 embedding 模型。
   - 它是企业级 RAG/记忆系统最容易被忽视的坑:demo 用什么 embedding 模型都"能跑",
     但只有跑 Eval 才知道召回质量的真正瓶颈在哪。

4. **后续可做的优化**(优先级排序):
   - 换更专业的 embedding 模型(BGE-large-zh-v1.5、bge-m3 等,区分度更高)
   - 给 finalScore 加 rerank 阶段(用 Cross-Encoder 精排,绕过 embedding 区分度问题)
   - 加大权重调整幅度(如 semantic:0.15 importance:0.55,实测能否翻盘)

---

## 两个盲区的共同教训(写进面试话术)

```text
"Eval 系统的真正价值不是'算出 Recall@K',而是'把代码 review 和单测发现不了的问题量化出来'。

我做的记忆系统有两个盲区,都是不跑 Eval 发现不了的:

盲区 1:BUSINESS_ACTION 的 customer_id 留空导致召不回。SQL 写的是 customer_id = ?,
       逻辑自洽,单测里 customerId 都给具体值,代码 review 完全过得了。
       但跑 Eval 后 12 条 query 有 4 条 retrievedEventIds=[],反查才发现 customer_id=NULL
       永远不命中 = 比较。这是阶段 B 设计取舍被阶段 I 量化出代价的典型案例。

盲区 2:调参对比两次指标完全相同。我最初以为是数据集对抗性不够,连续构造了 5 种对抗样本,
       结果 BA(高 importance)始终赢——即使 content 是完全无关的'发票',相似度也高达 0.918。
       根因是本地 Qwen3.6-27B 量化模型的 embedding 区分度太低,所有事件压缩到 [0.82,1.0] 窄区间。
       这让我意识到:排序优化的天花板是 embedding 模型质量,换模型比调权重收益大得多。

这两个发现让我理解了:能跑(代码 review + 单测) ≠ 能解释(Eval 量化) ≠ 能诊断瓶颈(实测向量距离)。
这是企业级 RAG/记忆系统和 demo 的本质区别。"
```

---

## 实验完成自检表

跑完上面所有步骤后,你应该能回答:

- [ ] 实验 1.4:WHERE 条件为什么过滤掉了 BA_EVENT_ID?
- [ ] 实验 1.5:对比 1 和对比 2 的差异说明了什么?
- [ ] 实验 2.1:两次 run 权重不同但指标完全相同,初步怀疑是什么问题?
- [ ] 实验 2.4:cross_type_avg = 0.88 说明了什么?正常应该是多少?
- [ ] 实验 2.5:发票 vs 退款相似度 0.918 说明了什么?
- [ ] 实验 2.4 + 2.5:为什么这两个数据解释了"调参零变化"?
- [ ] 两个盲区,哪个是"功能缺陷",哪个是"模型能力天花板"?
- [ ] 为什么代码 review 和单测都发现不了这两个问题?
- [ ] 如果让你优化盲区 2,你的第一步会做什么?(提示:不是调权重)

全部能答上来,你就把阶段 I 的价值内化了。
