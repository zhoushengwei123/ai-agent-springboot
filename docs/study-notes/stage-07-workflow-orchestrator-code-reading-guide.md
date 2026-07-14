# 第七阶段代码阅读指南：Workflow Orchestrator（LangGraph4j）

阅读时间：约 120-150 分钟  
阅读方法：按一次 `POST /api/v2/workflow/order-refund` 的真实执行顺序读，再看 `confirm` 恢复链路。

---

## 1. 阅读前整体认知

这一阶段有 **四条线**：

```text
第一条线：启动工作流
  /api/v2/workflow/order-refund
    -> OrderRefundWorkflowController
    -> OrderRefundWorkflowService.start()
    -> StateGraph.invoke()

第二条线：图内节点执行
  query_order
    -> ToolFacade.queryOrder()
  query_refund_policy
    -> ToolFacade.queryRefundPolicyKnowledge()
  evaluate_eligibility
    -> LlmService.decideEligibility()
  ... -> summarize_result

第三条线：审批阻断
  StateGraph 运行到 send_notification 前
    -> interruptBefore("send_notification")
    -> OrderRefundWorkflowService.buildBlockedResponse()
    -> PendingActionService.createPendingForRun()

第四条线：确认后恢复
  /api/v2/workflow/order-refund/{pendingActionId}/confirm
    -> PendingActionService.confirm()
    -> OrderRefundWorkflowService.resumeAfterApproval()
    -> updateState(..., asNode="send_notification")
    -> summarize_result
```

一句话先记住：

```text
LangGraph4j 管主流程
Spring AI ChatClient 管局部智能
pending_action 管人工审批
agent_run 管 checkpoint 总账
```

---

## 2. 基础知识

### 知识点 1：什么是 StateGraph

最朴素地理解：

```text
StateGraph = 带状态的有向图
```

它包含三样东西：

1. **节点（Node）**
   - 做一步具体工作
   - 例如“查订单”“查规则”“总结结果”

2. **边（Edge）**
   - 决定下一步去哪
   - 可以是固定边，也可以是条件边

3. **状态（State）**
   - 所有节点共享的一份上下文
   - 例如 `orderInfo`、`refundDecision`、`steps`

第七阶段你要把它和 ReAct 区分开：

```text
ReAct:
  模型自己决定下一步干什么

Workflow:
  后端显式规定节点顺序和分支
```

### 知识点 2：什么是 interruptBefore

LangGraph4j 的 `interruptBefore("send_notification")` 意思是：

```text
图已经知道“下一步要去 send_notification”
但真正进入这个节点之前，先暂停并落 checkpoint
```

这非常适合高风险动作：

- 发通知
- 退款
- 改订单状态

因为这些动作不应该直接在图里同步执行完。

### 知识点 3：为什么恢复时要 `updateState(..., asNode="send_notification")`

这是第七阶段最核心的恢复技巧。

场景：

```text
图在 send_notification 前暂停
用户确认
图外真实执行 sendNotification 工具
```

如果恢复时直接 `invoke(resume)`，图还是会尝试进入 `send_notification`。

但真实动作已经在图外执行过了，所以正确做法是：

```text
1. 把通知执行结果写回 state
2. 指定 asNode="send_notification"
3. 让 LangGraph4j 直接从 send_notification 的“后继边”继续
```

这样就能：

- 不重复执行动作
- 保留完整状态机语义

---

## 3. 按执行顺序逐文件精读

## 文件 1：pom.xml

**位置**：`pom.xml`

**作用**：引入第七阶段的 Workflow 内核依赖。

**关键代码块**：

```xml
<langgraph4j.version>1.8.20</langgraph4j.version>

<dependency>
    <groupId>org.bsc.langgraph4j</groupId>
    <artifactId>langgraph4j-core</artifactId>
    <version>${langgraph4j.version}</version>
</dependency>
```

**逐行讲解**：

