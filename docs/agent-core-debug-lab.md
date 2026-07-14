# Agent 核心机制 Debug 实战课

更新时间：2026-06-27

## 学习方式

结论：不要一次看完整个 Agent 系统。每次只 debug 一个最小闭环。

每一课固定流程：

1. 明确本课目标
2. 打 2-4 个断点
3. 发起一个最小请求或跑一个单测
4. 观察关键变量
5. 画出本次调用链
6. 回答 3 个面试级问题

## 总路线

| 课次 | 主题 | 你要掌握什么 |
|---|---|---|
| 第 1 课 | Agent 直接回答 | 不调工具时怎么结束 |
| 第 2 课 | Tool Calling | 模型怎么选择工具，后端怎么执行 |
| 第 3 课 | ReAct 循环 | Thought -> Action -> Observation 怎么循环 |
| 第 4 课 | maxIterations | Agent 怎么防死循环 |
| 第 5 课 | finish 工具 | 模型如何显式结束任务 |
| 第 6 课 | 动作型工具拦截 | 为什么不能让模型直接执行副作用操作 |
| 第 7 课 | Pending Action | 人工确认怎么落库 |
| 第 8 课 | 恢复执行 | 用户确认后怎么从 messages 快照继续 |
| 第 9 课 | Memory | 会话历史怎么进入模型上下文 |
| 第 10 课 | RAG + Agent | Agent 如何调用知识库工具 |
| 第 11 课 | Tool 安全 | 参数校验、权限、白名单怎么做 |
| 第 12 课 | Workflow | 为什么生产环境要用流程管住 Agent |

## 第 1 课：Agent 直接回答

目标：先搞懂“不调用工具”的最简单路径。

对应场景：

```text
用户问：什么是 RAG？
模型直接回答，不返回 tool_calls。
AgentExecutor 判断没有 tool_calls，生成 FINAL step，结束执行。
```

### 断点位置

打这些断点：

```text
src/main/java/com/example/aiagent/controller/AgentController.java
chat()

src/main/java/com/example/aiagent/service/ReActAgentService.java
chat()

src/main/java/com/example/aiagent/agent/AgentExecutor.java
execute()

src/main/java/com/example/aiagent/agent/AgentExecutor.java
if (!hasToolCalls)
```

### 推荐先跑单测

先不要直接调真实模型，先跑稳定单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldFinishImmediatelyWhenNoToolCalls test
```

你要观察：

```text
messages
assistantMessage
toolCalls
hasToolCalls
finalAnswer
steps
stopReason
messagesSnapshot
```

正确结果：

```text
hasToolCalls = false
steps[0].actionType = FINAL
result.finished = true
result.truncated = false
result.pendingActionId = null
result.stopReason = FINAL_ANSWER
```

### 本课调用链

```text
AgentExecutorTest
-> AgentExecutor.execute()
-> callModel()
-> assistantMessage
-> hasToolCalls=false
-> extractAssistantContent()
-> new AgentExecutionResult(...)
```

### 本课必须回答

1. Agent 什么情况下会结束？
2. `tool_calls` 为空为什么表示 Final Answer？
3. `steps` 和 `messagesSnapshot` 分别解决什么问题？

## 第 2 课：Tool Calling

目标：看懂模型返回工具调用后，后端怎么执行 Java 工具。

推荐单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldTurnToolErrorIntoObservation test
```

断点：

```text
AgentExecutor.execute()
readToolName()
readToolArguments()
toolRegistry.execute()
messages.add(buildToolResultMessage(...))
```

你要观察：

```text
toolName
arguments
toolCallId
run.result
run.error
messages 最后追加的 role=tool 消息
```

本课重点：

```text
模型不执行工具。
模型只返回 toolName + arguments。
真正执行工具的是 Java 后端。
```

## 第 3 课：ReAct 循环

目标：看懂 Thought -> Action -> Observation -> 下一轮 Thought。

推荐单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldTurnToolErrorIntoObservation test
```

观察重点：

```text
第 1 轮：模型调用工具
第 1 轮：工具失败，错误被写成 Observation
第 2 轮：模型基于 Observation 给最终回答
```

核心理解：

```text
工具失败不是直接 500。
错误会变成 Observation，让模型继续判断下一步。
```

## 第 4 课：maxIterations

目标：理解 Agent 为什么必须有刹车。

推荐单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldTruncateWhenReachingMaxIterations test
```

你要观察：

```text
iteration
maxIterationsTotal
steps.size()
result.truncated
result.stopReason
```

正确结果：

```text
result.finished = false
result.truncated = true
result.stopReason = MAX_ITERATIONS
```

面试表达：

```text
生产环境的 Agent 必须限制最大执行轮数，否则模型可能因为规划失败、工具失败或恶意 Prompt 进入无限循环。
```

## 第 5 课：finish 工具

目标：理解模型如何显式结束任务。

推荐单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldFinishWhenModelCallsFinishTool test
```

观察重点：

```text
toolName = finish
arguments.answer
result.finalAnswer
result.stopReason = FINISH_TOOL
```

本课重点：

```text
finish 不是业务工具，不注册到 ToolRegistry。
它只是 AgentExecutor 内部识别的结束信号。
```

## 第 6 课：动作型工具拦截

目标：理解 Human-in-the-loop。

推荐单测：

```powershell
mvn -Dtest=AgentExecutorTest#shouldBlockActionToolAndCreatePending test
```

断点：

```text
tool.isActionTool()
callbacks.onActionToolBlocked(...)
new AgentExecutionResult(...)
```

你要观察：

```text
toolName = sendNotification
isActionTool = true
allowActionToolInLoop = false
pendingActionId
messagesSnapshot 里是否包含 assistant tool_calls
```

正确结果：

```text
工具不会被 execute
创建 pending_action
Agent 暂停
stopReason = BLOCKED_ON_CONFIRM
```

## 后续规则

你每次学习只做一课。

你把当前单测跑起来、断点停住后，告诉我：

```text
我停在第 X 课第 Y 个断点了
```

然后把你看到的关键变量发我，我再带你往下一步走。
