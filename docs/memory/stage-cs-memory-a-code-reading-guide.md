# 客服 Agent 会话记忆代码阅读指南（阶段 A：Conversation Memory + Slot Memory）

> 配套总结文档：`stage-cs-memory-a-summary.md`
> 阅读对象：熟悉 Spring 但第一次接触「Agent 记忆系统」的工程师
> 目标：读完能用自己的话讲清「MemoryLoad 怎么读、ContextLoad 怎么用、FinalAnswer 怎么写」

---

## 1. 阅读前整体认知

### 1.1 本阶段的代码有几条线

```text
共 1 条主链路（数据流），3 个关键节点：

  [DB cs_conversation_memory]
         │ 读取
         ▼
  MemoryLoad 节点 ──写 state──► [state.activeSlots / state.memoryContext]
         │                          │
         │                          ▼ 读取
         ▼                       ContextLoad 节点 ──合并订单号──► [state.allowedOrderNos]
                                                       │
                                                       ▼
                                                  ToolExecution（prompt 读 slots）
                                                       │
                                                       ▼
                                                  FinalAnswer ──写槽位+摘要──┐
                                                       │                     │
                                                       ▼                     │
                                                    [END]                   │
                                                                          写入
                                                                            │
                                                                            ▼
                                                              [DB cs_conversation_memory]
```

**核心抽象**：会话记忆本质是一个「跨轮持久化的 key-value 存储」，每轮对话开始时读、结束时写，让下一轮能继承当前轮的业务上下文（订单号、主题、摘要）。

### 1.2 入口在哪

- HTTP 入口：`POST /api/v1/cs/agent/chat-graph`（`CustomerAgentChatController`）
- 图执行入口：`CustomerServiceAgentGraphService.start()`
- 图构建：`CustomerServiceAgentGraphService.buildGraph()`（节点注册 + 边连接）

### 1.3 执行顺序概览

```text
start() → buildInitialInput() → compiledGraph().invoke()
  → IntentRisk → MemoryLoad(新) → ContextLoad(改) → Plan → ToolExecution(改)
  → [ApprovalGate?] → RagAnswer → TicketEscalation → FinalAnswer(改，含 MemoryWrite)
  → END
```

---

## 2. 基础知识

### 知识点 1：什么是「会话记忆槽位（Slot）」

朴素理解：**把模型需要"记住"的关键业务对象，从自由文本里提取出来，存成结构化字段。**

```text
用户说："帮我查一下订单 RO-000010，顺便看看退款到账没"
                ┌──────────────────────────┐
                │  槽位抽取                  │
                └──────────────────────────┘
                          ▼
slots = {
  "activeOrderNo": "RO-000010",    ← 当前订单
  "currentTopic": "REFUND_INQUIRY" ← 当前主题
}
```

为什么需要：下一轮用户说「这个订单还能退吗」，系统不用从一堆历史消息里推断订单号，直接读 `slots.activeOrderNo` 就行。

类比：Dialog System 领域的「Frame / Slot Filling」概念。Agent 圈子里 OpenAI Assistants 的 `tool_resources`、Rasa 的 `slots`、mem0 的 `facts` 都是类似思路。

### 知识点 2：LangGraph4j 的 state 是什么

`CustomerServiceAgentState extends AgentState`，本质是一个 `Map<String, Object>` 的封装：

```text
- 写：节点返回 Map<String,Object>（partial update），框架自动 merge 进 state
- 读：通过访问器方法（如 state.allowedOrderNos()），内部调 value(KEY)
- 持久化：state 可以被 CheckpointSaver 序列化到 DB（本项目用 cs_agent_run.messages_snapshot）
```

**关键区分**：

| 概念 | 生命周期 | 存哪 | 例子 |
|---|---|---|---|
| LangGraph4j state | **单次图执行** | 内存 + checkpoint | allowedOrderNos、trace |
| 会话记忆槽位 | **跨多次图执行**（同一会话） | DB cs_conversation_memory | activeOrderNo（跨轮） |
| 长期事件记忆 | **跨会话** | DB cs_customer_memory_event（阶段 B） | 历史售后事件 |

本阶段做的是中间层：**会话记忆槽位**。它通过 MemoryLoad（读）和 FinalAnswer 里的 writeConversationMemory（写）桥接 DB 和 state。

