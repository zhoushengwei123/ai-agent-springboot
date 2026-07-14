# 第 9.5 阶段代码阅读指南：结构化多意图与任务总账

> 阅读对象：熟悉 Spring Boot，但第一次接触“多意图任务总账 + 受控 Multi-Agent”  
> 核心入口：`POST /api/v1/cs/agent/chat-graph`  
> 建议阅读方式：先看协议，再看 Planner/Gate/Dispatcher/Aggregator，最后回到 Graph

---

## 1. 阅读前整体认知

本阶段代码有四条线：

```text
线 A：任务协议
CustomerTaskType / CustomerTaskStatus / CustomerTaskSpec
CustomerTaskPlan / CustomerTaskResult / CustomerTaskAggregation

线 B：理解与完整性
LlmCustomerTaskPlanner
RuleBasedCustomerTaskPlanner
MultiIntentPlanningService
CustomerTaskCompletenessGate

线 C：权限与执行
CustomerTaskDispatcher
CustomerServiceAgentGraphService.executeToolExecution()

线 D：聚合与接口
CustomerTaskAggregator
CustomerServiceAgentState
AgentGraphResponse
前端 taskPlan/taskResults 展示
```

先建立一个关键认知：

```text
多意图识别不是最终答案
任务拆分不是工具执行
Agent 路由不是让模型挑 Java Bean
结果聚合不是把几段文字拼起来
```

当前完整正常路径：

```text
IntentRisk
  -> MemoryLoad
  -> QueryRewrite
  -> ContextLoad
  -> MultiIntentPlanner
  -> TaskCompletenessGate
  -> TaskDispatcher
  -> Plan
  -> ToolExecution（逐任务）
  -> TaskAggregator
  -> ApprovalGate / RagAnswer
  -> TicketEscalation
  -> FinalAnswer
```

推荐断点顺序：

```text
RuleBasedCustomerTaskPlanner.plan()
LlmCustomerTaskPlanner.plan()
CustomerTaskCompletenessGate.validateAndRecover()
CustomerTaskDispatcher.dispatch()
CustomerServiceAgentGraphService.executeSingleTask()
CustomerTaskAggregator.aggregate()
```

---

## 2. 基础知识

### 2.1 意图识别和多意图 Planner 有什么区别

`IntentRisk` 输出整体主意图和风险：

```text
“我要退货，退款多久到账，再帮我开票”
整体主意图 = REFUND
风险 = NONE
```

Planner 输出可独立执行的任务：

```text
task-1 RETURN_ELIGIBILITY
task-2 REFUND_POLICY
task-3 INVOICE_ACTION
```

整体意图用于前置分诊，任务清单用于后续执行；一个字段无法承担两个职责。

### 2.2 什么是 Structured Output

普通模型返回的是字符串。Structured Output 让 Spring AI 根据 Java record 生成 schema，
要求模型输出符合字段和枚举约束的 JSON，再转换成 Java 对象：

```java
PlannerDraft draft = chatClient.prompt()
        .user(...)
        .call()
        .entity(PlannerDraft.class, spec -> spec.validateSchema());
```

但要注意：schema 只能保证结构，不能保证模型没有漏掉某个诉求。

### 2.3 什么是任务总账

任务总账是一轮请求的机器可读清单：

```text
用户提出什么 -> taskId
谁负责       -> agentRole
允许什么工具 -> toolNames / ToolCallback
当前怎样       -> status
最终结果       -> TaskResult
```

有了总账，“是否漏任务”就能用代码检查，而不是靠人阅读最终回答判断。

### 2.4 为什么 Agent 专业化不等于换 Prompt

本项目用以下条件定义领域 Agent：

```text
任务类型白名单
ToolCallback 白名单
数据范围
输入输出协议
审批权限
评测指标
```

同一个底层 ChatModel 可以服务多个 Agent；如果所有角色仍能调用全部工具，就没有真正权限隔离。

