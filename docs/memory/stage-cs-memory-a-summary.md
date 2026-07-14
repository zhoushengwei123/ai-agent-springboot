# 阶段 A 总结：客服 Agent 会话记忆（Conversation Memory + Slot Memory）

> 对应计划：`docs/study-notes/customer-agent-long-term-memory-implementation-plan.md` 阶段 A
> 目标：把 `/api/v1/cs/agent/chat-graph` 从「纯文本最近 12 条消息上下文」升级为「带结构化槽位的会话记忆」

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 建表 cs_conversation_memory（一个会话一行，存槽位 slots_json + 滚动摘要 summary）
2. 新建 Entity / Mapper（照搬 CsConversationSummaryEntity 模式）
3. 新建 CustomerAgentMemoryService（封装 load/upsert + JSON 解析 + 槽位合并）
4. 在 CustomerServiceAgentState 加 2 个 key（MEMORY_CONTEXT / ACTIVE_SLOTS）+ 访问器
5. 在 AgentGraph 加 MemoryLoad 节点，插在 IntentRisk → ContextLoad 之间
6. 改造 ContextLoad：resolveAllowedOrderNos 并入 activeSlots.activeOrderNo
7. 改造 ToolExecution prompt：注入 activeSlots + memoryContext + 多轮指代消解指引
8. 在 executeFinalAnswer 末尾嵌入 writeConversationMemory（写槽位 + LLM 摘要）
```

---

## 2. 为什么要做（解决什么真实问题）

**痛点场景**：

```text
用户第一轮："帮我查一下订单 RO-000010"
系统回答："订单 RO-000010 已发货..."

用户第二轮："那这个订单还能退吗？"
旧实现：messageText = "那这个订单还能退吗？"，正则抽不出订单号
        → allowedOrderNos 为空
        → 模型只能靠「最近 12 条消息」的纯文本里推断订单号
        → 不稳定，关键上下文可能被截断或被淹没在闲聊里
```

**不做的代价**：

```text
1. 多轮指代（这个订单/刚才那个售后）完全依赖 LLM 从历史文本推断，不稳定
2. 关键业务对象（订单号、待审动作 ID）没有结构化保存，每轮重新推断
3. 历史消息一长就被截断（DEFAULT_HISTORY_LIMIT=12），上下文丢失
4. 无法向"长期记忆/跨会话召回"演进（会话记忆是长期记忆的地基）
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么 MemoryLoad 插在 IntentRisk 之后、ContextLoad 之前

```text
- 不能在 IntentRisk 之前：意图还没识别，阶段 C 向量召回会用到 intent 做过滤
- 必须在 ContextLoad 之前：ContextLoad 要从 activeSlots 取 activeOrderNo 补进 allowedOrderNos
- 必须在 ToolExecution 之前：prompt 注入需要 memoryContext

所以唯一合理位置：IntentRisk → MemoryLoad → ContextLoad
```

### 3.2 为什么 MemoryWrite 嵌入 FinalAnswer 而不是独立节点

计划书 §8.5 原本写的是独立 `memory_write` 节点（`FinalAnswer → memory_write → END`），但探索代码后发现独立节点有两个风险：

```text
风险 1：MemoryWrite 挂了会让整轮 FAILED
  - FinalAnswer 已经把 AI 消息写库、用户即将拿到答案
  - 此时记忆写挂了不该让用户看到 500
  - 嵌入 FinalAnswer 后，writeConversationMemory 内部 try-catch，失败只 log 不抛

风险 2：trace / response 组装要额外适配
  - 独立节点要改图拓扑 + 边连接
  - 嵌入 FinalAnswer 零拓扑改动，trace 自然多一条描述
```

**取舍结论**：嵌入 FinalAnswer 等效但更稳。代价是 FinalAnswer 方法变长，但用独立的 `writeConversationMemory` 私有方法抽出，可读性可接受。

### 3.3 为什么用独立 state key ACTIVE_SLOTS，而不是只放 MEMORY_CONTEXT

