# 第九阶段代码阅读指南：Multi-Agent（最小 supervisor 模式）

阅读时间：约 100-140 分钟  
阅读方法：先用 `/api/v2/multi-agent/supervisor` 看第九阶段的最小入口，再按 `Controller -> Service -> StateGraph -> LLM/Tool worker -> trace/checkpoint` 的顺序读。

---

## 1. 阅读前整体认知

这一阶段只有 **一条主线**，但里面有两层循环：

```text
第一层：HTTP 调用主线
  /api/v2/multi-agent/supervisor
    -> MultiAgentSupervisorController
    -> MultiAgentSupervisorService.run()

第二层：LangGraph4j supervisor 协作回环
  supervisor
    -> planner / retriever / tool / reviewer
    -> supervisor
    -> ...
    -> finish
```

先记住一句话：

```text
第九阶段的重点不是“多个 agent 一起聊天”，
而是“supervisor 如何把多 agent 的协作约束住”。
```

所以读代码时，重点不要放在“哪个 prompt 写得更花”，而要放在：

1. 共享状态怎么定义
2. supervisor 每轮怎么做路由和刹车
3. worker 的职责边界怎么限制
4. trace / checkpoint 怎么落回 `agent_run`

---

## 2. 基础知识

### 知识点 1：什么是 supervisor 模式

最朴素地理解：

```text
不是 5 个 agent 自由聊天，
而是 1 个总控 supervisor 负责：
  - 决定下一步交给谁
  - 决定什么时候结束
  - 决定什么时候强制刹车
```

worker 只做局部小事：

- Planner：拆任务
- Retriever：查知识
- Tool：补业务事实
- Reviewer：复核并尝试收口

### 知识点 2：为什么 Multi-Agent 比 Workflow 更难控

因为 Workflow 的路径是你在后端写死的：

```text
A -> B -> C -> D
```

而 Multi-Agent 的路径是动态决定的：

```text
Supervisor 每轮判断下一步交给谁
```

这会带来几个直接后果：

1. 路径更难预测
2. token 成本更容易膨胀
3. debug 时必须有 trace
4. 必须有强约束，否则会无限回环

### 知识点 3：为什么第九阶段还要继续用 LangGraph4j

因为 LangGraph4j 能把“多 Agent 协作回环”也变成显式状态图。

第九阶段虽然不再是第七阶段那种稳定业务流程，但依然有两个核心需要图来保证：

1. checkpoint / 恢复
2. 显式状态机

如果不用图，Multi-Agent 很容易退化成“递归调用几个 Service”。

### 知识点 4：为什么第九阶段只实现最小闭环

因为本阶段学习目标不是做一个“很强的群体智能系统”，而是：

```text
理解多 Agent 的适用边界和治理手段
```

所以当前实现故意做了这些收缩：

- 只有一个共享业务场景：订单退款分析
- ToolAgent 只允许查订单/查用户
- 没把动作型工具审批再套进来
- 最多 4 轮协作
- 估算 token 成本到上限就停

这不是“功能少”，而是刻意避免学习重点跑偏。

---

## 2.5 Apifox 调试入口

建议你按下面顺序调：

```text
第一步：POST /api/v2/multi-agent/supervisor
  先看最小 supervisor 主链路

第二步：打断点看 supervisor 如何路由

第三步：看 trace 如何回传到接口响应
```

### 接口：启动最小 supervisor 协作

**接口**：`POST /api/v2/multi-agent/supervisor`

**请求 body**：

```json
{
  "conversationId": null,
  "orderNo": "O1001",
  "userMessage": "帮我分析订单 O1001 当前是否满足退款条件，并给出处理建议。"
}
```

**预期响应关键字段**：

```json
{
  "conversationId": "...",
  "runId": 123,
  "answer": "...",
  "status": "DONE",
  "finished": true,
  "collaborationRounds": 5,
  "estimatedTokenCost": 2000,
  "finalAgent": "REVIEWER",
  "agentWhitelist": {
    "SUPERVISOR": ["route-only"],
    "PLANNER": ["plan-task-only"],
    "RETRIEVER": ["queryKnowledge"],
    "TOOL": ["queryOrderStatus", "queryUserById"],
    "REVIEWER": ["review-and-finalize"]
  },
  "trace": [
    {
      "round": 1,
      "actor": "SUPERVISOR",
      "action": "route-to-planner",
      "summary": "..."
    }
  ]
}
```

