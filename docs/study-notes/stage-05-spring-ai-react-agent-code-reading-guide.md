# 第 5 阶段代码阅读指南：Spring AI 版 ReAct Agent + Trace

阅读时间：约 120 分钟  
阅读方法：按一次 `POST /api/v2/agent/chat` 的真实执行顺序读。

---

## 1. 阅读前整体认知

本阶段有四条线：

```text
第一条线：HTTP 入口
SpringAiAgentController
  -> SpringAiAgentService

第二条线：Spring AI ReAct 循环
SpringAiAgentService
  -> MethodToolCallbackProvider
  -> SpringAiReActExecutor
  -> ChatModel.call(Prompt)
  -> ToolCallback.call(arguments)
  -> ToolResponseMessage

第三条线：工具集合
SpringAiTools
  -> queryUserById / queryOrderStatus / queryKnowledge / sendNotification / finish

第四条线：Trace 落库
SpringAiAgentService
  -> AgentRunService
  -> AgentStepService
  -> agent_run / agent_step
```

入口是：

```text
POST /api/v2/agent/chat
```

步骤回放接口是：

```text
GET /api/v2/agent/runs/{runId}/steps
```

执行顺序概览：

```text
1. Controller 接收 AgentRequest
2. Service 解析或创建 conversationId，并保存 user 消息
3. Service 创建 agent_run，生成 traceId
4. Service 组装 Spring AI Message 列表
5. Service 把 SpringAiTools 的 @Tool 方法转换成 ToolCallback
6. Executor 调 ChatModel，让模型决定是否调用工具
7. 如果没有 tool_calls：FINAL_ANSWER
8. 如果有 tool_calls：追加 AssistantMessage，逐个执行工具
9. 查询型工具：ToolCallback.call(arguments)，结果追加为 ToolResponseMessage
10. finish 工具：FINISH_TOOL，直接结束
11. 动作型工具：BLOCKED_ON_CONFIRM，创建 pending_action
12. 达到 maxIterations：MAX_ITERATIONS
13. Service 保存 agent_run 快照和 agent_step 明细
14. Controller 返回 SpringAiAgentResponse
```

---

## 2. 基础知识

### 2.1 什么是 ReAct

ReAct 可以简单理解成：

```text
Thought：模型判断下一步该做什么
Action：模型选择一个工具并生成参数
Observation：后端执行工具，把结果喂回模型
```

循环长这样：

```text
用户问题
  -> 模型：我要查订单
  -> 后端：执行 queryOrderStatus
  -> 模型：根据订单结果，我还要通知用户
  -> 后端：发现 sendNotification 是动作型工具，要求人工确认
```

生产系统里 ReAct 不能无限跑，所以必须有 `maxIterations`。

### 2.2 什么是 Spring AI ToolCallback

`ToolCallback` 是 Spring AI 对“可被模型调用的工具”的统一抽象。

本项目不是手写工具 schema，而是让 `@Tool` 方法自动变成 `ToolCallback`：

```java
MethodToolCallbackProvider.builder()
        .toolObjects(springAiTools)
        .build()
        .getToolCallbacks()
```

你可以把它理解成：

```text
@Tool 方法
  -> ToolDefinition：给模型看的 name / description / inputSchema
  -> ToolCallback.call(String)：后端真正执行工具
```

### 2.3 为什么不用 ToolCallingAdvisor 自动跑完

`ToolCallingAdvisor` 能自动做：

```text
模型返回 tool_calls
  -> 执行工具
  -> 追加工具结果
  -> 再调模型
```

但本阶段最重要的是学习：

```text
stopReason
maxIterations
agent_step trace
pending_action 阻断点
```

所以这里把自动循环显式写出来。注意：这不是退回手写 HTTP JSON，因为工具、消息、模型调用仍然使用 Spring AI 类型体系。

---

## 3. 按执行顺序逐文件精读

## 文件 1：SpringAiAgentController.java

位置：`src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java`

关键代码：

```java
@RestController
@RequestMapping("/api/v2/agent")
@RequiredArgsConstructor
public class SpringAiAgentController {

    private final SpringAiAgentService springAiAgentService;
    private final AgentStepService agentStepService;

    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public SpringAiAgentResponse chat(@Valid @RequestBody AgentRequest request) {
        return springAiAgentService.chat(request.conversationId(), request.message());
    }

    @GetMapping(value = "/runs/{runId}/steps", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public List<AgentStepEntity> listSteps(@PathVariable Long runId) {
        return agentStepService.listByRunId(runId);
    }
}
```

