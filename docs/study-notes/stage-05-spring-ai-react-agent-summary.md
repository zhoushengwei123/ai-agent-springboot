# 第 5 阶段总结：Spring AI 版 ReAct Agent + Trace

## 1. 本阶段做了什么

执行顺序：

```text
1. 阅读主纲第 5 阶段目标：Spring AI 版 ReAct Agent + Trace
2. 对照手写版 AgentExecutor / ReActAgentService，确认双轨并存边界
3. 核对本地 Spring AI 2.0.0 jar 的真实 API：
   - ChatModel#call(Prompt)
   - ToolCallingChatOptions.builder().toolCallbacks(...)
   - AssistantMessage#getToolCalls()
   - ToolResponseMessage.ToolResponse
   - MethodToolCallbackProvider#getToolCallbacks()
4. 新增 springai/agent 包：
   - SpringAiReActExecutor
   - SpringAiAgentService
   - SpringAiAgentController
   - SpringAiAgentExecutionResult
   - SpringAiActionToolHandler
   - SpringAiAgentResponse
5. 扩展 SpringAiTools，把业务查询、知识库查询、动作型通知、finish 工具暴露成 @Tool
6. 新增 agent_step Entity / Mapper / Service
7. 补 MySQL / PostgreSQL agent_run + agent_step DDL
8. 新增 SpringAiReActExecutorTest，覆盖 FINAL_ANSWER / TOOL / FINISH_TOOL / MAX_ITERATIONS
9. 运行聚焦测试、编译、全量测试
10. 更新主纲第 5 阶段状态
```

文件清单：

```text
src/main/java/com/example/aiagent/springai/agent/SpringAiReActExecutor.java
src/main/java/com/example/aiagent/springai/agent/SpringAiAgentService.java
src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java
src/main/java/com/example/aiagent/springai/agent/SpringAiAgentExecutionResult.java
src/main/java/com/example/aiagent/springai/agent/SpringAiActionToolHandler.java
src/main/java/com/example/aiagent/springai/agent/dto/SpringAiAgentResponse.java
src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java
src/main/java/com/example/aiagent/entity/AgentStepEntity.java
src/main/java/com/example/aiagent/mapper/AgentStepMapper.java
src/main/java/com/example/aiagent/service/AgentStepService.java
src/test/java/com/example/aiagent/springai/agent/SpringAiReActExecutorTest.java
docs/sql/mysql-schema.sql
docs/sql/postgresql-agent-schema.sql
docs/agent-production-master-plan-v2.md
```

## 2. 为什么要做

手写版 `AgentExecutor` 已经能跑 ReAct，但它直接拼 OpenAI 风格 JSON：

```text
messages: List<Map<String, Object>>
tools: List<Map<String, Object>>
tool_calls: JsonNode
role=tool: Map
```

这能帮助理解协议底层，但不是 Spring AI 项目里的主流写法。Spring AI 2.0 提供了类型体系：

```text
Message / AssistantMessage / ToolResponseMessage
ToolCallback / ToolDefinition
ChatModel / Prompt / ToolCallingChatOptions
```

第 5 阶段要解决的问题是：在不丢掉 `stopReason`、`maxIterations`、`agent_step trace` 的前提下，把 ReAct 内核迁移到 Spring AI 的工具协议上。

不做这一阶段的代价：

```text
1. 只能讲“我手写过 ReAct”，讲不出 Spring AI 生产项目怎么接工具协议
2. 用 ToolCallingAdvisor 自动循环时，中间步骤容易被框架吞掉，线上不好排查
3. 没有 agent_step 表，Agent 出错只能看最终回答，无法按 runId 回放 Thought/Action/Observation
4. maxIterations 和 stopReason 没有框架版实现，面试时容易停在概念层
```

## 3. 这么做的原因（设计取舍）

### 取舍 1：用 ChatModel + ToolCallback 显式循环，而不是直接交给 ToolCallingAdvisor 自动循环

主纲写的是 `ChatClient.tools(...) + ToolCallingAdvisor`。本阶段最终选择：

```text
ChatModel + Prompt + ToolCallingChatOptions + ToolCallback + ToolResponseMessage
```

原因：