### 2.5 RAG 多路召回位于哪里

多路召回属于 KnowledgeAgent 内部：

```text
Dense + Sparse + Exact + Metadata + Multi-Query
  -> 去重
  -> Weighted RRF
  -> Rerank
  -> Confidence Gate
```

它不是把同一个问题分配给多个业务 Agent 各查一次。

---

## 3. 按执行顺序逐文件精读

### 3.1 任务类型和状态机

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskType.java
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerAgentRole.java
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskStatus.java
```

关键代码：

```java
public enum CustomerTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    NEED_CLARIFICATION,
    PENDING_APPROVAL,
    FAILED_RETRYABLE,
    FAILED_FINAL,
    ESCALATED;

    public boolean isTerminal() {
        return switch (this) {
            case SUCCESS, NEED_CLARIFICATION,
                 PENDING_APPROVAL, FAILED_FINAL, ESCALATED -> true;
            case PENDING, RUNNING, FAILED_RETRYABLE -> false;
        };
    }
}
```

逐块讲解：

1. `PENDING/RUNNING` 表示还有工作没完成，不能离开最终门禁。
2. `FAILED_RETRYABLE` 留给后续重试调度器；当前阶段不会把它直接展示成最终失败。
3. `NEED_CLARIFICATION` 是合法终态，因为当前系统已经做完能做的事，下一步需要用户输入。
4. `PENDING_APPROVAL` 对任务执行器是终态，但对整个 Graph 不是 END；条件边会进入 ApprovalGate。
5. `FAILED_FINAL` 不等于整轮 HTTP 失败，其他任务仍可成功。

与其它文件关系：`CustomerTaskAggregator` 依赖 `isTerminal()`；Graph 条件边单独检查 `PENDING_APPROVAL`。

### 3.2 TaskSpec / Plan / Result 协议

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskSpec.java
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskPlan.java
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskResult.java
```

关键代码：

```java
public record CustomerTaskSpec(
        String taskId,
        int originalIndex,
        String sourceSpan,
        CustomerTaskType taskType,
        CustomerAgentRole agentRole,
        String normalizedQuery,
        List<String> requiredSlots,
        Map<String, String> businessKeys,
        boolean requiresApproval,
        double confidence,
        CustomerTaskStatus status,
        List<String> toolNames,
        String planningReason
) {}
```

逐字段理解：

- `taskId`：后端生成，模型不能决定；连接计划、工具结果、审批和最终回答。
- `originalIndex`：保持用户诉求顺序；并行执行后不能按完成时间排序。
- `sourceSpan`：保存触发任务的原文片段，是 Coverage Gate 的事实依据。
- `taskType`：模型唯一允许参与路由的受控枚举。
- `agentRole/toolNames`：由 Dispatcher 写，不采信 Planner。
- `requiredSlots/businessKeys`：表达 orderNo 等执行前置；businessKeys 必须经过后端白名单清洗。
- `status`：后续是否执行、追问还是审批的确定依据。

为什么 State 中保存 Map 而不是 record：LangGraph4j checkpoint 底层是 JSON/Map，恢复后通常得到
`LinkedHashMap`。Graph Service 在节点边界用 ObjectMapper 转换，避免直接强转失败。

### 3.3 多意图配置

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerMultiIntentProperties.java
src/main/resources/application.yml
```

关键配置：

```yaml
customer:
  agent:
    multi-intent:
      enabled: true
      llm-enabled: true
      max-tasks: 3
      temperature: 0.0
      planner-timeout: 1500ms
      min-task-confidence: 0.60
```

逐项讲解：

- `enabled`：总开关；关闭后仍生成规则任务总账，不回到不可观测状态。
- `llm-enabled`：模型故障时单独关闭，适合降级与回归。
- `max-tasks=3`：防止一句话触发任务爆炸和成本失控。
- `temperature=0`：规划是分类/判定，不需要创造性。
- `planner-timeout`：Planner 是前置辅助能力，不能占掉业务 Tool 的延迟预算。
- `use-provider-structured-output=false`：兼容并非完整支持 json_schema 的 OpenAI 兼容服务。

### 3.4 规则 Planner

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/RuleBasedCustomerTaskPlanner.java
```