- `langgraph4j.version` 单独提成属性：
  - 后续升级时只改一处
  - 文档里也能明确说明“这一阶段依赖了什么版本”

- 只引 `langgraph4j-core`：
  - 因为本阶段重点是 `StateGraph / CompileConfig / Checkpoint`
  - 节点内部 LLM 已经有 Spring AI `ChatClient`

**和其它文件的关系**：

- 后面 `OrderRefundWorkflowService` 直接用 `StateGraph`
- `OrderRefundWorkflowCheckpointSaver` 直接实现 LangGraph4j 的 saver 协议

---

## 文件 2：InternalOrderResponse.java + InternalOrderController.java

**位置**：

- `src/main/java/com/example/aiagent/dto/InternalOrderResponse.java`
- `src/main/java/com/example/aiagent/controller/InternalOrderController.java`

**作用**：给第七阶段补足“订单 -> customerId -> queryUserById”这条业务链。

**关键代码块**：

```java
public record InternalOrderResponse(
        boolean found,
        String orderNo,
        Long customerId,
        String status,
        String statusText,
        ...
) {
}
```

```java
"O1001",
new InternalOrderResponse(
        true,
        "O1001",
        1L,
        "DELIVERED",
        "已签收，仍在 7 天无理由退款窗口内",
        ...
),
"O1002",
new InternalOrderResponse(
        true,
        "O1002",
        2L,
        "DELIVERED",
        "已签收，超过 7 天无理由退款窗口",
        ...
)
```

**逐块讲解**：

- `customerId` 是第七阶段必须补的字段  
  否则流程第 4 步 `queryUserById(customerId)` 没有输入来源。

- `O1001` / `O1002` 的设计是刻意的：
  - `O1001`：可退款
  - `O1002`：不可退款

这样单测和真实联调都能稳定覆盖两个分支。

**和其它文件的关系**：

- `QueryOrderStatusTool` / `SpringAiTools.queryOrderStatus()` 会把 `customerId` 继续透给 Workflow

---

## 文件 3：SendNotificationTool.java + SpringAiTools.java

**位置**：

- `src/main/java/com/example/aiagent/tool/SendNotificationTool.java`
- `src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java`

**作用**：让第七阶段能发送“退款通过通知”，而不是只支持发货/签收通知。

**关键代码块**：

```java
private static final Set<String> ALLOWED_TEMPLATE_CODES = Set.of(
        "ORDER_SHIPPED",
        "ORDER_DELIVERED",
        "ORDER_REFUND_APPROVED",
        "GENERAL_NOTICE"
);
```

**为什么这一步不能省**：

- 第七阶段准备的通知方案会固定产出 `ORDER_REFUND_APPROVED`
- 如果工具白名单不放开，审批通过后真实执行工具会被后端自己拦掉

这正好体现一个重要原则：

```text
Prompt / LLM 输出不是系统真相
后端白名单才是真正边界
```

---

## 文件 4：OrderRefundWorkflowRequest.java / Response.java / WorkflowStepTrace.java

**位置**：

- `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowRequest.java`
- `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowResponse.java`
- `src/main/java/com/example/aiagent/springai/workflow/dto/WorkflowStepTrace.java`

**作用**：定义第七阶段对外契约和节点状态模型。

### 代码块 1：请求体

```java
public record OrderRefundWorkflowRequest(
        String conversationId,
        @NotBlank(message = "orderNo 不能为空")
        String orderNo,
        String userMessage
) {
}
```

**为什么同时保留 `orderNo` 和 `userMessage`**：

- `orderNo`：给 Workflow 固定输入，避免“订单号抽取”也交给模型
- `userMessage`：保留原始语境，给局部 LLM 节点参考

### 代码块 2：响应体

```java
public record OrderRefundWorkflowResponse(
        String conversationId,
        Long runId,
        String answer,
        String status,
        boolean finished,
        boolean requiresConfirmation,
        Long pendingActionId,
        List<WorkflowStepTrace> steps
) {
}
```