### 知识点 3：为什么 MemoryWrite 不做成独立节点

计划书 §8.5 原本设计独立 `memory_write` 节点（`FinalAnswer → memory_write → END`），但落地时改成了「嵌入 FinalAnswer」。原因见总结文档 §3.2，核心是：MemoryWrite 失败不该让整轮 FAILED。

---

## 3. 按执行顺序逐文件精读

## 文件 1：建表 SQL（docs/sql/customer-service-schema.sql）

### 关键代码块

```sql
CREATE TABLE IF NOT EXISTS cs_conversation_memory (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id   BIGINT NOT NULL REFERENCES cs_conversation(id) ON DELETE CASCADE,
    customer_id       BIGINT NOT NULL,
    current_topic     VARCHAR(64),
    last_intent       VARCHAR(64),
    last_risk_level   VARCHAR(32),
    summary           TEXT,
    slots_json        JSONB NOT NULL DEFAULT '{}'::JSONB,
    last_accessed_at  TIMESTAMP,           -- [预留] 阶段 D 归档
    version           INT NOT NULL DEFAULT 0,  -- [预留] §8.7 乐观锁
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_conv_memory_tenant_conv UNIQUE (tenant_id, conversation_id)
);
```

### 逐点讲解

- **`UNIQUE (tenant_id, conversation_id)`**：一个会话只允许一行。这是 upsert 的前提 —— 用 `selectByConversation` 判存不存在，存在则 UPDATE 不存在则 INSERT，靠 UNIQUE 约束兜底并发。
- **`ON DELETE CASCADE`（conversation_id 外键）**：会话删除时记忆自动删掉，不留孤儿数据。
- **`slots_json JSONB`**：槽位用 JSONB 不用多列。理由：槽位字段会演进（阶段 B 加 lastPendingActionId），JSONB 加字段不用 ALTER TABLE。
- **`last_accessed_at` / `version`**：本阶段不读写，**预留**给阶段 D（归档）和 §8.7（乐观锁）。预先建好避免后续 ALTER TABLE 影响线上。
- **为什么没 `deleted` 软删除字段**：对齐项目约定（cs_conversation / cs_conversation_summary 都没用软删除），删除靠 CASCADE。

---

## 文件 2：CsConversationMemoryEntity.java（实体类）

### 关键注解

```java
@TableName(value = "cs_conversation_memory", autoResultMap = true)  // ← autoResultMap 必加
public class CsConversationMemoryEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    ...
    @TableField(typeHandler = JsonbTypeHandler.class)  // ← JSONB 字段必加
    private String slotsJson;
}
```

### 逐点讲解

- **`autoResultMap = true`**：MyBatis-Plus 的坑 —— 不加这个，`@TableField(typeHandler=...)` 完全不生效，查询时 JSONB 字段会按默认 StringHandler 处理（虽然这里恰好也是 String，但语义上必须显式声明）。项目里 CsConversationSummaryEntity 就是这么写的。
- **`slotsJson` 用 String 而非 Map**：序列化/反序列化交给 Service 层的 ObjectMapper，Entity 保持薄。理由：MyBatis-Plus 的 TypeHandler 对泛型 Map 支持不好，String + 手动转最稳。
- **手写 getter/setter 不用 Lombok**：对齐项目惯例（CsConversationEntity 也手写）。AGENTS.md 没强制，但一致性优先。

---

## 文件 3：CustomerAgentMemoryService.java（核心服务）

这是本阶段最重要的新增类。两个公开方法：`loadMemoryContext`（读）和 `upsertSlots`（写）。

### 代码块 1：loadMemoryContext（读路径）

```java
public Map<String, Object> loadMemoryContext(Long tenantId, Long customerId, Long conversationId) {
    CsConversationMemoryEntity entity = selectByConversation(tenantId, conversationId);
    if (entity == null) {
        return Map.of();   // ← 容错：找不到返回空 Map，不抛异常
    }
    Map<String, Object> memoryContext = new LinkedHashMap<>();
    memoryContext.put("activeSlots", parseSlots(entity.getSlotsJson()));
    memoryContext.put("currentTopic", entity.getCurrentTopic());
    memoryContext.put("lastIntent", entity.getLastIntent());
    memoryContext.put("summary", entity.getSummary());
    return memoryContext;
}
```

