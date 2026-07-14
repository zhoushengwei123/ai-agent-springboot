# 客服 Agent 长期记忆 finalScore + Eval 代码阅读指南(阶段 I)

> 配套总结文档:`stage-cs-memory-i-summary.md`
> 阅读对象:熟悉 Spring 但第一次接触「召回排序公式 + 评测闭环」的工程师
> 建议先读阶段 C 的 `stage-cs-memory-c-code-reading-guide.md`(混合召回基础),本指南在其基础上扩展

---

## 1. 阅读前整体认知

### 1.1 阶段 I 在记忆系统里的位置

```text
阶段 A:会话记忆槽位 —— 当前会话内的多轮指代
阶段 B:事件型长期记忆(只写)—— 跨会话事件沉淀
阶段 C:向量检索 + 混合召回 —— 让 B 沉淀的事件"被读出来用"(原始 score 排序)
阶段 D:治理 API —— 归档/删除/物理清理
阶段 E:召回日志 —— 可复盘"召回了哪些"
阶段 F:治理审计 —— 谁删了/为什么删
阶段 G:PII 脱敏 —— 写入前阻断明文
阶段 H:embedding Outbox —— 异步重试解耦
阶段 I:finalScore + Eval —— ★ 让排序可调参、召回质量可评测可对比
```

### 1.2 阶段 I 的代码有几条线

```text
共 2 条主链路:

【排序链路】(改造阶段 C 的 mergeAndRank)
  vectorRecall / sqlRecall 组装 Map 时加 createdAt
    │
    ▼
  mergeAndRank 去重后,对每条调 MemoryScoreCalculator.computeFinalScore
    │
    ▼
  按 finalScore 降序取 topK(原 score 字段保留向后兼容)

【评测链路】(全新)
  LlmEvalCandidateGenerator 读 seed 事件 → LLM 生成 query → 落 cs_memory_eval_item
    │
    ▼
  MemoryEvalService.runEvaluation:逐 item 调召回 → 算 4 指标 → aggregate → 落 cs_memory_eval_run
    │
    ▼
  改 application.yml 权重 + 重启 + 再跑 → 对比两次 run 的 overall_metrics
```

### 1.3 复用的现成基础设施(零重写)

| 组件 | 阶段 I 用途 |
|---|---|
| `EvaluationMetricsCalculator`(RAG) | Recall@K / Precision@K / MRR / NDCG 纯算法,直接复用 |
| `JsonbTypeHandler` / `PgLongArrayTypeHandler` | eval 表的 JSONB + BIGINT[] 映射 |
| `ChatClient.Builder`(Spring AI) | LlmEvalCandidateGenerator 调 LLM 生成 query |
| `MemoryGovernanceAuditService`(阶段 F) | eval controller 接入审计(EVAL_SEED / EVAL_RUN action) |
| `@ConfigurationPropertiesScan` | MemoryRecallProperties 自动注册 |

---

## 2. 基础知识

### 知识点 1:finalScore 公式

```text
finalScore = semanticScore*w1 + importance*w2 + recencyScore*w3 + sourceTrust*w4

semanticScore: 召回路径给的原始分
  向量召回 = 1 - cosine_distance(0~1)
  SQL 召回 = recency 占位分(0~0.5)
importance:   事件重要度(0~1,写入时定死)
recencyScore: exp(-Δt/halfLifeHours),Δt = now - createdAt
sourceTrust:  按 source_type 查映射(BUSINESS_ACTION=1.0 > TOOL_RESULT=0.95 > ...)

权重 w1~w4 从 MemoryRecallProperties 读,默认 0.45/0.25/0.15/0.15
calculator 内部归一化(除以权重和),不强制总和=1
```

为什么四路加权:单 score 只反映"召回路径置信度",不考虑事件本身价值。
四路信号统一到 [0,1] 后加权,让"真执行了售后"压过"看一眼订单"。

### 知识点 2:IR(信息检索)4 指标