这和第 5/6 阶段 `SpringAiAgentResponse` 不同：

- 第 5/6 阶段关注 ReAct trace
- 第 7 阶段关注节点状态

### 代码块 3：步骤快照

```java
public record WorkflowStepTrace(
        String stepCode,
        String stepName,
        String status,
        String summary
) {
}
```

这里的 `status` 才是第七阶段验收重点：

```text
PENDING / COMPLETED / SKIPPED / BLOCKED / FAILED
```

---

## 文件 5：OrderRefundWorkflowState.java

**位置**：`src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowState.java`

**作用**：把 LangGraph4j 的状态字段收口成一个可读类。

**关键代码块**：

```java
public static final String ORDER_INFO = "orderInfo";
public static final String REFUND_POLICY = "refundPolicy";
public static final String REFUND_DECISION = "refundDecision";
public static final String CUSTOMER_INFO = "customerInfo";
public static final String NOTIFICATION_PLAN = "notificationPlan";
public static final String FINAL_REPLY = "finalReply";
public static final String STEPS = "steps";
```

```java
public class OrderRefundWorkflowState extends AgentState {
    public OrderRefundWorkflowState(Map<String, Object> initData) {
        super(initData);
    }
}
```

**逐块讲解**：

- `AgentState` 本质还是 `Map<String,Object>`
- 这里没有绕开框架，而是把散落的 key 收拢到一个地方

为什么这么做重要：

- 读 `OrderRefundWorkflowService` 时，你能马上分清哪些字段是 Graph 状态
- 以后要改 checkpoint 结构，也只需要从这一个类入手排查

---

## 文件 6：知识源文件 + OrderRefundWorkflowToolFacade.java

**位置**：

- `docs/knowledge-base/after-sales-refund-policy.md`
- `docs/knowledge-base/refund-notification-template.md`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowToolFacade.java`

**作用**：

1. 前两份 Markdown 是这次真实写入 PostgreSQL 的售后知识源文件
2. `ToolFacade` 屏蔽工具调用和 JSON 解析细节

**关键代码块**：

```java
public Map<String, Object> queryOrder(String orderNo) {
    return readJson(springAiTools.queryOrderStatus(orderNo));
}
```

```java
public Map<String, Object> queryRefundPolicyKnowledge() {
    return readJson(springAiTools.queryKnowledge(
            "订单退款规则 7天无理由退款 退款条件 是否能退款", 3));
}
```

```java
public Map<String, Object> queryNotificationTemplateKnowledge() {
    return readJson(springAiTools.queryKnowledge(
            "退款通过通知模板 ORDER_REFUND_APPROVED 客户通知 站内信模板", 3));
}
```

**逐块讲解**：

- 这次已经不再依赖代码 fallback  
  真正的售后知识来自：
  - `after-sales-refund-policy.md`
  - `refund-notification-template.md`

- 这两份文件通过 `/api/knowledge/upload` 走现有上传链路：

```text
Markdown 文件
  -> Tika 解析
  -> 文本清洗
  -> 切分成 chunk
  -> Embedding
  -> knowledge_document / knowledge_chunk
```

- `SpringAiTools` 返回的是 JSON 字符串  
  Workflow 节点更适合拿 `Map<String,Object>` 继续流转

- 检索词故意不是极短关键词，而是更接近真实业务表达：
  - `订单退款规则 7天无理由退款 退款条件 是否能退款`
  - `退款通过通知模板 ORDER_REFUND_APPROVED 客户通知 站内信模板`

为什么要这么写：

- 这能同时照顾向量召回和 BM25 关键词召回
- 比单独搜“退款规则”更稳定
- 更符合真实线上里“工具层会帮上层拼业务检索词”的习惯

**和其它文件的关系**：

- `OrderRefundWorkflowService` 的节点直接依赖这个门面
- 这样 Service 不用自己反复写 `objectMapper.readValue(...)`

---

## 文件 7：OrderRefundWorkflowLlmService.java

**位置**：`src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowLlmService.java`

**作用**：收口所有“局部智能节点”。

### 代码块 1：退款资格判断

```java
String content = chatClient.prompt()
        .system(buildEligibilitySystemPrompt())
        .user(buildEligibilityUserPrompt(userMessage, orderInfo, refundPolicyKnowledge))
        .call()
        .content();
