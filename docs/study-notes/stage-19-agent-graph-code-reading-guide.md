# Stage 19 LangGraph4j 客服 AgentGraph 代码阅读指南

> 配套总结文档：`docs/study-notes/stage-19-agent-graph-summary.md`
> 本指南假设你已读过 stage-18（Human Approval / pending_action），熟悉 BusinessActionExecutor 三事务隔离设计。

---

## 1. 阅读前整体认知

阶段 5.7 把客服 Agent 从「单轮 ChatClient + 工具」升级为 LangGraph4j StateGraph。
有**三条主线**，建议按顺序读：

```text
主线 A（图拓扑）：
  CustomerServiceAgentGraphService.buildGraph()
    → 7 节点 + 2 条件边 + interruptBefore(ApprovalGate)
    → 单例编译，CompiledGraph 复用

主线 B（启动 + 中断检测）：
  CustomerServiceAgentGraphService.start()
    → 创建 run → invoke(initialInput, config)
    → 检测 snapshot.next()==ApprovalGate → 返回 BLOCKED 或 DONE

主线 C（恢复）：
  BusinessActionExecutor.approveAndExecute（5.6，已验收）
    → 动作执行成功 → triggerGraphResumeIfNeeded
    → AgentGraphResumeCallback.onActionSucceeded
    → CustomerServiceAgentGraphService.resumeAfterApproval
    → updateState(config, results, ApprovalGate) → invoke(null, config) → 收口 DONE
```

执行顺序概览（用户场景）：

```text
用户「查物流」→ 主线 B：图一次性走完 7 节点 → DONE
用户「我要退款」→ 主线 B：图卡在 ApprovalGate → BLOCKED
                 → 用户确认（5.6 接口）
                 → 主线 C：BusinessActionExecutor 回调 → 图恢复 → DONE
```

---

## 2. 基础知识

### 2.1 什么是 LangGraph4j StateGraph

LangGraph4j 是 LangGraph 的 Java 实现，核心概念：

```text
StateGraph：一张有向图，节点是处理函数，边是流转关系。
AgentState：图的共享状态（一个 Map<String,Object>），所有节点读写它。
CompiledGraph：编译后的图（不可变拓扑 + checkpoint saver + interrupt 配置）。
Checkpoint：图执行到某节点时的状态快照，用于中断后恢复。
interruptBefore(node)：图执行到 node 之前自动暂停。
updateState(config, map, asNode)：把数据写回状态，假装 asNode 刚执行完。
invoke(null, config)：从 checkpoint 恢复执行（null 表示不传新输入）。
```

### 2.2 和阶段 5.5/5.6 的关系

```text
5.5（只读 Tool Calling）：ChatClient.tools(...).call() 单次同步，无法暂停。
5.6（Human Approval）：propose 工具生成 pending_action，确认接口恢复执行（但图外的）。
5.7（AgentGraph）：把整个客服流程变成一张图，ApprovalGate 节点可中断，确认后从图内恢复。
```

5.7 复用 5.5/5.6 的工具集合（CustomerAgentTools + CustomerAgentActionTools）和审批执行器（BusinessActionExecutor），
只是在外面包了一层图编排。

### 2.3 为什么 ApprovalGate 节点体是空操作

ApprovalGate 节点的 lambda 是 `state -> Map.of()`（空操作）。
真正的「执行 pendingActions」发生在图外（BusinessActionExecutor 三事务）。
ApprovalGate 只是作为 **interrupt 锚点**（interruptBefore 停在这里）和 **resume 时的 asNode 标记**。

---

## 3. 按执行顺序逐文件精读

### 3.1 状态对象：`CustomerServiceAgentState`

文件位置：`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentState.java`

这个类 extends `AgentState`，是图执行的「共享白板」。读它时关注：

```text
身份与上下文：tenantId/customerId/conversationId/runId/userMessage/allowedOrderNos
风控：intent/riskLevel/shouldEscalate（IntentRiskNode 产出）
编排：plan/needRag（PlanNode 产出）
执行产物：toolResults/pendingActions（ToolExecutionNode 产出）
RAG 与审批：ragAnswer/approvalResult
工单与回答：ticketInfo/finalAnswer
审计：trace（每节点追加一条）
```