```text
给定 retrieved(实际召回的有序列表)和 relevant(标准答案集合):

Recall@K    = |retrieved[0..K) ∩ relevant| / |relevant|
              "该找到的有没有找到"(系统性)
Precision@K = |retrieved[0..K) ∩ relevant| / K
              "找回来的有没有掺水"(准确性)
RR(单条)   = 1 / 第一个命中位置(1.0=第一位,0.5=第二位)
MRR(批量)  = 所有 RR 的平均(RAG/记忆最常用)
NDCG@K      = DCG/IDCG,考虑排名位置的折损(进阶)

本项目用 binary-relevance NDCG:命中=1,未命中=0,排名越靠前贡献越大。
```

### 知识点 3:为什么 Eval 数据集用 LLM 生成

```text
人工标 20+ 条 query:耗时,且容易"程序员视角"(用关键词而非自然语言)
LLM 基于 seed 事件生成:
  - 给 LLM 事件 content,让它"扮演客户"在新对话里提及这件事
  - 强调用"模糊表达"(我之前那个/上次说的),覆盖跨会话语义召回
  - expected_event_ids = 该事件 id(语义上该事件就是 ground truth)
  - 人工抽检修正 LLM 偏差
```

---

## 3. 按执行顺序逐文件精读

## 文件 1:MemoryRecallProperties(配置类)

### 关键设计

```java
@ConfigurationProperties(prefix = "customer.memory.recall")
public class MemoryRecallProperties {
    private double semanticWeight = 0.45;
    private double importanceWeight = 0.25;
    private double recencyWeight = 0.15;
    private double sourceTrustWeight = 0.15;
    private int recencyHalfLifeHours = 720;  // 30 天
    private Map<String, Double> sourceTrust = Map.of(
        "BUSINESS_ACTION", 1.0, "TOOL_RESULT", 0.95, ...);
    private double embeddingThreshold = 0.4;  // 从 service 常量迁入
}
```

### 逐点讲解

- **7 个字段全有默认值**:yml 不配也能跑,配了就覆盖
- **`@Validated` + `@DecimalMin/@Max`**:权重必须在 [0,1],半衰期必须 ≥1,启动时校验
- **`sourceTrust` 用 Map**:增删 source_type 不改代码,只改 yml
- **`embeddingThreshold` 迁移**:原 `EMBEDDING_THRESHOLD` 是 service 里的 `private static final`,
  搬到 properties 支持"不改代码跑 A/B"(试 0.3 或 0.5 阈值看召回质量变化)

---

## 文件 2:MemoryScoreCalculator(finalScore 计算器,核心)

### 关键设计:纯函数 + 权重归一化

```java
public double computeFinalScore(Map<String, Object> hit, MemoryRecallProperties properties, LocalDateTime now) {
    double semanticScore = toDouble(hit.get("score"), 0.0);
    double importance = toDouble(hit.get("importance"), 0.0);
    double recencyScore = computeRecencyScore(hit.get("createdAt"), halfLifeHours, now);
    double sourceTrust = properties.getSourceTrust().getOrDefault(sourceType, 0.5);

    double w1 = properties.getSemanticWeight();
    // ... w2, w3, w4
    double weightSum = w1 + w2 + w3 + w4;
    if (weightSum <= 0) { w1 = w2 = w3 = w4 = 0.25; weightSum = 1.0; }  // 防御全零

    double finalScore = (semanticScore*w1 + importance*w2 + recencyScore*w3 + sourceTrust*w4) / weightSum;
    return Math.max(0.0, Math.min(1.0, finalScore));  // 夹到 [0,1]
}
```

### 逐点讲解

