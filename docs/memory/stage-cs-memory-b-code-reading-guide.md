# 客服 Agent 长期事件记忆代码阅读指南（阶段 B：cs_customer_memory_event）

> 配套总结文档：`stage-cs-memory-b-summary.md`
> 阅读对象：熟悉 Spring 但第一次接触「事件型长期记忆」的工程师
> 建议先读阶段 A 的 `stage-cs-memory-a-code-reading-guide.md`，本指南在其基础上扩展

---

## 1. 阅读前整体认知

### 1.1 阶段 B 的代码有几条线

```text
共 1 条主链路（事件写入），3 个写入点（分布在 2 个类）：

  [业务系统/工具/审批 产物]
         │
         ├─ 写入点 1: BusinessActionExecutor.recordSucceeded/recordFailed
         │     └→ eventMemoryService.recordBusinessActionExecuted()  ──┐
         │                                                              │
         ├─ 写入点 2: executeTicketEscalation（建单分支）                │
         │     └→ eventMemoryService.recordHighRiskComplaint()  ────────┤
         │                                                              ▼
         ├─ 写入点 3: executeToolExecution（扫 toolResults）        [DB cs_customer_memory_event]
         │     └→ eventMemoryService.recordOrderQueried()  ─────────┐   (append-only 事件流)
         │     └→ eventMemoryService.recordReturnEligibilityChecked()├─►
         │                                                          │
         └─ 三个写入点都 try/catch 容错，失败只 log.warn 不抛 ◄──────┘
```

**核心抽象**：事件型长期记忆 = 把客服过程中的「可验证业务产物」结构化沉淀，每条带治理字段（source/confidence/importance/pii）。和阶段 A 的会话记忆（upsert 槽位）完全不同。

### 1.2 阶段 A vs 阶段 B 的关键区别

| 维度 | 阶段 A（会话记忆） | 阶段 B（事件记忆） |
|---|---|---|
| 表 | cs_conversation_memory | cs_customer_memory_event |
| 写入模式 | upsert（一对话一行，槽位覆盖） | insert（append-only，每事件一行） |
| 数据语义 | 当前会话状态（activeOrderNo） | 历史业务事件流 |
| 时间跨度 | 单会话内 | 跨会话累积 |
| 本阶段读/写 | 读写都做 | **只写不读**（读要等阶段 C 向量检索） |
| Service | CustomerAgentMemoryService | CustomerAgentEventMemoryService |

### 1.3 执行顺序概览

写入点的触发时机：
```text
chat-graph 请求进来
  → IntentRisk
  → MemoryLoad（阶段 A，读会话槽位）
  → ContextLoad（合并订单号白名单）
  → Plan
  → ToolExecution ──── 写入点 3：扫工具结果，写 ORDER_QUERIED / RETURN_ELIGIBILITY_CHECKED
  → [ApprovalGate → resume → BusinessActionExecutor.recordSucceeded/Failed]
  │                    └── 写入点 1：写 BUSINESS_ACTION_EXECUTED
  → RagAnswer
  → TicketEscalation ── 写入点 2：真正建单时写 HIGH_RISK_COMPLAINT
  → FinalAnswer（阶段 A，写会话槽位）
  → END
```

---

## 2. 基础知识

### 知识点 1：什么是「事件型记忆」（vs 状态型记忆）

```text
状态型记忆（阶段 A）：
  activeOrderNo = "RO-000010"   ← 当前值，会被覆盖
  用户改口"换 RO-002"时，RO-001 的痕迹就没了

事件型记忆（阶段 B）：
  2026-07-04 10:00 客户查询了订单 RO-000010
  2026-07-04 10:05 客户检查了订单 RO-000010 的退款资格
  2026-07-04 10:10 客户执行业务动作 CREATE_AFTER_SALES 成功（订单 RO-000010）
  ↑ 每条都是不可变的历史事实，append-only，永不覆盖
```

类比：状态型 = 变量赋值；事件型 = git log / 会计账本。

为什么客服场景两者都要：
- 状态型解决"现在处理什么"（activeOrderNo 用于多轮指代）
- 事件型解决"过去发生过什么"（跨会话召回、客户画像、审计）

### 知识点 2：「写入门禁」是什么