### 推荐断点

1. `MultiAgentSupervisorController.run()`
2. `MultiAgentSupervisorService.run()`
3. `MultiAgentSupervisorService.buildGraph()` 里 `NODE_SUPERVISOR`
4. `MultiAgentLlmService.decideNextAgent()`
5. `MultiAgentToolFacade.queryOrder()` / `queryRefundKnowledge()`
6. `MultiAgentLlmService.reviewAndSummarize()`
7. `MultiAgentSupervisorService.finishRun()`

### 每个断点重点看什么变量

在 `MultiAgentSupervisorService.run()` 看：

```text
normalizedOrderNo = "O1001"
userMessage = 原始用户话术
conversationId = 新建或复用后的会话 ID
run.id = 当前 agent_run 主键
```

在 supervisor 节点看：

```text
state.currentRound()
state.maxCollaborationRounds()
state.estimatedTokens()
state.maxTokenBudget()
state.finalAnswer()
nextAgent
```

在 Planner 节点看：

```text
plan.objective
plan.tasks
```

在 Retriever 节点看：

```text
retrieval.found
retrieval.results
```

在 Tool 节点看：

```text
orderInfo.found
orderInfo.customerId
toolInfo.customerInfo
```

在 Reviewer 节点看：

```text
review.approved
review.reason
review.finalAnswer
```

在 `finishRun()` 看：

```text
trace.size()
finalAnswer
state.finalAgent()
state.estimatedTokens()
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：MultiAgentSupervisorController.java

**位置**：`src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorController.java`

**作用**：第九阶段 HTTP 入口。

**关键代码块**：

```java
@RestController
@RequestMapping("/api/v2/multi-agent")
public class MultiAgentSupervisorController {

    @PostMapping("/supervisor")
    public MultiAgentSupervisorResponse run(@Valid @RequestBody MultiAgentSupervisorRequest request) {
        return multiAgentSupervisorService.run(request);
    }
}
```

**逐块讲解**：

- 路径单独放在 `/api/v2/multi-agent`
  - 避免和第六阶段 Agent、第七阶段 Workflow 混淆
- Controller 不做任何编排
  - 第九阶段所有重点都在 Service 层和 StateGraph 里

你可以把这个类理解成：

```text
“让第九阶段有一个独立、可调试、可回放的实验入口”
```

---

## 文件 2：MultiAgentSupervisorRequest.java / Response.java / TraceStep.java

**位置**：

- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorRequest.java`
- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorResponse.java`
- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentTraceStep.java`

### 代码块 1：为什么请求体同时保留 `orderNo` 和 `userMessage`

```java
public record MultiAgentSupervisorRequest(
        String conversationId,
        @NotBlank String orderNo,
        String userMessage
) {
}
```

这和第七阶段的设计一脉相承：

- `orderNo`
  - 给主流程一个确定性主键
- `userMessage`
  - 保留用户原始语境，供 planner / reviewer 参考

这样做的目的，是不把“从自然语言里抽订单号”也掺进第九阶段重点。

### 代码块 2：响应里为什么要直接暴露 `agentWhitelist` 和 `trace`

```java
public record MultiAgentSupervisorResponse(
        ...,
        Map<String, List<String>> agentWhitelist,
        List<MultiAgentTraceStep> trace
) {
}
```

因为第九阶段的核心不是只要一个最终 answer，而是要能看清：

1. 每个 agent 被允许干什么
2. 实际每一轮做了什么

如果只返回最终答案，第九阶段就退化成“又一个聊天接口”，学习价值会大打折扣。

---

## 文件 3：MultiAgentSupervisorState.java

**位置**：`src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorState.java`

这是第九阶段最重要的共享状态定义。

### 代码块 1：为什么要集中定义这些 key

```java
public static final String CURRENT_ROUND = "currentRound";
public static final String ESTIMATED_TOKENS = "estimatedTokens";
public static final String NEXT_AGENT = "nextAgent";
public static final String FINAL_AGENT = "finalAgent";
public static final String FINAL_ANSWER = "finalAnswer";
```

它们分别对应：

- `CURRENT_ROUND`
  - 第几轮协作
- `ESTIMATED_TOKENS`
  - 当前粗略成本
- `NEXT_AGENT`
  - supervisor 刚刚决定的下一跳