- **为什么抽成独立类**:可单测(纯函数不依赖 Spring/DB)+ 职责单一(service 已 800 行)+ 对齐 RAG rerank 的独立 provider 模式
- **`now` 由调用方传入**:不读时钟,相同输入永远相同输出(可单测的关键)
- **`computeRecencyScore` 指数衰减**:`exp(-hours/halfLife)`,createdAt 缺失兜底 0.5(不极端惩罚)
- **归一化**:权重和除到分子,让 yml 配置更宽容(0.6/0.3/0.2/0.1 总和 1.2 也能跑)
- **`DEFAULT_SOURCE_TRUST=0.5`**:未知来源给保守中性分,既不奖励也不惩罚
- **最后 `Math.max/min` 夹值**:浮点误差可能让结果略超 1(如 1.0000000002),夹一下保险

### 重要发现(单测揭示)

```text
默认权重(semantic=0.45 最高)下,语义主导:
  ORDER_QUERIED(semantic=0.9, importance=0.3)   finalScore = 0.7725
  BUSINESS_ACTION(semantic=0.4, importance=0.85) finalScore = 0.6925
  → ORDER_QUERIED 反而赢了

调高 importance 权重到 0.5、降 semantic 到 0.2 后:
  BUSINESS_ACTION 反超 ORDER_QUERIED

这说明默认权重不是最优,需要 Eval 数据集跑出最优配置。
```

---

## 文件 3:CsMemoryEventVectorResult(record 加 createdAt)

### 改动点

```java
public record CsMemoryEventVectorResult(
        Long eventId, String eventType, String content, String sourceType,
        BigDecimal confidence, BigDecimal importance,
        Long customerId, Long conversationId,
        LocalDateTime createdAt,   // ← 阶段 I 新增
        double distance
) {}
```

**为什么加**:finalScore 的 recency 项需要 createdAt。原 record 没这个字段,
vector SQL 也没 SELECT 它,导致向量召回的 hit Map 无法算 recency。

---

## 文件 4:CsCustomerMemoryEventEmbeddingMapper(SQL 加 created_at)

### 改动点

```sql
SELECT e.id AS event_id, e.event_type, e.content, e.source_type, e.confidence,
       e.importance, e.customer_id, e.conversation_id, e.created_at,  -- ← 新增
       emb.embedding <=> #{embedding}::halfvec AS distance
FROM cs_customer_memory_embedding emb
JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
...
```

**为什么只加一个字段**:JOIN 事件表本来就有,SELECT 多一列零成本,不改 WHERE/ORDER BY 不影响 HNSW 索引。

---

## 文件 5:CustomerAgentEventMemoryService 改造(组装 Map + mergeAndRank)

### 改动 1:vectorRecall / addEventToMap 组装 Map 加 createdAt

```java
// vectorRecall
item.put("createdAt", r.createdAt());   // 从 record 新字段取

// addEventToMap(SQL 路)
item.put("createdAt", e.getCreatedAt()); // 从实体取
```

### 改动 2:mergeAndRank 按 finalScore 排序

```java
private List<Map<String, Object>> mergeAndRank(...) {
    // 第 1 步:去重(仍用原始 score 比较,反映"该路径的召回置信度")
    Map<Long, Map<String, Object>> dedup = new LinkedHashMap<>();
    // ... dedup.merge ...

    // 第 2 步(阶段 I 新增):对每条去重后的候选算 finalScore
    LocalDateTime now = LocalDateTime.now();
    for (Map<String, Object> hit : dedup.values()) {
        double finalScore = memoryScoreCalculator.computeFinalScore(hit, memoryRecallProperties, now);
        hit.put("finalScore", finalScore);
    }

    // 第 3 步:按 finalScore 降序取 topK(原版按 score)
    return dedup.values().stream()
            .sorted(Comparator.comparingDouble((Map<String, Object> m) -> (double) m.get("finalScore")).reversed())
            .limit(topK)
            .collect(Collectors.toList());
}
```

**为什么 score 和 finalScore 并存**:
- score 兼容 prompt 文案("参考 score 高的事件")
- recall log 的 candidates_json 同时存两者,可解释每条排序依据(语义强但重要度低 vs 语义一般但重要度高)
- 调参实验时能看出"某条是哪个维度拉低的"