Agent 记忆特有的安全设计：**只允许「可验证的业务产物」进入长期记忆，禁止「模型猜测」**。

```text
允许写入（本项目 4 个写入点）：
  ✓ BUSINESS_ACTION_EXECUTED  ← 业务系统执行结果（最可信，confidence=1.0）
  ✓ HIGH_RISK_COMPLAINT       ← 工单建单结果
  ✓ ORDER_QUERIED             ← 工具调用结果
  ✓ RETURN_ELIGIBILITY_CHECKED← 工具调用结果

禁止写入（计划书 §6.2）：
  ✗ 模型猜测（"用户可能想投诉"）
  ✗ 没有工具验证的订单状态
  ✗ 主观人格评价（"用户比较难沟通"）
  ✗ 临时闲聊
```

为什么重要：长期记忆会被后续召回注入 prompt，如果允许模型猜测写入，会造成"幻觉自循环"——模型生成的错误被保存，下次召回又强化，越用越错。

### 知识点 3：confidence / importance / pii_level 三个治理字段

```text
confidence（置信度）：这条记忆有多可信。按 source 默认：
  BUSINESS_ACTION=1.0 > TOOL_RESULT=0.95 > TICKET/RISK_EVENT=0.90

importance（重要性）：这条记忆值不值得向量化。阶段 C 阈值 0.4：
  BUSINESS_ACTION=0.85（必向量化）
  ORDER_QUERIED=0.3（不向量化，只走 SQL 召回）—— 高频低价值，避免污染向量库

pii_level（PII 等级）：含多少个人敏感信息。LOW/MEDIUM/HIGH：
  HIGH 必须脱敏后入库（手机号/身份证/银行卡）
  阶段 B 默认 LOW（订单号属 LOW）
```

这三个字段让长期记忆「可过滤、可排序、可衰减」—— 阶段 C 召回时按 confidence 排序、按 pii_level 过滤；阶段 D 归档时按 importance 衰减。

---

## 3. 按执行顺序逐文件精读

## 文件 1：建表 SQL（cs_customer_memory_event）

### 关键设计

```sql
CREATE TABLE IF NOT EXISTS cs_customer_memory_event (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id       BIGINT,                            -- ★ 可空
    conversation_id   BIGINT REFERENCES cs_conversation(id) ON DELETE CASCADE,  -- ★ 可空
    source_type       VARCHAR(64) NOT NULL,
    event_type        VARCHAR(64) NOT NULL,
    memory_level      VARCHAR(32) NOT NULL,
    content           TEXT NOT NULL,
    content_json      JSONB,
    confidence        DECIMAL(5,4) NOT NULL DEFAULT 1.0000,
    importance        DECIMAL(5,4) NOT NULL DEFAULT 0.5000,
    risk_level        VARCHAR(32),
    pii_level         VARCHAR(32) NOT NULL DEFAULT 'LOW',
    expires_at        TIMESTAMP,
    -- 预留字段
    embedding_status  VARCHAR(16),    -- C 阶段
    last_accessed_at  TIMESTAMP,      -- D 阶段
    archived_at       TIMESTAMP,      -- D 阶段
    version           INT NOT NULL DEFAULT 0,
    ...
);
```

### 逐点讲解

- **无 UNIQUE 约束**：和阶段 A 的 `UNIQUE(tenant_id, conversation_id)` 不同。事件流每事件一行，允许多行同 conversation_id（一个会话发生多件事）。
- **customer_id 可空**：BUSINESS_ACTION_EXECUTED 的 CsBusinessActionEntity 无 customerId 字段，CREATE_AFTER_SALES/CREATE_INVOICE 拿不到。这是「写入路径要快」的取舍——不为反查 customer 增加主链路 DB 查询。
- **3 个索引**：`(tenant_id, customer_id, created_at)` 按客户查时间序列（阶段 C 召回主路径）；`(tenant_id, source_type, source_id)` 按 source 回溯（审计）；`(tenant_id, customer_id, event_type)` 按事件类型筛。
- **预留字段**：和阶段 A 同样的「一次性建好避免 ALTER TABLE」策略。embedding_status 给阶段 C（PENDING/DONE/FAILED），last_accessed_at/archived_at 给阶段 D（归档）。
- **DECIMAL(5,4)**：精度 5、小数 4 位，范围 0.0000~9.9999，足够存 0~1 的 confidence/importance。Java 侧用 BigDecimal 映射（无 TypeHandler）。