```text
MEMORY_CONTEXT 包含 activeSlots，二者有重叠 —— 这是有意的冗余：
- ContextLoad 只需要 activeSlots（取 activeOrderNo），不需要 summary/currentTopic
- ToolExecution 的 prompt 需要完整 memoryContext

分开两个 key 让消费侧各取所需，避免 ContextLoad 解析整个 memoryContext 再拎 activeSlots。
```

### 3.4 为什么槽位用 JSONB 而不是多列

```text
槽位字段会随业务演进（阶段 B 会加 lastPendingActionId、lastBusinessActionId），
JSONB 加字段不用 ALTER TABLE，且 PostgreSQL JSONB 支持 GIN 索引。
代价是失去强类型校验，但槽位本来就是「可选/动态」的，强类型反而是负担。
```

### 3.5 为什么 request.orderNo 的修复只标 TODO 不做

```text
探索发现 buildInitialInput 没把 request.orderNo 放进 state，是历史遗留缺口。
修复它要：①加 state key ORDER_NO_SEED ②改 buildInitialInput ③改 resolveAllowedOrderNos。
虽然简单，但和「会话记忆」是两件事，混做会让本阶段范围蔓延、总结文档讲不清。
按 AGENTS.md「一次只推进一个阶段」原则，标 TODO 留作后续。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_conversation_memory 表（在 cs_conversation_summary 之后） |
| `customer/copilot/entity/CsConversationMemoryEntity.java` | 新增 | 实体类，映射 cs_conversation_memory |
| `customer/copilot/mapper/CsConversationMemoryMapper.java` | 新增 | Mapper 接口（extends BaseMapper） |
| `customer/copilot/service/CustomerAgentMemoryService.java` | 新增 | 记忆读写服务（load/upsert + 槽位合并 + JSON 解析兜底） |
| `customer/agent/graph/CustomerServiceAgentState.java` | 修改 | 加 MEMORY_CONTEXT/ACTIVE_SLOTS 常量 + 访问器 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 加 MemoryLoad 节点 + 改 ContextLoad/prompt/FinalAnswer |
| `docs/study-notes/stage-cs-memory-a-summary.md` | 新增 | 本文档（三件套之一） |
| `docs/study-notes/stage-cs-memory-a-code-reading-guide.md` | 新增 | 阅读指南（三件套之二） |

无 pom / application.yml / 启动类改动（mapper 包已在 @MapperScan 注册）。

---

## 5. 验收结果

### 5.1 编译验证（已通过）

```powershell
mvn compile -q -o
# BUILD SUCCESS（静默无输出 = 成功）
```

### 5.2 建表验证（已通过）

```powershell
docker exec -i ai-pgvector psql -U aiagent -d ai_agent -c "\d cs_conversation_memory"
```

输出（关键字段确认）：

```text
 id              | bigint        | not null default nextval(...)
 tenant_id        | bigint        | not null  (外键 cs_tenant)
 conversation_id  | bigint        | not null  (外键 cs_conversation ON DELETE CASCADE)
 slots_json       | jsonb         | not null default '{}'::jsonb
 version          | integer       | not null default 0   [预留]
 last_accessed_at | timestamp     |                      [预留]
Indexes:
    "uk_cs_conv_memory_tenant_conv" UNIQUE CONSTRAINT (tenant_id, conversation_id)
    "idx_cs_conv_memory_tenant_customer" (tenant_id, customer_id)
```

### 5.3 端到端 curl 验收（✅ 通过，真实 LLM 链路）

> 环境：llama-server (PID 38644, 127.0.0.1:8080, Qwen3.6-27B-Q3_K_M.gguf) + 本项目应用 (PID 39784, 8081)
> 会话：conversationId=3571（真实有 16 条消息的会话，customer 4996）
> 命令用 PowerShell（规避 Git Bash 在 Windows 上的中文 GBK 编码坑）

**第一轮：建立 activeOrderNo 槽位**

```powershell
$body = @{tenantId=1; customerId=4996; conversationId=3571; messageText='帮我查一下订单 RO-000010'} | ConvertTo-Json -Compress
Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/v1/cs/agent/chat-graph' -Method Post `
  -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes($body))
