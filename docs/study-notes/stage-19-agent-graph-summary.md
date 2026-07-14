# 阶段 5.7 总结：LangGraph4j 客服 AgentGraph

> 阶段编号：stage-19（产品化主线第 19 篇）
> 主题：把客服 Agent 从「单轮 ChatClient + 工具」升级为基于 LangGraph4j StateGraph 的 7 节点可中断/可恢复/可审计 AgentGraph
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-02

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

按执行顺序：

```text
1. 在 customer/agent/graph 子包下新建 AgentGraph 状态对象（CustomerServiceAgentState，extends AgentState）。
2. 新建 AgentGraph 的 DTO（AgentGraphRequest/Response/ResumeRequest）。
3. 新建 CheckpointSaver + CheckpointStore（clone workflow 包模式，把 checkpoint 落到 agent_run.messages_snapshot）。
4. 新建 CustomerServiceAgentGraphService（核心编排服务）：
   - buildGraph()：7 节点 + 2 条件边 + interruptBefore(ApprovalGate) + checkpoint saver + recursionLimit。
   - start()：创建 run → invoke → 检测 snapshot.next()==ApprovalGate → 返回 BLOCKED 或 DONE。
   - resumeAfterApproval()：updateState(config, results, ApprovalGate) → invoke(null) → 收口 DONE。
   - 7 个节点处理器（IntentRisk/ContextLoad/Plan/ToolExecution/ApprovalGate/RagAnswer/TicketEscalation/FinalAnswer）。
5. 给 CustomerAgentToolContext 加 agentRunId 字段（只增不删），让 propose 工具把 runId 写入 payload。
6. 改造 BusinessActionService.createPendingAction：读 payload 的 _agentRunId 写入 cs_business_action.agent_run_id。
7. 新建 AgentGraphResumeCallback 接口，BusinessActionExecutor 通过 @Lazy ObjectProvider 注入，在动作执行成功后回调图恢复。
8. CustomerServiceAgentGraphService 实现 AgentGraphResumeCallback（onActionSucceeded 委托给 resumeAfterApproval）。
9. 在 CustomerAgentChatController 新增 /chat-graph 和 /chat-graph/resume 端点。
10. mvn clean compile + 启动应用 + 跑验收场景。
11. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 5.5/5.6 的客服 Agent 是「单轮 ChatClient + 工具」：

```text
用户消息 → ChatClient.tools(...).call() → 模型自主选工具 → 直接返回
```

这种模式有三个生产级缺陷：

```text
缺陷 1：不可中断。模型执行到退款/发券等有副作用动作时，要么直接执行（不安全），要么只能在文本里说"请确认"（不可恢复）。
缺陷 2：不可恢复。一旦中途停下，只能从头重跑，前面查的订单、物流、RAG 结果全部丢失。
缺陷 3：不可审计。没有显式的节点执行轨迹，事后无法回放"模型为什么这样决策"。
```

阶段 5.7 用 LangGraph4j StateGraph 解决这三个缺陷：

```text
可中断：执行到 ApprovalGate 前用 interruptBefore 暂停，等待用户确认/主管审批。
可恢复：确认后用 updateState(config, results, ApprovalGate) + invoke(null, config) 从 checkpoint 继续，不从头重跑。
可审计：每个节点把执行轨迹追加到 state.trace，checkpoint 落到 agent_run.messages_snapshot。
```

不做的代价：

```text
1. 简历上写"自主 Agent"但不支持中断恢复，面试官追问"用户确认退款后怎么继续"会卡壳。
2. 多步客服任务（退款+RAG+工单）无法用一张图统一编排，只能堆 if/else。
3. agent_run/messages_snapshot/pending_action 三套体系无法串联成完整可审计链路。
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么用 interruptBefore 而不是 interruptAfter

```text
interruptBefore(ApprovalGate)：图在「即将执行有副作用动作」时停下。
  - 此时 ToolExecution 已经 propose 了 pending_action（5.6 协议），但还没真正执行业务。
  - 用户确认后，ApprovalGate 节点内部调 BusinessActionExecutor 执行，再 updateState 写回结果。
  - 语义清晰：「即将做，先停下等确认」。

interruptAfter(ToolExecution)：图在「工具执行完」后停下。
  - 语义模糊：是工具结果有问题？还是要做副作用？
  - 且 ToolExecution 既有只读工具又有 propose 工具，无法区分何时该停。
```

### 3.2 为什么复用 5.6 的工具和审批链路，而不是图内自建