**为什么找不到返回空 Map 而不是抛异常**：MemoryLoad 是图的第二个节点（紧跟 IntentRisk），它挂了整轮对话就废了。记忆缺失最多让多轮指代失效（降级回纯文本历史），但主链路必须能跑。这是「记忆系统的降级哲学」—— 记忆是锦上添花，不是命脉。

### 代码块 2：upsertSlots（写路径）

```java
@Transactional
public void upsertSlots(...) {
    CsConversationMemoryEntity existing = selectByConversation(tenantId, conversationId);
    if (existing == null) {
        // INSERT：delta 直接作为初始 slots
        ...
    } else {
        // UPDATE：slots 走合并语义
        Map<String, Object> mergedSlots = mergeSlots(parseSlots(existing.getSlotsJson()), slotsDelta);
        existing.setSlotsJson(toJson(mergedSlots));
        if (currentTopic != null) existing.setCurrentTopic(currentTopic);  // null 表示不更新
        ...
        conversationMemoryMapper.updateById(existing);
    }
}
```

**两个关键设计**：

1. **slots 合并语义**（mergeSlots）：delta 覆盖 existing 同名 key，existing 独有的 key 保留。例：
   ```
   existing = {activeOrderNo:RO-001, lastActionType:REFUND}
   delta    = {activeOrderNo:RO-002}
   merged   = {activeOrderNo:RO-002, lastActionType:REFUND}  ← lastActionType 保留
   ```
   这对应计划书「同会话内 Slot 覆盖规则」。

2. **「null 表示不更新」语义**：currentTopic/lastIntent/summary 传 null 时保留上一轮的值。为什么这么设计：写路径是「增量更新」而非「全量覆盖」，避免本轮没产生新主题时把上一轮的主题清空。

### 代码块 3：parseSlots（JSON 解析容错）

```java
private Map<String, Object> parseSlots(String slotsJson) {
    if (!StringUtils.hasText(slotsJson)) {
        return new LinkedHashMap<>();
    }
    try {
        Map<String, Object> parsed = objectMapper.readValue(slotsJson, SLOTS_TYPE);
        return new LinkedHashMap<>(parsed);  // ← 用 LinkedHashMap 保证可变
    } catch (JsonProcessingException e) {
        log.warn("slots_json 解析失败，降级为空 Map：...", e);
        return new LinkedHashMap<>();
    }
}
```

**为什么用 LinkedHashMap 不用 HashMap**：mergeSlots 要往里 put，HashMap.of() / Map.of() 是不可变的会抛 UnsupportedOperationException。这个坑很容易踩。

**为什么异常返回空 Map 不抛**：JSONB 字段可能被人工改成非法 JSON（运维误操作），不该让整个 AgentGraph 崩。

---

## 文件 4：CustomerServiceAgentState.java（加 2 个 key）

### 新增常量

```java
public static final String MEMORY_CONTEXT = "memoryContext";
public static final String ACTIVE_SLOTS = "activeSlots";
```

### 新增访问器

```java
@SuppressWarnings("unchecked")
public Map<String, Object> memoryContext() {
    return value(MEMORY_CONTEXT).map(v -> (Map<String, Object>) v).orElse(Map.of());
}

@SuppressWarnings("unchecked")
public Map<String, Object> activeSlots() {
    return value(ACTIVE_SLOTS).map(v -> (Map<String, Object>) v).orElse(Map.of());
}
```

**为什么 ACTIVE_SLOTS 和 MEMORY_CONTEXT 有重叠**：MEMORY_CONTEXT 包含 activeSlots，是有意的冗余。ContextLoad 只需要 activeSlots（取 activeOrderNo），不需要 summary/currentTopic；ToolExecution 的 prompt 需要完整 memoryContext。分开两个 key 让消费侧各取所需。

**`@SuppressWarnings("unchecked")`**：LangGraph4j state 底层是 `Map<String,Object>`，从 Object 强转回 `Map<String,Object>` 必有 unchecked 警告，统一压制。

---

## 文件 5：CustomerServiceAgentGraphService.java（图的改造）

本阶段改动最集中的文件。4 处改动：

### 改动 1：注册 MemoryLoad 节点 + 改拓扑

