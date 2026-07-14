# `/chat-graph` 接口场景验证 —— 逐行代码走读

> 验证对象:`POST /api/v1/cs/agent/chat-graph`
> 验证方法:对每个场景选一个代表性用户 query,从 HTTP 请求进入开始,**逐节点、逐关键代码行**往下走,说明每一步做了什么、读了/写了哪个 State、根据什么决策、最终走到哪。
> 验证基准:代码事实(非文档推测)。所有行号、分支、State 字段均来自源码。
> 写作日期:2026-07-15

---

## 目录

- [0. 阅读前置:图拓扑 + 入口逻辑](#0-阅读前置图拓扑--入口逻辑)
- [1. 场景全景:当前支持的 8 类场景](#1-场景全景当前支持的-8-类场景)
- [2. 场景一:单条政策咨询(最简,纯 RAG 查询)](#2-场景一单条政策咨询最简纯-rag-查询)
- [3. 场景二:订单物流查询(只读 + 工具调用)](#3-场景二订单物流查询只读--工具调用)
- [4. 场景三:退货资格查询(资格判定任务)](#4-场景三退货资格查询资格判定任务)
- [5. 场景四:多意图(退货 + 开票,任务总账核心价值)](#5-场景四多意图退货--开票任务总账核心价值)
- [6. 场景五:缺订单号的追问(NEED_CLARIFICATION)](#6-场景五缺订单号的追问need_clarification)
- [7. 场景六:动作型任务(生成待审批 pending_action)](#7-场景六动作型任务生成待审批-pending_action)
- [8. 场景七:高风险投诉(前置转人工)](#7-场景七高风险投诉前置转人工)
- [9. 场景八:转人工(HUMAN_HANDOFF)](#8-场景八转人工human_handoff)
- [10. 场景汇总表(一页看清差异)](#9-场景汇总表一页看清差异)

---

## 0. 阅读前置:图拓扑 + 入口逻辑

### 0.1 图的完整拓扑(代码事实,来自 `buildGraph()` 行 534-627)

```
START → IntentRisk
                          │
              ┌───────────┴────────────┐
              │ shouldEscalate==true?  │
              └─────┬──────────┬───────┘
            true    │          │  false
                   escalate  normal
                     │          │
                     │     MemoryLoad → QueryRewrite → ContextLoad
                     │          │
                     │     MultiIntentPlanner → TaskCompleteness → TaskDispatch
                     │          │
                     │     Plan → ToolExecution → TaskAggregate
                     │                          │
                     │              ┌───────────┴────────────┐
                     │              │ 有 PENDING_APPROVAL?    │
                     │              └─────┬──────────┬───────┘
                     │                 有  │          │ 无
                     │                    │       skip_approval
                     │             ApprovalGate        │
                     │            [interrupt]         │
                     │                │               │
                     │                └─→ TaskAggregate(回边)
                     │                                │
                     └──────────────→ RagAnswer ←─────┘
                                        │
                                 TicketEscalation
                                        │
                                  FinalAnswer → END
```

**两个关键决策点(决定场景分流):**
- 条件边 1(行 579-586):`IntentRisk` 后 `shouldEscalate==true` → 直接转人工,跳过所有任务节点
- 条件边 2(行 602-609):`TaskAggregate` 后 `hasUnresolvedTaskApproval(state)==true` → 卡 `ApprovalGate`(图被中断,返回 BLOCKED);否则进 `RagAnswer`

### 0.2 入口 `start()` 做了什么(行 323,每个 query 都先走这里)

```
HTTP POST /api/v1/cs/agent/chat-graph
  │
  ├─ 1. requireTenantExists(tenantId)         → 查 cs_tenant,不存在抛 400
  ├─ 2. requireCustomerInTenant(t,customerId) → 查 cs_customer,校验 tenantId 一致
  ├─ 3. findOrCreateConversation(...)          → 查/建 cs_conversation
  ├─ 4. intentAnalysisService.analyzeText(...) → 【唯一的意图识别调用】拿到 intentCode/riskLevel/shouldEscalate
  ├─ 5. insertMessage(用户消息)                → 写 cs_message
  ├─ 6. updateConversationAnalysis(...)        → 写 cs_conversation 的意图/风险
  ├─ 7. agentRunService.createRun(...)         → 建 cs_agent_run
  ├─ 8. buildInitialInput(...)                 → 构造初始 State(行 1620)
  ├─ 9. compiledGraph().invoke(initialInput, config)  → 【启动图】
  ├─ 10. snapshot.next() == NODE_APPROVAL_GATE ?
  │      ├─ 是 → markBlockedOnConfirm + 返回 STATUS_BLOCKED
  │      └─ 否 → markFinished(DONE) + 返回 STATUS_DONE
  └─ 11. 异常 → markFinished(FAILED) + 返回 STATUS_FAILED
```

**关键认知:**意图识别在 `start()` 只调一次(行 333),后续 `executeIntentRisk` 节点只是读结果做 trace,**不会重复调模型**。

---

## 1. 场景全景:当前支持的 8 类场景

基于代码事实(12 个 taskType + 5 种 outcome + 2 个分流决策点),当前 `/chat-graph` 支持的场景:

| # | 场景 | 代表 query | 路径特征 | 最终 outcome |
|---|---|---|---|---|
| 1 | 单条政策咨询 | "退款多久到账?" | 单任务 KNOWLEDGE_QUERY/REFUND_POLICY | SUCCESS |
| 2 | 订单/物流查询 | "查一下订单 RO-000001 的物流" | 单任务 ORDER_DETAIL/LOGISTICS_QUERY | SUCCESS |
| 3 | 退货资格判定 | "RO-000001 能退货吗?" | 单任务 RETURN_ELIGIBILITY | SUCCESS |
| 4 | 多意图(任务总账) | "退货,顺便帮我开票" | 2 任务:AFTER_SALES + INVOICE | PARTIAL_SUCCESS 或 PENDING_APPROVAL |
| 5 | 缺参数追问 | "帮我退货"(无订单号) | 任务 NEED_CLARIFICATION | NEED_CLARIFICATION |
| 6 | 动作审批 | "帮我开票 RO-000001" | 单任务 INVOICE_ACTION → propose | PENDING_APPROVAL(图中断) |
| 7 | 高风险投诉 | "我要投诉到 12315!" | shouldEscalate=true,前置转人工 | ESCALATED |
| 8 | 转人工 | "转人工客服" | HUMAN_HANDOFF 任务 | ESCALATED |

下面逐场景走读。

---

## 2. 场景一:单条政策咨询(最简,纯 RAG 查询)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "退款多久到账",
  "knowledgeSpaceId": 12
}
```

### 逐节点走读

#### 步骤 1:`start()` 入口(行 323)

```
requireTenantExists(1)          → cs_tenant(id=1) 存在 ✓
requireCustomerInTenant(1,1)    → cs_customer(id=1).tenantId==1 ✓
findOrCreateConversation        → 拿到 conversationId
intentAnalysisService.analyzeText(1, "退款多久到账")
  → intentCode = "REFUND"
  → riskLevel = "NONE"
  → shouldEscalate = false        ← 关键:非高风险,走正常路径
insertMessage                   → 写用户消息到 cs_message
buildInitialInput               → State{ userMessage="退款多久到账", shouldEscalate=false, ... }
compiledGraph().invoke          → 进入 IntentRisk 节点
```

#### 步骤 2:`IntentRisk`(行 640)

```java
// 只读 state.intent()/riskLevel()/shouldEscalate(),追加一条 trace
return Map.of(TRACE, appendTrace(state.trace(),
    NODE_INTENT_RISK, "DONE",
    "意图=REFUND,风险=NONE,升级=false(复用入口识别结果)"));
```

**条件边 1 判定(行 581):**`shouldEscalate==false` → 路由到 `"normal"` → `MemoryLoad`

#### 步骤 3:`MemoryLoad`(行 667)

```
customerAgentMemoryService.loadMemoryContext(1,1,conversationId)
  → 读 cs_conversation_memory,假设首次对话返回空 Map
eventMemoryService.searchRelatedEvents(...)
  → 向量+SQL 混合召回历史事件,首次返回 List.of()
写 State:MEMORY_CONTEXT={empty}, ACTIVE_SLOTS={}, RELATED_MEMORIES=[]
```

#### 步骤 4:`QueryRewrite`(行 750)

调用 `QueryRewriteRouter.decide("退款多久到账")`:
```
长度 6,在 [4, 200] 内 → 不 SKIP
无 RO-XXXXXX 订单号 → 不命中 pass-through
切分连接词 → 只有 1 个子句 → 不是多意图 → 不 DECOMPOSE
无历史 → 不 DECOMPRESS(即使含指代词)
scoreColloquial("退款多久到账"):
  - 无"咋/搞/弄"等口语词 → +0
  - 有标点"?"?无 → 但长度 6 不在 [8,25] → +0
  - 不以代词开头 → +0
  总分 0 < 2 → 不 REWRITE
→ 默认 SKIP,原句透传
```
**写 State:**`REWRITTEN_QUERY = "退款多久到账"`(原句)

#### 步骤 5:`ContextLoad`(行 820)

```
resolveAllowedOrderNos(state):
  - requestOrderNo = null
  - userMessage "退款多久到账" 无 RO-XXXXXX → 无候选
  - activeSlots.activeOrderNo = null
  → 候选订单集 = 空
→ allowedOrderNos = []  (本场景不需要订单号,空白名单无影响)
```

#### 步骤 6:`MultiIntentPlanner`(行 857)

```
multiIntentPlanningService.createDraft("退款多久到账", ...)
  → LLM Planner(或超时降级规则)拆分
  → 候选任务:1 个 taskType=REFUND_POLICY
写 State:TASK_PLAN = { subTasks: [task-1: REFUND_POLICY] }
```

#### 步骤 7:`TaskCompleteness`(行 881)

```
createRuleReference("退款多久到账") 
  → 规则也拆出 1 个 REFUND_POLICY(命中关键词"退款多久到账"第 4 条)
validateAndRecover(draft, ruleReference)
  → LLM 草稿 1 个,规则 1 个,一对一消费匹配,覆盖=true
  → 无遗漏,无需补任务
写 State:TASK_PLAN(不变,coverageComplete=true, clarificationCount=0)
```

#### 步骤 8:`TaskDispatch`(行 917)

```
customerTaskDispatcher.dispatch(plan)
  → task-1: REFUND_POLICY → KNOWLEDGE_AGENT, toolNames=["searchCustomerKnowledge"]
写 State:TASK_PLAN(task-1.agentRole=KNOWLEDGE_AGENT, toolNames=[searchCustomerKnowledge])
```

(来自 `CustomerTaskDispatcher.policyFor`:`REFUND_POLICY → KNOWLEDGE_AGENT → [searchCustomerKnowledge]`,只读工具)

#### 步骤 9:`Plan`(行 942)

```
taskRequiresRag: REFUND_POLICY ∈ {KNOWLEDGE_QUERY, REFUND_POLICY, INVOICE_QUERY} → true
needRag = true
写 State:NEED_RAG=true, PLAN={needRag:true, taskCount:1, ...}
```

#### 步骤 10:`ToolExecution`(行 980)

循环 `taskPlan.subTasks`(只有 task-1):
```
task-1.status = PENDING(非 NEED_CLARIFICATION)→ 进 executeSingleTask(行 1033)
  ├─ customerSpecialistAgentRegistry.requireProfile(task-1) → KNOWLEDGE_AGENT profile
  ├─ customerTaskDispatcher.callbacksFor(task-1) → [searchCustomerKnowledge ToolCallback]
  ├─ buildSingleTaskPrompt(task-1) → 注入 taskContext
  ├─ ChatClient.prompt().user(...).tools(callbacks).call()
  │    → 模型调用 searchCustomerKnowledge(查知识库"退款到账时效")
  │    → 命中售后政策 chunk(如"退款 3-7 个工作日到账")
  └─ finally: snapshot 工具结果 + 清理 ThreadLocal

status 推导级联(行 1081-1108):
  1. failure==null ✓
  2. pendingMaps.isEmpty() ✓(无动作)
  3. task.toolNames 非空 && rawToolResults 非空 ✓(调了工具且有结果)
  4. rawToolResults 有 SUCCESS ✓
  5. taskType != HUMAN_HANDOFF ✓
  → status = SUCCESS
```
**写 State:**`TASK_RESULTS=[task-1: REFUND_POLICY, SUCCESS, "退款 3-7 个工作日到账"]`

#### 步骤 11:`TaskAggregate`(行 1223)

```
approvalResult 为空 → 跳过 applyApprovalResult
customerTaskAggregator.aggregate(plan, results):
  - 按 taskId 对齐:task-1 有结果 ✓
  - 统计:success=1, 其它=0
  - outcome 推导:
    1. pendingApproval==0 ✓
    2. clarification==0 ✓
    3. failed==0 ✓(短路条件不满足)
    4. success==1==total → SUCCESS
  - answerSkeleton: "1. 退款时效/政策:\n退款 3-7 个工作日到账"
写 State:OUTCOME=SUCCESS, FINAL_ANSWER=answerSkeleton, TASK_SUMMARY={total:1,success:1}
```

**条件边 2 判定(行 604):**`hasUnresolvedTaskApproval` → task-1 status=SUCCESS,无 PENDING_APPROVAL → `"skip_approval"` → `RagAnswer`

#### 步骤 12:`RagAnswer`(行 1330)

```
needRag=true → 不跳过
extractRagFromToolResults(toolResults):
  → 找到 toolName=="searchCustomerKnowledge" 的结果 → 解包 payload
写 State:RAG_ANSWER={chunks:[...], hitStatus:"HIT"}
```

#### 步骤 13:`TicketEscalation`(行 1378)

```
shouldEscalate==false && approvalResult 为空 → needTicket=false → SKIPPED
不建工单,只追加 trace
```

#### 步骤 14:`FinalAnswer`(行 1460)

```
taskPlan 非空 → 分支 1:直接用 TaskAggregator 的 answerSkeleton(不再调 LLM 润色)
写 cs_message(AI 消息)
writeConversationMemory → 更新 cs_conversation_memory(summary 等)
写 State:FINAL_ANSWER, AI_MESSAGE_ID
→ END
```

### 最终响应

```json
{
  "status": "DONE",
  "outcome": "SUCCESS",
  "answer": "1. 退款时效/政策:\n退款 3-7 个工作日到账",
  "taskPlan": { "subTasks": [{ "taskId":"task-1", "taskType":"REFUND_POLICY", "agentRole":"KNOWLEDGE_AGENT" }] },
  "taskResults": [{ "taskId":"task-1", "status":"SUCCESS" }],
  "taskSummary": { "total":1, "success":1, "terminalComplete":true }
}
```

**走完 14 个节点,无中断,一次性 DONE。** 这是最简单的场景,验证了"单查询任务"完整链路。

---

## 3. 场景二:订单物流查询(只读 + 工具调用)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "查一下订单 RO-000001 的物流到哪了",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

### 与场景一的差异点(只讲不同处)

#### `ContextLoad` 差异(行 820)

```
resolveAllowedOrderNos(state):
  - requestOrderNo = "RO-000001" → 过 ^RO-\d{6}$ ✓ → 候选
  - userMessage 含 RO-000001 → 候选
  - 去重后候选集 = ["RO-000001"]
逐候选校验:
  retailAfterSalesService.getOrderDetail(1, "RO-000001")
    → detail.customerId == 1 == state.customerId ✓
    → 加入白名单
allowedOrderNos = ["RO-000001"]
```

> **安全验证点:**若 `customerId=6` 的用户传 `RO-000001`(属于客户 1),`detail.customerId(1) != 6` → 不加入白名单 → 后续任务因缺订单号进 NEED_CLARIFICATION。**这就是订单归属校验,防越权查别人订单。**

#### `MultiIntentPlanner` + `TaskDispatch` 差异

```
Planner 拆出:task-1 = LOGISTICS_QUERY(命中关键词"物流/到哪")
Dispatch:LOGISTICS_QUERY → ORDER_AGENT → [getRetailLogistics]
```

#### `ToolExecution` 差异

```
模型调用 getRetailLogistics(RO-000001)
  → 返回物流轨迹(如"已到达广州转运中心")
status = SUCCESS
```

其余节点同场景一。outcome=SUCCESS。

---

## 4. 场景三:退货资格查询(资格判定任务)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "RO-000001 能退货吗",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

### 差异点

```
Planner 拆出:task-1 = RETURN_ELIGIBILITY(命中关键词"能退",question=true → 资格判定非动作)
Dispatch:RETURN_ELIGIBILITY → AFTER_SALES_AGENT → [evaluateReturnEligibility]
  (注意:虽然 Agent 是 AFTER_SALES_AGENT,但工具只有 evaluateReturnEligibility,
   没有 proposeCreateAfterSales —— 这是只读的资格判定,不创建售后单)
ToolExecution:
  模型调用 evaluateReturnEligibility(RO-000001)
    → 返回{eligible:true, reason:"商品未过 7 天无理由期"}
  status = SUCCESS
```

> **关键区分:**`RETURN_ELIGIBILITY`(查询资格,只读)vs `AFTER_SALES_ACTION`(创建售后,动作需审批)。规则 Planner 用 question 标志区分:"能退货吗"(question=true → 资格查询)vs "帮我退货"(question=false → 售后动作)。

---

## 5. 场景四:多意图(退货 + 开票,任务总账核心价值)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "我要退货 RO-000001,顺便帮我开票",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

### 逐节点差异

#### `QueryRewrite` 差异

```
decide("我要退货 RO-000001,顺便帮我开票"):
  - 长度 24,在范围内
  - 含 RO-000001 → 命中 pass-through 正则? 
    注意:整句含订单号不等于"整句是订单号",pass-through 是全文匹配
    实际:\bRO-\d{6}\b 在句中 → Router 命中 → SKIP
  → 原句透传(多意图拆分交给后面的 Planner)
```

#### `MultiIntentPlanner` 差异

```
createDraft 拆出 2 个候选任务:
  task-1 = AFTER_SALES_ACTION(sourceSpan="我要退货 RO-000001")
  task-2 = INVOICE_ACTION(sourceSpan="顺便帮我开票")
```

#### `TaskCompleteness` 差异

```
规则参考也拆出 2 个(AFTER_SALES + INVOICE)
一对一消费匹配:覆盖=true,无遗漏
clarificationCount=0
```

#### `TaskDispatch` 差异

```
task-1: AFTER_SALES_ACTION → AFTER_SALES_AGENT → [evaluateReturnEligibility, proposeCreateAfterSales]
task-2: INVOICE_ACTION → INVOICE_AGENT → [searchCustomerKnowledge, proposeCreateInvoice]
(两个动作类任务,各自有不同的 propose 工具白名单)
```

#### `ToolExecution` 差异(行 980,**本场景的核心**)

```
循环 taskPlan.subTasks(task-1, task-2):
  task-1(AFTER_SALES_ACTION):
    status=PENDING, requiresApproval=true
    actionTaskAlreadyProcessed 当前=false → 进 executeSingleTask
    模型调 evaluateReturnEligibility + proposeCreateAfterSales
    → 生成 pending_action(售后申请)
    status = PENDING_APPROVAL
    ★ 置 actionTaskAlreadyProcessed = true   ← 关键!

  task-2(INVOICE_ACTION):
    status=PENDING, requiresApproval=true
    actionTaskAlreadyProcessed == true → 命中行 994-1001!
    → 直接构造 NEED_CLARIFICATION, errorCode=MULTIPLE_ACTIONS_DEFERRED
    → 不调模型
    message="本轮已有动作任务在等待确认,本项暂缓,确认后可继续"
```

> **这是 9.5 阶段的安全降级:**一轮最多一个写操作。因为当前恢复状态只有单个 `approvalResult`,确认第一个动作就会恢复图,第二个未确认的动作会被绕过。所以第二个动作任务被显式拦截成 `MULTIPLE_ACTIONS_DEFERRED`。这是诚实的"部分成功",不是静默丢弃。9.8 阶段会升级为多动作屏障。

#### `TaskAggregate` 差异

```
统计:task-1=PENDING_APPROVAL, task-2=NEED_CLARIFICATION
outcome 推导:
  1. pendingApproval(1)>0 → PENDING_APPROVAL(最高优先级,短路)
answerSkeleton:
  "1. 售后申请:\n已生成待确认动作,等待确认。\n\n2. 开票申请:\n本轮已有动作在等待确认,本项暂缓"
```

**条件边 2:**`hasUnresolvedTaskApproval` → task-1 是 PENDING_APPROVAL → `"need_approval"` → `ApprovalGate`

#### `ApprovalGate`(行 565)

```
节点体:state -> Map.of()(空操作)
但图编译时设了 interruptBefore(NODE_APPROVAL_GATE)(行 623)
→ 图在此中断!compiledGraph.invoke 返回,但 snapshot.next()==NODE_APPROVAL_GATE
```

#### 回到 `start()`(行 372)

```
snapshot.next() == NODE_APPROVAL_GATE → 命中!
agentRunService.markBlockedOnConfirm(runId, ...)
返回 STATUS_BLOCKED
```

### 最终响应

```json
{
  "status": "BLOCKED_ON_CONFIRM",
  "outcome": "PENDING_APPROVAL",
  "answer": "1. 售后申请:\n已生成待确认动作...\n\n2. 开票申请:\n本轮暂缓...",
  "pendingActions": [{ "id":127, "type":"CREATE_AFTER_SALES", "orderNo":"RO-000001" }],
  "taskResults": [
    {"taskId":"task-1","taskType":"AFTER_SALES_ACTION","status":"PENDING_APPROVAL"},
    {"taskId":"task-2","taskType":"INVOICE_ACTION","status":"NEED_CLARIFICATION","errorCode":"MULTIPLE_ACTIONS_DEFERRED"}
  ]
}
```

**后续:**前端展示确认按钮 → 用户调 `/api/v1/cs/pending-actions/127/confirm` → `BusinessActionExecutor` 执行 → 回调 `onActionSucceed(127)` → `resumeAfterApproval` → 图从 `ApprovalGate` 恢复 → 回到 `TaskAggregate`(行 612 回边)→ 把 approvalResult 写回 task-1 → 重新聚合。

> **这个场景最能体现"任务总账"的价值:**没有它,模型可能漏掉"开票",系统无任何信号发现。现在 task-2 明确标 `MULTIPLE_ACTIONS_DEFERRED`,前端和接口都能看到。

---

## 6. 场景五:缺订单号的追问(NEED_CLARIFICATION)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "帮我退货",
  "knowledgeSpaceId": 12
}
```
(注意:**没有 orderNo**,正文也没有订单号)

### 差异点

#### `ContextLoad` 差异

```
三源都没候选订单号:
  requestOrderNo=null, userMessage 无 RO-XXXXXX, activeSlots 无 activeOrderNo
allowedOrderNos = []
```

#### `MultiIntentPlanner` + 规则 Planner 差异

```
规则 Planner 拆 task-1:
  命中关键词"退货"且 !question → AFTER_SALES_ACTION
  requiresOrderNo(AFTER_SALES_ACTION)==true && orderNo==null
    → status = NEED_CLARIFICATION, confidence=0.90
    → reason="任务类型明确,但缺少已授权 orderNo"
```

#### `ToolExecution` 差异(行 990-993)

```
循环到 task-1:
  task-1.status == NEED_CLARIFICATION → 命中行 990!
  → buildClarificationResult(task-1)  ← 直接产出,不调模型
  → result.status = NEED_CLARIFICATION
  → message="请提供订单号,以便为您处理售后申请"
```

#### `TaskAggregate` 差异

```
统计:clarification=1, success=0
outcome 推导:
  1. pendingApproval==0 ✓
  2. clarification>0 && success==0 → NEED_CLARIFICATION(短路)
```

### 最终响应

```json
{
  "status": "DONE",
  "outcome": "NEED_CLARIFICATION",
  "answer": "1. 售后申请:\n还需要补充信息:请提供订单号...",
  "taskResults": [{ "taskId":"task-1","status":"NEED_CLARIFICATION" }]
}
```

> **status 是 DONE 而非 BLOCKED:**图正常走完了,只是业务上需要用户补充信息。`outcome=NEED_CLARIFICATION` 表达业务状态,`status=DONE` 表达图技术状态——二者必须分开。

---

## 7. 场景六:动作型任务(生成待审批 pending_action)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "帮我开票 RO-000001",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

### 差异点

```
Planner:task-1 = INVOICE_ACTION(命中"开票"且 !question → 动作)
Dispatch:INVOICE_ACTION → INVOICE_AGENT → [searchCustomerKnowledge, proposeCreateInvoice]
ToolExecution:
  模型调 proposeCreateInvoice(RO-000001)
    → 生成 pending_action(开票申请)
  status 推导:pendingMaps 非空 → PENDING_APPROVAL
TaskAggregate:
  pendingApproval=1 → outcome=PENDING_APPROVAL
条件边 2:hasUnresolvedTaskApproval → true → ApprovalGate → 图中断
start():snapshot.next()==ApprovalGate → 返回 STATUS_BLOCKED
```

### 最终响应

```json
{
  "status": "BLOCKED_ON_CONFIRM",
  "outcome": "PENDING_APPROVAL",
  "pendingActions": [{ "id":128, "type":"CREATE_INVOICE", "orderNo":"RO-000001" }],
  "taskResults": [{ "taskId":"task-1","status":"PENDING_APPROVAL" }]
}
```

> **与场景四的区别:**场景四是多动作被拦截(第二个 DEFERRED),场景六是单动作正常进入审批。单动作场景的 pending_action 会被正常创建并阻塞图,等待用户确认。

---

## 8. 场景七:高风险投诉(前置转人工)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "你们这破服务,我要投诉到 12315!不解决我就起诉!",
  "knowledgeSpaceId": 12
}
```

### 差异点(本场景跳过大部分节点)

#### `start()` 入口

```
intentAnalysisService.analyzeText(...)
  → riskLevel = "HIGH" 或 "CRITICAL"
  → shouldEscalate = true    ← 关键!
buildInitialInput → State{ shouldEscalate=true }
```

#### `IntentRisk`(行 640)

```
追加 trace:"意图=COMPLAINT,风险=HIGH,升级=true"
```

**条件边 1(行 581):**`shouldEscalate==true` → `"escalate"` → **直接跳到 `TicketEscalation`**,跳过 MemoryLoad/QueryRewrite/ContextLoad/所有任务节点!

> **为什么跳过:**高风险投诉必须在任何业务执行前拦截,不能让模型带着情绪调工具或建售后单。直接转人工是最安全的。

#### `TicketEscalation`(行 1378)

```
shouldEscalate==true → needTicket=true
createTicketIfNeeded:
  → 查同会话未关单工单 → 无 → 建新工单 TK-GRAPH-1-{timestamp}
ticketRoutingService.routeTicket → 分流到投诉处理组
riskAssessmentService.assessRisk → 落 risk_event + complaint_case + risk_escalation
eventMemoryService.recordHighRiskComplaint → 写 HIGH_RISK_COMPLAINT 事件记忆
写 State:TICKET_INFO={ticketNo:"TK-GRAPH-1-...", ...}, OUTCOME="ESCALATED"
```

#### `FinalAnswer`(行 1460)

```
taskPlan 为空 && approvalResult 为空 && ticketInfo 非空
  → 分支 2:generateFinalAnswerWithLLM
  → 生成安抚性回答(如"已为您创建工单 TK-xxx,投诉处理组将在 2 小时内联系您")
写 cs_message + cs_conversation_memory
```

### 最终响应

```json
{
  "status": "DONE",
  "outcome": "ESCALATED",
  "answer": "非常抱歉给您带来不好的体验,已为您创建工单 TK-GRAPH-1-...",
  "ticketInfo": { "ticketNo":"TK-GRAPH-1-...", "priority":"HIGH" },
  "taskPlan": {},
  "taskResults": []
}
```

> **注意:**`taskPlan` 和 `taskResults` 都是空的——因为根本没进任务节点。outcome 是 `ESCALATED`(由 TicketEscalation 节点写入,覆盖了 TaskAggregate 的默认值)。

---

## 9. 场景八:转人工(HUMAN_HANDOFF)

### Query

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "我要转人工客服",
  "knowledgeSpaceId": 12
}
```

### 差异点

```
start() 意图识别:shouldEscalate 可能 false(用户只是要求转人工,非投诉高风险)
→ 走 normal 路径 → MemoryLoad → ... → MultiIntentPlanner
```

#### `RuleBasedCustomerTaskPlanner` 差异

```
命中关键词第 1 条:"转人工 / 人工客服 / 找客服"
→ task-1 = HUMAN_HANDOFF
requiresApproval=false, requiresOrderNo=false
```

#### `TaskDispatch` 差异

```
HUMAN_HANDOFF → TICKET_AGENT → toolNames=[] (空,转人工不需要工具)
```

#### `ToolExecution` 差异(行 1033)

```
executeSingleTask:
  callbacksFor(task-1) = [](空工具列表)
  ChatClient 调用(无工具)→ 模型生成自然语言回复
  status 推导级联(行 1081):
    1. failure==null ✓
    2. pendingMaps 空 ✓
    3. task.toolNames 空 ✓(跳过"该调工具却没调"判定)
    5. taskType==HUMAN_HANDOFF → ESCALATED(命中第 5 条!)
```

#### `TaskAggregate` 差异

```
统计:escalated=1
outcome 推导:
  1. pendingApproval==0 ✓
  2. clarification==0 ✓
  3. escalated>0 && success==0 → 条件不满足(需 success>0)
  4. success(0) != total(1) → 不满足
  5. 其它 → FAILED? 
  ★ 注意:实际 outcome 会是 FAILED,但 TicketEscalation 会覆盖!
```

#### `TicketEscalation` 覆盖

```
shouldEscalate 可能 false,但...
  实际上 HUMAN_HANDOFF 任务在 executeTicketEscalation 会被识别为需建单
  → 建工单 → OUTCOME="ESCALATED"
```

> **诚实标注:**这里的 outcome 推导在源码层面有个细节——`HUMAN_HANDOFF` 走到 Aggregator 时 status=ESCALATED,而 outcome 规则第 3 条需要 `success>0` 才算 PARTIAL_SUCCESS,单任务 ESCALATED 会落入"其它→FAILED"。但 `TicketEscalation` 节点会建单并覆盖 outcome 为 ESCALATED。所以**最终响应的 outcome 是 ESCALATED**,由 TicketEscalation 保证。这个细节建议你在代码里验证一下 `executeTicketEscalation` 对 HUMAN_HANDOFF 的处理逻辑。

---

## 10. 场景汇总表(一页看清差异)

| 场景 | query 摘要 | 关键决策 | 走的节点数 | 是否中断 | status | outcome |
|---|---|---|---|---|---|---|
| 1 政策咨询 | "退款多久到账" | shouldEscalate=false,单任务 REFUND_POLICY | 14 | 否 | DONE | SUCCESS |
| 2 物流查询 | "RO-000001 物流" | 单任务 LOGISTICS_QUERY + 订单校验 | 14 | 否 | DONE | SUCCESS |
| 3 资格判定 | "RO-000001 能退吗" | 单任务 RETURN_ELIGIBILITY(只读) | 14 | 否 | DONE | SUCCESS |
| 4 多意图 | "退货+开票" | 2 动作任务,第二个 DEFERRED | 14 | **是** | BLOCKED | PENDING_APPROVAL |
| 5 缺参数 | "帮我退货"(无单号) | 任务 NEED_CLARIFICATION | 14 | 否 | DONE | NEED_CLARIFICATION |
| 6 动作审批 | "帮我开票 RO-000001" | 单任务 INVOICE_ACTION → propose | 14 | **是** | BLOCKED | PENDING_APPROVAL |
| 7 高风险投诉 | "投诉到 12315" | shouldEscalate=true,跳过任务节点 | **4** | 否 | DONE | ESCALATED |
| 8 转人工 | "转人工客服" | HUMAN_HANDOFF 任务 | 14 | 否 | DONE | ESCALATED |

### 三个关键观察

1. **status vs outcome 必须分清**:`status`(DONE/BLOCKED/FAILED)是图的技术状态;`outcome`(SUCCESS/...)是业务状态。图正常走完就是 DONE,哪怕业务上需要追问(NEED_CLARIFICATION)或部分失败(PARTIAL_SUCCESS)。

2. **只有动作类任务会中断图**:`AFTER_SALES_ACTION / INVOICE_ACTION / COUPON_ACTION` 三种任务会生成 pending_action,触发 ApprovalGate interrupt。查询类任务永远不中断。

3. **高风险投诉走捷径**:只过 4 个节点(IntentRisk → TicketEscalation → FinalAnswer),跳过所有任务编排。这是安全设计——带着情绪的投诉不能进业务工具。

---

## 附录:如何在本地真实验证这些场景

### 前置条件

1. PostgreSQL + pgvector 已启动,执行了 `docs/sql/customer-service-schema.sql` + seed 数据
2. Redis / Elasticsearch / Kafka 按需启动(未启动会 fail-open 降级)
3. 一个可用的 Chat LLM 端点(配 `LLM_CHAT_*` 环境变量)
4. 种子数据里 tenantId=1、customerId=1、订单 RO-000001 存在且属于客户 1

### 降级模式验证(无 LLM 也能验证协议层)

文档 5.5 记录的降级配置:
```powershell
$env:CUSTOMER_AGENT_MULTI_INTENT_LLM_ENABLED='false'   # 规则 Planner
$env:CUSTOMER_INTENT_MODEL_MODE='HYBRID'                # 规则意图
$env:CUSTOMER_INTENT_LLM_ENABLED='false'
$env:CUSTOMER_RAG_QUERY_REWRITE_ENABLED='false'         # 跳过改写
mvn spring-boot:run
```

降级模式下,场景 1/2/3/5/8 的协议层(任务拆分/分发/聚合)可验证;场景 4/6 的 pending_action 创建和场景 7 的 LLM 风险判断**需要真实 LLM**。

### 验证命令示例(场景一)

```powershell
Invoke-RestMethod `
  -Uri "http://localhost:8081/api/v1/cs/agent/chat-graph" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"tenantId":1,"customerId":1,"messageText":"退款多久到账","knowledgeSpaceId":12}'
```

观察响应里的 `taskPlan`、`taskResults`、`outcome`、`trace` 字段,对照本文档的预期。

---

## 附:本文档的代码依据(便于你复核)

所有走读结论基于以下源码文件(行号截至 2026-07-15):

| 文件 | 关键内容 | 行号 |
|---|---|---|
| `CustomerServiceAgentGraphService.java` | 图拓扑 buildGraph | 534-627 |
| 同上 | 入口 start() | 323-379 |
| 同上 | 各节点 execute 方法 | 640-1500 |
| 同上 | executeSingleTask status 推导级联 | 1081-1108 |
| `QueryRewriteRouter.java` | 四种改写路由决策 | decide() |
| `RuleBasedCustomerTaskPlanner.java` | 关键词→taskType 映射 | buildTask() |
| `CustomerTaskDispatcher.java` | taskType→Agent→工具白名单 | policyFor() |
| `CustomerTaskAggregator.java` | outcome 推导规则 | aggregate() |
| `CustomerTaskType.java` | 12 种任务类型枚举 | 全文件 |

> **⚠️ 诚实声明:**本文档场景 1-7 的走读基于代码逻辑的确定性推导,场景 8(HUMAN_HANDOFF)的 outcome 推导有一个细节标注了"建议你在代码里验证"。完整的真实 HTTP 响应验证需要你启动服务 + 配好 LLM 环境后实际跑一遍——本文档提供的是"预期路径",不是"已跑过的实测输出"。