```

第一轮结果（关键部分）：

```text
status: DONE
intentCode: UNKNOWN (规则识别未命中，符合该会话历史特性)
toolResults: 含 getRetailOrderDetail → 订单 RO-000010 已签收、状态"售后中"
```

第一轮后 DB 核对：

```sql
SELECT slots_json, summary, last_intent FROM cs_conversation_memory WHERE conversation_id = 3571;
```

```text
slots_json  = {"activeOrderNo": "RO-000010"}          ← 槽位写入正确
summary     = 用户查询订单 RO-000010，系统告知该订单已签收且状态为售后中，并建议明确具体售后需求。
last_intent = UNKNOWN
```

**第二轮：多轮指代消解（关键验收场景，messageText 不带订单号）**

```powershell
$body = @{tenantId=1; customerId=4996; conversationId=3571; messageText='那这个订单还能退吗？'} | ConvertTo-Json -Compress
Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/v1/cs/agent/chat-graph' ...
```

第二轮 trace（完整节点轨迹）：

```text
[intent_risk]        DONE | 意图=REFUND，风险=NONE，升级=false
[memory_load]        DONE | 加载会话记忆：activeOrderNo=RO-000010，槽位数=1     ★ 槽位继承成功
[context_load]       DONE | 加载订单号白名单：[RO-000010]                        ★ 订单号没丢
[plan]               DONE | 本轮可能涉及政策问题，ToolExecution 后将走 RAG 政策回答
[tool_execution]     DONE | 工具结果 2 条，待确认动作 0 个
[rag_answer]         DONE | 提取 RAG 答案：hitStatus=HIT
[ticket_escalation]  SKIPPED | 无需工单升级
[final_answer]       DONE | 生成最终回答，长度=284；写会话记忆：activeOrderNo=RO-000010，summary长度=39
```

第二轮 toolResults：

```text
- 订单满足售后申请条件          ← evaluateReturnEligibility 成功调用（用槽位继承的 RO-000010）
- RAG hitStatus=HIT，citations=3
```

第二轮 LLM 回答（节选）：

```text
### 结论
订单 RO-000010 符合退货/退款申请条件。
### 关键原因
1. 系统判定：该订单当前状态允许创建售后单，最大可退金额为 90.00 元。
2. 政策依据：虽然订单已签收超过 7 天，不支持"七天无理由退货"...
```

**验收结论**：

| 验收点 | 期望 | 真实结果 |
|---|---|---|
| 第二轮 messageText 不带订单号 | 正则抽不出 RO-号 | ✓ `"那这个订单还能退吗？"` |
| trace 含 memory_load 节点 | 描述带 activeOrderNo | ✓ `加载会话记忆：activeOrderNo=RO-000010` |
| allowedOrderNos 含 RO-000010 | 来自槽位继承 | ✓ `加载订单号白名单：[RO-000010]` |
| ToolExecution 调用退款工具 | evaluateReturnEligibility | ✓ `订单满足售后申请条件` |
| FinalAnswer 写会话记忆 | trace 描述带"写会话记忆" | ✓ `写会话记忆：activeOrderNo=RO-000010` |
| DB slots_json 正确 | activeOrderNo | ✓ `{"activeOrderNo": "RO-000010"}` |

**对比旧实现**：旧实现第二轮 messageText 抽不出订单号 → allowedOrderNos 为空 → 模型无法调用 evaluateReturnEligibility，只能靠 12 条历史消息推断（不稳定）。新实现**确定性地从槽位继承**，100% 稳定。

---

## 6. ★ 面试常问八股文题目

### 题目：Agent 多轮对话里「这个订单」的指代消解怎么做？纯文本历史 vs 结构化槽位的区别？

**标准答案（分点）**：

```text
1. 问题本质：用户第二轮说「这个订单」，模型必须知道「这个」指代上一轮的哪个订单号。
   这是多轮对话的核心难题——指代消解（Coreference Resolution）。

2. 纯文本历史方案（旧）：
   把最近 N 条消息（用户/AI 交替）全部塞进 prompt，让 LLM 自己从历史里推断。
   - 优点：实现简单，通用性强
   - 缺点：
     a) 不稳定：LLM 可能推断错，尤其在历史很长、订单号被淹没时
     b) 受窗口限制：历史超过 N 条会被截断，关键上下文丢失
     c) 成本高：每次都要传一大段历史，token 消耗大
     d) 不可解释：模型为什么选了 RO-001 而不是 RO-002，无法审计