```java
// 节点注册
graph.addNode(NODE_MEMORY_LOAD, AsyncNodeAction.node_async(this::executeMemoryLoad));

// 条件边：IntentRisk 的 normal 分支从 context_load 改为 memory_load
graph.addConditionalEdges(
        NODE_INTENT_RISK,
        AsyncEdgeAction.edge_async(state -> state.shouldEscalate() ? "escalate" : "normal"),
        Map.of(
                "escalate", NODE_TICKET_ESCALATION,
                "normal", NODE_MEMORY_LOAD    // ← 原来是 NODE_CONTEXT_LOAD
        )
);

// 新增固定边
graph.addEdge(NODE_MEMORY_LOAD, NODE_CONTEXT_LOAD);
```

**为什么 MemoryLoad 插在 IntentRisk 之后**：IntentRisk 之前意图还没识别（阶段 C 向量召回会用 intent）；必须在 ContextLoad 之前（ContextLoad 要消费 activeSlots）。所以唯一合理位置是 IntentRisk → MemoryLoad → ContextLoad。

**为什么 escalate 路径不走 MemoryLoad**：高风险投诉直接转人工，不进 ToolExecution，不需要记忆槽位。这是性能优化，也是语义正确性（高风险路径不该被记忆干扰）。

### 改动 2：executeMemoryLoad 方法

```java
private Map<String, Object> executeMemoryLoad(CustomerServiceAgentState state) {
    Map<String, Object> memoryContext = customerAgentMemoryService.loadMemoryContext(
            state.tenantId(), state.customerId(), state.conversationId());
    Map<String, Object> activeSlots = memoryContext.isEmpty()
            ? Map.of()
            : (Map<String, Object>) memoryContext.getOrDefault("activeSlots", Map.of());
    return Map.of(
            CustomerServiceAgentState.MEMORY_CONTEXT, memoryContext,
            CustomerServiceAgentState.ACTIVE_SLOTS, activeSlots,
            CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                    NODE_MEMORY_LOAD, "DONE", "加载会话记忆：activeOrderNo=...")
    );
}
```

**复用约定**：

- 返回 Map 必须含 `TRACE`（项目硬约定，前端按 trace 渲染节点轨迹）
- trace 必须用 `appendTrace(state.trace(), ...)` 而非 `new ArrayList<>()`，否则会清空之前的 trace

### 改动 3：resolveAllowedOrderNos 并入槽位

```java
private List<String> resolveAllowedOrderNos(CustomerServiceAgentState state) {
    Set<String> orderNos = new LinkedHashSet<>();
    // 来源 1：messageText 正则抽取（原有）
    Matcher matcher = ORDER_NO_IN_TEXT_PATTERN.matcher(state.userMessage());
    while (matcher.find()) {
        orderNos.add(matcher.group().toUpperCase(Locale.ROOT));
    }
    // 来源 2（新增）：会话记忆槽位
    Object activeOrderNoObj = state.activeSlots().get("activeOrderNo");
    if (activeOrderNoObj instanceof String activeOrderNo && !activeOrderNo.isBlank()) {
        String upper = activeOrderNo.toUpperCase(Locale.ROOT);
        if (ORDER_NO_PATTERN_STRICT.matcher(upper).matches()) {  // ← 严格校验
            orderNos.add(upper);
        }
    }
    return List.copyOf(orderNos);
}
```

**为什么槽位来的订单号要过严格正则**：槽位是 DB 字段，可能被人工改库/异常写入污染。`ORDER_NO_IN_TEXT_PATTERN`（带 `\b` 边界）是「从文本里找」，不适合「整串校验」；所以新增 `ORDER_NO_PATTERN_STRICT`（`^RO-\d{6}$`）做严格匹配，和工具层 CustomerAgentTools 的校验一致 —— 确保槽位订单号能通过工具层白名单。

### 改动 4：buildToolUserPrompt 注入记忆

```java
promptContext.put("activeSlots", state.activeSlots());
promptContext.put("memoryContext", state.memoryContext());
// prompt 模板新增：
// 【多轮指代消解】当用户使用「这个订单」等指代表达，参考 activeSlots.activeOrderNo。
// 但涉及订单实时状态必须调 getRetailOrderDetail 确认，不能只凭记忆。
```

