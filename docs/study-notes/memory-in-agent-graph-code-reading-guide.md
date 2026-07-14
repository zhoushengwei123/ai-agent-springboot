# 记忆模块如何串进 AgentGraph —— 代码阅读指南

> 本文是一份**横切多个阶段(A-K)的总览阅读指南**,不是单个阶段的总结。
> 目标:假设你刚读完 `CustomerServiceAgentGraphService.buildGraph`,带你顺着**图的执行顺序**,
> 把"记忆模块"相关的所有代码 + 数据库表 + Service 串成一条完整的线。
>
> 阅读顺序:先看 buildGraph 的拓扑 → 再按节点顺序逐个精读 → 最后看数据库表如何承接读写。
> 配套阶段文档:
> - 阶段 A(会话记忆槽位): `docs/memory/stage-cs-memory-a-summary.md`
> - 阶段 B(长期事件写入): `docs/memory/stage-cs-memory-b-summary.md`
> - 阶段 C(混合召回): `docs/memory/stage-cs-memory-c-summary.md`
> - 阶段 D-K(治理/PII/Outbox/Kafka/Eval): `docs/memory/` 下对应文件

---

## 一、阅读前整体认知

### 1.1 记忆模块在图里的位置

本项目 AgentGraph(`CustomerServiceAgentGraphService`)用 LangGraph4j 实现,共 9 个节点。
**记忆模块横跨其中 4 个节点**(不是独立模块,而是嵌入在图的执行链里):

| 节点 | 节点名常量 | 记忆相关动作 | 阶段 |
|---|---|---|---|
| ② MemoryLoad | `NODE_MEMORY_LOAD` | **读**会话记忆槽位 + 跨会话混合召回历史事件 | A + C |
| ⑤ ToolExecution | `NODE_TOOL_EXECUTION` | **写**长期事件(ORDER_QUERIED / RETURN_ELIGIBILITY_CHECKED) | B |
| ⑧ TicketEscalation | `NODE_TICKET_ESCALATION` | **写**长期事件(HIGH_RISK_COMPLAINT) | B |
| ⑨ FinalAnswer | `NODE_FINAL_ANSWER` | **写**会话记忆槽位(activeOrderNo + 滚动摘要) | A |

> 第 4 个写入点 `BUSINESS_ACTION_EXECUTED` 不在图内,在 `BusinessActionExecutor`(图中断恢复后执行动作时调用)。

### 1.2 图的完整拓扑(从 buildGraph 读出来的)

```
START
  │
  ▼
① IntentRisk ──(shouldEscalate=true)──────────────────────┐
  │(shouldEscalate=false)                                  │
  ▼                                                        │
② MemoryLoad ◄──── 记忆读点 1:会话槽位 + 跨会话召回         │
  │                                                        │
  ▼                                                        │
②.5 QueryRewrite                                          │
  │                                                        │
  ▼                                                        │
③ ContextLoad                                             │
  │                                                        │
  ▼                                                        │
④ Plan                                                    │
  │                                                        │
  ▼                                                        │
⑤ ToolExecution ◄──── 记忆写点 2:ORDER_QUERIED 等         │
  │                                                        │
  ├─(有 pendingActions)──► ⑥ ApprovalGate(interrupt)       │
  │                              │(恢复后)                 │
  │                              ▼                         │
  └─(无 pendingActions)─────► ⑦ RagAnswer ◄────────────────┤
                                  │                         │
                                  ▼                         │
                          ⑧ TicketEscalation ◄──── 记忆写点 3:HIGH_RISK_COMPLAINT
                                  │(无条件边,但内部判断是否建单)
                                  ▼
                          ⑨ FinalAnswer ◄──── 记忆写点 4:会话槽位 + 摘要
                                  │
                                  ▼
                                END
```

**关键观察(为什么这么排)**:
- MemoryLoad 在 IntentRisk **之后**:意图识别完了才能做精细召回
- MemoryLoad 在 ContextLoad **之前**:ContextLoad 要消费 `activeSlots.activeOrderNo` 补进 `allowedOrderNos`
- MemoryLoad 在 QueryRewrite **之前**:DECOMPRESS 改写策略需要 `memoryContext.summary` 消解指代
- 高风险投诉走 `escalate` 边,**跳过 MemoryLoad**(直接转人工,不需要记忆槽位)

### 1.3 涉及的 5 张核心表

| 表 | 作用 | 谁读 | 谁写 |
|---|---|---|---|
| `cs_conversation_memory` | 会话级槽位 + 滚动摘要(一会话一行) | MemoryLoad | FinalAnswer |
| `cs_customer_memory_event` | 长期事件流(append-only,每事件一行) | 混合召回 | ToolExecution / TicketEscalation / BusinessActionExecutor |
| `cs_customer_memory_embedding` | 事件向量索引(halfvec 4000) | 向量召回 SQL | Kafka Consumer 异步写 |
| `cs_memory_recall_log` | 召回过程日志 | 治理面板 | MemoryLoad |
| `cs_memory_embedding_outbox` | embedding 任务队列 | Polling Publisher | ToolExecution 写 event 时同事务投递 |