- `FINAL_AGENT`
  - 最终答案是谁收口的
- `FINAL_ANSWER`
  - 当前是否已形成最终答案

这些字段都不是“随便起个名字”。

它们共同表达了第九阶段的治理边界：

```text
轮数可控
成本可控
下一跳可追踪
最终出口明确
```

### 代码块 2：为什么 worker 产出都写回同一份状态

```java
public static final String PLAN_INFO = "planInfo";
public static final String ORDER_INFO = "orderInfo";
public static final String RETRIEVAL_INFO = "retrievalInfo";
public static final String TOOL_INFO = "toolInfo";
public static final String REVIEW_INFO = "reviewInfo";
```

这说明第九阶段不是“多个 agent 私聊”，而是：

```text
所有 worker 都在往同一个共享白板写结果
supervisor 每轮都基于这块白板做下一跳决策
```

这正是多 Agent 想可控时最推荐的工程形态。

---

## 文件 4：MultiAgentCheckpointStore.java / MultiAgentCheckpointSaver.java

**位置**：

- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointStore.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointSaver.java`

### 代码块 1：为什么第九阶段继续复用 `agent_run`

```java
entity.setMessagesSnapshot(...)
entity.setStepsSnapshot(...)
```

这里的分工和第七阶段类似：

- `messagesSnapshot`
  - 保存 LangGraph4j checkpoint 列表
- `stepsSnapshot`
  - 保存多 Agent trace

重点不是“字段名长什么样”，而是理解：

```text
第九阶段没有另起一套数据库总账
而是把 multi-agent 也塞回了统一 run 账本
```

### 代码块 2：`threadId -> runId` 映射为什么单独收口

```java
private Long resolveRunId(RunnableConfig config) {
    String threadId = threadId(config);
    return Long.parseLong(threadId);
}
```

这是整个 “LangGraph4j 图线程 <-> 项目总账” 的唯一映射入口。

如果这里都不收口，后面每个节点都去各自解析，会非常混乱。

---

## 文件 5：MultiAgentToolFacade.java

**位置**：`src/main/java/com/example/aiagent/springai/multiagent/MultiAgentToolFacade.java`

### 代码块 1：为什么门面只暴露语义动作

```java
public Map<String, Object> queryOrder(String orderNo)
public Map<String, Object> queryUser(Long userId)
public Map<String, Object> queryRefundKnowledge(String orderNo)
```

worker 节点只关心：

- 我要查订单
- 我要查用户
- 我要查退款知识

而不关心：

- `@Tool` 方法返回的到底是不是 JSON 字符串
- 具体怎么反序列化

这就是“编排层”和“工具协议层”分离。

### 代码块 2：为什么检索 query 是业务化语句，不是单个短词

```java
"订单 " + orderNo + " 退款规则 7天无理由退款 退款条件 售后处理规则"
```

原因和第七阶段一样：

- 单个短词过于稀疏
- 混合检索更适合带业务语境的查询语句

这里也体现了一点：

```text
RetrieverAgent 虽然是个“角色”，
底层依然要复用前面阶段已经打好的 RAG 基础设施。
```

---

## 文件 6：MultiAgentLlmService.java

**位置**：`src/main/java/com/example/aiagent/springai/multiagent/MultiAgentLlmService.java`

这是第九阶段所有“局部智能判断”的集中处。

### 代码块 1：Supervisor 只做路由决策

```java
public String decideNextAgent(MultiAgentSupervisorState state)
```

System Prompt 里有一句最关键：

```text
你只能做路由决策，不能直接回答用户。
```

这句话非常重要。

如果不明确限制，supervisor 很容易：

- 一边路由
- 一边自己开始下结论

那样角色边界就塌了。

### 代码块 2：Planner 只负责拆任务

```java
public Map<String, Object> buildPlan(MultiAgentSupervisorState state)
```

输出协议：

```json
{
  "objective": "...",
  "tasks": ["...", "..."]
}
```

为什么一定要强制 JSON：

1. 稳定
2. 方便 supervisor 下轮直接消费
3. 避免 Planner 啰嗦写成大段自然语言

### 代码块 3：Reviewer 只负责复核和收口

```java
public Map<String, Object> reviewAndSummarize(MultiAgentSupervisorState state)
```

输出协议：

```json
{
  "approved": true,
  "reason": "...",
  "finalAnswer": "..."
}
```

这段设计表达的是：

```text
reviewer 不是“再讨论一次”
而是最后一层事实审核 + 收口候选人
```

---

## 文件 7：MultiAgentSupervisorService.java

**位置**：`src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorService.java`

这是第九阶段最核心的类，建议你重点读。

### 代码块 1：`run()` 为什么先建会话和 `agent_run`

```java
String conversationId = conversationService.resolveConversationId(...)
conversationService.addMessage(conversationId, "user", userMessage);
AgentRunEntity run = agentRunService.createRun(conversationId);
```

这说明第九阶段没有绕开前面基础设施。

作用：

1. 让 multi-agent 也归属于同一个会话系统
2. 让 multi-agent 也归属于同一个运行总账
3. 方便后续 trace / 审计 / 失败定位

### 代码块 2：初始输入为什么要显式写这么多字段

```java
input.put(MAX_COLLAB_ROUNDS, 4);
input.put(MAX_TOKEN_BUDGET, DEFAULT_TOKEN_BUDGET);
input.put(CURRENT_ROUND, 0);
input.put(ESTIMATED_TOKENS, 0);
input.put(PLAN_INFO, Map.of());
...
```

这些字段不是样板代码，而是在起点就把治理边界写死：

- 最多 4 轮
- 最多 6000 估算 token
- 初始没有任何 worker 产出

这正好对应主纲要求：

```text
最大协作轮数
最大 token 成本
```

### 代码块 3：supervisor 节点为什么最值得打断点

```java
if (StringUtils.hasText(state.finalAnswer())) { ... }
if (nextRound > state.maxCollaborationRounds()) { ... }
if (state.estimatedTokens() >= state.maxTokenBudget()) { ... }
String nextAgent = llmService.decideNextAgent(state);
```

这四段逻辑就是第九阶段的精华。

按顺序理解：

1. **先看是否已经有最终答案**
   - 有就直接收口
   - 不再误走轮数刹车

2. **再看轮数是否超限**
   - 超限就 supervisor 自己安全结束

3. **再看 token 成本是否超限**
   - 超限也安全结束

4. **最后才让 supervisor 去做路由判断**

这说明一个关键工程原则：

```text
治理约束优先于智能决策
```

### 代码块 4：为什么 `NODE_TOOL` 要按“先查订单，再查客户”的固定顺序补事实

```java
if (orderInfo.isEmpty() || !Boolean.TRUE.equals(orderInfo.get("found"))) {
    orderInfo = toolFacade.queryOrder(state.orderNo());
    ...
}
Long customerId = numberToLong(orderInfo.get("customerId"));
Map<String, Object> customerInfo = ...
```

ToolAgent 不是完全自由的。

它的边界是：

1. 先补订单事实
2. 订单有 `customerId` 时再补客户事实

为什么要这么限制：

- 工具白名单之外不能乱调
- 事实补全有明确顺序
- trace 更好理解

### 代码块 5：为什么 reviewer 批准后不直接 `END`，还要再回 supervisor

```java
if (approved && StringUtils.hasText(finalAnswer)) {
    updated.put(NEXT_AGENT, "FINISH");
    updated.put(FINAL_AGENT, "REVIEWER");
    updated.put(FINAL_ANSWER, finalAnswer);
}
```

接下来节点边仍然是：

```text
reviewer -> supervisor
```

原因：

- reviewer 负责产生“可收口答案”
- supervisor 负责“作为系统总控正式结束”

这样可以保证：

1. trace 最后一跳仍经过 supervisor
2. 最终收口路径统一
3. 治理职责更清晰

### 代码块 6：`finishRun()` 做了哪些真正的收口动作

```java
checkpointStore.saveTrace(runId, trace);
agentRunService.markFinished(runId, STATUS_DONE, finalAnswer, null);
conversationService.addMessage(conversationId, "assistant", finalAnswer);
```

这三步分别解决：

1. **trace 落库**
   - 保证回放和文档能看

2. **run 总账终态**
   - 保证状态一致

3. **会话闭环**
   - 保证前端聊天记录连续

所以 `finishRun()` 不是简单 return DTO，而是真正完成一次多 Agent run 的总收口。

---

## 文件 8：MultiAgentSupervisorServiceTest.java

**位置**：`src/test/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorServiceTest.java`

### 用例 1：正常协作后 reviewer 收口

```java
when(llmService.decideNextAgent(...))
        .thenReturn("PLANNER", "RETRIEVER", "TOOL", "REVIEWER", "FINISH");