关键设计：
- 所有字段是 `public static final String` 常量（key），值通过继承的 `value(KEY)` 读取。
- 访问器返回 `Optional` 友好类型（Long/String/List/Map），未设置时返回 null 或空集合，避免 NPE。
- 构造方法 `public CustomerServiceAgentState(Map<String,Object> initData)` 是给 `new StateGraph<>(CustomerServiceAgentState::new)` 用的方法引用。

### 3.2 图构建：`CustomerServiceAgentGraphService.buildGraph`

文件位置：`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java`

这是 5.7 的拓扑定义核心。读 `buildGraph()` 方法（约 60 行）：

```java
StateGraph<CustomerServiceAgentState> graph = new StateGraph<>(CustomerServiceAgentState::new);

// 7 个节点（+ ApprovalGate 空操作）
graph.addNode(NODE_INTENT_RISK, AsyncNodeAction.node_async(this::executeIntentRisk));
graph.addNode(NODE_CONTEXT_LOAD, AsyncNodeAction.node_async(this::executeContextLoad));
graph.addNode(NODE_PLAN, AsyncNodeAction.node_async(this::executePlan));
graph.addNode(NODE_TOOL_EXECUTION, AsyncNodeAction.node_async(this::executeToolExecution));
graph.addNode(NODE_APPROVAL_GATE, AsyncNodeAction.node_async(state -> Map.of())); // 空操作
graph.addNode(NODE_RAG_ANSWER, AsyncNodeAction.node_async(this::executeRagAnswer));
graph.addNode(NODE_TICKET_ESCALATION, AsyncNodeAction.node_async(this::executeTicketEscalation));
graph.addNode(NODE_FINAL_ANSWER, AsyncNodeAction.node_async(this::executeFinalAnswer));

// 入口边
graph.addEdge(GraphDefinition.START, NODE_INTENT_RISK);

// 条件边 1：IntentRisk 后按风险分流
graph.addConditionalEdges(NODE_INTENT_RISK,
    AsyncEdgeAction.edge_async(state -> state.shouldEscalate() ? "escalate" : "normal"),
    Map.of("escalate", NODE_TICKET_ESCALATION, "normal", NODE_CONTEXT_LOAD));

// 固定边
graph.addEdge(NODE_CONTEXT_LOAD, NODE_PLAN);
graph.addEdge(NODE_PLAN, NODE_TOOL_EXECUTION);

// 条件边 2：ToolExecution 后按是否有 pendingActions 分流
graph.addConditionalEdges(NODE_TOOL_EXECUTION,
    AsyncEdgeAction.edge_async(state -> state.pendingActions().isEmpty() ? "skip_approval" : "need_approval"),
    Map.of("skip_approval", NODE_RAG_ANSWER, "need_approval", NODE_APPROVAL_GATE));

// 恢复路径
graph.addEdge(NODE_APPROVAL_GATE, NODE_RAG_ANSWER);
graph.addEdge(NODE_RAG_ANSWER, NODE_TICKET_ESCALATION);
graph.addEdge(NODE_TICKET_ESCALATION, NODE_FINAL_ANSWER);
graph.addEdge(NODE_FINAL_ANSWER, GraphDefinition.END);

// 编译：checkpoint saver + interruptBefore(ApprovalGate) + recursionLimit
return graph.compile(CompileConfig.builder()
    .checkpointSaver(checkpointSaver)
    .interruptBefore(NODE_APPROVAL_GATE)
    .recursionLimit(20)
    .graphId("customer-service-agent-graph")
    .build());
```

读图结构时记住两条条件边：
1. IntentRisk → escalate（高风险）→ TicketEscalation（跳过中间所有节点）
2. ToolExecution → need_approval（有 pendingActions）→ ApprovalGate（会 interrupt）

### 3.3 启动 + 中断检测：`start`

```java
public AgentGraphResponse start(AgentGraphRequest request) {
    // 第 1-5 步：校验租户/客户 → 会话 → 意图识别 → 写用户消息 → 创建 agent_run
    AgentRunEntity run = agentRunService.createRun(conversation.getId().toString());
    RunnableConfig config = runnableConfig(run.getId());  // threadId = runId

    // 第 7 步：构造初始状态并启动图
    compiledGraph().invoke(buildInitialInput(...), config);

    // 第 8 步：读取最新状态快照
    StateSnapshot<CustomerServiceAgentState> snapshot = compiledGraph().getState(config);

    // 第 9 步：判断是否卡在 ApprovalGate
    if (NODE_APPROVAL_GATE.equals(snapshot.next())) {
        agentRunService.markBlockedOnConfirm(run.getId());
        return buildBlockedResponse(...);  // 返回 BLOCKED_ON_CONFIRM
    }

    // 第 10 步：未卡审批，图已走到 END
    agentRunService.markFinished(run.getId(), STATUS_DONE, snapshot.state().finalAnswer(), null);
    return buildDoneResponse(...);
}
```

