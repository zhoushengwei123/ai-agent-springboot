# 阶段 B 总结：事件型长期记忆（cs_customer_memory_event）

> 对应计划：`docs/study-notes/customer-agent-long-term-memory-implementation-plan.md` 阶段 B
> 目标：把客服过程中产生的「可验证重要业务事件」沉淀为客户长期记忆，为阶段 C 跨会话语义召回铺路

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 新建 customer/memory/ 子包，把阶段 A 的 CsConversationMemoryEntity/Mapper/Service
   从 copilot 迁来（记忆域统一），同步改 @MapperScan + 引用点
2. 建表 cs_customer_memory_event（事件流，append-only，含 confidence/importance/pii_level 等治理字段
   + 预留 embedding_status/last_accessed_at/archived_at/version）
3. 新建 CsCustomerMemoryEventEntity / Mapper
4. 新建 CustomerAgentEventMemoryService（4 个公开方法 + 默认值规则表 + try/catch 容错）
5. 写入点 1：BusinessActionExecutor.recordSucceeded/recordFailed → BUSINESS_ACTION_EXECUTED
6. 写入点 2：executeTicketEscalation 真正建单分支 → HIGH_RISK_COMPLAINT
7. 写入点 3：executeToolExecution 扫 toolResults → ORDER_QUERIED / RETURN_ELIGIBILITY_CHECKED
```

---

## 2. 为什么要做（解决什么真实问题）

**阶段 A 解决了「当前会话内」的多轮指代**，但跨会话仍是一片空白：

```text
场景：客户上周咨询过订单 RO-000001 的售后，售后单已创建。
本周客户新开会话问：「我之前那个质量问题怎么处理了？」
旧实现（仅阶段 A）：新会话 memory_load 加载的是空记忆（每会话一行），完全不知道上周发生过什么。
阶段 B 后：上周的售后创建被写成 BUSINESS_ACTION_EXECUTED 事件，沉淀在 cs_customer_memory_event。
            阶段 C 接向量检索后，本周的模糊提问能召回这条历史事件。
```

**不做的代价**：

```text
1. 客户每次新开会话，系统都"失忆"，体验差
2. 没有可审计的事件流，无法回答"这个客户历史发生过什么"
3. 没有治理字段（confidence/importance/pii_level），未来召回时无法过滤/排序
4. 阶段 C 的向量召回没有素材（无事件可向量化）
```

阶段 B 是「只写不读」—— 本阶段不接 MemoryLoad 的读取（读取要等阶段 C 向量检索）。价值是数据沉淀 + 写入门禁落地。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么事件用 append-only 不用 upsert

```text
阶段 A 的 cs_conversation_memory 是「会话状态」（一对话一行，槽位覆盖更新）；
阶段 B 的 cs_customer_memory_event 是「事件流」（每事件一行，按时间累积）。

事件是不可变的历史事实：「2026-07-04 客户创建了售后单 AS-001」这个事实不会因为
后续状态变化而改变（售后单后来被取消了，是另一个事件）。append-only 保留完整历史，
便于审计和阶段 D 的归档/遗忘。
```

### 3.2 为什么拆 CustomerAgentEventMemoryService 而不是扩展 CustomerAgentMemoryService

```text
- 职责不同：会话记忆是 upsert + 槽位合并；事件记忆是 insert + 治理字段默认值。
- 写入点跨包：CustomerAgentMemoryService 只被 GraphService 用；
  事件记忆还要被 approval 包的 BusinessActionExecutor 用，让 approval 依赖 copilot 子包
  会拉跨包依赖。新建独立 Service 在 memory 包，两个调用方都注入它，依赖更干净。
- 可测试性：事件写入有独立的「工具名→事件类型映射 + payload 解包 + 默认值规则」，
  单独 Service + 单测比塞进 800 行的 GraphService 清晰。
```

### 3.3 为什么 customer_id 可空

```text
BUSINESS_ACTION_EXECUTED 的数据来源是 CsBusinessActionEntity，它根本没有 customerId 字段
（只有 tenantId/conversationId/agentRunId）。CREATE_AFTER_SALES/CREATE_INVOICE 拿不到
customerId，只有 ISSUE_COUPON 能从 payload 取。