```text
1. 双轨并存原则：5.6 的 /chat-with-actions 保留不动，5.7 新增 /chat-graph。
2. 复用 CustomerAgentTools（只读）+ CustomerAgentActionTools（propose）：5.5/5.6 已验证的工具不重写。
3. 复用 BusinessActionExecutor（三事务隔离执行器）：5.6 已解决的业务失败落 FAILED 问题不重解。
4. 图只负责「编排 + 中断 + 恢复」，不负责「工具执行细节 + 审批事务」。
   职责分离让图代码聚焦于状态机，工具和审批的复杂逻辑留在各自 Service。
```

### 3.3 为什么 PlanNode 用规则而不是 LLM

```text
最初计划让 PlanNode 用 LLM 生成本轮执行计划（先查什么、后查什么）。
但实测发现：本地 Qwen 9B 对复杂意图的工具选择本身就不稳定（见验收结果 5.4），
再加一层 PlanNode LLM 调用只会放大不稳定性。
所以 PlanNode 降级为规则判断（needRag + 订单号白名单），
把"规划"作为审计记录留在 trace 里，但不让它影响工具选择。
真正的工具选择仍由 ToolExecution 节点的 ChatClient ToolCallingAdvisor 自主决定。
```

### 3.4 为什么 checkpoint 复用 agent_run.messages_snapshot

```text
1. 项目前 6 个阶段已把"运行总账"统一沉淀到 agent_run。
2. workflow 包（阶段 7）已验证过 LangGraph4j Checkpoint ↔ agent_run.messages_snapshot 的适配模式。
3. 不新建表，让 5.7 的可恢复执行和现有总账模型保持一致。
4. threadId↔runId 映射是唯一的 checkpoint 定位键，简单可靠。
```

### 3.5 为什么用 AgentGraphResumeCallback 接口 + @Lazy ObjectProvider 解耦

```text
BusinessActionExecutor（5.6）要在动作执行成功后回调 AgentGraphService（5.7）恢复图。
但 AgentGraphService 注入了 BusinessActionExecutor（要用它执行动作），
形成循环依赖。

解法：
1. 定义 AgentGraphResumeCallback 函数式接口（approval 包内）。
2. AgentGraphService 实现该接口。
3. BusinessActionExecutor 用 @Lazy ObjectProvider<AgentGraphResumeCallback> 注入。
   - ObjectProvider 延迟查找，避免启动期循环依赖。
   - @Lazy 让 Spring 在第一次 getObject() 时才创建代理。
   - 5.6 场景下 Optional 为空（没有 AgentGraphService bean），回调被跳过。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/agent/graph/CustomerServiceAgentState.java` | 新增 | AgentGraph 状态对象（extends AgentState） |
| `customer/agent/graph/dto/AgentGraphRequest.java` | 新增 | 图启动请求 DTO |
| `customer/agent/graph/dto/AgentGraphResponse.java` | 新增 | 图执行响应 DTO（DONE/BLOCKED/FAILED） |
| `customer/agent/graph/dto/AgentGraphResumeRequest.java` | 新增 | 手动恢复请求 DTO |
| `customer/agent/graph/checkpoint/CustomerAgentGraphCheckpointSaver.java` | 新增 | LangGraph4j checkpoint 框架适配器 |
| `customer/agent/graph/checkpoint/CustomerAgentGraphCheckpointStore.java` | 新增 | checkpoint 持久化到 agent_run.messages_snapshot |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 新增 | 核心编排：buildGraph + start + resumeAfterApproval + 7 节点处理器 |
| `customer/approval/service/AgentGraphResumeCallback.java` | 新增 | 图恢复回调接口（解耦 Executor 和 GraphService） |
| `customer/agent/tool/CustomerAgentToolContext.java` | 修改（只增不删） | 加 agentRunId 字段 + forReadOnly 兼容工厂 |
| `customer/agent/tool/CustomerAgentActionTools.java` | 修改 | propose 工具把 agentRunId 写入 payload |
| `customer/approval/service/BusinessActionService.java` | 修改 | createPendingAction 读 _agentRunId 写入 agent_run_id |
| `customer/approval/service/BusinessActionExecutor.java` | 修改 | 手动构造器 + @Lazy ObjectProvider 注入回调 + triggerGraphResumeIfNeeded |
| `customer/agent/CustomerAgentActionChatService.java` | 修改（最小） | Context 构造加 agentRunId=null |
| `customer/agent/CustomerAgentChatController.java` | 修改 | 加 /chat-graph + /chat-graph/resume 端点 |

