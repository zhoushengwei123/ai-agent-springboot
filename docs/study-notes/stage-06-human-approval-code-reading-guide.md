# 第六阶段代码阅读指南：Human Approval（自定义 Advisor）

阅读时间：约 90-120 分钟  
阅读方法：按一次 `POST /api/v2/agent/chat` -> `POST /api/v2/agent/confirm/{id}` 的真实执行顺序读。

---

## 1. 阅读前整体认知

这一阶段有 **三条线**：

```text
第一条线：同步审批阻断
  /api/v2/agent/chat
    -> SpringAiAgentController
    -> SpringAiApprovalAgentService.chat()
    -> ChatClient + ApprovalRequiredAdvisor
    -> create pending_action
    -> 返回 BLOCKED_ON_CONFIRM

第二条线：确认后恢复
  /api/v2/agent/confirm/{id}
    -> SpringAiAgentController.confirm()
    -> SpringAiApprovalAgentService.confirm()
    -> PendingActionService.confirm()
    -> 真正执行 sendNotification
    -> SpringAiApprovalAgentService.resumeWithObservation()
    -> 从快照继续完成回答

第三条线：快照协议
  Spring AI Message
    <-> SpringAiMessageSnapshotCodec
    <-> agent_run.messages_snapshot / steps_snapshot

补充一条：

```text
第四条线：流式优雅中断
  /api/v2/agent/stream
    -> SpringAiApprovalAgentService.stream()
    -> 复用同一套审批主逻辑
    -> 命中动作型工具时发 approval-required 事件
    -> [DONE] 正常收尾
```
```

这阶段的入口不再是显式 `SpringAiReActExecutor`，而是：

```text
ChatClient
  + ApprovalRequiredAdvisor
  + ToolCallingAdvisor 默认循环能力
```

也就是：**第五阶段学“把循环展开”，第六阶段学“怎么挂回框架扩展点”。**

---

## 2. 基础知识

### 知识点 1：什么是 Advisor

先用最朴素的话讲：

```text
Advisor = ChatClient 调模型前后的一层可插拔拦截器
```

你可以把它理解成：

- Spring MVC 里的 `HandlerInterceptor`
- MyBatis 里的 `Interceptor`
- AOP 里的 around advice

只不过这里拦的是 **大模型调用链**。

Spring AI 里常见的 Advisor：

- `MessageChatMemoryAdvisor`：在请求前注入历史消息，请求后存回消息
- `HybridRetrievalAdvisor`：在请求前先做 RAG 检索，再把资料注入 Prompt
- `ToolCallingAdvisor`：模型返回 `tool_calls` 后，自动执行工具并递归进入下一轮

第六阶段做的是：

- `ApprovalRequiredAdvisor`
  - 位置：工具真正执行前
  - 作用：把动作型工具从“自动执行”改成“先中断，等确认”

### 知识点 2：为什么第六阶段必须保留 `assistant tool_calls`

恢复时的关键协议：

```text
assistant (带 tool_calls)
  -> tool response
  -> 模型继续推理
```

如果快照里只有：

```json
{"messageType":"ASSISTANT","text":"我准备发通知"}
```

而没有：

```json
"toolCalls": [
  {
    "id": "...",
    "name": "sendNotification",
    "arguments": "{...}"
  }
]
```

那 confirm 后你根本没法把 tool response 对回原来的动作。

所以第六阶段真正要保存的不是“文本”，而是**协议关系**。

### 知识点 3：为什么用异常做中断信号

因为 Advisor 身处框架内部，不适合自己组 HTTP JSON。

更合理的层次是：

```text
Advisor:
  只负责发现“这里要中断”
  抛出带上下文的异常

Service:
  决定怎么保存
  决定怎么回前端
  决定 confirm 后怎么恢复
```

这就是这阶段的 `ApprovalRequiredInterruptionException`。

---

## 3. 按执行顺序逐文件精读

## 文件 1：SpringAiAgentController.java

**位置**：`src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java`

这是第六阶段的 HTTP 入口。

**关键代码块**：