```

**为什么单独建服务，不把这段直接写进 WorkflowService**：

- 第七阶段要刻意突出“流程控制”和“局部智能”两层边界
- 单测里也能直接 mock 这个服务，避免真的依赖模型

### 代码块 2：通知方案生成

```java
public OrderRefundNotificationPlan buildNotificationPlan(...)
```

它只负责一件事：

```text
把退款结论 + 客户信息 + 模板知识
变成一份结构化通知方案
```

### 代码块 3：结果总结

```java
public String summarizeResult(OrderRefundWorkflowState state)
```

注意这里用的是整个 `state`，不是零散参数。

原因：

- 总结节点是流程末尾
- 它最适合直接读“完整上下文状态”

---

## 文件 8：OrderRefundWorkflowCheckpointStore.java

**位置**：`src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointStore.java`

**作用**：把 LangGraph4j checkpoint 和 `agent_run` 做双向转换。

### 代码块 1：读 checkpoint

```java
List<Map<String, Object>> rawList = objectMapper.readValue(
        entity.getMessagesSnapshot(),
        new TypeReference<List<Map<String, Object>>>() {}
);
```

### 代码块 2：写 checkpoint

```java
raw.put("id", checkpoint.getId());
raw.put("nodeId", checkpoint.getNodeId());
raw.put("nextNodeId", checkpoint.getNextNodeId());
raw.put("state", checkpoint.getState());
```

**逐块讲解**：

- LangGraph4j 的 `Checkpoint` 没有直接给你数据库表
- 它只约定了最小信息：`id / nodeId / nextNodeId / state`

所以这里本质是在做一个协议映射：

```text
LangGraph4j Checkpoint
  <-> JSON array
  <-> agent_run.messages_snapshot
```

### 代码块 3：步骤快照单独存

```java
entity.setStepsSnapshot(objectMapper.writeValueAsString(steps));
```

为什么 `steps` 不和 checkpoint state 混在一起当“唯一真相”：

- checkpoint 是给图恢复用
- `steps_snapshot` 是给人看、给接口返回、给 debug 用

两者用途不同，分字段更清楚。

---

## 文件 9：OrderRefundWorkflowCheckpointSaver.java

**位置**：`src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointSaver.java`

**作用**：真正接到 LangGraph4j 的 `BaseCheckpointSaver` 扩展点上。

**关键代码块**：

```java
protected LinkedList<Checkpoint> loadCheckpoints(RunnableConfig config) {
    return checkpointStore.loadCheckpoints(resolveRunId(config));
}
```

```java
private Long resolveRunId(RunnableConfig config) {
    String threadId = threadId(config);
    return Long.parseLong(threadId);
}
```

**重点理解**：

- LangGraph4j 只认识 `threadId`
- 我们这里把 `threadId` 直接约定成 `agent_run.id`

所以：

```text
RunnableConfig.threadId
  -> agent_run.id
  -> 唯一定位这一条 Workflow 运行实例