---

## 二、入口:`buildGraph` 方法精读

**文件位置**:`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java:451-533`

### 2.1 buildGraph 做了什么

`buildGraph` 用 LangGraph4j 的 `StateGraph` API 把 9 个节点 + 边组装起来,编译成可执行的 `CompiledGraph`。
**它只声明"图的结构"**,真正的业务逻辑在每个 `executeXxx` 节点处理器里。

### 2.2 关键代码块逐块讲解

#### 节点 2(MemoryLoad)的注册(line 458)

```java
graph.addNode(NODE_MEMORY_LOAD, AsyncNodeAction.node_async(this::executeMemoryLoad));
```

**为什么要单独讲这一行**:
- `AsyncNodeAction.node_async(this::executeMemoryLoad)` 把同步方法包成异步节点动作。LangGraph4j 内部用线程池调度,节点间通过 state 传递数据。
- `executeMemoryLoad` 是方法引用,**不接收参数**——它需要的数据从 `CustomerServiceAgentState state`(节点动作的隐式第一个参数)里取。

#### 条件边 1:IntentRisk 后分流(line 489-496)

```java
graph.addConditionalEdges(
        NODE_INTENT_RISK,
        AsyncEdgeAction.edge_async(state ->
            Boolean.TRUE.equals(state.shouldEscalate()) ? "escalate" : "normal"),
        Map.of(
                "escalate", NODE_TICKET_ESCALATION,
                "normal", NODE_MEMORY_LOAD
        )
);
```

**逐行讲解**:
- 第 1 个参数:边的起点节点
- 第 2 个参数:边动作(返回字符串 "escalate" 或 "normal")
- 第 3 个参数:字符串 → 目标节点的映射

**为什么重要**:这条边决定了**高风险投诉完全绕过记忆模块**。如果你 debug 时发现高风险场景没有写会话记忆,不是 bug,是设计——转人工不需要槽位。

#### 边:MemoryLoad → QueryRewrite → ContextLoad(line 501-504)

```java
graph.addEdge(NODE_MEMORY_LOAD, NODE_QUERY_REWRITE);
graph.addEdge(NODE_QUERY_REWRITE, NODE_CONTEXT_LOAD);
graph.addEdge(NODE_CONTEXT_LOAD, NODE_PLAN);
graph.addEdge(NODE_PLAN, NODE_TOOL_EXECUTION);
```

**为什么 MemoryLoad 后面跟的是 QueryRewrite 而不是 ContextLoad**:
- QueryRewrite 的 DECOMPRESS 策略需要 `memoryContext.summary`("用户上次问了什么")来消解"那个""刚才的"这类指代
- 如果反过来,ContextLoad 拿到的 query 可能还是带指代的原句,后续向量召回质量会下降

#### 编译配置(line 527-532)

```java
return graph.compile(CompileConfig.builder()
        .checkpointSaver(checkpointSaver)          // 检查点保存器(支持中断恢复)
        .interruptBefore(NODE_APPROVAL_GATE)       // 审批闸门前暂停
        .recursionLimit(RECURSION_LIMIT)           // 递归上限防死循环
        .graphId("customer-service-agent-graph")
        .build());
```

**和记忆模块的关系**:checkpointSaver 把每轮 state(含 `memoryContext` / `relatedMemories`)序列化到 `agent_run.messages_snapshot`,中断恢复时能还原整个记忆状态,不用重新召回。

---

## 三、节点 ② MemoryLoad —— 记忆读路径核心

**文件位置**:`CustomerServiceAgentGraphService.java:579-633`(方法 `executeMemoryLoad`)

这是记忆模块**最核心的读路径**,一条链路串起了 3 个 Service + 4 张表。

### 3.1 执行流程图

```
executeMemoryLoad(state)
  │
  ├─ 第 1 步: customerAgentMemoryService.loadMemoryContext(tenantId, customerId, conversationId)
  │           └── 读 cs_conversation_memory (一会话一行)
  │               返回 {activeSlots, currentTopic, lastIntent, summary}
  │
  ├─ 第 2 步: 从 memoryContext 拎出 activeSlots 单独放一个 state key
  │           └── 给 ContextLoad 用(只需要 activeOrderNo)
  │
  ├─ 第 3 步: eventMemoryService.searchRelatedEvents(tenantId, customerId, userMessage, topK=5)
  │           └── 混合召回(向量 + SQL)读 cs_customer_memory_event + cs_customer_memory_embedding
  │
  ├─ 第 3.1 步: memoryRecallLogService.recordMemoryLoadRecall(...)
  │           └── 写 cs_memory_recall_log (旁路观测,失败不影响主链路)
  │
  └─ 第 4 步: 组装 partial update 写回 state:
              {MEMORY_CONTEXT, ACTIVE_SLOTS, RELATED_MEMORIES, TRACE}
```

### 3.2 关键代码块逐块讲解

#### 第 1 步:读会话记忆(line 582-583)