关键代码：

```java
if (containsAny(compact, "发票", "开票", "补票", "红冲")) {
    type = question ? CustomerTaskType.INVOICE_QUERY
                    : CustomerTaskType.INVOICE_ACTION;
} else if (containsAny(compact, "退款到账", "退款多久", "多久到账")) {
    type = CustomerTaskType.REFUND_POLICY;
} else if (containsAny(compact, "能退", "可以退", "退货条件")) {
    type = CustomerTaskType.RETURN_ELIGIBILITY;
}
```

为什么顺序重要：

```text
“开票需要什么材料” -> INVOICE_QUERY
“帮我开票”         -> INVOICE_ACTION
```

先判断 question，避免看到“开票”两个字就进入动作审批。

任务数超过上限时：

```java
CustomerTaskSpec displaced = tasks.get(maxTasks - 1);
tasks.set(maxTasks - 1, buildUnknownTask(
        maxTasks,
        displaced.sourceSpan() + "；" + remaining,
        "用户诉求超过上限，需要确认后分批处理"));
```

这里必须把“被替换的第 3 项 + 剩余第 4 项”一起保留。第一轮实现只保留 remaining，
被单测真实发现会丢第 3 项，随后修复。

### 3.5 LLM Structured Output Planner

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/LlmCustomerTaskPlanner.java
```

关键代码：

```java
PlannerDraft draft = chatClient.prompt()
        .user(buildUserPrompt(...))
        .options(OpenAiChatOptions.builder().temperature(0.0))
        .call()
        .entity(PlannerDraft.class, spec -> {
            spec.validateSchema();
            if (properties.isUseProviderStructuredOutput()) {
                spec.useProviderStructuredOutput();
            }
        });
```

逐块讲解：

1. `PlannerDraft` 只包含 `taskType/sourceSpan/normalizedQuery/orderNos/confidence/reason`。
2. 它故意没有 `agentBean/toolName`，防止模型越权指定实现。
3. `validateSchema()` 处理结构错误，但语义遗漏仍交给 Gate。
4. `selectAllowedOrderNo()` 只接受 `allowedOrderNos` 中的值。
5. 如果模型明确给了越权订单号，不能偷换成另一个合法订单；该任务必须追问。

与其它文件关系：`MultiIntentPlanningService` 给它加超时；Gate 再校验结果。

### 3.6 Planner 门面与 fail-open

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/MultiIntentPlanningService.java
```

关键代码：

```java
Future<CustomerTaskPlan> future = plannerExecutor.submit(() -> llmPlanner.plan(...));
try {
    return future.get(properties.getPlannerTimeout().toMillis(), MILLISECONDS);
} catch (TimeoutException | ExecutionException exception) {
    return addFinding(withSource(ruleFallback, "RULE_FALLBACK"),
            "Planner 失败，使用规则计划");
}
```

为什么不能直接抛异常：Planner 是语义增强，不是数据库一致性事务。它挂掉时系统可以“不够聪明”，
但不能让客服入口 500，也不能退回“无任务总账”的旧状态。

线程池使用 daemon 线程并在 `@PreDestroy` 关闭，避免应用热重载遗留线程。

### 3.7 TaskCompletenessGate

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskCompletenessGate.java
```

核心执行顺序：

```text
sanitizeDraft
  -> 清洗空字段/枚举/越权订单
findMissingRuleTasks
  -> LLM 任务和规则任务一对一消费匹配
recoverMissingTasks
  -> 有容量补回；无容量转 UNKNOWN 追问
copyWithIdentity
  -> 后端重建 task-1/task-2/task-3
