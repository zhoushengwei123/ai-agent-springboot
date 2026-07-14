# 客服 Agent 长期记忆召回日志代码阅读指南（阶段 E）

> 配套总结文档：`stage-cs-memory-e-summary.md`
> 阅读对象：熟悉 Spring / MyBatis-Plus，但第一次接触“记忆召回可观测与 Eval”的工程师

---

## 1. 阅读前整体认知

阶段 E 只有一条主线：

```text
MemoryLoad 做长期记忆召回
  -> 得到 relatedMemories
  -> MemoryRecallLogService 写 cs_memory_recall_log
  -> CustomerMemoryController 提供查询接口
```

它不改变召回算法本身，也不改变 prompt 注入内容。

本阶段解决的是：

```text
“召回发生了什么”从 trace 摘要变成可查询、可评测的结构化日志。
```

---

## 2. 基础知识

### 2.1 什么是召回日志

召回日志不是业务记忆本身。

对比：

```text
cs_customer_memory_event
  保存“客户过去发生了什么”

cs_memory_recall_log
  保存“本轮 MemoryLoad 查历史时查到了什么”
```

前者是长期记忆库，后者是长期记忆读取链路的观测数据。

### 2.2 为什么 Eval 需要 adopted_ids

记忆评测常见问题：

```text
query: 我之前那个退货资格检查结果是什么？
expectedMemoryEventIds: [6]
retrievedIds: [6, 4, 5]
```

指标可以这样算：

```text
Recall@3 = 1 / 1 = 1.0
Precision@3 = 1 / 3 = 0.333
MRR = 1 / 1 = 1.0
```

所以日志表必须保存“实际召回 ID 列表”。

---

## 3. 按执行顺序逐文件精读

## 文件 1：`docs/sql/customer-service-schema.sql`

### 关键代码块

```sql
CREATE TABLE IF NOT EXISTS cs_memory_recall_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id     BIGINT NOT NULL REFERENCES cs_customer(id),
    conversation_id BIGINT NOT NULL REFERENCES cs_conversation(id),
    agent_run_id    BIGINT,
    query_text      TEXT NOT NULL,
    top_k           INT NOT NULL,
    candidates_json JSONB NOT NULL DEFAULT '[]'::JSONB,
    adopted_count   INT NOT NULL DEFAULT 0,
    adopted_ids     BIGINT[],
    recall_ms       INT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);
```

### 逐块讲解

```text
tenant_id / customer_id / conversation_id：
  三个业务过滤维度。召回日志必须能按客户查，也必须能按某一轮会话查。

agent_run_id：
  逻辑关联 cs_agent_run.id。这里不加外键，因为 schema 中 cs_agent_run 在后面才创建。
  避免全量建库时外键顺序失败。

query_text：
  本次召回用的 query。第一版就是用户本轮 messageText。

candidates_json：
  保存完整候选明细。JSONB 的好处是后续可加 vectorCandidates/sqlCandidates/finalCandidates，
  不必每次改表。

adopted_ids：
  保存最终注入 prompt 的 eventId 数组。它是后续 Eval 最好用的字段。

recall_ms：
  召回耗时。后续可以用来观察 embedding 服务慢、DB 慢、SQL 兜底慢等问题。
```

---

## 文件 2：`CsMemoryRecallLogEntity`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/entity/CsMemoryRecallLogEntity.java
```

### 关键代码块

```java
@TableName(value = "cs_memory_recall_log", autoResultMap = true)
public class CsMemoryRecallLogEntity {

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String candidatesJson;

    @TableField(typeHandler = PgLongArrayTypeHandler.class)
    private Long[] adoptedIds;
}
```

### 逐块讲解

```text
autoResultMap = true：
  必须加。否则 MyBatis-Plus 不会启用字段级 TypeHandler。

JsonbTypeHandler：
  candidates_json 是 PG jsonb，不能直接当普通 varchar 写入。
  项目已有 JsonbTypeHandler，复用即可。

PgLongArrayTypeHandler：
  adopted_ids 是 BIGINT[]，项目评测模块已经有 Long[] <-> BIGINT[] 的 TypeHandler。
  复用它，避免为记忆系统再写一套数组映射。
```

和其它文件的关系：

```text
MemoryRecallLogService 负责填充这个实体；
CsMemoryRecallLogMapper 负责 BaseMapper 插入；
CustomerMemoryController 通过 Service 查询后转成 Map 返回。
```

---

## 文件 3：`CsMemoryRecallLogMapper`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/mapper/CsMemoryRecallLogMapper.java
```

### 关键代码块

```java
public interface CsMemoryRecallLogMapper extends BaseMapper<CsMemoryRecallLogEntity> {
}
```