### 改动 3:EMBEDDING_THRESHOLD 改读 properties

```java
// 原版:private static final BigDecimal EMBEDDING_THRESHOLD = new BigDecimal("0.4000");
// 新版:
BigDecimal embeddingThreshold = BigDecimal.valueOf(memoryRecallProperties.getEmbeddingThreshold());
boolean needsEmbedding = importance != null && importance.compareTo(embeddingThreshold) >= 0;
```

---

## 文件 6:cs_memory_eval_* 三张表(数据模型)

### 关键设计

```sql
cs_memory_eval_dataset(id, tenant_id, name, source_type[manual/llm-generated], item_count, ...)
cs_memory_eval_item(id, dataset_id, tenant_id, customer_id, query_text,
                    expected_event_ids BIGINT[], scenario, note, ...)
cs_memory_eval_run(id, dataset_id, tenant_id, run_name, dimensions JSONB, top_k,
                   overall_metrics JSONB, item_details JSONB, cost_ms, status, ...)
```

**和 RAG evaluation_* 的区别**:并行存在,字段语义不同(eventId vs chunkId),多租户字段 tenant_id。
**GIN 索引**:`expected_event_ids` 加 GIN 支持数组包含查询。

---

## 文件 7:MemoryEvalService(Eval 编排核心)

### 关键设计:runEvaluation 编排

```java
public CsMemoryEvalRunEntity runEvaluation(Long tenantId, Long datasetId, int topK, String runName) {
    // 第 1 步:加载 dataset + items
    // 第 2 步:逐 item 调召回 + 算指标
    for (CsMemoryEvalItemEntity item : items) {
        Map<String, Object> detail = evaluateOne(item, topK);
        itemDetails.add(detail);
        // 累加 4 指标
    }
    // 第 3 步:aggregate(4 指标平均 + hitRate)
    // 第 4 步:持久化 run(dimensions 快照 + overall_metrics + item_details)
}
```

### evaluateOne 的 5 步

```java
// 1. 调记忆召回(复用生产链路 searchRelatedEvents,保证评测和生产同一路径)
List<Map<String, Object>> recalled = eventMemoryService.searchRelatedEvents(...);
// 2. 取 retrieved eventIds(有序,召回结果已按 finalScore 降序)
List<Long> retrievedIds = recalled.stream().map(m -> (Long) m.get("eventId"))...;
// 3. 取 expected set(ground truth)
Set<Long> expected = new HashSet<>(Arrays.asList(item.getExpectedEventIds()));
// 4. 算 4 指标(复用 RAG 的纯算法类)
double recall = EvaluationMetricsCalculator.recallAtK(retrievedIds, expected, topK);
// ... precision, rr, ndcg
// 5. 找首个命中位置 + 组装 detail
```

**为什么调生产链路 searchRelatedEvents 而不是单独写一套**:保证评测的就是生产的,
不会出现"评测用一套召回逻辑,生产用另一套"导致评测结果失真。

### dimensions 快照

```java
private Map<String, Object> buildDimensionsSnapshot(int topK) {
    Map<String, Object> dims = new LinkedHashMap<>();
    dims.put("topK", topK);
    dims.put("weights", Map.of("semantic", ..., "importance", ...));
    dims.put("recencyHalfLifeHours", ...);
    dims.put("embeddingThreshold", ...);
    return dims;
}
```

**为什么存快照**:yml 改了权重后,旧 run 的 dimensions 仍可查(知道当时用什么权重跑的),
让历史 run 可复现、可对比。

---

## 文件 8:LlmEvalCandidateGenerator(LLM 生成数据集)

### 关键 prompt 设计