```

这就是第七阶段“框架概念”落到“现有业务表”的关键桥接。

---

## 文件 10：OrderRefundWorkflowService.java

**位置**：`src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowService.java`

这是整阶段最重要的文件。

### 代码块 1：构造器里编译图

```java
this.compiledGraph = buildGraph(checkpointSaver, agentProperties.getMaxIterations());
```

为什么在构造器编译一次：

- 图定义是稳定的，不需要每个请求重建
- 运行时每个请求只换 `RunnableConfig.threadId`

### 代码块 2：`start()`

```java
compiledGraph.invoke(buildInitialInput(...), config);
StateSnapshot<OrderRefundWorkflowState> snapshot = compiledGraph.getState(config);
if (STEP_SEND_NOTIFICATION.equals(snapshot.next())) {
    return buildBlockedResponse(...);
}
return finishRunFromSnapshot(...);
```

**逐步讲解**：

1. 先建会话、写 user 消息、创建 `agent_run`
2. `invoke(...)` 真正让图跑起来
3. 跑完后不急着看“有没有返回文本”，先看 checkpoint 的 `next()`
4. 如果下一节点是 `send_notification`，说明命中了审批阻断
5. 否则就是自然完成

这里最值得学的是：

```text
Workflow 的“是否完成”
不是看模型说没说 Done
而是看图当前停在哪个节点
```

### 代码块 3：`buildGraph()`

```java
graph.addNode(STEP_QUERY_ORDER, AsyncNodeAction.node_async(...));
graph.addNode(STEP_QUERY_POLICY, AsyncNodeAction.node_async(...));
graph.addNode(STEP_EVALUATE, AsyncNodeAction.node_async(...));
graph.addConditionalEdges(...);
...
graph.compile(CompileConfig.builder()
        .checkpointSaver(checkpointSaver)
        .interruptBefore(STEP_SEND_NOTIFICATION)
        .graphId("order-refund-workflow")
        .build());
```

**为什么节点都包成 `AsyncNodeAction.node_async(...)`**：

- LangGraph4j 的节点签名是异步版
- 我们当前业务逻辑仍然是同步实现
- `node_async(...)` 正好做“同步逻辑 -> CompletableFuture”的轻量适配

### 代码块 3.1：为什么 `query_refund_policy` / `query_notification_template` 现在是真检索

当前版不是：

```text
查不到 -> 代码补一段 fallback 文本
```

而是：

```text
查售后知识文档
-> 命中真实 knowledge_chunk
-> 把 chunk 内容交给后续判断/通知节点
```

所以第七阶段现在真正依赖数据库里的知识，而不是靠 Workflow 代码里硬编码规则。

### 代码块 4：退款资格条件边

```java
graph.addConditionalEdges(
        STEP_EVALUATE,
        AsyncEdgeAction.edge_async(state -> {
            Map<String, Object> decision = state.map(OrderRefundWorkflowState.REFUND_DECISION);
            return Boolean.TRUE.equals(decision.get("eligible")) ? "eligible" : "ineligible";
        }),
        Map.of(
                "eligible", STEP_QUERY_CUSTOMER,
                "ineligible", STEP_SUMMARIZE
        )
);
```

这是第七阶段最直观的“图编排”体现。

重点：

- 判断逻辑不写在 prompt 里
- 分支路由由后端状态机显式控制

### 代码块 5：`buildBlockedResponse()`

```java
PendingActionEntity pendingAction = pendingActionService.createPendingForRun(...);

compiledGraph.updateState(config, Map.of(
        OrderRefundWorkflowState.PENDING_ACTION_ID, pendingAction.getId(),
        OrderRefundWorkflowState.STEPS, toRawStepList(steps)
));
```

**为什么这里不是直接 `markBlockedOnConfirm()` 就完了，还要 `updateState()`**：

- `pendingActionId` 也是 Workflow 状态的一部分
- 下次恢复时，如果 checkpoint 里没有它，状态就不完整

所以阻断时要做两件事：

1. 业务总账：`agent_run.status = BLOCKED_ON_CONFIRM`
2. 图状态：把 `pendingActionId` 和 `send_notification=BLOCKED` 写回 checkpoint

### 代码块 6：`resumeAfterApproval()`

```java
RunnableConfig updatedConfig = compiledGraph.updateState(
        config,
        Map.of(
                OrderRefundWorkflowState.NOTIFICATION_RESULT, readJsonObject(observation),
                OrderRefundWorkflowState.STEPS, toRawStepList(steps)
        ),
        STEP_SEND_NOTIFICATION
);