逐块讲解：

```text
@RequestMapping("/api/v2/agent")
```

这说明 Spring AI 版 Agent 是 v2 接口，不覆盖手写版 `/api/agent/chat`。这是双轨并存策略。

```text
chat(@Valid @RequestBody AgentRequest request)
```

请求体复用旧的 `AgentRequest`，这样你可以用同一套前端或 Apifox 请求对比手写版和 Spring AI 版。

```text
listSteps(Long runId)
```

这是第 5 阶段新增的可观测入口。用户拿到 `runId` 后，可以查询 agent_step 明细，看每一轮模型调用了什么工具。

和其它文件的关系：

```text
SpringAiAgentController
  -> SpringAiAgentService：执行 Agent
  -> AgentStepService：回放步骤
```

## 文件 2：SpringAiAgentService.java

位置：`src/main/java/com/example/aiagent/springai/agent/SpringAiAgentService.java`

关键代码 1：聊天入口

```java
public SpringAiAgentResponse chat(String conversationId, String userMessage) {
    String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);
    conversationService.addMessage(resolvedConversationId, "user", userMessage);

    AgentRunEntity run = agentRunService.createRun(resolvedConversationId);
    String traceId = "springai-agent-" + UUID.randomUUID();

    List<Message> messages = buildInitialMessages(resolvedConversationId);

    List<ToolCallback> callbacks = Arrays.asList(
            MethodToolCallbackProvider.builder()
                    .toolObjects(springAiTools)
                    .build()
                    .getToolCallbacks()
    );

    SpringAiAgentExecutionResult result =
            springAiReActExecutor.execute(messages, callbacks, actionHandler);

    persistRun(run.getId(), result);
    for (AgentStep step : result.steps()) {
        agentStepService.saveStep(run.getId(), traceId, step);
    }
}
```

逐块讲解：

```text
conversationService.resolveConversationId(...)
conversationService.addMessage(...)
```

Spring AI 版仍复用项目已有会话体系。这样 v1/v2 的对话都能落到同一组 `chat_session/chat_message` 表里。

```text
agentRunService.createRun(...)
```

每次 Agent 执行都先建一条 `agent_run`。原因是 Agent 可能被截断、被动作型工具阻断，不能等成功后才建记录。

```text
traceId = "springai-agent-" + UUID.randomUUID()
```

学习阶段先用业务 traceId 串起步骤。后续接 Micrometer 时，可以把它替换成真实 span/trace id。

```text
MethodToolCallbackProvider.builder().toolObjects(springAiTools)
```

这是 Spring AI 版和手写版最核心的差异。手写版从 `ToolRegistry` 里拿 `AiTool`，Spring AI 版从 `@Tool` 方法生成 `ToolCallback`。

```text
springAiReActExecutor.execute(...)
```

Service 不直接写循环。循环算法交给 Executor，Service 只负责业务编排。

关键代码 2：动作型工具回调

```java
SpringAiActionToolHandler actionHandler = (toolCallId, toolName, arguments, confirmMessage) ->
        pendingActionService.createPending(
                resolvedConversationId,
                toolCallId,
                toolName,
                toJsonString(arguments),
                confirmMessage
        ).getId();
```

逐块讲解：

```text
SpringAiActionToolHandler
```

它把“动作型工具阻断后怎么创建 pending_action”从 Executor 里抽出来。Executor 只关心循环，不直接依赖 `PendingActionService`。

```text
createPending(...)
```

这里没有绑定 `agent_run_id`。原因是当前 `PendingActionService.confirm()` 绑定的是手写版恢复流程，不能拿 Spring AI Message 快照强行恢复。第 6 阶段再专门处理。

关键代码 3：持久化结果

```java
private void persistRun(Long runId, SpringAiAgentExecutionResult result) {
    agentRunService.saveSnapshot(
            runId,
            toSnapshot(result.messagesSnapshot()),
            result.steps(),
            result.steps().isEmpty() ? 0 : result.steps().get(result.steps().size() - 1).stepIndex()
    );

    if (result.pendingActionId() != null) {
        agentRunService.markBlockedOnConfirm(runId);
        return;
    }
    if (result.truncated()) {
        agentRunService.markFinished(runId, AgentRunService.STATUS_TRUNCATED, result.finalAnswer(), null);
        return;
    }
    if (result.finished()) {
        agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, result.finalAnswer(), null);
        return;
    }
    agentRunService.markFinished(runId, AgentRunService.STATUS_FAILED, result.finalAnswer(), "未知失败");
}
```