```java
Map<String, Object> memoryContext = new java.util.LinkedHashMap<>(
        customerAgentMemoryService.loadMemoryContext(state.tenantId(), state.customerId(), state.conversationId()));
```

**为什么要包 `LinkedHashMap`**:`loadMemoryContext` 可能返回不可变的 `Map.of()`(找不到记录时),后面 line 619 要 `memoryContext.put("relatedMemories", ...)`,不可变 Map 会抛 `UnsupportedOperationException`。这是实战坑。

**对应的数据库操作**(在 `CustomerAgentMemoryService.loadMemoryContext`):

```java
CsConversationMemoryEntity entity = conversationMemoryMapper.selectOne(
    new LambdaQueryWrapper<CsConversationMemoryEntity>()
        .eq(tenantId).eq(conversationId));
```

等价 SQL:
```sql
SELECT * FROM cs_conversation_memory
WHERE tenant_id = ? AND conversation_id = ?;
-- UNIQUE(tenant_id, conversation_id) 保证最多一行
```

**容错**:找不到返回空 Map,JSON 解析失败返回空 Map,**绝不抛异常**。原因:MemoryLoad 是图执行的第一个业务节点,它挂了整轮对话就废了。

#### 第 3 步:跨会话混合召回(line 595-604)

```java
long recallStartedNanos = System.nanoTime();
List<Map<String, Object>> relatedMemories;
try {
    relatedMemories = eventMemoryService.searchRelatedEvents(
            state.tenantId(), state.customerId(), state.userMessage(), MEMORY_RECALL_TOP_K);
} catch (Exception e) {
    log.warn("MemoryLoad 跨会话召回失败(不阻塞主链路)...", e);
    relatedMemories = List.of();
}
```

**为什么要计耗时**(`recallStartedNanos`):下一步要写 `cs_memory_recall_log.recall_ms` 字段,用于评测召回延迟。这是阶段 E 的可观测能力。

**`searchRelatedEvents` 内部做了什么**(在 `CustomerAgentEventMemoryService`,这里只画数据流,详见阶段 C 文档):

```
searchRelatedEvents(tenantId, customerId, queryText, topK=5)
  │
  ├─ 向量召回路径:
  │   queryText → EmbeddingService.embedQueryForSearch → halfvec(4000)
  │   → SQL: SELECT e.*, emb.embedding <=> ?::halfvec AS distance
  │           FROM cs_customer_memory_embedding emb
  │           JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
  │           WHERE tenant_id=? AND embedding_model=? AND customer_id=? AND archived_at IS NULL
  │           ORDER BY distance LIMIT 10
  │   → 算 similarity = 1 - distance
  │
  ├─ SQL 结构化召回路径(兜底,捞 importance<0.4 没向量化的 + 历史数据):
  │   SELECT * FROM cs_customer_memory_event
  │   WHERE tenant_id=? AND customer_id=? AND archived_at IS NULL
  │   ORDER BY created_at DESC LIMIT 5
  │   → 按 recency 给 0~0.5 占位分
  │
  └─ 合并: eventId 去重 → 算 finalScore(语义*0.45 + 重要度*0.25 + 时间*0.15 + 来源*0.15)
           → 按 finalScore 降序取 topK=5
           → markAccessed(更新 last_accessed_at,给归档任务用)
```

**两个召回路径对应的数据库索引**(在 schema 里):
- 向量召回用 `idx_cs_mem_embedding_hnsw`(HNSW + halfvec_cosine_ops)
- SQL 召回用 `idx_cs_mem_event_tenant_customer_time`(tenant_id, customer_id, created_at)

**容错哲学**:两路召回各自 try/catch,任一路径失败返回另一路径结果,全失败返回空 List。

#### 第 3.1 步:写召回日志(line 609-617)

```java
memoryRecallLogService.recordMemoryLoadRecall(
        state.tenantId(), state.customerId(), state.conversationId(),
        state.runId(), state.userMessage(), MEMORY_RECALL_TOP_K,
        relatedMemories, recallMs);
```

**对应数据库操作**:INSERT 一行到 `cs_memory_recall_log`,字段:
- `query_text`:本轮 userMessage(评测时反查"为什么召回了这些")
- `candidates_json`:召回结果完整 JSON(每条含 eventId/score/finalScore/source)
- `adopted_ids`:实际采纳的 eventId 数组(PG `BIGINT[]` 类型)
- `recall_ms`:召回耗时

**为什么是旁路**:`recordMemoryLoadRecall` 内部 catch 全部异常,只打 warn。日志缺失不影响主链路。

#### 第 4 步:组装 partial update(line 622-632)

```java
return Map.of(
        CustomerServiceAgentState.MEMORY_CONTEXT, memoryContext,      // 完整 memoryContext(给 prompt 用)
        CustomerServiceAgentState.ACTIVE_SLOTS, activeSlots,          // 只给 ContextLoad 用
        CustomerServiceAgentState.RELATED_MEMORIES, relatedMemories,  // 召回的历史事件
        CustomerServiceAgentState.TRACE, appendTrace(...)             // 节点轨迹(前端渲染用)
);
```

