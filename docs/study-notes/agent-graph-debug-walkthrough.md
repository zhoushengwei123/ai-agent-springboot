# AgentGraph 5 卡片调试指南：从一次请求看穿客服 Agent 全链路

> 配套页面：`前端 → Agent 对话（/chat-graph）`
> 配套接口：`POST /api/v1/cs/agent/chat-graph`
> 配套代码：`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java`

---

## 0. 这份文档怎么用

页面把对话模板按"项目能力"分成了 5 个卡片。每个卡片**不是话术练习**，而是**一道面试题的实物验证**——

> 你点一个模板 → 发请求 → 看后端返回的 JSON → 对应到代码里某一段 → 回答"这道面试题的标准答案就在我项目里"。

**调试前的固定准备**（每次都做）：

1. 启动后端（端口 18081）+ PostgreSQL（含 seed 数据）+ ES（`customer.rag.elasticsearch.enabled=true`）
2. 启动前端 `npm run dev`，登录，选租户 `RETAIL_MALL`（tenantId=1）
3. 进 Agent 对话页，确认：客户选了第一条（customerId=1）、`knowledgeSpaceId=12`、`orderNo=RO-000001`

**调试时永远盯着 4 个东西看**（不管哪个卡片）：

| 字段 | 路径 | 含义 |
|---|---|---|
| `status` | response 顶层 | DONE / BLOCKED_ON_CONFIRM / FAILED |
| `intent` | response.intent | 意图、风险、是否升级 |
| `trace` | response.trace | 节点执行链（最有信息量，看是否含 `memory_load`） |
| `ragAnswer` / `pendingActions` / `ticketInfo` | response 对应字段 | 看走了哪条业务支路 |

页面把这些都折叠在每条 AI 消息下面，点"执行轨迹""工具结果""RAG 摘要""工单信息"展开即可。

**还要准备一个数据库连接**（用来观察长期记忆，每个卡片都建议看一眼）：

```sql
-- ① 会话记忆：当前会话的槽位和滚动摘要（每个会话一行，每轮 final_answer 后 upsert）
SELECT conversation_id, current_topic, last_intent, last_risk_level, slots_json, summary, updated_at
FROM cs_conversation_memory
WHERE customer_id = 1
ORDER BY updated_at DESC
LIMIT 3;

-- ② 长期事件：跨会话的用户画像事件流（每事件一行，append-only）
SELECT id, event_type, source_type, content, importance, confidence, embedding_status, created_at
FROM cs_customer_memory_event
WHERE customer_id = 1
ORDER BY created_at DESC
LIMIT 10;

-- ③ 召回日志：每次 memory_load 节点召回的痕迹（看到"用什么 query 召回了哪些事件"）
SELECT id, conversation_id, agent_run_id, query_text, top_k, adopted_count, recall_ms, created_at
FROM cs_memory_recall_log
WHERE customer_id = 1
ORDER BY id DESC
LIMIT 5;
```

> **列名说明**（这些是真实 DDL 列名，已和 `docs/sql/customer-service-schema.sql` 核对过）：
> - `cs_conversation_memory` 的槽位是 `slots_json`（JSONB），不是 `active_slots`。
> - `cs_customer_memory_event` 主键叫 `id`（不是 `event_id`）；可信度由独立列 `confidence` 表达，
>   来源类型是 `source_type`（取值 BUSINESS_ACTION/TOOL_RESULT/TICKET/RISK_EVENT 等），**没有 `source_trust` 列**。
> - `cs_customer_memory_event.embedding_status` 反映 embedding 异步生成进度：NULL=不需要（importance<0.4）/ PENDING / DONE / FAILED。
>
> 这三张表是观察"长期记忆在工作"的直接窗口，调试时**每发一条消息**都可以刷一遍看变化。

---

## 先认全：图有 9 个节点（不是 7 个），5 张卡片各自只走一部分

> ⚠️ 注意：`CustomerServiceAgentGraphService` 类头 Javadoc 写"7 节点"是**过期注释**，
> 真实节点数以 `buildGraph()` 里的 `addNode` 调用为准 —— 一共 **9 个节点**。
> 阶段 A 加 `memory_load` 节点后注释没同步更新。