```

这个用例验证的不是“模型真能这么聪明”，而是：

```text
只要 supervisor 的路由是合理的，
系统能不能按预期把 plan / retrieval / tool / review 这条最小链走完
```

重点断言：

- `finalAgent = REVIEWER`
- `answer = reviewer 给出的最终答案`
- trace 里包含 `SUPERVISOR / PLANNER / RETRIEVER / TOOL / REVIEWER`

### 用例 2：到上限后 supervisor 主动刹车

```java
when(llmService.reviewAndSummarize(...))
        .thenReturn(Map.of(
                "approved", false,
                "reason", "...",
                "finalAnswer", ""
        ));
```

这个用例故意让 reviewer 不收口，验证：

```text
多 Agent 不能一直继续下去，
到达最大轮数后必须由 supervisor 主动结束
```

重点断言：

- `answer` 包含“最大协作轮数上限”
- `finalAgent = SUPERVISOR`
- trace 最后一条是 `stop-max-rounds`

这正是第九阶段最想表达的工程结论。

---

## 4. 阶段总流程图

```text
POST /api/v2/multi-agent/supervisor
  -> MultiAgentSupervisorController.run()
  -> MultiAgentSupervisorService.run()
     -> resolveConversationId()
     -> createRun()
     -> buildInitialInput()
     -> compiledGraph.invoke(...)
        -> supervisor
           -> 检查 finalAnswer / round / token budget
           -> decideNextAgent()
           -> route
              -> planner
                 -> buildPlan()
                 -> 回 supervisor
              -> retriever
                 -> queryRefundKnowledge()
                 -> 回 supervisor
              -> tool
                 -> queryOrder()
                 -> queryUser()
                 -> 回 supervisor
              -> reviewer
                 -> reviewAndSummarize()
                 -> 回 supervisor
              -> finish
                 -> END
     -> finishRun()
        -> saveTrace()
        -> markFinished(DONE)
        -> add assistant message
        -> 返回 MultiAgentSupervisorResponse