```java
String prompt = """
        你是一个客服系统的用户。系统里记录了这样一个历史事件:
        ---
        事件类型:%s
        事件内容:%s
        ---
        请你"扮演这个用户",在新的一次对话里用自然语言向客服提起这件事。
        要求:
        1. 用第一人称,像真实客户那样说话(可以用"我之前那个""上次说的"等模糊表达)。
        2. 不要直接复述事件内容,而是用你的话提及这件事。
        3. 只输出严格 JSON:{"query":"你的提问"},不要任何其它文字。
        """.formatted(event.getEventType(), event.getContent());
```

**为什么强调模糊表达**:覆盖跨会话语义召回场景(用户不会精确复述历史,只会模糊提及)。
**为什么输出 JSON**:便于解析,容错 markdown 代码块(复用 LlmRiskAssessor 的 extractJson 模式)。
**expected_event_ids = 该事件 id**:query 基于该事件生成,语义上它就是 ground truth。

---

## 文件 9:CustomerMemoryEvalController(6 个 API)

### 接口清单

```text
POST /api/v1/cs/memory/eval/datasets/seed   触发 LLM 生成数据集
GET  /api/v1/cs/memory/eval/datasets        列出数据集
GET  /api/v1/cs/memory/eval/datasets/{id}/items  列出条目(人工抽检)
POST /api/v1/cs/memory/eval/runs            跑评测
GET  /api/v1/cs/memory/eval/runs            列历史 run(调参对比)
GET  /api/v1/cs/memory/eval/runs/{id}       取单 run 明细
```

### 审计接入

```java
GovernanceAuditCommand cmd = memoryGovernanceAuditService.command(
        tenantId, "EVAL_SEED", "TENANT", customerId, ...);
memoryGovernanceAuditService.requireMutationAccess(cmd);
int generated = llmEvalCandidateGenerator.generateDataset(...);
memoryGovernanceAuditService.recordSuccess(cmd, generated);
```

**为什么用字符串 actionType "EVAL_SEED"/"EVAL_RUN"**:不修改 Stage F 的常量类(只增不删),
审计表 action_type 是 VARCHAR 直接存。

---

## 4. 阶段总流程图

### 4.1 排序链路(finalScore 改造后的混合召回)

```text
用户新会话:"我之前那个退货结果怎么样了"
  │
  ▼
executeMemoryLoad
  └─ eventMemoryService.searchRelatedEvents
       │
       ├─ 路径 A(向量召回):embedQueryForSearch → searchByVector(含 created_at) → 组装 Map(含 createdAt)
       ├─ 路径 B(SQL 召回):  selectList → addEventToMap(含 createdAt)
       │
       └─ mergeAndRank:
            ├─ eventId 去重(按原始 score 比)
            ├─ 对每条调 MemoryScoreCalculator.computeFinalScore
            │   finalScore = semantic*0.45 + importance*0.25 + recency*0.15 + sourceTrust*0.15
            ├─ Map 加 finalScore 字段
            └─ 按 finalScore 降序取 topK=5
                │
                ▼
       state.RELATED_MEMORIES(含 score + finalScore) → 注入 prompt
                │
                ▼
       MemoryRecallLogService.recordMemoryLoadRecall(candidates_json 含 finalScore)
```

### 4.2 评测链路(端到端调参对比)

```text
1. 准备事件素材:执行 customer-service-memory-seed.sql → 24 条事件落库

2. LLM 生成数据集:
   POST /api/v1/cs/memory/eval/datasets/seed?tenantId=1&limit=20
     │
     ▼
   LlmEvalCandidateGenerator 读 seed 事件 → 逐条调 LLM 生成 query → 落 cs_memory_eval_item
     │
     ▼
   人工抽检:GET /datasets/{id}/items → 修正/删除坏条目

3. 跑评测:
   POST /api/v1/cs/memory/eval/runs?datasetId=2&topK=5&runName=baseline-0.45
     │
     ▼
   MemoryEvalService.runEvaluation:
     逐 item 调 searchRelatedEvents → 取 retrievedIds → 算 4 指标 → aggregate → 落 run
     │
     ▼
   返回 overall_metrics {recallAt5, precisionAt5, mrr, ndcgAt5, hitRate}

4. 调参对比:
   改 application.yml(semantic=0.6 → 0.2,importance=0.25 → 0.5)→ 重启
   POST /runs 再跑一次 → GET /runs 对比两次 overall_metrics
   按 BUSINESS_ACTION 反超 ORDER_QUERIED 的比例判断是否更优
```