关键点：
- `invoke()` 返回值被丢弃，状态通过 `getState(config)` 读取。
- `snapshot.next()` 返回下一个要执行的节点名；如果等于 `NODE_APPROVAL_GATE`，说明 interruptBefore 命中。
- BLOCKED 时 run 状态标记为 `BLOCKED_ON_CONFIRM`，等待恢复。

### 3.4 恢复：`resumeAfterApproval`（5.7 最核心方法）

```java
public AgentGraphResponse resumeAfterApproval(Long pendingActionId) {
    // 第 1 步：从 pendingAction 反查 business_action 和 agent_run_id
    CsPendingActionEntity pending = pendingActionMapper.selectById(pendingActionId);
    CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
    Long runId = action.getAgentRunId();  // 关键：通过 agent_run_id 定位要恢复的图
    if (runId == null) return null;  // 非 AgentGraph 场景，不恢复

    RunnableConfig config = runnableConfig(runId);

    // 第 3 步：确认图确实卡在 ApprovalGate
    StateSnapshot<CustomerServiceAgentState> snapshot = compiledGraph().getState(config);
    if (!NODE_APPROVAL_GATE.equals(snapshot.next())) { ... return; }

    // 第 4 步：用 updateState 把审批结果写回状态，假装 ApprovalGate 刚执行完
    Map<String,Object> approvalResult = Map.of("status", action.getActionStatus(), ...);
    RunnableConfig updatedConfig = compiledGraph().updateState(
        config,
        Map.of(APPROVAL_RESULT, approvalResult, TRACE, appendTrace(..., "RESUMED", ...)),
        NODE_APPROVAL_GATE  // asNode：假装 ApprovalGate 刚执行完
    );

    // 第 5 步：从 checkpoint 恢复执行（传 null input）
    agentRunService.markRunning(runId);
    compiledGraph().invoke((Map<String,Object>) null, updatedConfig);

    // 第 6 步：读取恢复后的最终快照，标记 DONE
    StateSnapshot<CustomerServiceAgentState> finishedSnapshot = compiledGraph().getState(config);
    agentRunService.markFinished(runId, STATUS_DONE, finishedSnapshot.state().finalAnswer(), null);
    return buildDoneResponse(...);
}
```

读这个方法时重点理解三件事：
1. **agent_run_id 是恢复链路的定位键**：从 pendingActionId → business_action.agent_run_id → RunnableConfig(threadId=runId) → checkpoint。
2. **updateState 的 asNode 参数**：第三个参数 `NODE_APPROVAL_GATE` 让图认为「ApprovalGate 刚执行完」，下一跳自然进入 RagAnswer，不会重新触发 interruptBefore。
3. **invoke(null, config)**：传 null 表示「从 checkpoint 恢复，不要新初始输入」。图会从 ApprovalGate 之后继续执行。

### 3.5 节点处理器：7 个 private 方法

每个节点处理器签名都是 `(CustomerServiceAgentState state) -> Map<String,Object>`，返回 partial state update。

**IntentRiskNode**（复用 IntentAnalysisService）：
```java
private Map<String,Object> executeIntentRisk(CustomerServiceAgentState state) {
    IntentAnalysisResponse intent = intentAnalysisService.analyzeText(state.tenantId(), state.userMessage());
    return Map.of(INTENT, ..., RISK_LEVEL, intent.riskLevel(), SHOULD_ESCALATE, intent.shouldEscalate(), TRACE, appendTrace(...));
}
```

**ToolExecutionNode**（复用 5.5/5.6 工具，最复杂）：
```java
private Map<String,Object> executeToolExecution(CustomerServiceAgentState state) {
    // 第 1 步：设置工具安全上下文（和 5.6 一致，额外传 runId）
    CustomerAgentToolContext.set(new Context(..., state.runId()));
    // 第 2 步：ChatClient.tools(只读工具, 动作工具).call()
    String answer = buildToolChatClient().prompt().messages(...).user(...).tools(...).call().content();
    CustomerAgentToolContext.clear();
    // 第 3 步：收集工具结果和动作提议
    List<ToolResult> toolResults = customerAgentTools.snapshotToolResults();
    toolResults.addAll(customerAgentActionTools.snapshotAsToolResults());
    // 第 4 步：写入状态
    return Map.of(TOOL_RESULTS, ..., PENDING_ACTIONS, ..., FINAL_ANSWER, answer, TRACE, ...);
}
```