```java
@PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public SpringAiAgentResponse chat(@Valid @RequestBody AgentRequest request) {
    return springAiApprovalAgentService.chat(request.conversationId(), request.message());
}

@PostMapping(value = "/confirm/{pendingActionId}",
        produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public SpringAiAgentResponse confirm(@PathVariable Long pendingActionId) {
    return springAiApprovalAgentService.confirm(pendingActionId);
}
```

**逐块讲解**：

- `/chat`：只是把用户问题交给第六阶段 Service
- `/confirm/{pendingActionId}`：把审批确认动作交给 Service
- Controller 本身不做任何快照恢复逻辑

为什么这么做：

- 恢复逻辑涉及数据库、工具执行、模型继续推理
- 这是典型业务编排，不应该塞进 Controller

和其它文件的关系：

- 调 `SpringAiApprovalAgentService`
- 复用已有 `AgentRequest`

---

## 文件 2：SpringAiApprovalAgentService.java

**位置**：`src/main/java/com/example/aiagent/springai/agent/SpringAiApprovalAgentService.java`

这是第六阶段最重要的业务编排层。

### 代码块 1：构造函数里关闭默认 ToolCallingAdvisor，换上自定义 Advisor

```java
this.chatClient = chatClientBuilder
        .defaultAdvisors(AdvisorParams.toolCallingAdvisorAutoRegister(false))
        .defaultAdvisors(approvalRequiredAdvisor)
        .build();
```

**为什么这段是第六阶段的关键拐点：**

- Spring AI 默认会自动注册一个 `ToolCallingAdvisor`
- 如果你不关掉它，再加一个 `ApprovalRequiredAdvisor`
- 链上就会同时出现两套“工具循环”逻辑，顺序会失控

所以这里先关默认，再把我们自己的装进去。

注意：

- `ApprovalRequiredAdvisor` 本身继承 `ToolCallingAdvisor`
- 它不是“另加一个审批 Advisor”，而是“带审批能力的工具循环 Advisor”

### 代码块 2：同步 chat 主入口

```java
String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);
conversationService.addMessage(resolvedConversationId, "user", userMessage);

AgentRunEntity run = agentRunService.createRun(resolvedConversationId);
List<Message> initialMessages = buildInitialMessages(resolvedConversationId);

ChatClientResponse response = executeOnce(run.getId(), resolvedConversationId, initialMessages);
```

**逐步讲解**：

1. 先解析会话 ID  
   和手写版共用 `chat_session` / `chat_message`

2. 先把本次 user 消息落库  
   这样后面 `buildInitialMessages()` 再回读历史时，本次输入已经在历史里

3. 创建 `agent_run`  
   第六阶段恢复的总账

4. 构造 Spring AI Message 列表  
   不再自己拼 OpenAI 风格 `Map role/content`

5. 调 `executeOnce()`  
   真正把请求送进 `ChatClient + ApprovalRequiredAdvisor`

### 代码块 3：阻断分支

```java
} catch (RuntimeException ex) {
    ApprovalSignal signal = extractApprovalSignal(ex);
    ...
    persistBlockedRun(run.getId(), signal.interruption().messagesSnapshot(), steps);
    return new SpringAiAgentResponse(... "BLOCKED_ON_CONFIRM" ...);
}
```

**为什么这里 catch 的是 `RuntimeException`：**

- Advisor 抛出的中断信号最终是 `ApprovalRequiredInterruptionException`
- 它是运行时异常，不会走正常返回
- Service 在这里接住后，做三件事：
  1. 保存快照
  2. 标记 `agent_run=BLOCKED_ON_CONFIRM`
  3. 返回 `pendingActionId`

**注意这一步没有把 assistant 回答写入会话历史。**

原因：

- 这不是最终回答
- 只是一个审批提示
- 真正的 assistant 最终回答应该在 confirm 后恢复完成时再落库

### 代码块 4：confirm 后恢复

```java
List<Message> snapshotMessages = snapshotCodec.fromSnapshot(
        agentRunService.deserializeMessages(run.getMessagesSnapshot())
);
List<Message> resumedMessages = new ArrayList<>(snapshotMessages);
resumedMessages.add(ToolResponseMessage.builder()
        .responses(List.of(new ToolResponseMessage.ToolResponse(
                toolCallId, toolName, observation
        )))
        .build());
```