3. 结构化槽位方案（本阶段）：
   把「当前正在处理的订单号」作为结构化槽位 activeOrderNo 存数据库，
   每轮对话开始时加载到 state，注入 prompt。
   - 优点：
     a) 稳定：槽位是确定性的数据库读，不靠模型推断
     b) 可解释：activeOrderNo 来自哪一轮、什么时候更新的，DB 里可查
     c) 省 token：不用塞全部历史，只传当前槽位
     d) 跨节点共享：ContextLoad、ToolExecution、FinalAnswer 都能直接读
   - 缺点：
     a) 要预先定义槽位字段（订单号、售后单号等），不如纯文本通用
     b) 槽位更新时机要设计好（什么时候覆盖、什么时候保留）

4. 生产实践：两者结合
   - 结构化槽位处理「当前业务对象」（订单号、售后单号、待审动作 ID）—— 高频、确定性
   - 纯文本历史保留「对话语气、上下文连贯性」—— 兜底、补充
   - 槽位失效时（用户改口「我说的是另一个订单」），靠纯文本历史 + LLM 推断兜底
```

**本项目如何体现**：

```text
- cs_conversation_memory.slots_json 存 activeOrderNo 等槽位，一个会话一行
- MemoryLoad 节点（IntentRisk 之后、ContextLoad 之前）从 DB 加载槽位到 state
- ContextLoad 改造：allowedOrderNos = messageText 抽取 + activeSlots.activeOrderNo
- ToolExecution prompt 注入 activeSlots + memoryContext + 多轮指代消解指引
- FinalAnswer 末尾 writeConversationMemory：把本轮 allowedOrderNos[0] 写回 activeOrderNo
- 同时保留 loadRecentMessages（最近 12 条）作为纯文本兜底
```

**加分点 / 深挖追问**：

```text
追问 1：槽位什么时候该覆盖、什么时候该保留？
答：同会话内「同一个业务对象」覆盖（用户一直在问 RO-001，activeOrderNo 一直是 RO-001）；
    用户明确改口（「换一个订单 RO-002」）时，新一轮的 messageText 抽取会覆盖槽位；
    跨会话不共享槽位（每个 conversation_id 一行，隔离）。
    本阶段用「合并语义」：delta 覆盖 existing 同名 key，其它 key 保留。

追问 2：槽位和 LangGraph4j 的 state 有什么区别？
答：LangGraph4j state 是「单次图执行」的内存状态，图跑完就没了（除非 checkpoint）。
    槽位是「跨多次图执行」的持久化状态，存数据库，下一次对话还能读回。
    state 是短期记忆的载体，槽位是会话级记忆的载体，二者通过 MemoryLoad/MemoryWrite 桥接。

追问 3：为什么不用 RAG 向量检索做指代消解？
答：向量检索是「跨会话语义召回」，适合「我之前那个质量问题怎么处理了」这种模糊历史回忆。
    而「这个订单」是「当前会话内的精确指代」，用结构化槽位更准、更快、更省 token。
    本项目的层次：槽位（当前会话精确）→ 纯文本历史（当前会话兜底）→ 向量检索（跨会话语义）。
    向量检索是阶段 C 才做的，本阶段先把槽位做扎实。
```

---

## 7. 不在本阶段范围（明确划界）

```text
❌ 向量检索 / cs_customer_memory_event / cs_customer_memory_embedding（阶段 B/C）
❌ BusinessActionExecutor 写长期事件（阶段 B）
❌ PROFILE 聚合 / 会话级固化（计划书 §9.5，阶段 B）
❌ cs_memory_recall_log / Eval 集（计划书 §4.4/§7.5，阶段 C 配套）
❌ 主动遗忘定时任务 / 乐观锁逻辑（schema 已预留 version 字段，逻辑阶段 D）
❌ request.orderNo 修复（仅标 TODO，避免范围蔓延）
```