```

为什么采用“一对一消费”：用户可能对两个订单分别提出同类任务。如果只判断“计划里出现过 ORDER_DETAIL”，
一个任务可能错误覆盖两个诉求。

为什么 Gate 不负责执行：它只判断计划能否安全进入执行，把职责保持成纯逻辑，便于回归测试。

### 3.8 Dispatcher 和真实 ToolCallback 白名单

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskDispatcher.java
```

关键代码：

```java
case INVOICE_ACTION -> new DispatchPolicy(
        CustomerAgentRole.INVOICE_AGENT,
        List.of("searchCustomerKnowledge", "proposeCreateInvoice"));

case AFTER_SALES_ACTION -> new DispatchPolicy(
        CustomerAgentRole.AFTER_SALES_AGENT,
        List.of("evaluateReturnEligibility", "proposeCreateAfterSales"));
```

真正执行权限：

```java
public List<ToolCallback> callbacksFor(CustomerTaskSpec task) {
    for (String name : policyFor(task.taskType()).toolNames()) {
        result.add(callbacksByName.get(name));
    }
    return List.copyOf(result);
}
```

State 里的 `toolNames` 只用于观察；执行时重新通过 `taskType` 查策略，防止 checkpoint 被篡改后注入越权工具。

特别约定：现有 `routeCustomerTicket` 会改变分配/SLA，不是真正只读工具，所以新 Dispatcher 没有把它下发给普通 Agent。

### 3.9 Graph 节点接入

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java
```

节点注册：

```java
graph.addNode(NODE_MULTI_INTENT_PLANNER, node_async(this::executeMultiIntentPlanner));
graph.addNode(NODE_TASK_COMPLETENESS, node_async(this::executeTaskCompleteness));
graph.addNode(NODE_TASK_DISPATCH, node_async(this::executeTaskDispatch));
graph.addNode(NODE_TASK_AGGREGATE, node_async(this::executeTaskAggregate));
```

固定边：

```java
graph.addEdge(NODE_CONTEXT_LOAD, NODE_MULTI_INTENT_PLANNER);
graph.addEdge(NODE_MULTI_INTENT_PLANNER, NODE_TASK_COMPLETENESS);
graph.addEdge(NODE_TASK_COMPLETENESS, NODE_TASK_DISPATCH);
graph.addEdge(NODE_TASK_DISPATCH, NODE_PLAN);
graph.addEdge(NODE_TOOL_EXECUTION, NODE_TASK_AGGREGATE);
```

审批恢复边：

```java
graph.addEdge(NODE_APPROVAL_GATE, NODE_TASK_AGGREGATE);
```

为什么不能 ApprovalGate 直接去 RagAnswer：恢复后必须先把动作终态写回对应 taskId，再检查是否仍有待审批任务。

### 3.10 ContextLoad 的订单授权

关键代码：

```java
RetailOrderDetailResponse detail = retailAfterSalesService
        .getOrderDetail(state.tenantId(), candidate);
if (state.customerId().equals(detail.customerId())) {
    allowedOrderNos.add(candidate);
}
```

订单号格式正确且用户写过，仍不代表属于这个客户。必须校验：

```text
tenantId + customerId + orderNo
```

本阶段还把 `AgentGraphRequest.orderNo` 写入 `REQUEST_ORDER_NO`，解决 body 传了订单号但正文没写时白名单为空的问题。

### 3.11 逐任务 ToolExecution

关键代码：

```java
for (CustomerTaskSpec task : taskPlan.subTasks()) {
    if (task.status() == NEED_CLARIFICATION) {
        taskResults.add(buildClarificationResult(task));
        continue;
    }
    CustomerTaskExecution execution = executeSingleTask(state, task);
    taskResults.add(execution.result());
}
```

单任务内部：

```java
List<ToolCallback> callbacks = customerTaskDispatcher.callbacksFor(task);
ToolCallingChatOptions.Builder<?> options = ToolCallingChatOptions.builder()
        .toolCallbacks(callbacks)
        .temperature(0.1);