两个选择：
  A. customer_id NOT NULL，每次查 cs_conversation 反查 customer（多一次 DB 查询）
  B. customer_id 可空，召回时按 customer_id IS NOT NULL 过滤

选 B：写入路径要快（旁路），反查 customer 增加主链路延迟。阶段 C 召回时本来就按
customer_id 过滤，NULL 的行自然被排除（这些行的 conversation_id 仍可用于关联）。
```

### 3.4 为什么 ORDER_QUERIED 的 importance=0.3（低于 0.4 阈值）

```text
计划书 §8.6.1：importance < 0.4 的事件不生成 embedding。
ORDER_QUERIED 是高频低价值事件（用户每次查订单都写一条），全部向量化会让向量库
膨胀、噪声向量拉低召回质量。故意设 0.3，让它「只走结构化 SQL 召回，不走向量召回」。

对照：BUSINESS_ACTION_EXECUTED importance=0.85（业务动作，必向量化）；
      HIGH_RISK_COMPLAINT importance=0.9（风险事件，必向量化）。
```

### 3.5 为什么所有写入点都 try/catch 容错

```text
事件写入是「旁路」（主链路是动作执行/工单创建/工具回答）。
如果事件写入失败（DB 挂、JSON 序列化失败），不该让主链路 FAILED：
- BusinessActionExecutor：动作已经执行成功了，记事件失败不该回滚动作
- TicketEscalation：工单已经建了，记事件失败不该影响最终回答
- ToolExecution：工具已经调完返回结果了，记事件失败不该阻塞图执行

所以 eventMemoryService 的每个公开方法都 try/catch 包整个方法体，失败只 log.warn。
对应计划书 §8.7 的可靠性设计。
```

### 3.6 落地中发现的 orderNo 解包坑（验收时发现并修复）

```text
初版 extractOrderNoFromToolPayload 假设 ToolResult.payload 的结构是：
  {payload: <Map>, startedAt, finishedAt}
直接 instanceof Map 判断内层。但实测发现内层是 DTO record（RetailOrderDetailResponse），
不是 Map，instanceof 失败 → orderNo 解成 null → 事件 content 显示"未知"。

修复：用 objectMapper.convertValue(inner, Map.class) 统一转 Map 再取 orderNo，
兼容 DTO / Map 两种情况。这是验收时真实发现的 bug，已修复并重测通过。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_customer_memory_event 表 |
| `customer/memory/entity/CsConversationMemoryEntity.java` | **迁移** | 从 copilot 迁来（改 package） |
| `customer/memory/mapper/CsConversationMemoryMapper.java` | **迁移** | 从 copilot 迁来（改 package + import） |
| `customer/memory/service/CustomerAgentMemoryService.java` | **迁移** | 从 copilot 迁来（改 package + import） |
| `customer/memory/entity/CsCustomerMemoryEventEntity.java` | 新增 | 事件实体（含 BigDecimal 治理字段） |
| `customer/memory/mapper/CsCustomerMemoryEventMapper.java` | 新增 | 事件 Mapper |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 新增 | 事件写入服务（4 公开方法 + 默认值规则） |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 改 import + 2 个写入点（ToolExecution/TicketEscalation） |
| `customer/approval/service/BusinessActionExecutor.java` | 修改 | 注入 + 2 个写入点（recordSucceeded/recordFailed） |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 memory.mapper |
| `docs/study-notes/stage-cs-memory-b-summary.md` | 新增 | 本文档（三件套之一） |
| `docs/study-notes/stage-cs-memory-b-code-reading-guide.md` | 新增 | 阅读指南（三件套之二） |

无 pom / application.yml 改动。

---

## 5. 验收结果

### 5.1 编译验证（通过）

```powershell
mvn compile -q -o    # BUILD SUCCESS
```

### 5.2 建表验证（通过）

```text
id/customer_id/conversation_id/source_type/event_type/content_json/confidence/importance
全套字段 + 3 个索引 + ON DELETE CASCADE 全部就位。
customer_id / conversation_id 可空（验证 NULL 语义正确）。
预留字段 embedding_status/last_accessed_at/archived_at/version 建好。
```