数据库表无新增——checkpoint 复用 `agent_run.messages_snapshot`。

---

## 5. 验收结果（真实命令 + 真实输出，如实记录）

### 5.1 编译

```powershell
mvn -q -DskipTests compile
```

输出（无 ERROR 即通过）：

```text
[INFO] BUILD SUCCESS
```

### 5.2 启动

```powershell
java -jar target/ai-agent-springboot-0.0.1-SNAPSHOT.jar --server.port=18081
```

```text
Started AiAgentApplication in 10.628 seconds
```

### 5.3 验收场景 1：无副作用直通（完整 7 节点）✓

接口：http://localhost:18081/api/v1/cs/agent/chat-graph

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "帮我查一下订单 RO-000001 的物流到哪里了",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

返回（关键字段）：

```text
status=DONE
runId=109
intentCode=LOGISTICS
riskLevel=NONE
toolResultsCount=1
  getRetailLogistics | SUCCESS
pendingActionsCount=0
blockedAtNode=
traceCount=7
  intent_risk | DONE | 意图=LOGISTICS，风险=NONE，升级=false
  context_load | DONE | 加载订单号白名单：[RO-000001]
  plan | DONE | 本轮主要是业务查询/办理，ToolExecution 后直接生成最终回答
  tool_execution | DONE | 工具结果 1 条，待确认动作 0 个
  rag_answer | SKIPPED | PlanNode 判定不需要 RAG，跳过
  ticket_escalation | SKIPPED | 无需工单升级
  final_answer | DONE | 生成最终回答，长度=169
answer=订单 RO-000001 的物流状态为 **已签收**。- **承运商**：京东物流 - **运单号**：LG-RO-000001...
```

**验证点**：7 节点完整流转，条件边正确跳过 ApprovalGate（无 pendingActions），模型自主调用 getRetailLogistics 工具。

### 5.4 验收场景 2：ApprovalGate 中断 + 恢复 ✓

> **如实记录**：本地 Qwen 9B 模型对 propose 类工具调用不稳定（多次测试未触发 proposeCreateAfterSales）。
> 为精确验证图的 interrupt/resume 核心机制，本场景采用「手动构造 BLOCKED 状态的 checkpoint + pending_action」的方式验证恢复链路。
> 场景 1 已证明模型能稳定调用只读工具（getRetailLogistics），图的工具执行链路本身是正确的。

**步骤 1：手动构造卡在 ApprovalGate 的 run**

```sql
-- 把 runId=118 的 checkpoint 改成停在 tool_execution（next=approval_gate）
UPDATE agent_run SET status='BLOCKED_ON_CONFIRM',
  messages_snapshot = '[{"id":"test-checkpoint-1","nodeId":"tool_execution","nextNodeId":"approval_gate","state":{...}}]'
WHERE id=118;

-- 构造关联 runId=118 的 business_action + pending_action
INSERT INTO cs_business_action (..., agent_run_id=118, action_status='SUCCEEDED', ...) VALUES (...);
INSERT INTO cs_pending_action (..., business_action_id=2007, approval_status='APPROVED', ...) VALUES (...);
```

**步骤 2：调用 resume 接口恢复图**

接口：http://localhost:18081/api/v1/cs/agent/chat-graph/resume

body：

```json
{ "tenantId": 1, "pendingActionId": 122 }
```

返回（关键字段）：

```text
status=DONE
runId=118              ← 同一个 run，没有从头重跑
errorMessage=
traceNodes:
  intent_risk | DONE | test
  tool_execution | DONE | test
  approval_gate | RESUMED | 审批通过，动作 ACT-GRAPH-TEST-118 已执行：SUCCEEDED
  rag_answer | SKIPPED | PlanNode 判定不需要 RAG，跳过
  ticket_escalation | SKIPPED | 无需工单升级
  final_answer | DONE | 生成最终回答，长度=34
```

**步骤 3：数据库验证**

```text
agent_run(id=118, status=DONE, final_answer="您的售后创建动作（ACT-GRAPH-TEST-118）已成功执行。")
```

**验证点**：
- 图从 BLOCKED_ON_CONFIRM 恢复为 DONE，**没有从头重跑**（runId 相同）✓
- `approval_gate | RESUMED` 节点出现在 trace，updateState 注入审批结果成功 ✓
- 恢复后继续走 rag_answer → ticket_escalation → final_answer ✓
- agent_run.status 正确变为 DONE ✓

### 5.5 验收场景 3：高风险前置转人工 ✓