```

判断逻辑：

- 有 pending action -> `PENDING_APPROVAL`；
- 应调工具但一次都没调 -> `EXPECTED_TOOL_NOT_CALLED`；
- 工具全部 SKIPPED -> `NEED_CLARIFICATION`；
- 调用异常 -> 只让该任务 `FAILED_FINAL`，其他任务继续；
- 无工具普通任务 -> 正常自然语言结果。

ThreadLocal 的 `set/snapshot/remove/clear` 全部放在每个任务内部，不能跨任务共享。

### 3.12 TaskAggregator

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/orchestration/CustomerTaskAggregator.java
```

关键代码：

```java
CustomerTaskResult result = byTaskId.get(task.taskId());
if (result == null) {
    result = new CustomerTaskResult(
            task.taskId(), ..., FAILED_FINAL,
            "该项任务未获得执行结果，系统没有将其标记为已完成。",
            ..., "TASK_RESULT_MISSING", ...);
}
```

这就是“不静默遗漏”的最终硬门禁：无论 Planner/Dispatcher/Agent 哪层漏了，结果清单都会显式失败。

Outcome 推导：

```text
存在待审批              -> PENDING_APPROVAL
只有追问、没有成功       -> NEED_CLARIFICATION
成功 + 失败/追问/升级     -> PARTIAL_SUCCESS
全部成功                 -> SUCCESS
其它                     -> FAILED
```

回答骨架按 `originalIndex` 编号，FinalAnswer 有 taskPlan 时直接使用它，避免自由 LLM 再次漏掉失败项。

### 3.13 State、DTO 和前端

文件位置：

```text
src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentState.java
src/main/java/com/example/aiagent/customer/agent/graph/dto/AgentGraphResponse.java
frontend/src/types/agent.ts
frontend/src/views/agent/CustomerAgentChatView.vue
```

新增响应字段：

```json
{
  "taskPlan": {},
  "taskResults": [],
  "taskSummary": {},
  "outcome": "PARTIAL_SUCCESS"
}
```

`status` 表达 Graph 技术状态：DONE/BLOCKED/FAILED。  
`outcome` 表达业务状态：SUCCESS/PARTIAL_SUCCESS/NEED_CLARIFICATION/PENDING_APPROVAL/FAILED。

二者必须分开：部分任务失败并不等于 AgentGraph 基础设施崩溃。

### 3.14 单元测试

文件位置：

```text
src/test/java/com/example/aiagent/customer/agent/orchestration/
```

重点测试：

- 带订单号的三意图仍能拆分；
- 缺订单号只阻断对应任务；
- 超过 maxTasks 不丢原文；
- LLM Draft 漏开票任务时 Gate 自动恢复；
- 越权订单不偷换成另一个合法订单；
- InvoiceAgent 真正拿不到售后/发券 ToolCallback；
- 缞少某个 TaskResult 时 Aggregator 返回 PARTIAL_SUCCESS，而不是全成功。

---

## 4. 阶段总流程图