```

---

## 5. 阅读完成自测题（带答案）

### 1. 第九阶段为什么强调“最小 supervisor 模式”，而不是做自由协作群聊？

答：因为第九阶段重点是讲清多 Agent 的治理边界。自由协作群聊太容易失控、难 trace、难控成本；最小 supervisor 模式更适合学习“谁负责路由、谁负责收口、谁负责补事实”。

### 2. 为什么第九阶段仍然要继续复用 `agent_run`？

答：因为单 Agent、Workflow、Multi-Agent 虽然编排不同，但运行总账可以统一。这样能复用既有状态持久化能力，也更能体现工程抽象的一致性。

### 3. supervisor 节点为什么要先检查 `finalAnswer`、轮数上限、token 预算，再做路由？

答：因为治理约束优先于智能决策。先保证系统不会失控，再让模型决定下一跳，这是生产系统和玩具系统的关键区别。

### 4. 为什么 ToolAgent 不允许自由调用所有工具？

答：因为第九阶段要强调白名单治理。当前 ToolAgent 只允许补订单和客户事实，避免动作型工具把学习重点重新带回审批/恢复链路。

### 5. 为什么 reviewer 批准后还要回 supervisor，而不是 reviewer 直接结束？

答：因为 reviewer 负责“给出可收口答案”，supervisor 负责“作为总控正式结束”。这样 trace 更清晰，最终出口也更统一。

### 6. 第九阶段当前实现的最大协作轮数和 token 预算是什么？

答：初始输入里写死为 4 轮协作、6000 的估算 token 预算。它们是第九阶段展示治理约束的最小实现。

### 7. 什么情况下第九阶段的 `finalAgent` 会是 `SUPERVISOR`？

答：当 reviewer 没有收口，且系统达到最大轮数或 token 上限时，supervisor 会自己输出安全兜底结论并结束，此时 `finalAgent=SUPERVISOR`。

### 8. 为什么说很多业务其实更适合“单 Agent + Workflow + 多工具”？

答：因为很多业务流程稳定、分支有限、事实来源明确，不需要多个 agent 互相讨论。Multi-Agent 会增加 token 成本、调试复杂度和治理难度，只有在子任务确实异构、角色隔离有明显收益时才值得引入。