compiledGraph.invoke((Map<String, Object>) null, updatedConfig);
```

这是整个恢复链路最核心的代码。

**逐块讲解**：

- `observation` 是图外真实执行 `sendNotification` 的结果
- 先把它写回状态
- 再指定 `asNode = STEP_SEND_NOTIFICATION`

这会让 LangGraph4j 做一件很关键的事：

```text
不再执行 send_notification 节点本身
而是直接按它的后继边推进到 summarize_result
```

这就是“图内暂停，图外执行，图内恢复”的标准姿势。

### 代码块 7：`finishRunFromSnapshot()`

```java
String finalReply = state.finalReply();
agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, finalReply, null);
conversationService.addMessage(conversationId, "assistant", finalReply);
```

这一步把 LangGraph 状态真正落到项目既有业务表里：

- `agent_run.final_answer`
- `chat_message`

也就是说：

```text
图状态机跑完
-> 最终还是要翻译回你项目自己的业务总账
```

---

## 文件 11：PendingActionService.java

**位置**：`src/main/java/com/example/aiagent/service/PendingActionService.java`

**作用**：第七阶段对第六阶段恢复分发逻辑的扩展。

**关键代码块**：

```java
if (isWorkflowSnapshot(run.getMessagesSnapshot())) {
    orderRefundWorkflowService.resumeAfterApproval(
            entity.getAgentRunId(),
            entity.getToolCallId(),
            entity.getToolName(),
            observation
    );
    return;
}
```

```java
return first.has("nodeId") && first.has("nextNodeId") && first.has("state");
```

**逐块讲解**：

- 前 6 阶段这里只有两条恢复链：
  - 手写 ReAct
  - Spring AI Advisor

- 第七阶段加上第三条：
  - Workflow checkpoint

为什么仍然不加数据库 `engine_type` 字段：

- 当前最小改动策略是“看 JSON 形状分发”
- Workflow checkpoint 的第一层对象天然就有 `nodeId / nextNodeId / state`

这让 `pending_action` 仍然不必改表。

---

## 文件 12：RerankService.java

**位置**：`src/main/java/com/example/aiagent/service/rerank/RerankService.java`

**作用**：给第七阶段真实知识库检索补一个线上级空结果保护。

**关键代码块**：

```java
if (ranked.isEmpty() && !candidates.isEmpty()) {
    usedProvider = usedProvider + "(empty-fallback)";
    ranked = sortByOriginalScore(candidates, topK);
}
```

**为什么第七阶段要关心这个文件**：

Workflow 调 `queryKnowledge` 时，走的不是裸向量检索，而是：

```text
向量召回
-> 关键词召回
-> RRF 融合
-> Rerank 精排
```

问题在于：

- 售后知识已经真实入库
- RRF 也已经召回到了真实退款 chunk
- 但本地 `llm-judge` 对中文制度类内容打分偏保守

于是会出现一种非常糟糕的线上现象：

```text
trace 里明明看到候选命中了
-> 最终 topResults 却被全部过滤空
-> 上层误以为知识库没有内容
```

这次加的保护就是为了解这个问题：

- 不伪造新知识
- 不回到 Workflow 硬编码 fallback
- 只是把**同一批真实召回候选**按原始 RRF 顺序返还

这是典型的 production fail-open 思路。

---

## 4. 阶段总流程图

```text
POST /api/v2/workflow/order-refund
  -> OrderRefundWorkflowController.start()
  -> OrderRefundWorkflowService.start()
     -> ConversationService.resolveConversationId()
     -> ConversationService.addMessage(user)
     -> AgentRunService.createRun()
     -> CompiledGraph.invoke(initialInput, threadId=runId)
        -> query_order
           -> ToolFacade.queryOrder()
        -> query_refund_policy
           -> ToolFacade.queryRefundPolicyKnowledge()
        -> evaluate_eligibility
           -> LlmService.decideEligibility()
        -> conditional edge
           -> eligible   -> query_customer
                        -> query_notification_template
                        -> prepare_notification
                        -> interruptBefore(send_notification)
                        -> buildBlockedResponse()
                        -> PendingActionService.createPendingForRun()
                        -> agent_run = BLOCKED_ON_CONFIRM
           -> ineligible -> summarize_result
                        -> LlmService.summarizeResult()
                        -> agent_run = DONE
                        -> ConversationService.addMessage(assistant)