---

## 5. 阅读完成自测题(带答案)

### 题 1:finalScore 公式有哪四路信号?为什么不能用单一 score?

**答**:semantic(语义相似度)+ importance(事件重要度)+ recency(时间新近度)+ sourceTrust(来源可信度)。
单 score 只反映召回路径置信度,不考虑事件本身价值。四路加权让"真执行了售后"压过"看一眼订单"。

### 题 2:权重不强制总和=1,calculator 怎么处理?

**答**:内部归一化——每个权重除以总和。配 0.6/0.3/0.2/0.1(总和 1.2)也能跑,
finalScore 仍落在 [0,1]。这让 yml 调参更宽容(不用手算凑 1.0)。

### 题 3:recency 为什么用指数衰减?半衰期多少?

**答**:线性对"半年前 vs 一年前"和"一周前 vs 一天前"给同样差值,违反"近期重要"直觉。
指数衰减让近期差异显著、远期收敛。半衰期 720h(30 天):刚写入=1.0,30 天前=0.5。

### 题 4:为什么新建记忆专属 Eval 不扩展 RAG EvaluationService?

**答**:违背"只增不删"(RAG eval 已上线),且 expected_chunk_ids 字段名是 chunkId 语义,
塞 eventId 会让代码自相矛盾。新建并行表 + 镜像编排,改记忆 Eval 不回归影响 RAG。
但指标算法(EvaluationMetricsCalculator)是纯函数,直接复用,不重写。

### 题 5:为什么 evaluateOne 调生产链路 searchRelatedEvents 而不是单独写一套?

**答**:保证评测的就是生产的,不会"评测用一套召回逻辑,生产用另一套"导致评测失真。
召回结果已按 finalScore 降序,retrievedIds 直接拿来算指标即可。

### 题 6:为什么 dimensions 快照要存权重?

**答**:yml 改了权重后,旧 run 的 dimensions 仍可查(知道当时用什么权重跑的),
让历史 run 可复现、可对比。这是 Eval 闭环的关键——能回答"当时是用什么配置跑的"。

### 题 7:默认权重下高 importance 不一定赢,这是 bug 吗?

**答**:不是 bug,是公式真实行为(semantic 权重 0.45 > importance 0.25)。
单测 finalScore_defaultWeights_semanticDominates 验证:ORDER_QUERIED(语义 0.9)反超 BUSINESS_ACTION(语义 0.4)。
这正是需要 Eval 调参的场景——调高 importance 权重到 0.5 后 BUSINESS_ACTION 反超(单测 finalScore_tunedWeights_importanceDominates 验证)。

### 题 8:LLM 生成的 expected_event_ids 为什么就是该事件 id?

**答**:query 是 LLM 基于该事件 content 生成的,语义上该事件就是 ground truth。
人工抽检环节修正 LLM 偏差(如 query 太宽泛导致多事件都算正确时补充 expected)。

### 题 9:为什么 vector SQL 要加 created_at?

**答**:finalScore 的 recency 项需要 createdAt。原 record/SQL 没这个字段,
向量召回的 hit Map 无法算 recency。JOIN 事件表本来就有,SELECT 多一列零成本。

### 题 10:score 和 finalScore 为什么并存?

**答**:score 兼容 prompt 文案("参考 score 高的事件")向后兼容;
recall log 的 candidates_json 同时存两者,可解释每条排序依据
(语义强但重要度低 vs 语义一般但重要度高),调参实验时能看出某条是哪个维度拉低的。