**ApprovalGateNode**（空操作）：
```java
graph.addNode(NODE_APPROVAL_GATE, AsyncNodeAction.node_async(state -> Map.of()));
```
真正执行在图外（BusinessActionExecutor）。本节点只是 interrupt 锚点。

**TicketEscalationNode**（条件建单）：
```java
private Map<String,Object> executeTicketEscalation(CustomerServiceAgentState state) {
    boolean needTicket = state.shouldEscalate();
    String approvalStatus = state.approvalResult().get("status");
    if ("FAILED".equals(approvalStatus) || "REJECTED".equals(approvalStatus)) needTicket = true;
    if (!needTicket) return Map.of(TRACE, appendTrace(..., "SKIPPED", ...));  // 不建单
    CsTicketEntity ticket = createTicketIfNeeded(state);
    TicketRouteResponse route = ticketRoutingService.routeTicket(...);
    return Map.of(TICKET_INFO, ..., TRACE, ...);
}
```

### 3.6 回调接口：`AgentGraphResumeCallback` + `BusinessActionExecutor` 集成

文件位置：`src/main/java/com/example/aiagent/customer/approval/service/AgentGraphResumeCallback.java`

这个接口是为了解耦 BusinessActionExecutor（5.6）和 CustomerServiceAgentGraphService（5.7）的循环依赖。

**为什么需要它**：
```text
BusinessActionExecutor 要在动作执行成功后回调 AgentGraphService 恢复图。
但 AgentGraphService 注入了 BusinessActionExecutor（要执行动作）。
循环依赖！
```

**解法**：
```java
// 定义接口（approval 包内）
@FunctionalInterface
public interface AgentGraphResumeCallback {
    void onActionSucceeded(Long pendingActionId);
}

// AgentGraphService 实现接口
public class CustomerServiceAgentGraphService implements AgentGraphResumeCallback {
    @Override public void onActionSucceeded(Long pendingActionId) { resumeAfterApproval(pendingActionId); }
}

// BusinessActionExecutor 用 @Lazy ObjectProvider 注入（可选依赖）
public BusinessActionExecutor(..., @Lazy ObjectProvider<AgentGraphResumeCallback> resumeCallbackProvider) { ... }

// 动作执行成功后触发回调
private void triggerGraphResumeIfNeeded(Long pendingActionId) {
    AgentGraphResumeCallback callback = resumeCallbackProvider.getIfAvailable();
    if (callback != null) callback.onActionSucceeded(pendingActionId);
}
```

读这段时关注三个解耦手段：
1. **接口**：让 BusinessActionExecutor 不直接依赖 AgentGraphService 具体类。
2. **@Lazy**：让 Spring 在第一次使用时才创建代理，避免启动期循环依赖。
3. **ObjectProvider**：可选依赖，5.6 场景下（没有 AgentGraphService）getIfAvailable() 返回 null。

---

## 4. Apifox 调试示例

### 4.1 场景 1：无副作用直通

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

返回关键字段：`status=DONE`，`traceCount=7`（完整 7 节点），`toolResults` 含 getRetailLogistics。

### 4.2 场景 3：高风险前置转人工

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

返回关键字段：`status=DONE`，`intentRiskLevel=HIGH`，`shouldEscalate=True`，`ticketInfo` 含 ticketNo/queueCode=RISK_ESCALATION，trace 只有 3 节点（intent_risk → ticket_escalation → final_answer）。

### 4.3 场景 2：中断恢复（手动构造验证）

由于本地模型 propose 不稳定，本场景通过手动构造 BLOCKED checkpoint 验证。详见总结文档 5.4 节。

恢复接口：http://localhost:18081/api/v1/cs/agent/chat-graph/resume

body：

```json
{ "tenantId": 1, "pendingActionId": 122 }
```

返回关键字段：`status=DONE`，trace 含 `approval_gate | RESUMED | 审批通过...` + 后续节点。

---

## 5. 推荐 Debug 顺序和断点

### 5.1 推荐 Debug 顺序