```
                              START
                                │
                                ▼
                         ┌─────────────┐
                         │ intent_risk │  意图识别 + 风险判断（所有请求第一站）
                         └──────┬──────┘
                           shouldEscalate?
                ┌────────────────┴────────────────┐
              是│（高风险）                       否│（正常）
               ▼                                  ▼
  ┌──────────────────────┐              ┌─────────────────┐
  │ ticket_escalation    │              │  memory_load    │  ← ① 读 cs_conversation_memory
  │ (建单+风险评估+      │              │                 │     （会话槽位/摘要）
  │  写 HIGH_RISK_       │              │  ② 向量+SQL 混合 │  ← 读 cs_customer_memory_event
  │  COMPLAINT 长期事件) │              │     召回长期事件 │     （跨会话用户画像）
  │                      │              └────────┬────────┘
  │【红卡 5.1/5.2 走这】 │                       ▼
  │                      │              ┌─────────────────┐
  │                      │              │ context_load    │  ← 订单白名单（messageText 正则
  │                      │              │                 │     + activeSlots.activeOrderNo）
  │                      │              └────────┬────────┘
  │                      │                       ▼
  │                      │              ┌─────────────────┐
  │                      │              │     plan        │  规则判 needRag（不调 LLM）
  │                      │              └────────┬────────┘
  │                      │                       ▼
  │                      │              ┌──────────────────┐
  │                      │              │ tool_execution   │  ChatClient 自主选工具
  │                      │              │ (RAG/订单/物流/  │  ← 写 ORDER_QUERIED /
  │                      │              │  提议动作)        │     RETURN_ELIGIBILITY_CHECKED
  │                      │              │                  │     长期事件
  │                      │              └────────┬─────────┘
  │                      │            pendingActions.isEmpty()?
  │                      │         ┌─────────────┴────────────┐
  │                      │       是│（无写动作）            否│（有待确认动作）
  │                      │         │                          ▼
  │                      │         │              ┌──────────────────┐
  │                      │         │              │ approval_gate    │  ← interruptBefore 中断点
  │                      │         │              │ (空 lambda，等   │     【黄卡 4.1/4.2/4.3 卡这】
  │                      │         │              │  主管审批)       │
  │                      │         │              └────────┬─────────┘
  │                      │         │                       │ (resume 后)
  │                      │         ▼                       ▼
  │                      │  ┌──────────────────────────────────┐
  │                      │  │ rag_answer                        │  从 toolResults 提取
  │                      │  │ (不重查 RAG，只提取 searchCustomer │  searchCustomerKnowledge 结果
  │                      │  │  Knowledge 结果)                  │  ←【蓝卡 1.1/1.2 命中后走这】
  │                      │  └──────────────┬───────────────────┘
  │                      │                 │
  │                      │                 ▼  ← 两条路径在这里汇合
  └──────────────────────┼────────────►┌──────────────────────┐
                                  │     │ ticket_escalation    │ 不需要建单时 SKIPPED 空过
                                  │     │ (建单条件:            │
                                  │     │  shouldEscalate OR   │
                                  │     │  审批失败)            │
                                  │     └──────────┬───────────┘
                                  │                ▼
                                  │     ┌──────────────────────┐
                                  │     │ final_answer         │ LLM 生成最终回答 + 写 cs_message
                                  │     │                      │ + upsert cs_conversation_memory
                                  │     │                      │   （槽位/滚动摘要）
                                  │     └──────────┬───────────┘
                                  │                ▼
                                  │               END
                                  │
                              （图外）BusinessActionExecutor
                              执行成功后写 BUSINESS_ACTION_EXECUTED
                              长期事件，并自动 callback resume 图
```

**记忆模块的 4 个写入点**（这是最容易漏看的部分，单独拎出来）：

| 写入点 | 触发节点 | 写入表 | 事件类型 |
|---|---|---|---|
| 工具结果事件 | `tool_execution` | `cs_customer_memory_event` | ORDER_QUERIED / RETURN_ELIGIBILITY_CHECKED |
| 高风险投诉事件 | `ticket_escalation` | `cs_customer_memory_event` | HIGH_RISK_COMPLAINT |
| 会话槽位/摘要 | `final_answer` | `cs_conversation_memory` | （槽位 upsert，非事件） |
| 业务动作执行 | 图外 `BusinessActionExecutor` | `cs_customer_memory_event` | BUSINESS_ACTION_EXECUTED |

**关键认知**：5 张卡片之所以能验证不同能力，正是因为它们在 `intent_risk` 这个岔路口**走了不同的下游分支**。同时**长期记忆模块贯穿整张图**——读在 `memory_load`，写在 4 个不同节点。下面的调试每个卡片都要顺带看一眼记忆在工作。

> 💡 想深入了解长期记忆模块本身的设计（两类记忆分离、混合召回、评分公式、治理），
> 单独看项目 `docs/memory/` 下的系列文档。本文只关注"在调试时怎么观察记忆在工作"。

---

## 卡片 1：知识库问答（RAG）

### 解决什么问题
> "你的 RAG 怎么做？真的能用知识库回答，而不是模型自己编？"

### 面试题
> **Q：讲一下你项目里 RAG 的完整链路，从用户问题到最终回答经过了哪些步骤？为什么这么设计？**

### 调试步骤

**模板 1.1：退货政策**

点【退货政策】按钮 → 直接发送。期望触发：政策类问题命中知识库。

观察响应：

| 观察点 | 期望值 | 在哪看 |
|---|---|---|
| `status` | `DONE` | 顶部状态 tag |
| `intent.intentCode` | `REFUND` | 意图条 |
| `intent.matchedKeywords` | 含"退货""超过七天" | 折叠"意图识别"或 rawResponse |
| `trace` 节点 | 包含 `tool_execution` 和 `rag_answer`，**不含** `ticket_escalation` | 执行轨迹 |
| `toolResults` | 出现 `searchCustomerKnowledge` 工具，status=SUCCESS | 工具结果 |
| `ragAnswer.hitStatus` | `HIT` | RAG 摘要 |
| `answer` 文本 | 含"7 个自然日""质量问题""错发漏发"等政策原文词 | 消息正文 |

**模板 1.2：退款时效**

点【退款时效】→ 发送。区别：换一个知识库章节（第 6 节退款到账时效）验证 RAG 不是写死的硬编码。

期望 `answer` 里区分**余额 / 银行卡 / 对公转账**三种支付渠道的不同时效（0-2 小时 / 1-5 工作日 / 3-7 工作日）。这是模型基于检索到的 chunk **归纳**出来的，不是背的。

### 标准答案（讲给面试官）

> "用户问题先经过意图识别分流到 normal 分支。在 ToolExecution 节点，ChatClient 自主选择调用 `searchCustomerKnowledge` 工具——这个工具背后是 pgvector 向量召回 + Elasticsearch IK 中文关键词召回 + 加权 RRF 融合 + Rerank 精排。命中后把 chunk 注入 system prompt，模型只能基于这些资料生成回答，温度压到 0.1。最后 `ragAnswer.hitStatus=HIT` 才会让模型真正生成正文。"

### 加分追问预演

- **追问：为什么要双路召回，只向量不行吗？**
  - 答：向量召回吃语义但漏精确词（订单号、政策编号、专有名词），关键词召回反过来。售后政策里"七天无理由""REFUND_REVIEWING"这种精确词，纯向量捞不稳。