逐块讲解：

```text
saveSnapshot(...)
```

无论成功、截断还是阻断，都先保存快照。这是线上排查的前提。

```text
pendingActionId != null -> BLOCKED_ON_CONFIRM
truncated -> TRUNCATED
finished -> DONE
```

这里把 Executor 的 stopReason 语义映射成数据库状态。

和其它文件的关系：

```text
SpringAiAgentService
  -> ConversationService：会话
  -> AgentRunService：总账
  -> AgentStepService：明细
  -> SpringAiTools：工具来源
  -> SpringAiReActExecutor：循环
```

## 文件 3：SpringAiReActExecutor.java

位置：`src/main/java/com/example/aiagent/springai/agent/SpringAiReActExecutor.java`

关键代码 1：主循环

```java
for (int iteration = 1; iteration <= agentProperties.getMaxIterations(); iteration++) {
    ChatResponse response = callModel(messages, toolCallbacks);
    AssistantMessage assistant = response.getResult().getOutput();
    String thought = assistant.getText();

    if (!assistant.hasToolCalls()) {
        String finalAnswer = StringUtils.hasText(thought) ? thought : "";
        steps.add(new AgentStep(iteration, finalAnswer, "FINAL", null, null, finalAnswer, cost, true));
        messages.add(assistant);
        return new SpringAiAgentExecutionResult(
                finalAnswer, steps, true, false, null,
                List.copyOf(messages), "FINAL_ANSWER"
        );
    }

    messages.add(assistant);
    ...
}
```

逐块讲解：

```text
for (... <= maxIterations)
```

这是生产 Agent 的硬刹车。模型再想继续，也不能超过配置上限。

```text
callModel(messages, toolCallbacks)
```

每一轮都让模型决定下一步：直接回答、调用工具、调用 finish。

```text
!assistant.hasToolCalls()
```

没有工具调用，说明模型已经自然回答。stopReason 是 `FINAL_ANSWER`。

```text
messages.add(assistant)
```

最终回答也要写进快照。这样 `agent_run.messages_snapshot` 能完整回放到结束状态。

关键代码 2：finish 工具

```java
if (FINISH_TOOL.equals(toolName)) {
    String finalAnswer = arguments.path("answer").asText(thought);
    steps.add(new AgentStep(
            iteration, thought, "FINAL",
            FINISH_TOOL, arguments, finalAnswer,
            System.currentTimeMillis() - stepStart, true
    ));
    return new SpringAiAgentExecutionResult(
            finalAnswer, steps, true, false, null,
            List.copyOf(messages), "FINISH_TOOL"
    );
}
```

逐块讲解：

```text
finish
```

它不是业务工具，而是模型显式告诉后端“我已经完成”。这样比单纯判断没有 tool_calls 更可控。

```text
arguments.path("answer")
```

最终回答从工具参数里取。模型调用 `finish({answer: "..."})`，后端不需要真的执行一个外部动作。

关键代码 3：动作型工具阻断

```java
ToolRiskLevel riskLevel = toolGateway.riskLevelOf(toolName);
if (riskLevel == ToolRiskLevel.ACTION && !agentProperties.isAllowActionToolInLoop()) {
    AiTool tool = toolRegistry.getTool(toolName);
    String confirmMessage = tool != null
            ? tool.buildConfirmMessage(arguments)
            : "即将执行动作型工具：" + toolName + "，请确认是否执行？";
    Long pendingActionId = actionHandler.onActionToolBlocked(
            toolCallId, toolName, arguments, confirmMessage);
    steps.add(new AgentStep(iteration, thought, "ACTION_TOOL_BLOCKED", toolName, arguments, "等待用户确认后执行", cost, true));
    return new SpringAiAgentExecutionResult(
            confirmMessage, steps, false, false, pendingActionId,
            List.copyOf(messages), "BLOCKED_ON_CONFIRM"
    );
}
```

逐块讲解：

```text
toolGateway.riskLevelOf(toolName)
```

复用手写版的工具风险分级。Spring AI 版工具声明不同，但安全规则不能变。