```text
1. 先跑场景 1（物流查询），在 start() 里看完整的图执行流程。
2. 在 buildGraph() 打断点，看图拓扑是怎么编译的。
3. 在每个节点处理器（executeIntentRisk/executeToolExecution/...）打断点，看状态如何流转。
4. 跑场景 3（高风险投诉），看条件边如何跳过中间节点。
5. 手动构造 BLOCKED checkpoint，调 resume，在 resumeAfterApproval 看恢复机制。
```

### 5.2 断点和观察变量

**断点 1：`start` 第 8 步（getState 后）**

观察变量：
- `snapshot.next()`：DONE 场景应该是 null（走到 END）；BLOCKED 场景应该是 "approval_gate"。
- `snapshot.state().trace()`：看节点执行轨迹。
- `snapshot.state().toolResults()`：看工具调用结果。

**断点 2：`executeToolExecution` 第 2 步（ChatClient.call 前后）**

观察变量：
- `state.allowedOrderNos()`：订单号白名单。
- `state.runId()`：图运行 ID（要传给工具上下文）。
- `customerAgentTools.snapshotToolResults()`：只读工具结果。
- `customerAgentActionTools.snapshotActionResults()`：动作提议（pendingActions）。

正常值：物流查询时 toolResults 有 1 条 getRetailLogistics，pendingActions 为空。

**断点 3：`resumeAfterApproval` 第 4 步（updateState 后）**

观察变量：
- `action.getAgentRunId()`：要恢复的 agent_run ID。
- `snapshot.next()`：恢复前应该是 "approval_gate"。
- `updatedConfig`：updateState 返回的新 config。
- 恢复后的 `finishedSnapshot.next()`：应该是 null（走到 END）。

**断点 4：`BusinessActionExecutor.triggerGraphResumeIfNeeded`**

观察变量：
- `resumeCallbackProvider.getIfAvailable()`：5.7 场景下非 null，5.6 场景下为 null。

### 5.3 预期响应字段

| 字段 | 含义 | 对应核心概念 |
|---|---|---|
| `status` | DONE/BLOCKED_ON_CONFIRM/FAILED | 图执行状态 |
| `runId` | agent_run ID | checkpoint 定位键 |
| `trace` | 节点执行轨迹 | 可审计回放 |
| `pendingActions` | 待确认动作 | ApprovalGate 中断时的产物 |
| `ticketInfo` | 工单信息 | TicketEscalation 产物 |
| `blockedAtNode` | 阻塞节点名 | interruptBefore 命中点 |
| `approvalResult` | 审批结果 | resume 时 updateState 注入 |

---

## 6. 阶段总流程图

```text
用户：「帮我查物流 RO-000001」
   │
   ▼
POST /api/v1/cs/agent/chat-graph
   │
   ▼
CustomerServiceAgentGraphService.start
   ├─ 校验租户/客户/会话
   ├─ IntentAnalysisService 前置意图识别
   ├─ 写用户消息 + 创建 agent_run
   ├─ compiledGraph.invoke(initialInput, config)
   │    │
   │    ▼ 图执行
   │    START → IntentRisk → (shouldEscalate?)
   │                ├─ false → ContextLoad → Plan → ToolExecution → (pendingActions?)
   │                │                                              ├─ 空 → RagAnswer → TicketEscalation → FinalAnswer → END
   │                │                                              └─ 非空 → [interruptBefore] ApprovalGate ← 暂停
   │                └─ true → TicketEscalation → FinalAnswer → END
   │
   ▼ invoke 返回
getState(config).next()?
   ├─ == ApprovalGate → markBlocked → 返回 BLOCKED_ON_CONFIRM + pendingActions
   └─ == null (END) → markFinished(DONE) → 返回 DONE + answer
   │
   ▼ [BLOCKED 场景] 用户调 /pending-actions/{id}/confirm（5.6 接口）
   │
   ▼
BusinessActionExecutor.approveAndExecute（5.6 三事务）
   ├─ advanceToApproved（REQUIRES_NEW）
   ├─ executeBusiness（REQUIRES_NEW）→ 业务 Service 执行
   ├─ recordSucceeded（REQUIRES_NEW）
   └─ triggerGraphResumeIfNeeded（5.7 新增）
        │
        ▼
AgentGraphResumeCallback.onActionSucceeded
   │
   ▼
CustomerServiceAgentGraphService.resumeAfterApproval
   ├─ 从 pendingActionId 反查 business_action.agent_run_id
   ├─ getState(config).next() == ApprovalGate? 确认
   ├─ updateState(config, approvalResult, ApprovalGate)  ← 假装 ApprovalGate 刚执行完
   ├─ markRunning(runId)
   ├─ invoke(null, updatedConfig)  ← 从 checkpoint 恢复
   │    │
   │    ▼ 图恢复执行
   │    ApprovalGate(已跳过) → RagAnswer → TicketEscalation → FinalAnswer → END
   │
   ▼
getState(config) → markFinished(DONE) → 返回 DONE + 最终 answer
```