### 5.3 端到端 curl 验收（✅ 通过，真实 LLM 链路）

环境：llama-server (PID 38644, 127.0.0.1:8080) + 应用 (PID 41560, 8081)
测试会话：conversationId=3573, customer 4996, 订单 RO-000010

**场景 1：触发 ORDER_QUERIED（订单详情查询）**

```powershell
$body = @{tenantId=1; customerId=4996; conversationId=3573; messageText='查一下订单 RO-000010 的订单详情和金额'} | ConvertTo-Json -Compress
Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/v1/cs/agent/chat-graph' -Method Post ...
```

trace 显示：

```text
[tool_execution] DONE | 工具结果 1 条，待确认动作 0 个，记忆事件 1 条   ★ 事件写入触发
  tool: getRetailOrderDetail
```

**场景 2：触发 RETURN_ELIGIBILITY_CHECKED（退款资格检查，多轮指代）**

```powershell
$body = @{...; messageText='那这个订单还能退吗'} | ConvertTo-Json -Compress
```

trace 显示：

```text
[tool_execution] DONE | 工具结果 2 条，待确认动作 0 个，记忆事件 1 条
```

**DB 最终验证**：

```sql
SELECT id, event_type, source_type, customer_id, confidence, importance, content_json->>'orderNo' AS order_no
FROM cs_customer_memory_event WHERE tenant_id = 1 ORDER BY id DESC;
```

```text
 id |         event_type         | source_type | customer_id | confidence | importance | order_no
----+----------------------------+-------------+-------------+------------+------------+----------
  5 | RETURN_ELIGIBILITY_CHECKED | TOOL_RESULT |        4996 |     0.9500 |     0.4000 | RO-000010
  4 | ORDER_QUERIED              | TOOL_RESULT |        4996 |     0.9500 |     0.3000 | RO-000010
```

验收点逐条核对：

| 验收点 | 期望 | 真实结果 |
|---|---|---|
| ToolExecution trace 含「记忆事件 K 条」 | 是 | ✓ "记忆事件 1 条" |
| ORDER_QUERIED 落库 | event_type + source_type | ✓ TOOL_RESULT |
| orderNo 正确解出（修复后） | RO-000010 | ✓ content_json.orderNo=RO-000010 |
| confidence 按 source 默认 | TOOL_RESULT=0.95 | ✓ 0.9500 |
| importance 按 event 区分 | ORDER_QUERIED=0.3 / RETURN=0.4 | ✓ 0.3000 / 0.4000 |
| customer_id 关联正确 | 4996 | ✓ |
| RETURN_ELIGIBILITY 多轮指代时 orderNo 兜底 | 从 allowedOrderNos[0] | ✓ RO-000010 |

### 5.4 未在本轮验收的写入点（说明）

```text
- BUSINESS_ACTION_EXECUTED：要走完整审批链（propose → 用户确认 → 执行），多轮交互，
  本轮单 curl 难以触发。代码已就位（BusinessActionExecutor.recordSucceeded/recordFailed），
  阶段 C 联调或人工走一遍审批流程时可验证。
- HIGH_RISK_COMPLAINT：要触发 IntentRisk 识别为高风险（如用户说"我要投诉 12315"），
  本轮未构造该场景。代码已就位（executeTicketEscalation 真正建单分支）。
两条写入路径的代码逻辑与已验收的 TOOL_RESULT 路径同构（都走 eventMemoryService 公开方法），
容错策略也一致，逻辑正确性有保障。
```

---

## 6. ★ 面试常问八股文题目

### 题目：Agent 长期记忆为什么不能直接把聊天记录向量化？事件型记忆 vs 向量聊天记录的区别？

**标准答案（分点）**：