POST /api/v2/workflow/order-refund/{pendingActionId}/confirm
  -> OrderRefundWorkflowController.confirm()
  -> PendingActionService.confirm()
     -> ToolRegistry.execute(sendNotification)
     -> resumeLinkedRun()
        -> OrderRefundWorkflowService.resumeAfterApproval()
           -> compiledGraph.updateState(asNode="send_notification")
           -> compiledGraph.invoke(resume)
           -> summarize_result
           -> agent_run = DONE
           -> ConversationService.addMessage(assistant)
```

---

## 5. 阅读完成自测题（带答案）

### 1. 为什么第七阶段不能继续只靠 Advisor 链？

答：因为 Advisor 更适合线性前后置增强，不擅长显式分支和 checkpoint 状态机。退款流程有固定步骤、固定分支、固定审批点，更适合 `StateGraph`。

### 2. `interruptBefore("send_notification")` 暂停时，图停在“哪里”？

答：图已经算出了“下一步要去 `send_notification`”，但真正进入该节点前暂停。checkpoint 里保存的是上一个已完成节点和 `nextNodeId=send_notification`。

### 3. 为什么恢复时不能直接再次 `invoke(resume)`？

答：因为真实通知已经在图外执行过了，直接 resume 会再次尝试进入 `send_notification`。必须先 `updateState(..., asNode="send_notification")`，把结果写回状态并跳过该动作节点。

### 4. 为什么 `pendingActionId` 也要写回 checkpoint state？

答：因为它属于这次 Workflow 的运行状态。只改数据库状态、不改图状态，会让恢复时的上下文不完整。

### 5. `agent_run.messages_snapshot` 在第七阶段存的是什么？

答：不是消息数组，而是 LangGraph4j checkpoint 数组。里面至少包含 `id / nodeId / nextNodeId / state`。

### 6. 第七阶段里，哪些步骤属于“Agent 负责”，哪些属于“Workflow 负责”？

答：

- Workflow 负责：查订单、查规则、路由分支、审批阻断、恢复推进
- Agent / ChatClient 负责：退款资格判断、通知方案生成、结果总结

### 7. 为什么现在不再需要 `ToolFacade` 里的退款知识 fallback？

答：因为这次已经把退款规则和通知模板作为真实 Markdown 文档通过上传链路写进 PostgreSQL，并且检索接口已经能返回这些文档对应的 chunk。现在依赖的是数据库里的真实知识，不是 Workflow 代码里的硬编码兜底。

### 8. `PendingActionService` 怎么知道当前要恢复哪套引擎？

答：看 `agent_run.messages_snapshot` 的 JSON 形状：

- 有 `messageType`：Spring AI Advisor
- 有 `nodeId / nextNodeId / state`：Workflow
- 都不是：回退到手写 ReAct

### 9. 为什么还要给 Rerank 加“空结果回退”？

答：因为本地 `llm-judge` 精排对中文制度类文本打分偏保守，可能把已经召回到的真实相关 chunk 全部过滤空。线上不能把这种“精排过严”直接暴露成 `found=false`，所以要回退到原始 RRF 结果。