**为什么 prompt 里要加「实时状态必须重新调工具」约束**：对应计划书「读时确认」原则 —— 记忆可能过期（订单状态会变），实时事实必须以业务系统为准。记忆只解决「这个订单指的是哪个订单号」，不解决「这个订单现在什么状态」。

### 改动 5：executeFinalAnswer 嵌入 writeConversationMemory

```java
// 在 return update 之前：
String memoryWriteSummary = writeConversationMemory(state, finalAnswer);
update.put(CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
        NODE_FINAL_ANSWER, "DONE",
        "生成最终回答，长度=" + finalAnswer.length() + "；" + memoryWriteSummary));
```

**writeConversationMemory 的关键设计**：

```java
private String writeConversationMemory(...) {
    try {
        Map<String, Object> slotsDelta = new LinkedHashMap<>();
        if (!orderNos.isEmpty()) {
            slotsDelta.put("activeOrderNo", orderNos.get(0));  // ← 第一个就是最优先的
        }
        String summary = generateConversationSummary(state.userMessage(), finalAnswer);  // LLM 摘要
        customerAgentMemoryService.upsertSlots(...);
        return "写会话记忆：activeOrderNo=...";
    } catch (Exception exception) {
        log.warn("会话记忆写入失败，已跳过", exception);
        return "记忆写入跳过（异常）";   // ← 绝不抛异常
    }
}
```

**为什么 try-catch 包整个方法**：FinalAnswer 已经把 AI 消息写库、用户即将拿到答案，此时记忆写挂了不该让整轮 FAILED（用户会看到 500，体验断裂）。对应计划书 §8.7。

**为什么 activeOrderNo 取 allowedOrderNos[0]**：allowedOrderNos 已在 ContextLoad 合并去重（messageText 抽取 + 槽位继承），第一个就是 ContextLoad 排序后的最优先订单号。

---

## 4. 阶段总流程图（数据流）

### 4.1 第一轮（建立记忆）

```text
用户："帮我查一下订单 RO-000010"
  │
  ▼
IntentRisk ──► intent=ORDER_QUERY, risk=NONE
  │
  ▼
MemoryLoad ──► 读 cs_conversation_memory(conversation_id=3574) → 空（首次）
  │             state.activeSlots = {}
  ▼
ContextLoad ──► resolveAllowedOrderNos:
  │             - messageText 抽出 RO-000010
  │             - activeSlots 空，无补充
  │             → allowedOrderNos = [RO-000010]
  ▼
ToolExecution ──► getRetailOrderDetail(RO-000010)
  │                prompt 带 activeSlots={} + memoryContext={}
  ▼
FinalAnswer ──► 生成回答
  │             writeConversationMemory:
  │               slotsDelta = {activeOrderNo: RO-000010}
  │               summary = LLM("用户查 RO-000010 订单状态")
  │               → UPSERT cs_conversation_memory
  ▼
END
```

### 4.2 第二轮（继承记忆，关键场景）

```text
用户："那这个订单还能退吗？"
  │
  ▼
IntentRisk ──► intent=RETURN_ELIGIBILITY, risk=NONE
  │
  ▼
MemoryLoad ──► 读 cs_conversation_memory(conversation_id=3574)
  │             → activeSlots = {activeOrderNo: RO-000010}  ★ 关键：从记忆继承
  │             state.activeSlots = {activeOrderNo: RO-000010}
  ▼
ContextLoad ──► resolveAllowedOrderNos:
  │             - messageText "那这个订单还能退吗" 抽不出订单号
  │             - activeSlots.activeOrderNo = RO-000010  ★ 补进白名单
  │             → allowedOrderNos = [RO-000010]  ★ 没丢订单号
  ▼
ToolExecution ──► evaluateReturnEligibility(RO-000010)  ★ 能调用工具了
  │                prompt 带 activeSlots + memoryContext（含上轮摘要）
  ▼
FinalAnswer ──► 生成回答 + 更新记忆
  ▼
END
```

**对比旧实现**：旧实现第二轮 messageText 抽不出订单号、activeSlots 不存在 → allowedOrderNos 为空 → ToolExecution 无法调 evaluateReturnEligibility → 模型只能靠最近 12 条消息推断（不稳定）。

---