```text
1. ToolCallingAdvisor 自动循环更省代码，但中间 tool call / observation 不容易逐步落 agent_step
2. 本阶段学习重点是 trace、stopReason、maxIterations，不是“让框架黑盒跑完”
3. ChatModel 仍然是 Spring AI 抽象，没有退回手写 HTTP JSON
4. ToolCallback 仍由 @Tool 生成，工具声明和参数 schema 仍走 Spring AI 协议
```

一句话：本阶段不是绕开 Spring AI，而是把 Spring AI 自动做的工具循环展开，方便学习和观测。

### 取舍 2：保留手写版，不替换 `/api/agent/chat`

新增接口是：

```text
POST /api/v2/agent/chat
GET  /api/v2/agent/runs/{runId}/steps
```

原因：

```text
1. 手写版 AgentExecutor 是理解协议的基准，不能删
2. Spring AI 版是框架化对照，路径放 /api/v2
3. 两套实现可以对比：手写 JSON vs Spring AI Message/ToolCallback
4. 面试表达更清楚：我既懂底层协议，也懂框架抽象
```

### 取舍 3：动作型工具先阻断，不在 v2 里做自动恢复

`sendNotification` 在 Spring AI 版里仍声明为 `@Tool`，但默认不会直接执行。`SpringAiReActExecutor` 会通过 `ToolGateway.riskLevelOf(toolName)` 判断风险，发现是 `ACTION` 且配置不允许时，创建 `pending_action` 并返回 `BLOCKED_ON_CONFIRM`。

本阶段不把 Spring AI 版 pending_action 绑定到 `agent_run_id` 自动恢复。

原因：

```text
1. 现有 PendingActionService.confirm() 会触发手写版 ReActAgentService.resumeWithObservation()
2. Spring AI Message 快照和手写 Map 快照结构不同，强行复用会污染恢复链路
3. 第 5 阶段先完成“阻断 + trace”，第 6 阶段再专门做 Human Approval 恢复
```

### 取舍 4：agent_run 存总账，agent_step 存明细

`agent_run` 记录一次执行的整体状态，`agent_step` 记录每一步。

```text
agent_run:
  status / final_answer / messages_snapshot / steps_snapshot / iteration_offset

agent_step:
  step_index / thought / action_type / tool_name / arguments_json / observation / duration_ms / trace_id
```

原因：