```text
ACTION && !allowActionToolInLoop
```

默认不允许 Agent 在循环里直接执行副作用工具。这是企业级 Agent 的安全红线。

```text
actionHandler.onActionToolBlocked(...)
```

Executor 通过回调创建 pending_action，避免把数据库细节塞进循环引擎。

关键代码 4：执行 Spring AI ToolCallback

```java
ToolCallback callback = callbackMap.get(toolName);
try {
    if (callback == null) {
        throw new IllegalStateException("Spring AI 未注册工具：" + toolName);
    }
    observation = callback.call(toolCall.arguments());
    success = true;
} catch (Exception ex) {
    observation = "工具执行失败：" + ex.getMessage();
    success = false;
}

messages.add(ToolResponseMessage.builder()
        .responses(List.of(new ToolResponseMessage.ToolResponse(
                toolCallId, toolName, observation)))
        .build());
```

逐块讲解：

```text
callback.call(toolCall.arguments())
```

Spring AI 会负责把 JSON 字符串反序列化给 `@Tool` 方法，并把返回值转成字符串。

```text
success=false
```

工具失败不直接让整个请求异常退出，而是作为 Observation 喂回模型。模型可以换策略或向用户解释。

```text
ToolResponseMessage
```

这是 Spring AI 对 `role=tool` 的类型化表达。下一轮模型必须看到它，才能把工具结果和 tool_call_id 对齐。

关键代码 5：maxIterations 截断

```java
String truncatedAnswer = "已达到最大推理步数（" + agentProperties.getMaxIterations()
        + "），任务未能完成。请缩小问题范围或拆分成多个子任务。";
steps.add(new AgentStep(
        agentProperties.getMaxIterations(), "",
        "TRUNCATED", null, null, truncatedAnswer,
        0, false
));
return new SpringAiAgentExecutionResult(
        truncatedAnswer, steps, false, true, null,
        List.copyOf(messages), "MAX_ITERATIONS"
);
```

逐块讲解：

```text
TRUNCATED
```

这是后端强制停止，不是模型自然结束。`success=false` 是为了让前端和日志能明显区分。

```text
MAX_ITERATIONS
```

这是面试和生产排查都要能讲清的 stopReason：模型没有完成，但系统主动刹车。

## 文件 4：SpringAiTools.java

位置：`src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java`

关键代码：

```java
@Tool(name = "queryKnowledge",
        description = "查询公司知识库（员工手册、考勤制度、请假制度、报销制度等公司政策）。")
public String queryKnowledge(
        @ToolParam(description = "要查询的问题，例如'年假有几天'或'报销审批流程'。")
        String query,
        @ToolParam(required = false, description = "返回的检索结果数量，默认 3，最大 5。")
        Integer topK) {
    ...
    List<SearchResult> results = hybridSearchService.search(normalizedQuery, normalizedTopK);
    ...
}
```

逐块讲解：

```text
@Tool(name = "queryKnowledge")
```

工具名就是模型看到的函数名。它必须稳定，否则 Prompt、测试、前端调试都会受影响。

```text
@ToolParam
```

参数描述会进入 JSON Schema。模型越清楚参数含义，生成参数越稳定。

```text
hybridSearchService.search(...)
```

这里复用第 4 阶段的混合检索能力。Agent 不重新实现 RAG，而是把 RAG 作为一个工具使用。

另一个关键工具：

```java
@Tool(name = "sendNotification",
        description = "模拟发送业务通知。...")
public String sendNotification(...) {
    ...
    return sendNotificationTool.execute(arguments);
}
```

逐块讲解：

```text
sendNotification
```

它是动作型工具。声明为 `@Tool` 是为了让模型能规划这一步；真正执行前由 `SpringAiReActExecutor` 根据风险等级拦截。

```text
sendNotificationTool.execute(arguments)
```

如果配置允许循环内执行动作工具，Spring AI 版仍复用手写版工具逻辑，保证双轨行为一致。

## 文件 5：SpringAiAgentExecutionResult.java

位置：`src/main/java/com/example/aiagent/springai/agent/SpringAiAgentExecutionResult.java`

关键代码：

```java
public record SpringAiAgentExecutionResult(
        String finalAnswer,
        List<AgentStep> steps,
        boolean finished,
        boolean truncated,
        Long pendingActionId,
        List<Message> messagesSnapshot,
        String stopReason
) {
}
```