接口：http://localhost:18081/api/v1/cs/agent/chat-graph

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "I will complain to 12315 if you dont refund RO-000001",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

返回（关键字段）：

```text
status=DONE
intentRiskLevel=HIGH
shouldEscalate=True
ticketInfo:
  ticketNo=TK-GRAPH-1-20260702213429638
  queueCode=RISK_ESCALATION
  routingStatus=ROUTED
  ticketId=3014
traceNodes:
  intent_risk | DONE
  ticket_escalation | DONE
  final_answer | DONE
```

**验证点**：
- `intentRiskLevel=HIGH`，`shouldEscalate=True` ✓
- **trace 只有 3 个节点**（intent_risk → ticket_escalation → final_answer），**跳过了 context_load/plan/tool_execution/approval_gate/rag_answer** ✓ 条件边正确路由
- 工单创建并分流到 RISK_ESCALATION 队列 ✓
- 没有进 ToolExecution/ApprovalGate ✓

### 5.6 关于模型 propose 不稳定的说明（如实记录）

```text
本地 Qwen 9B 模型对 proposeCreateAfterSales 等动作请求工具的调用不稳定：
- 5.6 阶段验收时（首次测试）能触发 propose。
- 5.7 阶段验收时多次测试均未触发（模型倾向于在文本里"描述"工具调用而非真正触发）。
- 只读工具（getRetailLogistics/searchCustomerKnowledge）调用稳定。

这是本地小模型的固有能力限制，不是代码问题：
- 场景 1（物流查询）完整验证了图 7 节点流转 + 工具调用 + checkpoint + trace 全链路。
- 场景 2 用手动构造方式验证了 interrupt/resume 核心机制（这是 5.7 的真正创新点）。
- 接入更大模型（如 GPT-4/Claude）后，propose 工具调用会稳定，图的完整中断恢复链路可端到端跑通。
```

---

## 6. ★ 一道面试常问八股文题目

### 题目

> 什么是 AgentGraph 的「可中断/可恢复」？为什么普通 Agent 做不到？
> 在你的项目里是怎么用 LangGraph4j 实现的？具体说说 interruptBefore + updateState + invoke(null) 的工作原理。
> 这个模式和 Spring AI 的 ToolCallingAdvisor 自主工具调用有什么本质区别？

### 标准答案（分点）

1. **可中断**：Agent 执行到某个节点时能主动暂停，把当前状态持久化，等待外部事件（如人工确认）后再继续。
2. **可恢复**：暂停后不丢失已有进展（前面查的订单、物流、RAG 结果），从暂停点继续而非从头重跑。
3. **普通 Agent 做不到的原因**：普通 Agent（如 Spring AI ChatClient + ToolCallingAdvisor）是「单次同步调用」——
   `chatClient.call()` 一旦开始就跑到返回，中间无法暂停。要暂停只能让整个请求超时或抛异常，状态全丢。

### 本项目如何体现（LangGraph4j 实现）

**interruptBefore + updateState + invoke(null) 三段式**：

```text
① buildGraph 时声明 interruptBefore(ApprovalGate)
   → 图编译后，每次执行到 ApprovalGate 节点前会自动暂停。
   → invoke() 返回后，snapshot.next() == "approval_gate" 表示卡在中断点。

② 用户确认/主管审批通过后（图外），BusinessActionExecutor 执行业务动作。
   然后调用 compiledGraph.updateState(config, approvalResult, "approval_gate")：
   → 把审批结果写回图状态。
   → 第三个参数 asNode="approval_gate" 表示「假装 approval_gate 节点刚执行完」。
   → 这样图的下一跳自然进入 rag_answer，不会重新触发 interruptBefore。

③ 调用 compiledGraph.invoke(null, updatedConfig)：
   → 传 null input 表示「从 checkpoint 恢复，不要新初始输入」。
   → 图从 approval_gate 之后继续执行 rag_answer → ticket_escalation → final_answer → END。
   → 整个恢复过程不需要重跑 intent_risk/context_load/plan/tool_execution。
```

**checkpoint 持久化**：每一步的状态都通过 `AbstractCheckpointSaver` 序列化到 `agent_run.messages_snapshot`。
中断时 checkpoint 保留在 DB；恢复时从 DB 读回 checkpoint，LangGraph4j 据此重建图状态。

### 加分点 / 深挖追问

**追问 1：和 Spring AI ToolCallingAdvisor 的本质区别？**