```text
1. 列表接口查 agent_run 就够了
2. 排查细节时再按 runId 查 agent_step
3. 每一步都有 trace_id，后续可接 Micrometer span
4. 数据库结构和内存 DTO 分离，避免接口字段变化影响表结构
```

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/springai/agent/SpringAiReActExecutor.java` | 新增 | Spring AI 版显式 ReAct 循环，负责模型调用、工具执行、stopReason、maxIterations |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiAgentService.java` | 新增 | v2 Agent 业务编排：会话、run、ToolCallback、执行、落库、响应 |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java` | 新增 | 暴露 `/api/v2/agent/chat` 和步骤回放接口 |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiAgentExecutionResult.java` | 新增 | Executor 和 Service 之间的内部结果契约 |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiActionToolHandler.java` | 新增 | 动作型工具阻断回调，把 pending_action 创建交给 Service |
| `src/main/java/com/example/aiagent/springai/agent/dto/SpringAiAgentResponse.java` | 新增 | v2 响应 DTO，包含 runId、traceId、stopReason、pendingActionId |
| `src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java` | 修改 | 新增 queryUserById、queryOrderStatus、queryKnowledge、sendNotification、finish 等 @Tool |
| `src/main/java/com/example/aiagent/entity/AgentStepEntity.java` | 新增 | agent_step 表 Entity |
| `src/main/java/com/example/aiagent/mapper/AgentStepMapper.java` | 新增 | agent_step 的 MyBatis-Plus Mapper |
| `src/main/java/com/example/aiagent/service/AgentStepService.java` | 新增 | 保存和回放 AgentStep |
| `src/test/java/com/example/aiagent/springai/agent/SpringAiReActExecutorTest.java` | 新增 | 隔离真实 LLM，验证 stopReason 和工具循环 |
| `docs/sql/mysql-schema.sql` | 修改 | 补 agent_run、agent_step、pending_action.agent_run_id |
| `docs/sql/postgresql-agent-schema.sql` | 修改 | 补 agent_step，调整 agent_run 重建顺序 |
| `docs/agent-production-master-plan-v2.md` | 修改 | 标记第 5 阶段完成 |

## 5. 验收结果

### 5.1 定向单测

命令：

```powershell
mvn -q "-Dtest=SpringAiReActExecutorTest" test
```

真实输出关键行：

```text
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.example.aiagent.springai.agent.SpringAiReActExecutorTest
```

说明：输出中有 Mockito 动态 agent warning，这是 JDK/Mockito 的运行时提示，不影响测试结果。

### 5.2 编译验证

命令：

```powershell
mvn -q "-DskipTests" compile
```

真实结果：

```text
命令退出码：0
无编译错误输出
```

### 5.3 全量测试

命令：

```powershell
mvn test
```

真实输出关键行：

```text
Tests run: 45, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-06-28T23:33:08+08:00
```

说明：全量测试日志里的中文乱码是终端显示编码问题，文件未坏，测试结果正常。

## 6. ★ 一道面试常问八股文题目

### 题目

Spring AI 的 `ToolCallingAdvisor` 和手写 ReAct `AgentExecutor` 有什么区别？生产环境如何同时保留可观测性和 `maxIterations`？

### 标准答案

1. `ToolCallingAdvisor` 是 Spring AI ChatClient Advisor 链里的工具调用组件。
   它会把工具定义传给模型，解析模型返回的 tool calls，执行 `ToolCallback`，再把工具结果追加回上下文，让模型继续生成。

2. 手写 ReAct `AgentExecutor` 是业务自己控制循环。
   后端显式维护 `messages`，自己解析 `tool_calls`，自己执行工具，自己追加 `role=tool` 结果，自己决定什么时候停止。

3. 框架版优点是少写协议细节。
   `@Tool`、`ToolCallback`、`ToolDefinition`、`ToolResponseMessage` 由 Spring AI 提供，参数 schema、工具调用消息格式更规范。

4. 手写版优点是控制力强。
   可以天然保留 `stopReason`、`maxIterations`、每一步 trace、Human Approval 中断点、恢复快照。

5. 生产环境不能只依赖黑盒自动循环。
   至少要有循环上限、工具超时、权限校验、动作型工具审批、工具调用审计、runId/traceId 回放。

6. 如果使用 `ToolCallingAdvisor` 自动循环，要通过自定义 Advisor、包装 `ToolCallback`、Observation/Micrometer、或显式循环来补足 trace 和上限。
   核心原则是：工具调用过程必须可观测、可截断、可审计。

### 本项目如何体现

本项目第 5 阶段没有直接把循环完全交给 `ToolCallingAdvisor`，而是使用 Spring AI 类型体系显式展开：

```text
ChatModel.call(Prompt)
ToolCallingChatOptions.toolCallbacks(...)
AssistantMessage.getToolCalls()
ToolCallback.call(arguments)
ToolResponseMessage.ToolResponse
```

这样既保留 Spring AI 的工具协议，又能继续保留：

```text
FINAL_ANSWER
FINISH_TOOL
MAX_ITERATIONS
BLOCKED_ON_CONFIRM
agent_run
agent_step
trace_id
```

### 加分点 / 深挖追问

追问 1：为什么不直接用 `ChatClient.tools()`？

回答：可以用，但自动循环会隐藏中间步骤。第 5 阶段目标是学习 trace 和 stopReason，所以选择显式循环。后续如果要回到 Advisor，可以包装 ToolCallback 或自定义 Advisor，把每次工具执行落 `agent_step`。

追问 2：为什么 `maxIterations` 重要？

回答：LLM 可能陷入重复查工具、参数修正失败、模型规划发散。没有循环上限会造成 token 浪费、接口长时间阻塞，甚至重复执行副作用工具。生产 Agent 必须有硬刹车。

追问 3：Tool result 为什么要追加成 `ToolResponseMessage`？

回答：模型返回 tool call 后，下一轮必须看到对应 tool call id 的工具结果，才能把 Action 和 Observation 对齐。手写协议里是 `role=tool`，Spring AI 里对应 `ToolResponseMessage`。

追问 4：动作型工具怎么处理？

回答：查询型工具可以直接执行；动作型工具默认阻断，写入 `pending_action`，返回 `BLOCKED_ON_CONFIRM`。确认后恢复属于下一阶段 Human Approval 的重点。