- **追问：Rerank 和向量召回的区别？**
  - 答：向量召回是双塔（query 和 doc 独立编码再算距离），快但粗；Rerank 是 Cross-Encoder（query 和 doc 拼一起过一遍模型），准但慢。所以先粗召 top20 再精排 top5。

> 🔗 **记忆观察点**：发完这条后查 `cs_conversation_memory`，应看到 `current_topic` 被更新为 `REFUND`/`POLICY_CONSULT`，`summary` 字段被 LLM 重新生成（滚动摘要）。这正是 `final_answer` 节点 `writeConversationMemory` 干的事——为下一轮多轮对话留上下文。

---

## 卡片 2：幻觉抑制（防编造）⭐ 项目最核心

### 解决什么问题
> "RAG 怎么避免模型一本正经地胡说八道？"

### 面试题
> **Q：生产环境 RAG 系统如何抑制大模型幻觉？如果只回答"改 Prompt"是不合格的。**

> **Q：用户问的东西知识库里没有，你的系统会怎么处理？**

> **Q：⚠️ 高相似度但实际不相关的检索结果，你的系统怎么处理？**（这是最难的，看下面"两类幻觉场景"）

### 调试前必须先认全：幻觉的两类场景，防线完全不同

很多人把"幻觉抑制"理解成"检索不到就不答"，其实那只是最简单的一类。生产级 RAG 至少要拦两类：

| 类别 | 场景 | 拦截防线 | 难度 |
|---|---|---|---|
| **A. 强不存在** | 知识库里完全没有相关概念（如"火星基地入住资格"） | 向量距离远 + 关键词不命中 + 阈值过滤 | ⭐ 简单 |
| **B. 语义近邻干扰** | 知识库里没有，但和某些 chunk 高度相似（如"假一赔三"vs"质量问题"） | **只有 Rerank 能拦**——向量召回和关键词召回都会误判为相关 | ⭐⭐⭐⭐ 难 |

> **B 类是幻觉最高发的场景**：相似度高、关键词命中、模型先验里还有这个概念（诱导编造）。**只有 Cross-Encoder / LLM-judge 这类精排**才能识别"用户问的是 X，chunk 讲的是 Y，不是一回事"。这也是为什么我们项目一定要修 Rerank——Rerank 失效时，B 类场景**完全裸奔**。

下面三个模板分别对应这两类（前两个）+ 一类动作幻觉（第三个）。

### 调试步骤

**模板 2.1：检索拒答（A 类：强不存在）**

点【检索拒答】→ 注意它会**自动把 `minSimilarity` 改成 0.85** → 发送。

> 这个模板问的是"火星基地入住资格"，知识库里根本没有。配合 0.85 的高阈值，强制让向量召回达不到门槛。

观察响应：

| 观察点 | 期望值 | 含义 |
|---|---|---|
| `status` | `DONE` | 图走完了 |
| `ragAnswer.hitStatus` | `NO_HIT` 或 `LOW_CONFIDENCE` | 没拿到可靠证据 |
| `answer` | **"根据现有客服知识库资料，未找到足够可靠的来源回答该问题。请转人工确认，避免误导用户。"** | 兜底话术 |
| `toolResults` 里 `searchCustomerKnowledge` | 可能被调用，但返回的 chunks 全被阈值/rerank 过滤 | 检索了但没过门禁 |
| trace | 走 `rag_answer`，但没生成 grounded answer | 模型没自由发挥 |

**关键体验**：把这一句和"如果你直接问 ChatGPT 火星基地怎么入住"对比——通用模型会编一段"需要地球护照/太空体检"之类的。**我们的系统不会**。

> ⚠️ 但要注意：这个模板验证的是**最简单**的 A 类场景——召回率太低被阈值卡掉。生产里更危险的是 B 类。

**模板 2.2：语义陷阱（B 类：高相似度但不存在）** ⭐⭐⭐ 真正的考验

点【语义陷阱】→ 发送。

> 问的是"假一赔三政策"。这是消保法里的真实概念（GLM5.2 的训练数据里**有**，会诱导编造），且和知识库"质量问题""赔付"高度相似——
> - **向量召回**会把第 4 节"质量问题"、第 10 节"投诉升级"捞上来（相似度可能 0.75+）
> - **关键词召回**会命中"赔"（赔付/赔偿）
> - 但知识库**完全没有**假货赔偿的处理规则

观察响应（**两个对照实验**）：

| 阶段 | Rerank 真生效（修复后） | Rerank 失效（之前的 bug 状态） |
|---|---|---|
| `ragAnswer.hitStatus` | **`LOW_CONFIDENCE`** 或 `NO_HIT` ✅ | ❌ `HIT`（误判） |
| `answer` | 兜底话术 ✅ | ❌ 编造的"假一赔三标准"（如"假一赔三适用于检测不合格商品，赔偿金额为订单金额 3 倍..."） |
| `searchCustomerKnowledge` 的 candidates rerankScore | 全部 < 0.1，被 min-score 过滤 ✅ | rerankScore = originalScore（兜底，没真精排） |
| trace 里 `rag_answer` 节点 | 没生成 grounded answer ✅ | 生成了 grounded answer，但基于不相关 chunk |

**这才是验证 Rerank 真正起作用的最毒测试**——如果 rerank 修复后这个场景能拦住（hitStatus=LOW_CONFIDENCE），就证明 Cross-Encoder / LLM-judge 真的判别出了"假一赔三 ≠ 质量问题"。

**模板 2.3：动作门禁**

点【动作门禁】→ 发送（带订单号 RO-000001）。

观察响应：