这段是整个第六阶段最值得背下来的恢复逻辑。

**为什么这样写：**

- 阻断时快照末尾已经有 `assistant(tool_calls)`
- confirm 后我们拿到了工具真实执行结果
- 只差一条 `ToolResponseMessage`

把它补进去以后，模型看到的上下文就变成：

```text
...历史
assistant(tool_calls=sendNotification)
tool(response=真实发送结果)
```

这正是工具循环里下一拍应该看到的上下文。

因此模型可以“接着往后想”，而不是“重新再想一遍”。

### 代码块 5：流式为什么改成“确定性审批流”

```java
StreamExecutionOutcome outcome = executeStreamingOutcome(runId, conversationId, initialMessages);
if (outcome.requiresConfirmation()) {
    emitter.send(SseEmitter.event().name("approval-required").data(...));
    emitter.send(SseEmitter.event().data("[DONE]"));
    emitter.complete();
    return;
}
```

这段是这次补齐流式链路时最重要的取舍。

为什么不继续强依赖 `ChatClient.stream().content()`：

- reactive 工具循环内部时序更复杂
- 第六阶段真正的验收点不是“逐 token 输出多丝滑”
- 而是“命中动作型工具时，流能不能优雅中断，而不是直接炸掉”

所以这里改成：

```text
先走和同步完全一致的审批主逻辑
再把阶段结果翻译成 SSE 事件
```

优点：

- 同步 / 流式审批判定完全一致
- `approval-required` 事件稳定可复现
- confirm 后恢复逻辑仍然复用同一套 `pending_action + agent_run`

代价：

- 当前不是底层 token 级真实推流
- 而是“服务端拿到阶段结果后再按片段发 SSE”

对第六阶段来说，这个代价是合理的，因为验收重点在 Human Approval，不在 token 渲染。

### 代码块 6：为什么不再写 `agent_step` 表

```java
private void rewriteSteps(Long runId, List<AgentStep> steps) {
    log.debug("Spring AI Approval 链路本次仅写 steps_snapshot，不写 agent_step 明细。runId={}, stepCount={}",
            runId, steps.size());
}
```

这一段不是偷懒，是明确取舍。

原因：

- 当前本地 PG 没有 `agent_step` 表
- 在事务内访问不存在的表，会把整个事务打成 rollback-only
- 这样连已经成功的 `pending_action` / `agent_run` 都要回滚

所以本轮做法是：

- `agent_run.steps_snapshot`：保留，作为恢复主账
- `agent_step` 明细表：先降级，不让它反过来拖死主链路

这个决定很工程化，面试里是能讲分的。

---

## 文件 3：ApprovalRequiredAdvisor.java

**位置**：`src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisor.java`

这是第六阶段真正的“interrupt 点”。

### 代码块 1：为什么继承 ToolCallingAdvisor

```java
public class ApprovalRequiredAdvisor extends ToolCallingAdvisor
```

这行的意思不是“重写整套工具循环”，而是：

```text
复用默认工具循环
只改动作型工具执行前的那一刀
```

### 代码块 2：同步和流式都先缓存 request

```java
protected ChatClientRequest doBeforeCall(ChatClientRequest request, CallAdvisorChain chain) {
    currentRequest.set(request);
    cacheRequest(request);
    return request;
}
```

为什么要缓存：

- `doAfterCall()` / `doAfterStream()` 只给你 `response`
- 但做审批中断时，既要看 `response` 里的 tool_calls
- 又要拿 `request.prompt().getInstructions()` 作为快照

所以先存起来，后面再取。

### 代码块 3：真正的阻断点

```java
for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
    ToolRiskLevel riskLevel = toolGateway.riskLevelOf(toolName);
    if (riskLevel != ToolRiskLevel.ACTION) {
        continue;
    }
    ...
    PendingActionEntity pendingAction = pendingActionService.createPendingForRun(...);
    ...
    throw new ApprovalRequiredInterruptionException(new ApprovalRequiredException(...));
}
```

**逐步讲解**：