---

## 文件 2：CsCustomerMemoryEventEntity（实体类）

### 关键模式

```java
@TableName(value = "cs_customer_memory_event", autoResultMap = true)  // ← autoResultMap 必加
public class CsCustomerMemoryEventEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    ...
    @TableField(typeHandler = JsonbTypeHandler.class)   // ← JSONB 字段
    private String contentJson;

    private BigDecimal confidence;   // ← DECIMAL 字段，无 TypeHandler
    private BigDecimal importance;
}
```

### 和阶段 A Entity 的差异

| 字段类型 | 阶段 A (CsConversationMemoryEntity) | 阶段 B (CsCustomerMemoryEventEntity) |
|---|---|---|
| JSONB | slotsJson (String + JsonbTypeHandler) | contentJson (同) |
| 数值 | version (Integer) | confidence/importance (**BigDecimal**) |
| 可空字段 | 无（conversation_id NOT NULL） | customer_id/conversation_id 可空 |

**BigDecimal 而非 double**：DECIMAL 列必须用 BigDecimal 映射，不能用 double（精度丢失）。参考 CsSimilarTicketMatchEntity 的 matchScore。

---

## 文件 3：CustomerAgentEventMemoryService（核心服务）

本阶段最重要的新增类。

### 代码块 1：默认值常量（对齐计划书 §6.3 + §8.6.1）

```java
private static final BigDecimal CONFIDENCE_BUSINESS_ACTION = new BigDecimal("1.0000");
private static final BigDecimal CONFIDENCE_TOOL_RESULT = new BigDecimal("0.9500");
private static final BigDecimal IMPORTANCE_ORDER_QUERIED = new BigDecimal("0.3000");   // < 0.4 不向量化
private static final BigDecimal IMPORTANCE_BUSINESS_ACTION = new BigDecimal("0.8500");
```

**为什么用常量不用枚举**：这些值是「写死的最优解」，枚举会过度设计。常量集中定义便于查阅，修改时一处改全。

**为什么用 `new BigDecimal("0.3000")` 不用 `0.3`**：double 字面量有精度丢失（0.3 实际是 0.299999...），BigDecimal 字符串构造才精确。

### 代码块 2：4 个公开方法的统一模式

```java
public void recordOrderQueried(...) {
    try {
        // 第 1 步：组装人可读 content
        String content = String.format("客户查询了订单 %s。", orderNo);
        // 第 2 步：组装结构化 contentJson
        Map<String, Object> contentJson = new LinkedHashMap<>();
        contentJson.put("orderNo", orderNo);
        ...
        // 第 3 步：调内部 insertEvent，传默认 confidence/importance
        insertEvent(SOURCE_TOOL_RESULT, EVENT_ORDER_QUERIED, LEVEL_EPISODIC,
                tenantId, customerId, conversationId, null,
                content, contentJson,
                CONFIDENCE_TOOL_RESULT, IMPORTANCE_ORDER_QUERIED, null);
    } catch (Exception exception) {
        log.warn("ORDER_QUERIED 事件写入失败：...", exception);   // ★ 容错
    }
}
```

**4 个方法的差异只在 3 处**：source_type/event_type 常量、confidence/importance 默认值、content 模板。结构完全同构。

**为什么 try/catch 在公开方法而不是 insertEvent**：让每个事件的失败互相独立——A 事件写失败不影响 B 事件。如果 try/catch 在 insertEvent，调用方循环写多条时一条失败会中断。

### 代码块 3：insertEvent 内部统一写入

```java
private void insertEvent(String sourceType, String eventType, String memoryLevel,
                         ..., BigDecimal confidence, BigDecimal importance, String riskLevel) {
    CsCustomerMemoryEventEntity entity = new CsCustomerMemoryEventEntity();
    entity.setTenantId(tenantId);
    ...
    entity.setConfidence(confidence);
    entity.setImportance(importance);
    entity.setPiiLevel(PII_LOW);     // 默认 LOW
    entity.setVersion(0);
    entity.setCreatedAt(now);
    eventMapper.insert(entity);
}
```