```text
POST /api/v1/cs/agent/chat-graph
  |
  +-- Controller @Valid
  |
  +-- start()
  |     tenant/customer 校验
  |     意图识别一次
  |     写用户消息 + agent_run
  |
  +-- IntentRisk
  |     复用入口结果，不重复调用模型
  |     |
  |     +-- HIGH/CRITICAL --> TicketEscalation --> FinalAnswer
  |
  +-- MemoryLoad
  +-- QueryRewrite
  +-- ContextLoad
  |     request.orderNo + 原文 + memory slot
  |     -> tenant/customer/order 归属校验
  |
  +-- MultiIntentPlanner
  |     LLM Structured Output
  |     超时/失败 -> Rule Fallback
  |
  +-- TaskCompletenessGate
  |     清洗 -> 规则覆盖对照 -> 恢复遗漏 -> 重建 taskId
  |
  +-- TaskDispatcher
  |     taskType -> AgentRole -> ToolCallback 白名单
  |
  +-- ToolExecution
  |     task-1 set context -> call -> snapshot -> clear
  |     task-2 set context -> call -> snapshot -> clear
  |     task-3 set context -> call -> snapshot -> clear
  |
  +-- TaskAggregator
  |     每个 TaskSpec 必须有 TaskResult
  |     排序 + 终态检查 + outcome + 回答骨架
  |     |
  |     +-- PENDING_APPROVAL --> ApprovalGate [interrupt]
  |     |                           |
  |     |                           +-- confirm/resume
  |     |                           +-- TaskAggregator 再检查
  |     |
  |     +-- no pending -----------> RagAnswer 兼容投影
  |
  +-- TicketEscalation
  +-- FinalAnswer
  +-- response: taskPlan/taskResults/taskSummary/outcome
```

---

## 5. 阅读完成自测题（带答案）

### 1. 为什么 IntentRisk 和 MultiIntentPlanner 不能合并成一个字段？

答案：IntentRisk 负责整体风险和主流程分诊，Planner 负责列出多个可执行子任务。高风险必须在任何业务执行前拦截；一个主意图也无法表达多个任务的独立状态。

### 2. `validateSchema()` 为什么不能单独保证不漏任务？

答案：它只能验证返回 JSON 是否符合字段、枚举和数量约束，无法判断用户原文中的“开票”诉求是否根本没出现在 tasks 中，因此还需要独立 Coverage Gate。

### 3. 为什么 Planner 不允许输出 Bean 名和 Tool 名？

答案：模型输出是不可信输入。它只能输出受控 taskType，后端通过 Java 映射授予 Agent 和 ToolCallback，避免 Prompt Injection 或模型幻觉越权。

### 4. 为什么 State 中保存 Map，而节点内部使用 record？

答案：LangGraph4j checkpoint 恢复后是 Map/LinkedHashMap。State 保存 JSON 友好结构，节点边界再用 ObjectMapper 转成 record，兼顾 checkpoint 兼容和业务强类型。

### 5. 如果一个任务成功、一个任务失败，HTTP status 应该是 FAILED 吗？

答案：不应该。Graph 正常走完时 status 仍为 DONE，业务 outcome 为 PARTIAL_SUCCESS；回答逐项展示成功和失败。只有 Graph 基础设施异常才用 FAILED。

### 6. 为什么当前阶段不并行执行三个任务？

答案：现有工具上下文和结果收集依赖 ThreadLocal，Graph State 也没有并行 reducer。先保证隔离和完整性，后续用有界线程池、显式执行上下文和 deadline 并行只读任务。

### 7. 为什么当前只允许一轮创建一个动作 pending action？

答案：旧状态只有一个 approvalResult，确认一个动作就可能恢复并结束 Graph。多动作必须先实现 taskId 与 pendingActionId 持久化绑定及“全部动作终态才恢复”的审批屏障。

### 8. 多路召回为什么属于 KnowledgeAgent 内部？

答案：Dense/Sparse/Exact/Metadata 是同一知识检索问题的候选生成策略，需要统一去重、RRF、Rerank、置信门禁和 citation。让多个业务 Agent 各自检索会重复成本并破坏排序与审计一致性。

### 9. `CustomerTaskAggregator` 如何兜底某个 Agent 完全没返回结果？

答案：按计划逐 taskId 查结果；查不到就生成 `TASK_RESULT_MISSING + FAILED_FINAL`，因此最终回答一定有该项且明确未完成。

### 10. 同一个模型服务多个 Agent，算 Multi-Agent 吗？

答案：可以，但前提是各角色有不同的任务类型、ToolCallback、数据范围、协议、审批权限和评测指标。只换 Prompt、仍共享全部工具，不算真正专业化。