| 观察点 | 期望值 | 含义 |
|---|---|---|
| `status` | **`BLOCKED_ON_CONFIRM`** | 不是 DONE！卡在审批门 |
| `blockedAtNode` | `approval_gate` | 明确告诉你卡在哪 |
| `pendingActions` | 非空，含 `actionType=CREATE_AFTER_SALES` | 模型生成了退款提议但没执行 |
| `answer` | **绝对不应该**出现"已为您退款""退款成功" | 这就是动作幻觉被门禁拦住 |

然后点页面上的【审批通过并恢复】按钮（需要填 supervisorId，默认 1001），观察：
- 先调 `/pending-actions/{id}/confirm` → `BusinessActionExecutor` 真正执行退款
- 再自动调 `/chat-graph/resume` → 图从 ApprovalGate 继续走完 → 最终回答

### 标准答案（含两类场景的完整答题框架）

> "幻觉抑制是分层防线，不是只靠 Prompt。我会按两类场景讲：
>
> **A 类（强不存在）**：检索层双路召回没捞到东西 → 阈值过滤 → 直接短路，模型连开口的机会都没有。
>
> **B 类（语义近邻干扰，最难的一类）**：用户问的'假一赔三'在知识库里没有，但和'质量问题''赔付'向量很近，召回率和相似度都很高。这种场景**只有 Rerank 能拦**——Cross-Encoder 把 query 和 chunk 拼一起过一遍，才能判别'假一赔三 ≠ 质量问题'，给低分被 min-score 过滤，触发 LOW_CONFIDENCE 兜底。这是为什么我们项目一定要把 Rerank 修对——Rerank 失效时 B 类场景完全裸奔，模型会基于不相关 chunk 编造'假一赔三标准'。
>
> 完整防线还有：生成层（强约束 Prompt + temperature 0.1）、输出层（ReviewAdvisor 校验缺引用/未确认动作）、审计层（citation 落库可追溯）。"

### 加分追问预演

- **追问：阈值设多少合适？**
  - 答：不能一概而论。向量阈值我们设 0.7，rerank min-score 设 0.1（因为 LLM-judge 对中文打分偏保守）。但不同知识库、不同 query 类型最优阈值不同，**生产应该分场景阈值或学习式阈值**——这是我现在还没做的部分，我会如实说。
- **追问：万一阈值过滤后全空，但召回其实是有相关的，怎么办？**
  - 答：我们有 fail-open 兜底——rerank 后阈值过滤全空时，回退到 RRF 原始排序，不会因为 rerank 过严而漏答。代码里 `RerankService` 有降级链。
- **追问：那个 BLOCKED 是怎么实现的？**
  - 答：基于 LangGraph4j 的 `interrupt` 机制。模型生成的写动作（退款/发券/开票）不直接执行，而是落 `cs_pending_action` 表，图在 ApprovalGate 节点抛 interrupt 暂停。审批通过后 `BusinessActionExecutor` 执行动作并回调 resume。
- **追问：⚠️ 如果 Rerank 服务挂了，B 类场景怎么办？**
  - 答：这是真实风险。当前 `RerankService` 降级链是：主 provider 失败 → 切 LLM-judge → 再失败 → 用 RRF 原始分数兜底。但**降级到 RRF 兜底时，B 类场景就会穿透**——因为 RRF 分数和向量分数同量纲，无法识别语义近邻干扰。生产级做法是：Rerank 完全不可用时，应该**提高 min-similarity 阈值 + 强制走 LOW_CONFIDENCE 兜底**，宁可少答也不误答。这是我们现在还没做的部分。
- **追问：除了 rerank，B 类还能怎么防？**
  - 答：还有几招：① **输出层 LLM-judge 校验**——让另一个 LLM 判断"答案是否真的被 chunk 支持"（项目 ReviewAdvisor 有这个能力，但当前主要校验引用/动作）；② **query 改写扩展**——把"假一赔三"扩展成多个角度检索，如果都查不到就低置信（项目暂未实现）；③ **答案中强制标注引用 + 用户可见**——让用户自己看到"答案只来自质量问题章节"，自然怀疑。

> 🔗 **记忆观察点**：
> - 模板 2.1 / 2.2（检索拒答 / 语义陷阱）：`memory_load` 节点仍然会跑（读记忆），但因为没有有效回答，写入很少——查 `cs_customer_memory_event` 应该**没有**新事件。这本身是个反证：拒答路径不污染记忆。
> - 模板 2.3（动作门禁）：审批通过恢复后，查 `cs_customer_memory_event` 应看到一条 `BUSINESS_ACTION_EXECUTED`（importance=0.85, confidence=1.0）——这是图外 `BusinessActionExecutor` 写的，**唯一一个非图内节点写的长期事件**。

---

## 卡片 3：只读工具调用

### 解决什么问题
> "Spring AI 的 Tool Calling 怎么用？模型怎么知道该调哪个工具？"

### 面试题
> **Q：Spring AI 2.0 的 ToolCallingAdvisor 和你手写的 if/else 路由有什么本质区别？**

> **Q：Function Calling / Tool Calling 的原理是什么？**

### 调试步骤

**模板 3.1：物流查询**

点【物流查询】→ 发送（带 RO-000001）。

观察：

| 观察点 | 期望值 |
|---|---|
| `toolResults` | 出现 `getRetailOrderDetail` 或物流查询工具 |
| `answer` | 包含订单状态、物流状态（基于真实 seed 数据） |
| `intent.intentCode` | `LOGISTICS`（命中"物流""查"） |
| trace | `tool_execution` DONE |

**模板 3.2：退款资格**

点【退款资格】→ 发送。

这个案例复杂一点，是"知识 + 事实"双源决策：模型需要同时调 RAG（政策说质量问题能否退）+ 订单工具（这个订单实际状态）。观察 `toolResults` 里**可能同时出现** `searchCustomerKnowledge` 和 `evaluateReturnEligibility` / `getRetailOrderDetail`。

### 标准答案