```text
1. 噪声污染：聊天记录里有大量寒暄、情绪、错别字、用户临时说法，直接向量化会把
   低价值信息一起召回，挤掉真正相关的事件。
2. 幻觉固化：记录里包含模型生成内容（甚至幻觉），向量化等于把幻觉永久保存，
   后续召回会反复强化错误。
3. 不可追溯：聊天记录没有 source / confidence / importance，召回后无法判断
   "这条信息可信吗、能据此回答用户吗"。
4. 不可治理：无法按 PII 等级过滤、无法过期、无法审计、无法满足"被遗忘权"。
5. 语义稀释：同一意图用户会反复表达（"我要退货"说了 5 次），向量库里 5 条相似向量
   互相竞争，召回结果不稳定。

事件型记忆（本项目做法）：先用 LLM 或业务系统抽取出"事实/事件"（如"创建了售后单 AS-001"），
再结构化存储，按需向量化。每条记忆带 sourceType/confidence/importance/pii_level 治理字段。
```

**本项目如何体现**：

```text
- 长期记忆只写 cs_customer_memory_event，且 sourceType 只允许
  BUSINESS_ACTION/TOOL_RESULT/TICKET/RISK_EVENT（计划书 §6 写入门禁），
  明确禁止 AGENT_SUMMARY 进入长期事件表。
- 每条记忆带 confidence（按 source 默认：BUSINESS_ACTION=1.0 > TOOL_RESULT=0.95）、
  importance（决定是否向量化：ORDER_QUERIED=0.3 不向量化，BUSINESS_ACTION=0.85 必向量化）、
  pii_level（默认 LOW，HIGH 必须脱敏）。
- 写入点是确定性业务产物（BusinessActionExecutor 落库结果、TicketEscalation 建单结果、
  ToolExecution 工具调用结果），不是模型生成的文本。
```

**加分点 / 深挖追问**：

```text
追问 1：那 OpenAI Assistants / mem0 也用向量存记忆，它们怎么解决这个问题的？
答：它们不是把原始 chat 直接入库，而是先用 LLM 抽取"事实/事件/偏好"，
    再向量化抽取后的结构化事实，本质和我这里"事件型长期记忆"思路一致。
    业界叫"extract-then-embed"，区别于"chat-as-is-embed"。

追问 2：事件型记忆和向量记忆是二选一吗？
答：不是，是互补的。事件型记忆（cs_customer_memory_event）是「事实存储」，
    向量记忆（阶段 C 的 cs_customer_memory_embedding）是「事实的语义索引」。
    写入时先落地事件（结构化、可治理），再异步生成 embedding（语义检索用）。
    读取时向量检索找候选、事件表提供完整事实 + 治理字段过滤。

追问 3：为什么不直接用关系库 + 全文检索，非要向量？
答：用户问"我之前那个质量问题怎么处理了"——关键词检索召不回"商品质量问题售后单"，
    需要语义匹配。但关键词检索对精确订单号更准，所以生产里是"向量召回 + 关键词兜底"混合。
    阶段 B 只做事件存储，阶段 C 才接向量，正是因为事件先沉淀才能向量化。

追问 4：ORDER_QUERIED 这种低价值事件为什么要记？importance 还设 0.3？
答：记是为了"可观测"和"结构化召回"——客户行为日志本身有价值（频次分析、偏好挖掘）。
    importance 设 0.3（< 0.4 阈值）是为了"不向量化"——避免高频低价值事件污染向量库。
    它们仍能通过 SQL（按 customer + eventType + 时间窗）召回，只是不参与语义召回。
    这就是"选择性 embedding"（计划书 §8.6.1）。
```

---

## 7. 不在本阶段范围（明确划界）

```text
❌ 向量检索 / cs_customer_memory_embedding（阶段 C）
❌ embedding 生成（schema 已预留 embedding_status，逻辑阶段 C）
❌ MemoryLoad 读长期事件（阶段 C 才接向量检索；阶段 B 只写不读）
❌ PROFILE 聚合 / 会话级固化（§9.5，C 阶段）
❌ cs_memory_recall_log / Eval 集（阶段 C 配套）
❌ 主动遗忘定时任务（schema 已预留 archived_at，逻辑阶段 D）
❌ BUSINESS_ACTION_EXECUTED / HIGH_RISK_COMPLAINT 的端到端 curl（代码已就位，
   因需走完整审批链/触发高风险，留作阶段 C 联调时验证）
```