**为什么 MEMORY_CONTEXT 和 ACTIVE_SLOTS 有重叠**(状态类注释 line 67-69 已说明):
- ContextLoad 只需要 `activeOrderNo`,单独给一个 `ACTIVE_SLOTS` key 让它不必解包整个 memoryContext
- ToolExecution 的 prompt 需要 summary/currentTopic,用 `MEMORY_CONTEXT` 整体
- 这是**有意的冗余**,便于不同节点按需读取

---

## 四、节点 ⑤ ToolExecution —— 长期事件写入点 2

**文件位置**:`CustomerServiceAgentGraphService.java:835-869`(辅助方法 `recordToolResultEvents`)

ToolExecution 节点执行完工具后,**嵌入节点末尾**(不是独立节点)扫描 toolResults,把工具调用映射成长期事件。

### 4.1 映射规则

| 工具名 | 映射事件类型 | orderNo 来源 | importance |
|---|---|---|---|
| `getRetailOrderDetail` | ORDER_QUERIED | 从工具 payload 解包 | 0.3(不向量化) |
| `evaluateReturnEligibility` | RETURN_ELIGIBILITY_CHECKED | 从 `state.allowedOrderNos()[0]` 兜底 | 0.4(向量化) |

### 4.2 关键代码块

```java
private int recordToolResultEvents(List<...> toolResults, CustomerServiceAgentState state) {
    int count = 0;
    for (CustomerAgentChatResponse.ToolResult tr : toolResults) {
        if (!"SUCCESS".equals(tr.status())) {
            continue;   // SKIPPED / FAILED 不记事件
        }
        try {
            switch (tr.toolName()) {
                case "getRetailOrderDetail" -> {
                    String orderNo = extractOrderNoFromToolPayload(tr.payload());
                    eventMemoryService.recordOrderQueried(
                            state.tenantId(), state.customerId(), state.conversationId(), state.runId(),
                            orderNo, tr.summary());
                    count++;
                }
                case "evaluateReturnEligibility" -> { /* 类似 */ }
            }
        } catch (Exception e) {
            log.warn("ToolExecution 长期事件写入失败:tool={}", tr.toolName(), e);
        }
    }
    return count;
}
```

**逐行讲解**:
- **只记 SUCCESS**:工具 SKIPPED(白名单空跳过)和 FAILED 不记——失败的工具调用不是"可验证业务产物",写入会污染记忆
- **单条 try/catch**:某一条事件写入失败不阻塞其它事件和主链路(对应 AGENTS.md 的容错哲学)

**对应的数据库写入链路**(在 `CustomerAgentEventMemoryService.insertEvent`):
1. MemoryPiiSanitizer.sanitize(content, contentJson) → 脱敏(阶段 G)
2. eventMapper.insert(entity) → 写 cs_customer_memory_event
3. 如果 importance >= 0.4(阈值在 application.yml 可配):memoryEmbeddingOutboxService.enqueue() → 写 cs_memory_embedding_outbox(PENDING),同事务
4. 异步:Polling Publisher 扫 outbox → Kafka → Consumer 生成向量 → 写 cs_customer_memory_embedding

### 4.3 RETURN_ELIGIBILITY_CHECKED 的 orderNo 兜底

```java
String orderNo = state.allowedOrderNos().isEmpty() ? null : state.allowedOrderNos().get(0);
```

**为什么要兜底**:`evaluateReturnEligibility` 工具 payload 里没有 orderNo 字段,但工具能被调起来说明 ContextLoad 已经把白名单算出来了。取白名单第一个是最优猜测。

**坑(已知盲区,见阶段 I 文档)**:如果 `customerId` 是 null(部分 BUSINESS_ACTION 场景),写入的事件 `customer_id` 为 NULL,后续 `customer_id = ?` 召回 SQL 永远命不中。这是阶段 I Eval 量化出来的盲区,roadmap 待修复。

---

## 五、节点 ⑧ TicketEscalation —— 长期事件写入点 3

**文件位置**:`CustomerServiceAgentGraphService.java:943-1015`(方法 `executeTicketEscalation`)

### 5.1 触发条件

- IntentRisk 标记 `shouldEscalate=true`(高风险投诉前置转人工)
- ApprovalGate 有动作 FAILED/REJECTED

如果都不满足,节点是空操作(不建单,也不写事件)。

### 5.2 关键代码块(line 996-1005)

```java
String escalationReason = (String) ticketInfo.get("reason");
try {
    eventMemoryService.recordHighRiskComplaint(
            ticket.getTenantId(), ticket.getCustomerId(), ticket.getConversationId(),
            state.runId(), ticket.getId(), ticket.getTicketNo(),
            escalationReason, state.riskLevel());
} catch (Exception e) {
    log.warn("TicketEscalation 长期事件写入失败 ticketId={}", ticket.getId(), e);
}
```

**为什么这里 catch 而不靠 service 内部 catch**:
- service 内部已 catch(line 184-187 in CustomerAgentEventMemoryService)
- 这里再 catch 是**双重保险**,防极端情况(service 注入失败 / 事务回滚抛 UnexpectedRollback)