### 讲解

第一版只需要：

```text
insert
selectList by tenant/customer
selectList by tenant/conversation
```

这些 BaseMapper 都能覆盖，不需要写自定义 SQL。

---

## 文件 4：`MemoryRecallLogService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryRecallLogService.java
```

### 代码块 1：写召回日志

```java
public void recordMemoryLoadRecall(Long tenantId, Long customerId, Long conversationId,
                                   Long agentRunId, String queryText, int topK,
                                   List<Map<String, Object>> relatedMemories, int recallMs) {
    try {
        List<Map<String, Object>> safeMemories = relatedMemories == null ? List.of() : relatedMemories;
        CsMemoryRecallLogEntity entity = new CsMemoryRecallLogEntity();
        entity.setTenantId(tenantId);
        entity.setCustomerId(customerId);
        entity.setConversationId(conversationId);
        entity.setAgentRunId(agentRunId);
        entity.setQueryText(queryText == null ? "" : queryText);
        entity.setTopK(topK);
        entity.setCandidatesJson(toJson(safeMemories));
        entity.setAdoptedCount(safeMemories.size());
        entity.setAdoptedIds(extractEventIds(safeMemories));
        entity.setRecallMs(Math.max(recallMs, 0));
        entity.setCreatedAt(LocalDateTime.now());
        recallLogMapper.insert(entity);
    } catch (Exception exception) {
        log.warn("MemoryLoad 召回日志写入失败（不影响主链路）", exception);
    }
}
```

### 逐步讲解

```text
第 1 步：safeMemories 兜底
  relatedMemories 理论上不为 null，但日志服务是旁路能力，防御性处理更稳。

第 2 步：保存 query 与 topK
  没有 query_text，就无法复现这次召回。

第 3 步：candidatesJson 保存完整候选
  这里保存的是 Map 原样序列化结果，包含 eventId/eventType/content/score/source 等。

第 4 步：adoptedIds 单独提取
  Eval 不应该每次解析大 JSON。单独数组字段更直接。

第 5 步：try/catch 全包
  日志写失败不能让用户对话失败。
```

### 代码块 2：查询召回日志

```java
public List<Map<String, Object>> listCustomerRecallLogs(Long tenantId, Long customerId, int limit) {
    List<CsMemoryRecallLogEntity> logs = recallLogMapper.selectList(new LambdaQueryWrapper<CsMemoryRecallLogEntity>()
            .eq(CsMemoryRecallLogEntity::getTenantId, tenantId)
            .eq(CsMemoryRecallLogEntity::getCustomerId, customerId)
            .orderByDesc(CsMemoryRecallLogEntity::getCreatedAt)
            .last("LIMIT " + clampLimit(limit)));
    return toResponse(logs);
}
```

### 讲解

```text
tenantId 必须参与过滤：
  召回日志也是客户数据，不能跨租户查询。

limit 钳制：
  Controller 是治理接口，可能被前端误传超大 limit。clamp 到 200。

返回 Map 而不是 Entity：
  Controller 不暴露持久化实体，避免后续字段变化影响 API 形状。
```

---

## 文件 5：`CustomerServiceAgentGraphService`

位置：

```text
src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java
```

### 关键代码块

```java
long recallStartedNanos = System.nanoTime();
List<Map<String, Object>> relatedMemories;
try {
    relatedMemories = eventMemoryService.searchRelatedEvents(
            state.tenantId(), state.customerId(), state.userMessage(), MEMORY_RECALL_TOP_K);
} catch (Exception e) {
    relatedMemories = List.of();
}
int recallMs = (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - recallStartedNanos);
memoryRecallLogService.recordMemoryLoadRecall(
        state.tenantId(),
        state.customerId(),
        state.conversationId(),
        state.runId(),
        state.userMessage(),
        MEMORY_RECALL_TOP_K,
        relatedMemories,
        recallMs);
```

### 逐步讲解

```text
第 1 步：召回前记 System.nanoTime()
  用 nanoTime 计算耗时比 currentTimeMillis 更适合度量时间差。

第 2 步：调用 searchRelatedEvents
  这仍然是阶段 C 的混合召回主逻辑，本阶段不改召回算法。

第 3 步：失败降级为空列表
  召回失败不影响主对话，这是 A-D 一直坚持的原则。

第 4 步：recordMemoryLoadRecall
  把召回过程落库。该方法内部也 catch，所以这里不用再套一层。
```

和其它文件的关系：

```text
CustomerServiceAgentGraphService 调用 CustomerAgentEventMemoryService 找记忆；
再调用 MemoryRecallLogService 记日志；
最后把 relatedMemories 放进 state，给 buildToolUserPrompt 注入 prompt。
```

---

## 文件 6：`CustomerMemoryController`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java
```