**不加 @Transactional**：让调用方的事务传播过来。BusinessActionExecutor 的 recordSucceeded 是 REQUIRES_NEW（事件和动作状态同事务原子提交），ToolExecution/TicketEscalation 无显式事务（自动提交）。

---

## 文件 4：写入点 1 —— BusinessActionExecutor

### 改动点（构造注入 + recordSucceeded/recordFailed 各加一段）

```java
public BusinessActionExecutor(...,
        CustomerAgentEventMemoryService eventMemoryService) {   // ← 新增参数
    ...
    this.eventMemoryService = eventMemoryService;
}

@Transactional(propagation = Propagation.REQUIRES_NEW)
public ExecuteActionResult recordSucceeded(...) {
    ...
    businessActionMapper.updateById(action);
    recordAudit(...);
    recordBusinessActionEvent(action, result, null, true);    // ← 阶段 B 新增
    return new ExecuteActionResult(...);
}

// 抽取的辅助方法（orderNo 从 requestPayload 解析）
private void recordBusinessActionEvent(CsBusinessActionEntity action, ...) {
    Map<String, Object> payload = parsePayload(action.getRequestPayload());
    String orderNo = payload == null ? null : readString(payload, "orderNo");
    eventMemoryService.recordBusinessActionExecuted(
            action.getTenantId(),
            null,                          // CsBusinessActionEntity 无 customerId
            action.getConversationId(),
            action.getAgentRunId(),
            action.getId(),
            action.getActionType(),
            orderNo, success, errorMessage);
}
```

**事务设计**：recordSucceeded 是 REQUIRES_NEW，事件写入和动作状态落库同事务。但 eventMemoryService 内部 try/catch 不抛异常，所以事件写入失败**不会回滚动作状态**（异常被吞了，事务正常提交）。这是有意的——动作已经执行成功了，记事件失败不该影响业务结果。

**为什么抽取 recordBusinessActionEvent 辅助方法**：recordSucceeded/recordFailed 都要用，且 orderNo 解析逻辑（从 requestPayload）有独立可读性，抽出来便于单测。

---

## 文件 5：写入点 2/3 —— CustomerServiceAgentGraphService

### 写入点 2：executeTicketEscalation（建单分支）

```java
// 在 ticketInfo 组装完、return 前：
String escalationReason = (String) ticketInfo.get("reason");
try {
    eventMemoryService.recordHighRiskComplaint(
            ticket.getTenantId(), ticket.getCustomerId(), ticket.getConversationId(),
            state.runId(), ticket.getId(), ticket.getTicketNo(),
            escalationReason, state.riskLevel());
} catch (Exception e) {
    log.warn("TicketEscalation 长期事件写入失败 ticketId={}", ticket.getId(), e);
}
// trace summary 追加 "，已记录 HIGH_RISK_COMPLAINT 事件"
```

**为什么放在建单分支末尾**：needTicket=false 时前面已 return（SKIPPED），走到这里说明是真正建单。天然满足"真的建单成功才写"。

**双重 try/catch**：service 内部已 catch，这里再 catch 是双重保险（极端情况兜底），对应计划书 §8.7 可靠性设计。

### 写入点 3：executeToolExecution（扫 toolResults）

```java
// 在 toolResults snapshot 后、写 state 前：
int memoryEventCount = recordToolResultEvents(toolResults, state);

// trace summary 追加 "，记忆事件 K 条"
update.put(TRACE, appendTrace(..., "工具结果 N 条，待确认动作 M 个"
        + (memoryEventCount > 0 ? "，记忆事件 " + memoryEventCount + " 条" : "")));
```

**recordToolResultEvents 的 switch 映射**：

```java
switch (tr.toolName()) {
    case "getRetailOrderDetail" -> { ... recordOrderQueried(...); }
    case "evaluateReturnEligibility" -> { ... recordReturnEligibilityChecked(...); }
    default -> { /* 其它工具（如 getRetailLogistics）暂不记事件 */ }
}
```

**只记 SUCCESS**：`if (!"SUCCESS".equals(tr.status())) continue;`。SKIPPED（白名单为空跳过）和 FAILED 不记事件。

**extractOrderNoFromToolPayload 的坑**（验收时发现并修复）：