---

## 7. 阅读完成自测题（带答案）

### 题 1：ApprovalGate 节点体为什么是空操作？

**答**：真正的「执行 pendingActions」发生在图外（BusinessActionExecutor 三事务隔离执行）。
ApprovalGate 只是作为 **interrupt 锚点**（interruptBefore 停在这里）和 **resume 时的 asNode 标记**（updateState 的第三个参数）。
如果节点体里调 BusinessActionExecutor，会和图的事务边界冲突，且无法表达「暂停等确认」。

### 题 2：resumeAfterApproval 怎么找到要恢复的图？

**答**：通过 `pendingActionId → business_action.agent_run_id → RunnableConfig(threadId=runId) → checkpoint`。
agent_run_id 是在 createPendingAction 时从 payload 的 _agentRunId 读入的（5.7 在 CustomerAgentActionTools 写入）。
非 AgentGraph 场景（5.6 /chat-with-actions）下 agent_run_id 为 null，resumeAfterApproval 直接返回不恢复。

### 题 3：updateState 的第三个参数 asNode 有什么作用？

**答**：`updateState(config, map, asNode)` 的第三个参数表示「假装 asNode 这个节点刚执行完」。
在 resumeAfterApproval 里 asNode=ApprovalGate，让图认为 ApprovalGate 已执行，
下一跳自然进入 RagAnswer，不会重新触发 interruptBefore(ApprovalGate)。
如果不传 asNode，updateState 只更新状态但不推进节点指针，invoke(null) 会重新卡在 ApprovalGate。

### 题 4：为什么 invoke(null, config) 能从 checkpoint 恢复？

**答**：传 null 作为 input 表示「不传新初始输入，从 checkpoint 状态继续」。
LangGraph4j 的 CompiledGraph 看到 null input 时，会从 RunnableConfig 的 threadId 对应的 checkpoint 链读取最新状态，
从中断点之后继续执行。checkpoint 已经通过 updateState 更新过（写入了 approvalResult），所以恢复时能看到审批结果。

### 题 5：BusinessActionExecutor 和 AgentGraphService 的循环依赖怎么解的？

**答**：用 AgentGraphResumeCallback 接口 + @Lazy ObjectProvider。
- 定义接口让 Executor 不直接依赖 AgentGraphService 具体类。
- @Lazy 让 Spring 在第一次使用时才创建代理，避免启动期循环依赖解析。
- ObjectProvider 是可选依赖，getIfAvailable() 在 5.6 场景（没有 AgentGraphService）返回 null，回调被跳过。

### 题 6：高风险投诉为什么只走 3 个节点而不是 7 个？

**答**：IntentRisk 节点识别到 shouldEscalate=true 后，条件边直接路由到 TicketEscalation，
跳过 ContextLoad/Plan/ToolExecution/ApprovalGate/RagAnswer。
这是安全设计：高风险投诉不让 AI 自主调工具或提议动作，直接转人工。

### 题 7：图的 checkpoint 存在哪里？为什么不清空？

**答**：存在 agent_run.messages_snapshot（JSONB 字段），通过 AbstractCheckpointSaver 适配。
和 workflow 包不同的是，5.7 的 releaseCheckpoints 不清空 checkpoint（保留用于审计回放）。
threadId↔runId 是唯一的 checkpoint 定位键，保证不同请求不会串。

### 题 8：为什么 PlanNode 降级为规则而不是用 LLM？

**答**：本地 Qwen 9B 模型对复杂意图的工具选择本身就不稳定，再加一层 PlanNode LLM 调用会放大不稳定性。
PlanNode 降级为规则判断（needRag + 订单号白名单），把"规划"作为审计记录留在 trace 里，但不影响工具选择。
真正的工具选择仍由 ToolExecution 节点的 ChatClient ToolCallingAdvisor 自主决定。
接入更大模型后可以升级 PlanNode 为真正的 LLM 规划。