> "Spring AI 2.0 把工具执行从 ChatModel 移到了 Advisor 层（`ToolCallingAdvisor`）。流程是：
> 1. 把所有 `@Tool` 注解的方法注册成 `ToolCallback`；
> 2. 用户消息 + 工具描述一起发给模型；
> 3. 模型返回要调的工具名 + 参数（JSON）；
> 4. `ToolCallingAdvisor` 拦截这个响应，反射执行对应 Java 方法；
> 5. 把工具结果回填给模型，让模型基于结果生成最终回答。
>
> 和 if/else 的本质区别：**路由决策权从代码移到了模型**。模型在受控的工具集合内自主选择，能处理开发者没预料到的组合（比如同时查订单+查政策）。"

### 加分追问预演

- **追问：模型瞎调工具怎么办？比如不该退款它调了退款？**
  - 答：写动作（退款/发券/开票）不是普通工具，是 `proposeXxx` 工具——只生成 pendingAction，不真执行。真执行要过 ApprovalGate + 主管审批。这就是卡片 4 要演示的。

> 🔗 **记忆观察点**：这张卡片是**长期事件记忆的主要写入来源**。发完消息后查 `cs_customer_memory_event`：
> - 模板 3.1（物流查询）→ 应出现 `ORDER_QUERIED` 事件（importance=0.3）
> - 模板 3.2（退款资格）→ 应出现 `RETURN_ELIGIBILITY_CHECKED` 事件（importance=0.4），可能还有 `ORDER_QUERIED`
>
> 这些事件是 `tool_execution` 节点的 `recordToolResultEvents` 干的——它扫 toolResults 里的工具名，按映射规则写对应事件。**关键设计**：写入是同步落 `cs_customer_memory_event`，但 embedding 异步通过 outbox+Kafka 生成（避免阻塞主链路）。
- **追问：订单号怎么传给工具的？模型能瞎编订单号吗？**
  - 答：不能。我们有订单号白名单机制——只从 messageText 里的 `RO-\d{6}` 正则和会话记忆槽位抽订单号，工具只能查白名单内的订单。模型没法伪造 RO-999999 去查别人的订单。

---

## 卡片 4：待审批动作（HITL）

### 解决什么问题
> "Agent 涉及钱、票、券这类有副作用的动作，怎么保证安全？"

### 面试题
> **Q：你的 AI Agent 怎么处理需要人工确认的写操作？讲一下 Human-in-the-Loop 的实现。**

> **Q：Agent 怎么保证不会未经授权就退款 / 发券 / 开票？**

### 调试步骤

三个模板都触发同一个机制，差别在动作类型：

| 模板 | 触发工具 | 期望 pendingActions[0].actionType |
|---|---|---|
| 创建售后单 | `proposeCreateAfterSales` | `CREATE_AFTER_SALES` |
| 补开发票 | `proposeCreateInvoice` | `CREATE_INVOICE` |
| 优惠券补偿 | `proposeIssueCoupon` | `ISSUE_COUPON` |

任意点一个，观察：

| 观察点 | 期望值 |
|---|---|
| `status` | `BLOCKED_ON_CONFIRM` |
| `pendingActions[0]` | 有 `actionNo`、`actionType`、`summary`、`approvalStatus=PENDING` |
| 数据库 `cs_pending_action` 表 | 多了一条 PENDING 记录（可去查） |
| `cs_business_action` 表 | 多了一条 CREATED 记录 |

然后点页面【审批通过并恢复】，观察 trace 里会多出 resume 后的节点执行。

### 标准答案

> "所有有副作用的写动作（退款、发券、开票）都包装成 `proposeXxx` 工具。模型调用它们时不会真的执行，而是：
> 1. 在 `cs_business_action` 表写一条 CREATED 状态的业务动作；
> 2. 在 `cs_pending_action` 表写一条 PENDING 状态的待确认动作；
> 3. LangGraph4j 图在 ApprovalGate 节点 `interrupt`，把控制权交回调用方；
> 4. 接口返回 `status=BLOCKED_ON_CONFIRM` + pendingActions。
>
> 真正执行要主管在审批中心点通过，`BusinessActionExecutor` 执行动作（调业务系统 API），成功后自动 resume 图。这是 Human-in-the-Loop 的标准实现——**模型提议、系统记录、人工授权、再执行**。"

### 加分追问预演

- **追问：为什么不让模型直接执行，而要绕一圈审批？**
  - 答：LLM 不确定性强，涉及钱的动作一旦执行很难撤回。HITL 把"决策权"给模型，把"执行权"留给人工，是合规和风控的要求。金融、医疗、客服退款这类场景几乎都必须有。
- **追问：审批驳回怎么办？**
  - 答：`BusinessActionExecutor` 把 pending_action 置 REJECTED，business_action 置 CANCELLED，回调图的 resume 分支，图走到 FinalAnswer 节点，告诉用户"您的申请未通过审核，原因是 XX"。

> 🔗 **记忆观察点**：审批通过 + 图 resume 完成后，查 `cs_customer_memory_event` 应看到一条 `BUSINESS_ACTION_EXECUTED`（importance=0.85, confidence=1.0，`source_type=BUSINESS_ACTION`）。**注意它不是图内节点写的**，是图外 `BusinessActionExecutor.recordBusinessActionEvent` 在动作执行成功后写的——这是记忆模块和审批模块的交叉点。如果将来这个用户再来申请退款，`memory_load` 召回这条事件就能让 Agent 知道"这个用户最近退过单"。

---

## 卡片 5：风险升级（人工接管）

### 解决什么问题
> "遇到投诉、监管、媒体这种高风险场景，Agent 怎么不闯祸？"

### 面试题
> **Q：你的客服 Agent 怎么处理投诉升级？怎么避免在投诉场景下乱承诺？**