```java
// 初版：直接 instanceof Map 判断内层
if (!(inner instanceof Map<?, ?> business)) return null;   // ← DTO record 会失败

// 修复版：用 objectMapper.convertValue 统一转 Map
if (inner instanceof Map<?, ?> m) {
    business = m;
} else {
    business = objectMapper.convertValue(inner, Map.class);   // ← 兼容 DTO record
}
```

**根因**：ToolResult.payload 的结构是 `{payload: <业务对象>, startedAt, finishedAt}`，其中「业务对象」（如 RetailOrderDetailResponse）是个 **DTO record**，运行时不是 Map。直接 instanceof Map 会失败，导致 orderNo 解成 null。用 objectMapper.convertValue 兼容两种情况。

---

## 4. 阶段总流程图（写入时机）

### 4.1 一次完整 chat-graph 请求的事件写入时机

```text
用户："查一下订单 RO-000010 详情，然后看看能不能退"
  │
  ▼
IntentRisk ──► intent=ORDER_QUERY
  │
  ▼
MemoryLoad ──► （阶段 A，读会话槽位）
  │
  ▼
ContextLoad ──► allowedOrderNos = [RO-000010]
  │
  ▼
ToolExecution ──► 调 getRetailOrderDetail(RO-000010) + evaluateReturnEligibility(RO-000010)
  │                │
  │                └─► ★ 写入点 3 触发：
  │                    eventMemoryService.recordOrderQueried(RO-000010)      → 事件 1
  │                    eventMemoryService.recordReturnEligibilityChecked(RO-000010) → 事件 2
  │
  ▼
[如无 pendingActions：RagAnswer → TicketEscalation(SKIPPED) → FinalAnswer → END]
  │
  │   [如有 pendingActions：ApprovalGate(interrupt) → 用户确认 → resume]
  │                                                     │
  │                                                     ▼
  │                                          BusinessActionExecutor.recordSucceeded
  │                                                     │
  │                                                     └─► ★ 写入点 1 触发：
  │                                                         eventMemoryService.recordBusinessActionExecuted
  │                                                         → 事件 3 (BUSINESS_ACTION_EXECUTED)
  ▼
FinalAnswer ──► （阶段 A，写会话槽位）
  │
  ▼
END

DB cs_customer_memory_event:
  事件1 ORDER_QUERIED              confidence=0.95 importance=0.30
  事件2 RETURN_ELIGIBILITY_CHECKED confidence=0.95 importance=0.40
  事件3 BUSINESS_ACTION_EXECUTED   confidence=1.00 importance=0.85   ← 最可信
```

### 4.2 TicketEscalation 的条件触发

```text
TicketEscalation 节点
  │
  ├─ needTicket=false（无风险、无动作失败）
  │   └─► return SKIPPED（不写事件）   ← 多数正常请求走这里
  │
  └─ needTicket=true（高风险投诉 OR 动作 FAILED/REJECTED）
      ├─ createTicketIfNeeded 建单
      ├─ riskAssessmentService.assessRisk（try/catch，失败不阻塞）
      ├─ 组装 ticketInfo
      ├─ ★ eventMemoryService.recordHighRiskComplaint(...)   ← 只有这里才写事件
      └─ return DONE + "已记录 HIGH_RISK_COMPLAINT 事件"
```

---

## 5. 阅读完成自测题（带答案）

### 题 1：阶段 B 为什么是「只写不读」？读要等阶段 C？

**答**：阶段 B 的价值是数据沉淀 + 写入门禁落地，为阶段 C 的向量召回提供素材。读取要用向量检索（用户模糊提问「我之前那个质量问题」），而向量索引要等阶段 C 建 cs_customer_memory_embedding 表 + 异步生成 embedding。阶段 B 没有 embedding，强行用 SQL LIKE 检索效果差（关键词匹配召不回语义相似的事件），所以本阶段不接 MemoryLoad 的读取，长期事件先沉淀。

### 题 2：customer_id 为什么可空？召回时怎么过滤？

**答**：BUSINESS_ACTION_EXECUTED 的数据来源 CsBusinessActionEntity 没有 customerId 字段（CREATE_AFTER_SALES/CREATE_INVOICE 拿不到），只有 ISSUE_COUPON 能从 payload 取。可空是为了「写入路径要快」（不为反查 customer 增加主链路 DB 查询）。召回时 SQL 加 `WHERE customer_id = ?` 自然排除 NULL 行；这些行的 conversation_id 仍可用于关联反查（阶段 C 如需可补 join cs_conversation）。