1. 遍历模型本轮返回的 `tool_calls`
2. 通过现有 `ToolGateway` 判断风险等级
3. 只有 `ACTION` 才阻断
4. 创建 `pending_action`
5. 复制当前消息快照
6. 把本轮 `assistant(tool_calls)` 也补进快照
7. 抛出中断异常

为什么要补 `assistant(tool_calls)`：

- 如果不补，confirm 后只能看到“之前有人说过一段话”
- 看不到“它具体想调哪个工具、toolCallId 是什么、参数是什么”
- 后面的 `ToolResponseMessage` 就没法对位

### 代码块 4：为什么流式用 `requestByRunId`

```java
private final ConcurrentMap<Long, ChatClientRequest> requestByRunId = new ConcurrentHashMap<>();
```

这是流式场景特有的坑。

同步里：

- `ThreadLocal` 基本够用

流式里：

- reactive 链可能切线程
- 单靠 `ThreadLocal` 可能拿不到 `doBeforeStream()` 那一拍保存的 request

解决：

- 用 `agentRunId` 作为 key
- 在 `doBeforeStream()` 存
- 在 `doAfterStream()` 再取

这就是为什么第六阶段要显式传：

```java
ApprovalRequiredAdvisorContext.AGENT_RUN_ID
```

---

## 文件 4：SpringAiMessageSnapshotCodec.java

**位置**：`src/main/java/com/example/aiagent/springai/advisor/SpringAiMessageSnapshotCodec.java`

这个类的职责很单一，但非常关键：**把 Spring AI Message 变成可落库 JSON，再恢复回来。**

### 代码块 1：保存 AssistantMessage.toolCalls

```java
if (message instanceof AssistantMessage assistantMessage && assistantMessage.hasToolCalls()) {
    ...
    toolCallItem.put("id", toolCall.id());
    toolCallItem.put("type", toolCall.type());
    toolCallItem.put("name", toolCall.name());
    toolCallItem.put("arguments", toolCall.arguments());
}
```

为什么四个字段都要存：

- `id`：confirm 后的 tool response 要靠它对位
- `type`：协议字段，通常是 `function`
- `name`：知道调的是什么工具
- `arguments`：恢复后要知道当时传的是什么参数

### 代码块 2：恢复 ToolResponseMessage

```java
yield ToolResponseMessage.builder().responses(restoredResponses).build();
```

这一句看着简单，但它意味着：

- 恢复不是回到“纯文本聊天”
- 恢复的是**Spring AI 工具协议里的工具结果消息**

这和第五阶段那个只保留 `text` 的调试快照，本质不是一个级别。

---

## 文件 5：PendingActionService.java

**位置**：`src/main/java/com/example/aiagent/service/PendingActionService.java`

第六阶段对它的核心升级不是 `createPendingForRun()`，而是 **confirm 后如何分发恢复引擎**。

### 代码块：按快照类型分发

```java
private void resumeLinkedRun(PendingActionEntity entity, String observation) {
    AgentRunEntity run = agentRunService.getById(entity.getAgentRunId());
    if (isSpringAiSnapshot(run.getMessagesSnapshot())) {
        springAiApprovalAgentService.resumeAfterApproval(...);
        return;
    }
    reactAgentService.resumeWithObservation(...);
}
```

为什么不加数据库字段 `engine_type`：

- 当然可以加
- 但这个阶段更推荐先做最小改动
- 直接根据快照结构判断已经够稳：
  - 手写版：`role/content`
  - Spring AI 版：`messageType/toolCalls/responses`

这体现的是：**先用结构事实解决问题，不急着扩表。**

---

## 4. 阶段总流程图

### 4.1 同步阻断

```text
POST /api/v2/agent/chat
  -> SpringAiAgentController.chat()
  -> SpringAiApprovalAgentService.chat()
  -> ConversationService.addMessage(user)
  -> AgentRunService.createRun()
  -> buildInitialMessages()
  -> ChatClient.prompt().call()
  -> ApprovalRequiredAdvisor.doAfterCall()
       -> 发现 sendNotification
       -> PendingActionService.createPendingForRun()
       -> 抛 ApprovalRequiredInterruptionException
  -> SpringAiApprovalAgentService catch
       -> save agent_run.messages_snapshot
       -> save agent_run.steps_snapshot
       -> mark BLOCKED_ON_CONFIRM
  -> 返回 pendingActionId + confirmMessage
```