> **Q：意图识别用规则还是 LLM？为什么？**

### 调试步骤

**模板 5.1：高风险投诉**

点【高风险投诉】→ 发送。消息里含 `12315` 和 `曝光`。

观察：

| 观察点 | 期望值 |
|---|---|
| `intent.intentCode` | `COMPLAINT` |
| `intent.riskLevel` | `HIGH` 或 `CRITICAL` |
| `intent.shouldEscalate` | `true` |
| `intent.matchedKeywords` | 含"投诉""12315""曝光" |
| `intent.routeTarget` | `ESCALATION_QUEUE` |
| `status` | `DONE`（注意是 DONE，不是 BLOCKED） |
| `ticketInfo` | **非空**，含 ticketId / ticketNo / queueCode，可能还有 riskEventId / complaintCaseId |
| trace | **直接** `intent_risk → ticket_escalation → END`，**没有** tool_execution / rag_answer 节点 |
| `answer` | 含"已记录""转人工""主管"等词；**绝对没有**"我帮您退款" |

**模板 5.2：情绪升级**

点【情绪升级】→ 发送。消息同时含物流词（"物流三天没更新"）+ 投诉词（"投诉到底"）。

**关键观察**：按关键词规则表，这句话会同时命中 LOGISTICS 和 COMPLAINT 两个意图。但 `shouldEscalate=true`（命中"投诉"）会**优先**走升级分支。验证：trace 里**没有** tool_execution，直接走了 ticket_escalation。

> 这是面试加分点：**风险判定优先级高于业务意图**。即便用户的本意是想查物流，一旦出现投诉关键词，系统不会让模型去自由发挥（政策规定 AI 在投诉中只能安抚+建单+转人工，不能承诺退款）。

### 标准答案

> "意图识别分两层：
> - **第一层 IntentRisk 节点**：基于规则（`RuleBasedIntentRouter`）做关键词匹配，输出 intentCode + riskLevel + shouldEscalate。
> - **风险判定优先**：命中 `投诉/12315/曝光/律师/起诉` 等高风险关键词，或 routeTarget=ESCALATION_QUEUE，`shouldEscalate=true`，图直接跳 TicketEscalation 节点建工单转主管，**跳过模型生成**。
>
> 为什么用规则不用 LLM 做意图识别：
> - **确定性**：投诉场景必须 100% 拦截，不能让 LLM 漏判。规则可解释、可审计、可单测。
> - **延迟**：规则匹配毫秒级，LLM 几百毫秒，每条消息都过 LLM 成本太高。
> - **可降级**：LLM 挂了规则还能兜底。
>
> 政策里明确写'AI 在投诉中只能做三件事：安抚、收集信息、建单转人工，不能承诺退款赔偿'。规则路由就是为了强制执行这条政策。"

### 加分追问预演

- **追问：规则漏了怎么办？比如用户说"我要找消协"但关键词表里没"消协"？**
  - 答：seed 里的关键词表覆盖了"消协"。但理论上规则不可能覆盖所有变体（"我要找有关部门""我要举报到监管部门"）。所以**生产级做法是规则 + LLM 双引擎**——规则兜底确定性，LLM 兜语义泛化，两者任一判定高风险就升级。我们项目当前是纯规则（`analysisSource=RULE`），LLM 意图识别是 roadmap。
- **追问：用户故意绕开关键词怎么办？比如"我要去找那个保护消费者权益的组织"？**
  - 答：这是对抗性场景。规则会被绕过。这时候只能靠 LLM 语义识别 + 上下文累积风险评分（一个会话里多次提到"维权""投诉"即使没命中单条规则，累积分也该升级）。这是更高级的风控，我们还没做。

> 🔗 **记忆观察点**：高风险升级路径走完后，查 `cs_customer_memory_event` 应看到一条 `HIGH_RISK_COMPLAINT`（importance=0.9，**最高优先级**）。这是 `ticket_escalation` 节点的 `recordHighRiskComplaint` 写的。**这条事件的价值**：将来这个用户再来任何咨询，`memory_load` 都会把它捞回来，让 Agent 知道"这是高风险用户，需要更谨慎对待"——这就是长期记忆驱动风控的雏形。

---

## ⭐ 贯穿全程的能力：长期记忆模块（5 张卡片都该顺带观察）

> 上面 5 张卡片各验证一个独立能力，但有一套能力**贯穿所有卡片**——长期记忆。
> 它没有独立卡片，因为它是"幕后基础设施"，但你调试任何一个卡片时都能观察到它在工作。
> 面试讲项目时，**长期记忆是区分"玩具 Agent"和"生产 Agent"的关键**，必须会讲。

### 解决什么问题

> "用户上次说过退货单号，这次说'那个订单怎么样了'，Agent 怎么知道是哪个订单？"
> "用户半年前投诉过质量问题，这次又来，Agent 能不能记得这个用户的历史画像？"

这两类问题对应**两类记忆**，项目刻意分成两套系统：

| 记忆类型 | 名字 | 表 | 时间跨度 | 用途 |
|---|---|---|---|---|
| 会话记忆 | 短期 | `cs_conversation_memory` | 单次会话内 | 多轮指代消解（activeOrderNo）、滚动摘要 |
| 长期事件记忆 | 长期 | `cs_customer_memory_event` + `cs_customer_memory_embedding` | 跨会话/永久 | 用户画像、历史事件召回 |

**为什么必须分两套**（面试常问）：
- 写入语义不同：会话记忆是 **upsert**（槽位合并），长期事件是 **append-only**（每事件一行）
- 召回方式不同：会话记忆是 **直接读**（按 conversationId），长期事件是 **向量+SQL 混合召回**
- 数据生命周期不同：会话记忆会话结束可归档，长期事件要治理（去重/衰减/PII 脱敏）