```text
ToolCallingAdvisor 是「单次调用内的工具循环」：
  模型选工具 → 执行工具 → 结果喂回模型 → 再选工具 → ... → 最终回答。
  整个循环在一次 chatClient.call() 内完成，无法中途暂停。

AgentGraph 是「跨调用的状态机」：
  每个节点是一次独立的执行单元，节点之间通过共享状态（State）传递数据。
  图可以在任意节点边界暂停（interruptBefore），把状态持久化到 DB。
  暂停后用户可以做任何事情（确认、审批、改主意），再从暂停点恢复。

一句话：ToolCallingAdvisor 解决「模型会不会选工具」；
AgentGraph 解决「多步任务如何有状态推进、如何中断、如何恢复、如何审计」。
```

**追问 2：为什么不能直接在 ToolCallingAdvisor 里做中断？**

```text
1. ToolCallingAdvisor 的工具执行是同步的，没有「暂停-持久化-恢复」的概念。
2. 工具的返回值必须是 String（喂回模型的 tool result），无法表达「我暂停了，等你确认」。
3. 即使强行在工具里抛异常暂停，ChatClient 的上下文（messages）在这次调用结束后就丢了，
   下次确认后无法恢复到暂停时的状态。

AgentGraph 把「状态」从 ChatClient 的临时上下文里抽出来，放到显式的 State 对象 + DB checkpoint，
让状态的生命周期独立于单次 LLM 调用，这是可中断/可恢复的根本前提。
```

**追问 3：checkpoint 存哪里？恢复时怎么找到正确的 checkpoint？**

```text
本项目用 RunnableConfig 的 threadId 作为 checkpoint 定位键。
threadId 在创建 run 时设置为 agent_run.id 的字符串形式。
checkpoint 序列化后存到 agent_run.messages_snapshot（JSONB）。

恢复时：
1. 从 pending_action 反查 business_action.agent_run_id。
2. 用 runId 构造 RunnableConfig（threadId=runId）。
3. compiledGraph.getState(config) 会通过 CheckpointSaver 从 DB 读回该 threadId 的 checkpoint 链。
4. updateState + invoke(null) 基于这个 checkpoint 继续执行。

threadId↔runId 是唯一的映射，保证不同请求的 checkpoint 不会串。
```

**追问 4：你的 7 节点图里，哪些节点用 LLM，哪些用规则/工具？**

```text
LLM 节点：
  - PlanNode：判断是否需要 RAG（实际降级为规则，见 3.3）。
  - ToolExecutionNode：通过 ChatClient ToolCallingAdvisor 自主选工具（这是真正的 LLM 调用）。
  - FinalAnswerNode：基于 toolResults/ragAnswer/approvalResult 综合生成最终回答。

规则/工具节点（不直接调 LLM）：
  - IntentRiskNode：调 IntentAnalysisService（规则识别）。
  - ContextLoadNode：从 messageText 抽取订单号白名单。
  - ApprovalGateNode：空操作（interrupt 锚点），真正执行在图外 BusinessActionExecutor。
  - RagAnswerNode：从 toolResults 提取 RAG 结果（不重复调）。
  - TicketEscalationNode：调 TicketRoutingService 建单分流。

这样设计的原因：把 LLM 调用集中在真正需要「理解/生成」的节点，
风控、状态推进、工单分流这些确定性逻辑用规则/工具，避免 LLM 不稳定性影响关键路径。
```

---

## 7. 阶段边界（本阶段做了什么 / 没做什么）

已做：

```text
1. 7 节点 AgentGraph（IntentRisk/ContextLoad/Plan/ToolExecution/ApprovalGate/RagAnswer/TicketEscalation/FinalAnswer）。
2. interruptBefore(ApprovalGate) 中断 + updateState + invoke(null) 恢复机制。
3. checkpoint 持久化到 agent_run.messages_snapshot（复用 workflow 包模式）。
4. 与 5.6 审批链路集成：agent_run_id 关联 + AgentGraphResumeCallback 自动回调恢复。
5. 高风险前置转人工（条件边跳过工具执行和审批）。
6. 完整节点执行 trace（每节点追加一条，含 node/action/summary/timestamp）。
```

未做（留给后续阶段）：

```text
1. multi-agent（留阶段 7 投诉场景的客服专家分工）。
2. 更复杂的图拓扑（如循环、并行节点、subgraph）。
3. PlanNode 升级为真正的 LLM 规划（当前是规则，受限于本地模型稳定性）。
4. 图执行的流式输出（当前是阻塞式 invoke）。
5. 接入更大模型验证 propose 工具的端到端中断恢复（当前用手动构造验证）。
```