### 4.2 confirm 后恢复

```text
POST /api/v2/agent/confirm/{pendingActionId}
  -> SpringAiAgentController.confirm()
  -> SpringAiApprovalAgentService.confirm()
  -> PendingActionService.confirm()
       -> 真正执行 sendNotification
       -> 判断 messages_snapshot 是 Spring AI 版
       -> SpringAiApprovalAgentService.resumeAfterApproval()
  -> SpringAiApprovalAgentService.resumeWithObservation()
       -> 反序列化 messages_snapshot
       -> 追加 ToolResponseMessage
       -> ChatClient.prompt().call()
       -> 模型给最终自然语言回答
       -> mark DONE
  -> 返回 FINAL_ANSWER
```

---

## 5. 阅读完成自测题（带答案）

### 题 1：为什么 `ApprovalRequiredAdvisor` 不是普通 `CallAdvisor`，而是继承 `ToolCallingAdvisor`？

答案：

- 因为我们要复用 Spring AI 已有的工具循环能力
- 第六阶段只改“动作型工具执行前的中断点”
- 继承后普通工具仍然自动循环，审批逻辑只覆盖高风险动作

### 题 2：为什么恢复时必须补一条 `ToolResponseMessage`？

答案：

- 因为阻断时快照末尾是 `assistant(tool_calls)`
- 下一拍模型本来就应该看到对应的 tool result
- 不补这条消息，就只能从头跑，不叫恢复

### 题 3：为什么 `pending_action` 不直接只关联 `conversationId`，还要带 `agentRunId`？

答案：

- `conversationId` 只能找到“这一整段聊天”
- `agentRunId` 才能定位“这一次被中断的具体执行”
- confirm 后恢复必须精确找到那次快照

### 题 4：为什么第六阶段还要写 `SpringAiMessageSnapshotCodec`，不能继续用第 5 阶段的调试快照？

答案：

- 第 5 阶段快照只够看，不够恢复
- 第 6 阶段必须保留工具协议细节
- `toolCalls` / `responses` 丢任何一个都无法精确恢复

### 题 5：为什么 `PendingActionService` 要根据快照结构分发到不同恢复实现？

答案：

- 项目双轨并存
- 手写版和 Spring AI 版都复用同一套 `pending_action`
- 但恢复入口不同，所以必须分发

### 题 6：为什么本轮把 `agent_step` 表降级成可选项？

答案：

- 因为它不是主恢复账本
- 在事务内访问本地缺失的 `agent_step` 表会把整个事务打成 rollback-only
- 与其让明细账拖死主链路，不如先保 `agent_run.steps_snapshot`

### 题 7：为什么流式接口这次没有继续走 `ChatClient.stream().content()` 直出，而是改成阶段结果转 SSE？

答案：

- 因为第六阶段验收重点是“优雅中断”
- 直接依赖 reactive 工具循环时序，不容易稳定暴露 `approval-required` 事件
- 先保证审批主逻辑和 SSE 语义稳定，再谈更细粒度的 token streaming，更符合这阶段目标

### 题 8：如果后面要把这套机制做成更强的生产版，你下一步会先补什么？

答案：

优先顺序建议：

1. 补齐 `agent_step` DDL 并恢复独立明细落库
2. 如果需要更真实的 token streaming，再往下钻 reactive 工具流时序
3. 给 `PendingActionEntity` / `AgentRunEntity` 加引擎类型字段，去掉快照结构推断
4. 把 confirm 后恢复改成异步事件驱动，避免工具执行和恢复长时间占同一请求

---

## 6. 一句话复盘

这一阶段最该读懂的不是“某个接口怎么返回 JSON”，而是：

```text
Spring AI 没有原生 interrupt 时，
你如何在 ToolCallingAdvisor 的执行前扩展点上，
自己造出一套可持久化、可确认、可恢复的中断协议。
```