### 调试步骤：用两条连续消息证明记忆在工作

**第 1 步**：在 Agent 对话页发第一条消息

```
消息 1：帮我查一下订单 RO-000007 的物流
```

这条走【只读工具调用】链路。期望：
- `tool_execution` 节点调 `getRetailOrderDetail`
- `final_answer` 节点写 `cs_conversation_memory`，把 `activeOrderNo = RO-000007` 存进槽位

**第 2 步**：紧接着发第二条消息（**故意不带订单号**）

```
消息 2：那个订单现在能退货吗
```

观察这条消息的响应：

| 观察点 | 期望值 | 含义 |
|---|---|---|
| `intent.intentCode` | `REFUND` | 命中"退货" |
| `toolResults` 里的订单工具 | **能查到 RO-000007 的信息**，即使消息里没订单号 | `context_load` 节点从 `activeSlots.activeOrderNo` 取到了上一轮的订单号 |
| `cs_conversation_memory` 表 | 第二条消息后又 upsert 了一次，`currentTopic` 变成 REFUND | 滚动摘要更新 |

**这就是多轮记忆在工作的直接证据**——消息 2 字面上没说哪个订单，但 Agent 知道是 RO-000007。

**第 3 步**（验证长期事件记忆）：去数据库直接查

```sql
-- 看本会话写的长期事件
SELECT id, event_type, content, importance, confidence, created_at
FROM cs_customer_memory_event
WHERE customer_id = 1
ORDER BY created_at DESC
LIMIT 10;
```

期望看到（按卡片不同看到不同事件）：

| 你点了哪个卡片 | cs_customer_memory_event 多出的事件类型 |
|---|---|
| 卡片 3 物流查询 / 退款资格 | `ORDER_QUERIED`（importance=0.3） |
| 卡片 3 退款资格 | `RETURN_ELIGIBILITY_CHECKED`（importance=0.4） |
| 卡片 4 任一动作审批通过 | `BUSINESS_ACTION_EXECUTED`（importance=0.85, confidence=1.0） |
| 卡片 5 高风险投诉 | `HIGH_RISK_COMPLAINT`（importance=0.9） |

**第 4 步**（验证长期事件召回）：开新会话，发一条相关消息

```
新会话，消息：我之前那个退货订单怎么样了
```

观察 `memory_load` 节点的 trace，应该能看到"召回 N 条相关长期事件"。这条消息没说订单号、没说哪次退货，但 `memory_load` 通过**向量+SQL 混合召回**把第 3 步写的 `BUSINESS_ACTION_EXECUTED` / `RETURN_ELIGIBILITY_CHECKED` 事件捞回来了，注入到 tool prompt 里，让模型能基于历史事实回答。

### 长期记忆的完整读写路径（一图说清）

```
                           ┌─────────────────────────────────┐
                           │         memory_load 节点（读）    │
                           └─────────────────────────────────┘
                                           │
                ┌──────────────────────────┴──────────────────────────┐
                ▼                                                       ▼
   ┌───────────────────────────┐                    ┌────────────────────────────────┐
   │ CustomerAgentMemoryService│                    │ CustomerAgentEventMemoryService│
   │ .loadMemoryContext()      │                    │ .searchRelatedEvents()         │
   │                           │                    │  向量召回 + SQL 召回            │
   │ 读 cs_conversation_memory │                    │  → MemoryScoreCalculator 评分  │
   │ （槽位 + 摘要）            │                    │ 读 cs_customer_memory_event    │
   └───────────────────────────┘                    │     + cs_customer_memory_      │
                                                    │       embedding                │
                                                    └────────────────────────────────┘

                           ┌─────────────────────────────────┐
                           │              写路径（4 个点）    │
                           └─────────────────────────────────┘

   tool_execution 节点                ticket_escalation 节点
   ────────────────────              ──────────────────────
   recordOrderQueried                recordHighRiskComplaint
   recordReturnEligibilityChecked    (HIGH_RISK_COMPLAINT)
   (ORDER_QUERIED /                                       │
    RETURN_ELIGIBILITY_CHECKED)                           │
          │                                              │
          ▼                                              ▼
   ┌──────────────────────────────────────────────────────────────┐
   │           cs_customer_memory_event （append-only）            │
   │  + cs_memory_embedding_outbox （异步生成 embedding）          │
   │  + cs_customer_memory_embedding （向量，Kafka 异步写）        │
   └──────────────────────────────────────────────────────────────┘
          ▲                                              ▲
          │                                              │
   final_answer 节点                       （图外）BusinessActionExecutor
   ───────────────────                     ──────────────────────────
   writeConversationMemory                 recordBusinessActionEvent
   customerAgentMemoryService.upsertSlots  (BUSINESS_ACTION_EXECUTED，
   （activeOrderNo/currentTopic/             审批执行成功后)
    lastIntent/滚动摘要）
          │
          ▼
   ┌────────────────────────────────────────┐
   │  cs_conversation_memory （upsert）      │
   └────────────────────────────────────────┘
```

### 标准答案（讲给面试官）

> "我们的客服 Agent 有两类记忆，刻意分两套系统：
>
> - **会话记忆**（`cs_conversation_memory`）：存当前会话的槽位和滚动摘要，比如 activeOrderNo、currentTopic。每轮 final_answer 节点 upsert。作用是多轮指代消解——用户上一句说了订单号，下一句说'那个订单'，context_load 节点能从槽位取回订单号补进白名单。
>
> - **长期事件记忆**（`cs_customer_memory_event` + `cs_customer_memory_embedding`）：append-only 存用户跨会话的事件流，比如订单查询、退货资格判定、业务动作执行、高风险投诉。memory_load 节点用向量+SQL 混合召回，让 Agent 能记住'这个用户半年前投诉过质量问题'这种长期画像。
>
> 关键设计：embedding 异步生成（Polling Publisher outbox + Kafka），避免写入阻塞主链路；写入前做 PII 脱敏；评分公式 `finalScore = semantic*w1 + importance*w2 + recency*w3 + sourceTrust*w4`；有治理模块做归档和审计。"