## 5. 阅读完成自测题（带答案）

### 题 1：为什么 MemoryLoad 必须在 ContextLoad 之前，不能放在 ToolExecution 之前？

**答**：ContextLoad 要从 `state.activeSlots` 取 `activeOrderNo` 补进 `allowedOrderNos`。如果 MemoryLoad 在 ContextLoad 之后，ContextLoad 读到的 activeSlots 是空的，订单号白名单就没法从记忆继承。MemoryLoad 必须先于 ContextLoad 执行，把槽位加载进 state。

### 题 2：MEMORY_CONTEXT 和 ACTIVE_SLOTS 两个 state key 有重叠，为什么不全合并成一个？

**答**：是有意的冗余。MEMORY_CONTEXT 是给 ToolExecution 的 prompt 用的完整上下文（含 summary/currentTopic）；ACTIVE_SLOTS 是给 ContextLoad 单独取 activeOrderNo 用的。分开让消费侧各取所需，ContextLoad 不用解析整个 memoryContext 再拎 activeSlots。

### 题 3：writeConversationMemory 为什么要用 try-catch 包整个方法体？

**答**：因为它跑在 FinalAnswer 末尾，此时 AI 消息已经写库、用户即将拿到答案。如果记忆写挂了（DB 异常、JSON 序列化失败），不该让整轮对话 FAILED（用户会看到 500）。try-catch 让记忆写入失败只 log 不抛，对应计划书 §8.7 的可靠性设计。

### 题 4：slots 合并语义是什么？为什么用 LinkedHashMap 而不是 Map.of()？

**答**：delta 覆盖 existing 同名 key，existing 独有的 key 保留。用 LinkedHashMap 是因为 mergeSlots 要往里 put，而 `Map.of()` 返回的是不可变 Map，put 会抛 UnsupportedOperationException。

### 题 5：从 activeSlots 取来的 activeOrderNo，为什么还要过 ORDER_NO_PATTERN_STRICT 正则？

**答**：槽位是 DB 字段，可能被人工改库或异常写入污染成非法字符串（例如 "test" 或 "DROP TABLE"）。严格正则 `^RO-\d{6}$` 确保只有合法订单号进 allowedOrderNos，和工具层 CustomerAgentTools 的校验一致 —— 否则槽位订单号过不了工具白名单检查，工具调用会失败。

### 题 6：executeMemoryLoad 找不到记忆记录时返回什么？为什么不抛异常？

**答**：返回空 Map（`Map.of()`），不抛异常。因为 MemoryLoad 是图的第二个节点，它挂了整轮对话就废了。记忆缺失最多让多轮指代失效（降级回纯文本历史），但主链路必须能跑。这是「记忆是锦上添花，不是命脉」的降级哲学。

### 题 7：为什么 prompt 里要加「涉及订单实时状态必须调 getRetailOrderDetail」这句约束？

**答**：对应计划书「读时确认」原则。记忆可能过期（写入时订单是"已发货"，召回时可能已"已退款"），所以记忆只解决"这个订单指的是哪个订单号"，不解决"这个订单现在什么状态"。实时事实必须以业务系统为准，重新调工具确认。

### 题 8：upsertSlots 里 currentTopic 传 null 时会发生什么？为什么这么设计？

**答**：传 null 时保留 existing 的 currentTopic（不更新该字段）。这是「null 表示不更新」语义，让写路径成为「增量更新」而非「全量覆盖」—— 避免本轮没产生新主题时，把上一轮的主题清空成 null。

### 题 9：cs_conversation_memory 表的 `last_accessed_at` 和 `version` 字段本阶段用吗？为什么预先建好？

**答**：本阶段不读写。`last_accessed_at` 预留给阶段 D（主动遗忘归档任务用），`version` 预留给 §8.7（同会话并发写的乐观锁）。预先建好是为了避免后续 ALTER TABLE 影响线上表（大表加字段在 PG 会锁表）。

### 题 10：escalate（高风险投诉）路径为什么不走 MemoryLoad 节点？

**答**：高风险投诉直接转人工（TicketEscalation），不进 ToolExecution，不需要记忆槽位。这是性能优化（少一次 DB 读），也是语义正确性 —— 高风险路径的决策应该基于当前消息的风险等级，不该被历史记忆干扰。