**写入的事件特征**(对应 `insertEvent` 默认值):
- source_type=RISK_EVENT
- confidence=0.90(风控系统产物)
- importance=0.9(高价值风险事件,必向量化)
- 走到这一步说明"真正建单",所以 SKIPPED 分支不会调本方法

---

## 六、节点 ⑨ FinalAnswer —— 会话记忆写路径核心

**文件位置**:`CustomerServiceAgentGraphService.java:1024-1064`(方法 `executeFinalAnswer`)+ `1086-1124`(方法 `writeConversationMemory`)

### 6.1 为什么写记忆嵌入 FinalAnswer 而不是独立节点

注释 line 1056-1058 说得很清楚:
1. **零拓扑改动**:不新增 `memory_write` 节点,不改 buildGraph
2. **不打断 trace/response 组装**
3. **writeConversationMemory 内部已做异常兜底**

### 6.2 writeConversationMemory 执行流程

```
writeConversationMemory(state, finalAnswer)
  │
  ├─ 第 1 步: 抽取本轮槽位 delta
  │           activeOrderNo = state.allowedOrderNos().get(0)
  │           (ContextLoad 已合并 messageText 抽取 + 会话记忆槽位,第一个是最优先的)
  │
  ├─ 第 2 步: 抽取主题/意图/风险等级
  │           lastIntent = state.intent().intentCode
  │           currentTopic = lastIntent (第一版用 intent 兜底)
  │
  ├─ 第 3 步: generateConversationSummary(userMessage, finalAnswer)
  │           └── 调 LLM 生成一句话摘要(覆盖式滚动)
  │           └── 失败降级为 userMessage 前 50 字
  │
  └─ 第 4 步: customerAgentMemoryService.upsertSlots(tenantId, customerId, conversationId,
                                                       slotsDelta, topic, intent, risk, summary)
              └── INSERT or UPDATE cs_conversation_memory
```

### 6.3 关键代码块:upsert 落库(line 1104-1113)

```java
customerAgentMemoryService.upsertSlots(
        state.tenantId(),
        state.customerId(),
        state.conversationId(),
        slotsDelta,
        currentTopic,
        lastIntent,
        lastRiskLevel,
        summary);
```

**对应的数据库操作**(在 `CustomerAgentMemoryService.upsertSlots`):
- 按 (tenantId, conversationId) 查现有记录
- 不存在 → INSERT(一会话一行)
- 已存在 → UPDATE,slots 走**合并语义**(delta 覆盖 existing 同名 key,其它保留)

等价 SQL(已存在分支):
```sql
UPDATE cs_conversation_memory
SET slots_json = ?,          -- 合并后的完整 JSON
    current_topic = COALESCE(?, current_topic),    -- null 表示不更新
    summary = ?,
    updated_at = NOW()
WHERE tenant_id = ? AND conversation_id = ?;
```

**null 字段语义**(line 1097-1098):`currentTopic` / `lastIntent` / `lastRiskLevel` 为 null 表示"不更新该字段",避免把上一轮的值误清空。

### 6.4 槽位合并语义(面试高频)

```
existing = {activeOrderNo: "RO-001", lastActionType: "REFUND"}
delta    = {activeOrderNo: "RO-002"}
─────────────────────────────────────────
merged   = {activeOrderNo: "RO-002", lastActionType: "REFUND"}   ← lastActionType 保留
```

对应计划书"同会话内 Slot 覆盖规则:新值直接覆盖旧值"。**跨会话不合并**——跨会话靠读取时按 conversationId 隔离,每会话一行。

### 6.5 异常容错(line 1118-1123)

```java
} catch (Exception exception) {
    log.warn("会话记忆写入失败,已跳过...", exception);
    return "记忆写入跳过(异常)";
}
```

**为什么这么重要**:FinalAnswer 此时已经把 AI 消息写库、用户即将拿到答案。如果记忆写挂了让整轮 FAILED,用户会看到 500,体验断裂。记忆是**旁路**,失败只 log + 降级返回描述。

---

## 七、第 4 个写入点:BusinessActionExecutor(图外)

**文件位置**:`src/main/java/com/example/aiagent/customer/approval/service/BusinessActionExecutor.java:397`

这个写入点不在图内,在**图中断恢复后**执行动作时调用。

### 7.1 触发链路

```
图执行到 ApprovalGate → interruptBefore 暂停
  → 前端返回"待审批"
  → 用户/主管调 POST /pending-actions/{id}/confirm
  → BusinessActionExecutor.execute() 执行动作
  → recordSucceeded / recordFailed
  → eventMemoryService.recordBusinessActionExecuted(...)   ◄──── 写入点 4
  → resumeCallback.resumeAfterApproval(runId)              ◄──── 恢复图
  → 图从 ApprovalGate 继续 → RagAnswer → TicketEscalation → FinalAnswer → END
```

### 7.2 这个写入点写什么事件

- event_type=BUSINESS_ACTION_EXECUTED
- source_type=BUSINESS_ACTION
- confidence=1.0(**最可信**——业务系统执行结果)
- importance=0.85(高价值,必向量化)