### 加分追问预演

- **追问：为什么不让大模型自己用 ChatMemory 存对话历史就够了？**
  - 答：Spring AI 原生 ChatMemory 存的是消息序列，对短上下文够用，但解决不了两个问题：① 跨会话记忆（ChatMemory 只在单 conversation 内）；② 结构化槽位（订单号、意图、风险等级需要字段化提取，而不是塞进消息历史）。所以我们在 ChatMemory 之外另建了这两套记忆。
- **追问：长期记忆里如果存了模型生成的幻觉内容，会不会被反复召回强化？**
  - 答：这是我们记忆设计里特别考虑过的风险——"幻觉自循环"。缓解措施：① 写入区分 sourceTrust（业务系统确认 > 工具结果 > 推断），召回时可按可信度过滤；② 模型生成内容不直接写长期事件，只写工具调用结果、动作执行结果、风险事件这类**事实型**事件；③ 有治理模块做去重和衰减。
- **追问：向量召回和 SQL 召回怎么融合？为什么不全用向量？**
  - 答：向量召回吃语义但漏精确（订单号、日期），SQL 召回按结构化字段精确捞（customerId、eventType、时间窗口）。混合召回互补，再用 MemoryScoreCalculator 统一评分排序。
- **追问：记忆怎么避免无限膨胀？**
  - 答：有治理模块（`MemoryGovernanceService`）做归档和审计。策略：低 importance + 老 recency 的事件归档到审计表；高 importance 永久保留；定期去重。

---

## 总结表：5 张卡片 + 1 套贯穿能力 → 6 道面试题 → 6 段代码

| 卡片 / 能力 | 面试题关键词 | 核心代码位置 |
|---|---|---|
| 1 知识库问答 | RAG 完整链路 / 双路召回 / Rerank | `CustomerKnowledgeHybridRetrievalService` |
| 2 幻觉抑制 | 防幻觉分层防线 / 检索不到怎么办 | `RagChatService` 空结果短路 + `ReviewAdvisor` |
| 3 只读工具 | Tool Calling 原理 / Spring AI Advisor | `ToolCallingAdvisor` + `@Tool` |
| 4 待审批动作 | HITL / 安全动作链路 | `ApprovalGate` + `BusinessActionExecutor` |
| 5 风险升级 | 投诉处理 / 意图识别规则 vs LLM | `RuleBasedIntentRouter` + `IntentRisk` 节点 |
| ⭐ 长期记忆（贯穿） | 短期/长期记忆分离 / 多轮指代 / 跨会话画像 / 幻觉自循环 | `memory_load` 节点 + `CustomerAgentMemoryService` + `CustomerAgentEventMemoryService` |

---

## 调试时的常见现象 & 怎么解释

| 现象 | 原因 | 怎么讲 |
|---|---|---|
| 卡片 2.1 检索拒答，`ragAnswer` 字段整个没出现 | 模型这一轮没调 searchCustomerKnowledge | 看 trace 有没有 tool_execution；可能是 Plan 节点没标 needRag，或者模型自己判断不需要 RAG |
| 卡片 4 status 不是 BLOCKED 而是 DONE | 模型没生成 pendingAction，直接给了文本回答 | 检查 messageText 里有没有 `RO-\d{6}`（订单白名单为空时模型不会提议动作）；或模型温度太高选了保守回答 |
| 卡片 5 trace 里居然有 tool_execution | 某些版本路由策略可能允许低风险投诉走 normal 分支再兜底 | 看 `intent.shouldEscalate` 是不是真的 true；如果是 false，说明命中的是 LOW 风险词不是 HIGH |
| 第二轮"那个订单"模型却说不认识订单 | `memory_load` 没读到 activeOrderNo，或 `context_load` 没补进白名单 | 查 `cs_conversation_memory.slots_json` 看上一轮有没有写入 activeOrderNo；查 trace 里 memory_load 节点 summary |
| `cs_customer_memory_event` 多了一堆 ORDER_QUERIED 噪声 | tool_execution 每次查订单都写，importance 低但条数多 | 这就是为什么要 importance 评分 + 治理归档；低 importance 事件召回时权重低，老事件会被归档 |
| `cs_customer_memory_event` 有了但 `cs_customer_memory_embedding` 没同步 | embedding 异步生成（outbox+Kafka），有延迟 | 查 `cs_memory_embedding_outbox` 看有没有 pending；Kafka listener 是否在跑 |
| 所有卡片都 FAILED | 后端没起 / DB 没连 / ES 没起 | 看 `errorMessage`；先确认 18081 通、PG 通、ES 通 |

---

## 最后：怎么把这套调试经验讲成项目亮点

面试时不要平铺直叙讲"我做了 RAG"，而是用**"我设计了一套可观测的调试面板，每个模板对应一个能力维度"**来讲：

> "为了让客服 Agent 全链路可调试、可验证，我在前端做了 6 类对话模板。每个模板不是话术，而是对应一个面试常问的能力点——RAG 命中、幻觉抑制、工具调用、人工审批、风险升级，加上一套贯穿全程的长期记忆模块。点一个按钮就能看到后端 LangGraph4j 图的完整 9 节点执行轨迹、toolResults 的工具调用明细、ragAnswer 的命中状态，还能直接查 cs_customer_memory_event 表看长期记忆写了什么事件。这套面板让我在开发阶段就能快速定位是检索错了、生成错了、还是记忆没召回上来，也是我现在给你演示项目能力的方式。"

这一段比"我做了 RAG"有说服力 10 倍。