逐项讲解：

```text
finalAnswer
```

可能是真正回答，也可能是“请确认是否执行”的提示。

```text
steps
```

内存里的 Thought/Action/Observation 明细，后续会落 `agent_step`。

```text
finished / truncated / pendingActionId
```

这三个字段决定 Service 如何更新 `agent_run.status`。

```text
messagesSnapshot
```

用于调试快照。当前 v2 不基于它自动恢复，恢复留到第 6 阶段。

```text
stopReason
```

第 5 阶段最关键的语义字段，告诉你 Agent 为什么停。

## 文件 6：AgentStepEntity.java / AgentStepService.java

位置：

```text
src/main/java/com/example/aiagent/entity/AgentStepEntity.java
src/main/java/com/example/aiagent/service/AgentStepService.java
```

关键代码：

```java
@TableName("agent_step")
public class AgentStepEntity {
    private Long agentRunId;
    private Integer stepIndex;
    private String thought;
    private String actionType;
    private String toolName;
    private String argumentsJson;
    private String observation;
    private Long durationMs;
    private Boolean success;
    private String traceId;
}
```

逐块讲解：

```text
agentRunId
```

把多条 step 归到一次 run 下。没有它，就无法按一次 Agent 执行回放。

```text
thought / actionType / observation
```

这是 ReAct 三段式的数据库表达。`thought` 来自 assistant content，`actionType` 说明本轮做什么，`observation` 是工具结果或最终回答。

```text
argumentsJson
```

参数保存成字符串，而不是 JsonNode。数据库字段需要稳定类型，DTO 可以是 JsonNode。

服务层关键代码：

```java
public void saveStep(Long agentRunId, String traceId, AgentStep step) {
    AgentStepEntity entity = new AgentStepEntity();
    entity.setAgentRunId(agentRunId);
    entity.setStepIndex(step.stepIndex());
    entity.setThought(step.thought());
    entity.setActionType(step.actionType());
    entity.setToolName(step.toolName());
    entity.setArgumentsJson(toJson(step));
    entity.setObservation(step.observation());
    entity.setDurationMs(step.durationMs());
    entity.setSuccess(step.success());
    entity.setTraceId(traceId);
    agentStepMapper.insert(entity);
}
```

逐块讲解：

```text
Service 转 Entity
```

Controller 和 Executor 都不直接碰 Mapper。以后如果改成批量写入或异步写入，只改 Service。

```text
toJson(step)
```

只序列化工具参数。没有参数的 FINAL/TRUNCATED 步骤写 null。

## 文件 7：SpringAiReActExecutorTest.java

位置：`src/test/java/com/example/aiagent/springai/agent/SpringAiReActExecutorTest.java`

关键代码：

```java
class SpringAiReActExecutorTest {

    @Test
    void shouldFinishWhenModelReturnsPlainAssistantMessage() { ... }

    @Test
    void shouldExecuteToolAndContinueUntilFinalAnswer() { ... }

    @Test
    void shouldStopWhenModelCallsFinishTool() { ... }

    @Test
    void shouldBlockActionToolAndReturnPendingActionId() { ... }

    @Test
    void shouldTruncateWhenMaxIterationsReached() { ... }
}
```

逐块讲解：

```text
不用真实 LLM
```

循环控制测试必须稳定。真实模型可能今天调工具、明天直接回答，无法断言 stopReason。

```text
StubChatModel
```

每次 `call(Prompt)` 返回一个预设 `AssistantMessage`，模拟模型行为。

```text
calculateTool()
```

测试里手写一个最小 `ToolCallback`，验证 Executor 会调用 Spring AI 工具回调，而不是手写 ToolRegistry。

覆盖的 stopReason：

```text
FINAL_ANSWER
FINISH_TOOL
BLOCKED_ON_CONFIRM
MAX_ITERATIONS
```

---

## 4. 阶段总流程图