### 新增接口 1：按客户查

```java
@GetMapping("/recall-logs/customers/{customerId}")
public List<Map<String, Object>> listCustomerRecallLogs(...)
```

请求示例：

```powershell
Invoke-RestMethod `
  -Uri "http://127.0.0.1:8081/api/v1/cs/memory/recall-logs/customers/4996?tenantId=1&limit=20" `
  -Method Get
```

### 新增接口 2：按会话查

```java
@GetMapping("/recall-logs/conversations/{conversationId}")
public List<Map<String, Object>> listConversationRecallLogs(...)
```

请求示例：

```powershell
Invoke-RestMethod `
  -Uri "http://127.0.0.1:8081/api/v1/cs/memory/recall-logs/conversations/3569?tenantId=1&limit=20" `
  -Method Get
```

### 返回字段

```json
[
  {
    "id": 1,
    "tenantId": 1,
    "customerId": 4996,
    "conversationId": 3569,
    "agentRunId": 10001,
    "queryText": "我之前那个退货资格检查的结果是什么",
    "topK": 5,
    "adoptedCount": 3,
    "adoptedIds": [6, 5, 4],
    "recallMs": 238,
    "candidates": [
      {
        "eventId": 6,
        "eventType": "RETURN_ELIGIBILITY_CHECKED",
        "score": 0.82,
        "source": "VECTOR"
      }
    ],
    "createdAt": "2026-07-04T16:50:00"
  }
]
```

---

## 4. 阶段总流程图

```text
用户请求 /api/v1/cs/agent/chat-graph
  |
  v
IntentRisk
  |
  v
MemoryLoad
  |
  |-- customerAgentMemoryService.loadMemoryContext
  |      读取会话槽位 activeSlots
  |
  |-- eventMemoryService.searchRelatedEvents
  |      向量召回 + SQL 召回 + mergeAndRank
  |
  |-- memoryRecallLogService.recordMemoryLoadRecall
  |      写 cs_memory_recall_log
  |
  v
ContextLoad / ToolExecution / FinalAnswer
```

调试顺序：

```text
1. 调 chat-graph，触发 MemoryLoad
2. 看 response.trace 是否出现 memory_load
3. 调 /api/v1/cs/memory/recall-logs/conversations/{conversationId}
4. 检查 candidates / adoptedIds / recallMs
```

建议断点：

```text
CustomerServiceAgentGraphService.executeMemoryLoad()
  看 relatedMemories / recallMs / state.runId()

MemoryRecallLogService.recordMemoryLoadRecall()
  看 candidatesJson / adoptedIds

CustomerMemoryController.listConversationRecallLogs()
  看接口返回 Map 是否包含 candidates
```

---

## 5. 阅读完成自测题（带答案）

### 题 1：召回日志和长期记忆事件表有什么区别？

答：`cs_customer_memory_event` 保存客户历史发生过的业务事件；`cs_memory_recall_log` 保存某次 MemoryLoad 读取长期记忆时召回了哪些事件。前者是记忆本体，后者是读取过程日志。

### 题 2：为什么不只用 trace？

答：trace 只适合展示节点摘要，如“召回 3 条”；召回日志保存 eventId、score、source、confidence、importance、queryText、recallMs，是后续评测和排查的数据源。

### 题 3：为什么 adopted_ids 要单独存 BIGINT[]？

答：Eval 计算依赖 ID 集合比较。单独存数组可以直接和 expectedMemoryEventIds 比较，避免每次解析 candidates_json。

### 题 4：MemoryRecallLogService 为什么要吞异常？

答：召回日志是旁路观测数据，写失败不应该影响用户对话。最坏情况只是少一条日志，不能让 chat-graph 失败。

### 题 5：为什么 agent_run_id 不加外键？

答：schema 中记忆域比 Agent 域更早创建，直接引用后面才创建的 `cs_agent_run` 会导致全量建库顺序失败。本阶段用逻辑关联，查询仍可按 runId 串联。

### 题 6：recall_ms 包含哪些耗时？

答：从调用 `searchRelatedEvents` 前到返回后，包含向量召回、SQL 召回、合并排序、markAccessed 等召回主流程耗时；不包含后续 prompt 构造和 LLM 生成。

### 题 7：阶段 E 有没有改变召回算法？

答：没有。它只增加可观测日志，不改变 `searchRelatedEvents` 的召回结果和排序。

### 题 8：为什么修正 SQL 召回注释？

答：实现实际是取最近未归档事件，不严格过滤 `importance < 0.4`。这是有意的：阶段 B 的旧数据可能 importance 达阈值但没有 embedding，最近事件兜底能召回这些历史。