**已知盲区**:CREATE_AFTER_SALES / CREATE_INVOICE 动作从 `CsBusinessActionEntity` 拿不到 customerId,传 null。这导致写入的事件 `customer_id` 为 NULL,后续向量召回 SQL `customer_id = ?` 永远命不中(详见阶段 I blindspots 文档实验 1)。

---

## 八、数据库表承接读写总览

### 8.1 一轮对话涉及的数据库操作(按时间顺序)

```
用户发消息
  │
  ▼
IntentRisk 节点
  │ (无 DB 操作,纯 LLM)
  ▼
MemoryLoad 节点
  ├─ SELECT cs_conversation_memory WHERE tenant_id=? AND conversation_id=?    [读 1]
  ├─ SELECT cs_customer_memory_event + cs_customer_memory_embedding           [读 2-向量召回]
  │        WHERE tenant_id=? AND customer_id=? AND archived_at IS NULL
  │        ORDER BY embedding <=> query_vector LIMIT 10
  ├─ SELECT cs_customer_memory_event                                          [读 3-SQL召回]
  │        WHERE tenant_id=? AND customer_id=? AND archived_at IS NULL
  │        ORDER BY created_at DESC LIMIT 5
  ├─ UPDATE cs_customer_memory_event SET last_accessed_at=NOW()               [写 1-markAccessed]
  │        WHERE id IN (...)
  └─ INSERT cs_memory_recall_log                                              [写 2-旁路日志]
  │
  ▼
QueryRewrite / ContextLoad / Plan 节点
  │ (ContextLoad 可能读 cs_retail_order 验证订单)
  ▼
ToolExecution 节点
  ├─ (执行工具,可能有 DB 操作)
  ├─ INSERT cs_customer_memory_event (ORDER_QUERIED)                          [写 3-长期事件]
  └─ INSERT cs_memory_embedding_outbox (PENDING, 仅 importance>=0.4)          [写 4-outbox 任务]
  │   └── (同事务,事务性 Outbox 模式)
  │
  ▼ (异步,后续几秒内)
Polling Publisher (@Scheduled 10s)
  ├─ SELECT cs_memory_embedding_outbox WHERE status='PENDING' AND kafka_published_at IS NULL
  ├─ Kafka send
  └─ UPDATE cs_memory_embedding_outbox SET kafka_published_at=NOW()
  │
  ▼
Kafka Consumer (@KafkaListener)
  ├─ SELECT cs_customer_memory_event WHERE id=? (取 content)
  ├─ 调 EmbeddingService 生成向量
  ├─ INSERT cs_customer_memory_embedding ... ON CONFLICT DO UPDATE           [写 5-向量索引]
  └─ UPDATE cs_memory_embedding_outbox SET status='DONE'
      UPDATE cs_customer_memory_event SET embedding_status='DONE'
  │
  ▼ (回到主链路)
FinalAnswer 节点
  ├─ INSERT cs_message (AI 消息)
  └─ UPSERT cs_conversation_memory                                            [写 6-会话记忆]
        (slots 合并 + summary 覆盖)
```

### 8.2 表字段速查表

#### cs_conversation_memory(会话级,一会话一行)

| 字段 | 类型 | 作用 | 谁写 |
|---|---|---|---|
| tenant_id + conversation_id | UNIQUE | 多租户隔离 + 会话隔离 | — |
| slots_json | JSONB | 槽位 JSON(activeOrderNo 等) | FinalAnswer |
| summary | TEXT | LLM 滚动摘要(每轮覆盖) | FinalAnswer |
| current_topic / last_intent | VARCHAR | 主题/意图 | FinalAnswer |
| customer_id | BIGINT | 跨会话按客户检索用 | FinalAnswer |

#### cs_customer_memory_event(长期事件,append-only)

| 字段 | 类型 | 作用 | 谁写 |
|---|---|---|---|
| customer_id | BIGINT (可空) | 跨客户隔离(踩坑点) | 4 个写入点 |
| event_type | VARCHAR | 事件类型(4 种) | 4 个写入点 |
| content | TEXT | 人可读描述(已 PII 脱敏) | insertEvent |
| content_json | JSONB | 结构化内容(已 PII 脱敏) | insertEvent |
| confidence / importance | DECIMAL(5,4) | 置信度/重要度(决定向量化/排序) | insertEvent |
| pii_level / expires_at | VARCHAR/TIMESTAMP | PII 分级 + 过期(阶段 G) | MemoryPiiSanitizer |
| embedding_status | VARCHAR | NULL/PENDING/DONE/FAILED | insertEvent + Consumer |
| last_accessed_at | TIMESTAMP | 归档判断依据 | MemoryLoad.markAccessed |
| archived_at | TIMESTAMP | 软遗忘标记(NULL=在用) | MemoryGovernanceService |

#### cs_customer_memory_embedding(向量索引)