### 题 3：ORDER_QUERIED 的 importance 为什么设 0.3（低于 0.4 阈值）？

**答**：importance 决定阶段 C 是否生成 embedding（阈值 0.4）。ORDER_QUERIED 是高频低价值事件（用户每次查订单都写一条），全部向量化会让向量库膨胀、噪声向量拉低召回质量。故意设 0.3 让它「只走结构化 SQL 召回，不走向量召回」。对照 BUSINESS_ACTION_EXECUTED importance=0.85（必向量化）。这是「选择性 embedding」（计划书 §8.6.1）。

### 题 4：BusinessActionExecutor 的事件写入和动作状态落库同事务，事件写入失败会回滚动作吗？

**答**：不会。虽然 recordSucceeded 是 REQUIRES_NEW，事件写入和动作状态同事务，但 eventMemoryService.recordBusinessActionExecuted 内部 try/catch 包整个方法体，失败只 log.warn **不抛异常**。异常被吞了，事务正常提交，动作状态不回滚。这是有意的——动作已经执行成功了，记事件失败不该影响业务结果。对应计划书 §8.7。

### 题 5：recordToolResultEvents 为什么只记 SUCCESS 的工具调用？

**答**：SKIPPED（如白名单为空时工具主动跳过）和 FAILED（工具执行异常）不算「可验证的业务事件」。比如订单查询因为没订单号被跳过，这条信息没有业务价值，不该进长期记忆。只有 SUCCESS（工具真返回了业务数据）才是可验证事实，符合写入门禁。

### 题 6：extractOrderNoFromToolPayload 为什么要用 objectMapper.convertValue 而不是直接 instanceof Map？

**答**：ToolResult.payload 的结构是 `{payload: <业务对象>, startedAt, finishedAt}`，其中「业务对象」（如 RetailOrderDetailResponse）是个 DTO record，运行时不是 Map 而是特定类。直接 `instanceof Map` 判断会失败，导致 orderNo 解成 null（验收时真实发现的 bug）。用 objectMapper.convertValue(inner, Map.class) 能把 DTO record 也转成 Map，兼容两种情况。

### 题 7：4 个公开方法的 try/catch 为什么在公开方法层而不是 insertEvent 内部？

**答**：让每个事件的失败互相独立。如果 try/catch 在 insertEvent，调用方循环写多条事件时（比如 ToolExecution 扫到多个工具结果），一条失败会中断循环，后面的事件都没机会写。在公开方法层 catch，每条事件独立 try/catch，A 失败不影响 B。

### 题 8：TicketEscalation 写事件为什么放在「真正建单分支末尾」而不是节点开头？

**答**：因为 needTicket=false 时（无风险、无动作失败）节点前面就 return SKIPPED 了，根本走不到末尾。放在末尾天然满足「真的建单成功才写事件」的语义——只有高风险投诉或动作失败转人工时才记录 HIGH_RISK_COMPLAINT。正常请求不会污染记忆库。

### 题 9：为什么新建 CustomerAgentEventMemoryService 而不是扩展阶段 A 的 CustomerAgentMemoryService？

**答**：两者职责完全不同：CustomerAgentMemoryService 管会话记忆（upsert 槽位、一对话一行），本服务管事件记忆（insert 事件、append-only）。写入点也跨包：CustomerAgentMemoryService 只被 GraphService 用，本服务还要被 approval 包的 BusinessActionExecutor 用。拆成独立 Service 让职责单一、依赖干净（approval 不用依赖 copilot 子包）、便于阶段 C 扩展读取。

### 题 10：content 和 content_json 两个文本字段有什么区别？

**答**：content 是「人可读的自然语言一句话」（如"客户查询了订单 RO-000010"），主要用于阶段 D 前端调试面板展示和阶段 C 向量化（embedding 模型吃 content）。content_json 是「结构化键值对」（如 `{orderNo, actionType, success, errorMessage}`），用于精确字段检索和审计回溯。两者冗余但有不同用途——content 给 LLM/向量用，content_json 给 SQL/人工用。