```text
POST /api/v2/agent/chat
  |
  v
SpringAiAgentController.chat()
  |
  v
SpringAiAgentService.chat()
  |
  +--> ConversationService.resolveConversationId()
  +--> ConversationService.addMessage(user)
  +--> AgentRunService.createRun()
  +--> buildInitialMessages()
  +--> MethodToolCallbackProvider(@Tool -> ToolCallback)
  |
  v
SpringAiReActExecutor.execute()
  |
  +--> for iteration <= maxIterations
        |
        +--> ChatModel.call(Prompt(messages, toolCallbacks))
        |
        +--> AssistantMessage.hasToolCalls() == false
        |       |
        |       +--> AgentStep(FINAL)
        |       +--> stopReason=FINAL_ANSWER
        |
        +--> toolName == finish
        |       |
        |       +--> AgentStep(FINAL)
        |       +--> stopReason=FINISH_TOOL
        |
        +--> riskLevel == ACTION
        |       |
        |       +--> SpringAiActionToolHandler
        |       +--> PendingActionService.createPending()
        |       +--> AgentStep(ACTION_TOOL_BLOCKED)
        |       +--> stopReason=BLOCKED_ON_CONFIRM
        |
        +--> normal tool
                |
                +--> ToolCallback.call(arguments)
                +--> AgentStep(TOOL / ERROR)
                +--> ToolResponseMessage
                +--> 下一轮
  |
  +--> maxIterations 用完
        |
        +--> AgentStep(TRUNCATED)
        +--> stopReason=MAX_ITERATIONS
  |
  v
SpringAiAgentService.persistRun()
  |
  +--> AgentRunService.saveSnapshot()
  +--> AgentStepService.saveStep()
  +--> ConversationService.addMessage(assistant)
  |
  v
SpringAiAgentResponse
```

---

## 5. 阅读完成自测题（带答案）

### 1. 为什么第 5 阶段没有直接让 ToolCallingAdvisor 自动跑完？

答案：因为本阶段重点是 `trace`、`stopReason`、`maxIterations` 和动作型工具阻断。自动循环更省代码，但中间步骤不容易逐步落 `agent_step`。显式循环仍使用 Spring AI 的 `Message`、`ToolCallback`、`ToolResponseMessage`，不是退回手写 HTTP。

### 2. `ToolResponseMessage` 对应手写协议里的什么？

答案：对应手写 OpenAI 协议里的 `role=tool` 消息。它必须跟在带 tool calls 的 `AssistantMessage` 后面，模型下一轮才能把工具结果和 tool_call_id 对齐。

### 3. `FINAL_ANSWER` 和 `FINISH_TOOL` 有什么区别？

答案：`FINAL_ANSWER` 是模型没有返回 tool_calls，直接用 assistant content 回答；`FINISH_TOOL` 是模型显式调用 `finish` 工具，并把最终答案放在 `answer` 参数里。前者是自然结束，后者是显式结束。

### 4. 为什么动作型工具默认不允许在循环里直接执行？

答案：动作型工具有副作用，比如发通知、改状态。模型可能误判或被用户诱导。生产系统必须先创建 `pending_action`，让用户确认后再执行。

### 5. `agent_run` 和 `agent_step` 的区别是什么？

答案：`agent_run` 是一次 Agent 执行的总账，记录状态、最终答案、快照；`agent_step` 是明细账，记录每一轮 Thought/Action/Observation、工具参数、结果、耗时和 traceId。

### 6. 为什么单元测试不用真实模型？

答案：真实模型输出不稳定，无法稳定复现工具调用、finish、截断等边界。测试 ReAct 内核时应该用 fake `ChatModel` 固定返回，让断言只关注循环控制。

### 7. `maxIterations` 到达后为什么不是异常，而是 `TRUNCATED`？

答案：达到最大轮数是预期内的安全兜底，不是系统崩溃。返回 `TRUNCATED` 可以让前端提示用户缩小问题范围，也方便日志区分“模型没完成”和“程序异常”。

### 8. Spring AI 版和手写版最大的共同点是什么？

答案：共同点是 ReAct 本质没变：模型决定工具、后端执行工具、工具结果喂回模型、循环直到结束或截断。区别只是协议表达从手写 JSON 变成 Spring AI 类型体系。

### 9. 为什么 `SpringAiActionToolHandler` 要做成回调接口？

答案：Executor 是循环算法，不应该知道 pending_action 表和会话细节。回调让 Service 决定怎么创建待确认动作，保持算法和业务编排解耦。

### 10. 线上排查一次 Agent 异常，应该先看什么？

答案：先拿响应里的 `runId` 查 `agent_run` 状态，再查 `/api/v2/agent/runs/{runId}/steps` 回放 `agent_step`。重点看最后一个 step 的 `actionType`、`toolName`、`argumentsJson`、`observation` 和 `success`。