| 字段 | 类型 | 作用 |
|---|---|---|
| memory_event_id | BIGINT FK CASCADE | 事件删除时向量自动删 |
| embedding | halfvec(4000) | 向量(`<=>` 余弦距离) |
| embedding_model | VARCHAR | 模型名(换模型靠此字段区分) |
| UNIQUE(tenant_id, memory_event_id, embedding_model) | | 幂等 upsert 保证 |

#### cs_memory_embedding_outbox(embedding 任务队列)

| 字段 | 类型 | 作用 |
|---|---|---|
| outbox_status | VARCHAR | PENDING/PROCESSING/RETRYABLE/DONE/FAILED |
| kafka_published_at | TIMESTAMP | 阶段 K:已投递到 Kafka(条件 update 锁) |
| retry_count / max_retries | INT | 阶段 H 手写 worker 用(阶段 K 保留审计) |
| last_error | VARCHAR | 失败原因(截断 1000 字) |

---

## 九、记忆相关的 State Key(图节点间数据传递)

**文件位置**:`CustomerServiceAgentState.java:67-85`

```java
public static final String MEMORY_CONTEXT  = "memoryContext";    // 完整 memoryContext(给 prompt)
public static final String ACTIVE_SLOTS    = "activeSlots";      // 只给 ContextLoad 用
public static final String RELATED_MEMORIES = "relatedMemories"; // 召回的历史事件
```

**数据流**:
```
MemoryLoad 写入 state → ContextLoad 读 ACTIVE_SLOTS → ToolExecution 读 MEMORY_CONTEXT
                      → QueryRewrite 读 MEMORY_CONTEXT(summary)
                      → FinalAnswer 不读(它写,不读)
```

---

## 十、阶段总流程图(数据流视角)

```
┌─────────────────────────── 写路径(沉淀记忆) ────────────────────────────┐
│                                                                          │
│  ToolExecution ──┐                                                       │
│  (ORDER_QUERIED) │                                                       │
│                  ├──► insertEvent ──┬──► cs_customer_memory_event         │
│  TicketEscalation│                  │    (PII 脱敏后入库)                  │
│  (HIGH_RISK)     │                  │                                    │
│                  │                  └──► cs_memory_embedding_outbox       │
│  BusinessAction ─┤                      (PENDING, 同事务)                 │
│  (ACTION_EXEC)   │                          │                            │
│                  │                          ▼ (异步)                      │
│                  │                  Polling Publisher → Kafka → Consumer  │
│                  │                                          │            │
│                  │                                          ▼            │
│                  │                                  cs_customer_memory_   │
│                  │                                  embedding (向量)      │
│                  │                                                       │
│  FinalAnswer ────┴──► upsertSlots ──► cs_conversation_memory (会话级)    │
│  (槽位+摘要)         (一会话一行)                                       │
└──────────────────────────────────────────────────────────────────────────┘

┌─────────────────────────── 读路径(召回记忆) ────────────────────────────┐
│                                                                          │
│  MemoryLoad                                                              │
│    ├─ loadMemoryContext ──► cs_conversation_memory (会话槽位)            │
│    │                                                                     │
│    └─ searchRelatedEvents ─┬─ 向量召回 ──► cs_customer_memory_embedding   │
│                            │              + cs_customer_memory_event      │
│                            │                                              │
│                            └─ SQL 召回 ──► cs_customer_memory_event       │
│                            │                                              │
│                            └─ finalScore 排序 → topK                      │
│                                                                          │
│    └─ recordMemoryLoadRecall ──► cs_memory_recall_log (旁路日志)         │
└──────────────────────────────────────────────────────────────────────────┘
```

---

## 十一、阅读完成自测题(带答案)

### Q1: 为什么 MemoryLoad 在 IntentRisk 之后而不是图入口?
IntentRisk 之前意图还没识别,无法按意图做精细化召回。IntentRisk 之后才能拿到 `state.intent()` 用于召回策略(阶段 C 向量检索会用到 intent)。

### Q2: 高风险投诉为什么绕过 MemoryLoad?
高风险投诉走 `escalate` 条件边直接到 TicketEscalation,不进 MemoryLoad。原因:转人工不需要槽位(不需要 activeOrderNo),直接建单分流即可。

### Q3: MEMORY_CONTEXT 和 ACTIVE_SLOTS 为什么有重叠?
分开两个 key 是有意的冗余。ContextLoad 只需要 `activeSlots.activeOrderNo`,单独给一个 key 让它不必解包整个 memoryContext;ToolExecution 的 prompt 需要 summary/currentTopic,用 MEMORY_CONTEXT 整体。不同节点按需读取。

### Q4: ToolExecution 写入的 ORDER_QUERIED 事件,importance=0.3,会被向量化吗?
不会。向量化阈值默认 0.4(在 application.yml `customer.memory.recall.embedding-threshold` 可配)。importance=0.3 < 0.4,所以 ORDER_QUERIED 不会写 outbox,不生成向量,只靠 SQL 结构化召回(按 created_at 兜底)。

### Q5: 写入长期事件时,为什么 importance >= 0.4 的要同事务投递 outbox?
这是"事务性 Outbox 模式"。如果 event insert 和 outbox insert 不在同一事务,可能出现"event 落了但 outbox 没落"的不一致。同事务保证要么都成功要么都回滚。Polling Publisher 后续扫 outbox 时,只要看到 PENDING + kafka_published_at IS NULL 就投递。

### Q6: FinalAnswer 写会话记忆失败会怎样?
不影响整轮 DONE。writeConversationMemory 内部 try/catch 包整个方法体,失败只 log.warn + 返回"记忆写入跳过(异常)"。此时 AI 消息已写库,finalAnswer 已生成,用户能正常拿到答案。记忆是旁路,失败不该让用户体验断裂。

### Q7: 召回日志(cs_memory_recall_log)写失败会影响对话吗?
不会。recordMemoryLoadRecall 内部 catch 全部异常,只打 warn。日志是旁路观测数据,缺失最多让治理面板少一条记录,不影响 chat-graph 主链路。

### Q8: 跨会话召回 customer_id=NULL 的事件会发生什么?
**召不回**。向量召回 SQL 是 `WHERE customer_id = ?`,NULL 在 SQL 三值逻辑里 `NULL = 11` 是 UNKNOWN,被 WHERE 过滤掉。这是阶段 I Eval 量化出来的盲区(BUSINESS_ACTION 部分动作拿不到 customerId),roadmap 待修复。

### Q9: 一轮对话写多少次 cs_customer_memory_event?
取决于工具调用次数和是否建单。每个 SUCCESS 的 getRetailOrderDetail / evaluateReturnEligibility 调用各写一次;如果建单,额外写一次 HIGH_RISK_COMPLAINT;如果中断恢复后有业务动作执行,业务动作成功/失败各写一次 BUSINESS_ACTION_EXECUTED。典型一轮 0~3 次。

### Q10: 槽位合并时,delta 里有 existing 没有的 key 会怎样?
直接 putAll 覆盖/新增。existing 里有 delta 没有的 key 保留。这对应计划书"同会话内 Slot 覆盖规则:新值直接覆盖旧值"。跨会话不合并,每会话独立一行。

---

## 十二、配套阅读路径

读完本文后,按以下顺序深入:

1. **阶段 A 文档**(`docs/memory/stage-cs-memory-a-code-reading-guide.md`)—— 会话记忆槽位的合并语义、容错哲学
2. **阶段 B 文档** —— 4 个写入点的 importance/confidence 默认值设计
3. **阶段 C 文档** —— 混合召回的向量路径和 SQL 路径细节、finalScore 公式
4. **阶段 D 文档** —— 软遗忘(archived_at)如何零侵入召回 SQL
5. **阶段 E 文档** —— 召回日志的字段设计
6. **阶段 G 文档** —— PII 脱敏如何嵌入 insertEvent
7. **阶段 H/K 文档** —— 事务性 Outbox + Kafka 投递链路
8. **阶段 I blindspots 文档**(`docs/memory/stage-i-blindspots-reproduction-guide.md`)—— Eval 发现的两个盲区(强烈推荐)

**关键代码文件清单**:
- `CustomerServiceAgentGraphService.java` —— 图编排 + 4 个记忆节点
- `CustomerAgentMemoryService.java` —— 会话记忆读写(阶段 A)
- `CustomerAgentEventMemoryService.java` —— 长期事件写入 + 混合召回(阶段 B/C)
- `MemoryScoreCalculator.java` —— finalScore 计算(阶段 I)
- `MemoryRecallLogService.java` —— 召回日志(阶段 E)
- `MemoryEmbeddingOutboxService.java` —— Outbox + Kafka 投递(阶段 H/K)
- `CsCustomerMemoryEventEmbeddingMapper.java` —— 向量检索 SQL(halfvec + <=>)

---

## 附录:本文涉及的文件清单

| 文件路径 | 作用 | 本文用途 |
|---|---|---|
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 图编排核心 | buildGraph + 4 个记忆节点处理器 |
| `customer/agent/graph/CustomerServiceAgentState.java` | 图状态定义 | MEMORY_CONTEXT/ACTIVE_SLOTS/RELATED_MEMORIES key |
| `customer/memory/service/CustomerAgentMemoryService.java` | 会话记忆服务 | MemoryLoad 的读 + FinalAnswer 的写 |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 长期事件服务 | 混合召回 + 4 个写入点的统一入口 |
| `customer/memory/service/MemoryScoreCalculator.java` | finalScore 计算 | 混合召回的排序公式 |
| `customer/memory/service/MemoryRecallLogService.java` | 召回日志服务 | MemoryLoad 的旁路观测 |
| `customer/memory/service/MemoryEmbeddingOutboxService.java` | Outbox 服务 | 异步 embedding 链路 |
| `customer/memory/mapper/CsCustomerMemoryEventEmbeddingMapper.java` | 向量检索 Mapper | halfvec + <=> 的 SQL |
| `customer/approval/service/BusinessActionExecutor.java` | 业务动作执行 | 第 4 个长期事件写入点 |
| `docs/sql/customer-service-schema.sql` | 数据库 DDL | 4 张记忆表的字段定义 |
