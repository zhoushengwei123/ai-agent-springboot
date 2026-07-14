# 第六阶段总结：Human Approval（自定义 Advisor）

当前状态：**第六阶段主链路已打通：同步审批、确认恢复、流式优雅中断全部通过。**

---

## 1. 本阶段做了什么

按执行顺序：

1. 新增 Spring AI Advisor 版人工审批上下文协议与中断异常
2. 新增 Spring AI Message 快照编解码器，支持 `assistant tool_calls` / `tool response` 恢复
3. 新增 `ApprovalRequiredAdvisor`，在工具真正执行前拦截动作型工具
4. 新增 `SpringAiApprovalAgentService`，接管 `/api/v2/agent/chat`、`/api/v2/agent/confirm`、`/api/v2/agent/stream`
5. 修改 `PendingActionService.confirm()`，能根据快照类型分发到手写版或 Spring AI 版恢复
6. 修改 `SpringAiAgentController`，切到第六阶段入口
7. 补两个单元测试：Advisor 阻断测试、Message 快照恢复测试
8. 做本地命令验证：编译、单测、同步接口联调、流式接口冒烟

涉及文件：

- `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisorContext.java`
- `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredException.java`
- `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredInterruptionException.java`
- `src/main/java/com/example/aiagent/springai/advisor/SpringAiMessageSnapshotCodec.java`
- `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisor.java`
- `src/main/java/com/example/aiagent/springai/agent/SpringAiApprovalAgentService.java`
- `src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java`
- `src/main/java/com/example/aiagent/service/PendingActionService.java`
- `src/test/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisorTest.java`
- `src/test/java/com/example/aiagent/springai/advisor/SpringAiMessageSnapshotCodecTest.java`

---

## 2. 为什么要做

这一阶段解决的是**“模型提议高风险动作时，系统不能直接执行”**这个生产级问题。

如果不做：

- 模型一句话就可能直接发通知、改状态、做有副作用的动作
- 一旦模型理解错用户意图，后端已经执行完，事后补救成本很高
- Spring AI 默认的 ToolCallingAdvisor 会把“模型选工具 -> 执行工具”自动串起来，缺少人工审批这一刀
- 面试里也很难讲出你做过真正像 LangGraph `interrupt()` 的能力

这一阶段的目标不是“再写一个 Agent”，而是把已有 `pending_action + agent_run` 能力，**挂到 Spring AI Advisor 链上**。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么选“继承 ToolCallingAdvisor”，不重新手写一套流转

推荐原因：

- 第五阶段已经有显式循环执行器，底层原理已经讲过
- 第六阶段重点是**框架扩展点上的中断/恢复**
- 继承 `ToolCallingAdvisor`，可以直接复用：
  - tools schema 注入
  - 普通工具自动循环
  - 流式聚合与递归

也就是：**只改“工具执行前那一刀”**，不重做整个轮子。

### 3.2 为什么用“特定异常”把中断抛回业务层

因为 `Advisor` 不应该直接关心 HTTP 返回格式。

分层方式：

- `ApprovalRequiredAdvisor`：发现动作型工具、创建 `pending_action`、抛中断异常
- `SpringAiApprovalAgentService`：接异常、保存快照、返回 `pendingActionId`
- `PendingActionService.confirm()`：执行真实工具，再恢复

这样做的好处是：

- 业务层和框架层边界清楚
- 同步接口和流式接口都能复用同一套中断语义
- 后续如果要接 WebSocket / MQ / 任务队列，Advisor 层不用改

### 3.3 为什么要写 `SpringAiMessageSnapshotCodec`

因为第 5 阶段的 Spring AI 快照只有：

```json
{"messageType":"ASSISTANT","text":"..."}
```

这只能调试，**不能恢复**。

恢复必须保留：

1. `AssistantMessage.toolCalls`
2. `ToolResponseMessage.responses`

否则 confirm 后就不知道上一次模型到底调用了什么工具，也就只能从头跑，违背了第六阶段目标。

### 3.4 为什么 `PendingActionService` 要按快照类型分发恢复

当前项目是双轨并存：

- 手写版：`ReActAgentService`
- Spring AI 版：`SpringAiApprovalAgentService`

两边都复用 `pending_action` / `agent_run`，但恢复方式不同。

本轮取舍：

- **不新增数据库枚举字段**
- 直接根据 `messages_snapshot` JSON 结构判断
  - 有 `messageType`：Spring AI 版
  - 没有：手写版

原因：最小改动，不扩表，不破坏现有数据。

### 3.5 为什么本轮不再强依赖 `agent_step` 表

本地 PG 环境没有跑 `agent_step` DDL。

如果在同一个事务里去查不存在的 `agent_step` 表：

- PostgreSQL 会把事务标记为 rollback-only
- 最后连 `pending_action` / `agent_run` 主链路也一起回滚

所以本轮取舍是：

- 主恢复链路只依赖 `agent_run.steps_snapshot`
- `agent_step` 明细账先降级成可选增强项

提醒：这不是说 `agent_step` 不重要，而是**不能让可观测性明细账反过来打断主业务事务**。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisorContext.java` | 新增 | 定义 Advisor 与 Service 之间的上下文 key 协议 |
| `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredException.java` | 新增 | 定义人工审批中断上下文载体 |
| `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredInterruptionException.java` | 新增 | 把中断上下文包成真正可抛出的运行时异常 |
| `src/main/java/com/example/aiagent/springai/advisor/SpringAiMessageSnapshotCodec.java` | 新增 | 把 Spring AI Message 精确序列化/反序列化，支持恢复 |
| `src/main/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisor.java` | 新增 | 在工具执行前拦截动作型工具，创建 `pending_action` 并中断 |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiApprovalAgentService.java` | 新增 | 第六阶段主编排：同步 chat、stream、confirm、resume |
| `src/main/java/com/example/aiagent/springai/agent/SpringAiAgentController.java` | 修改 | `/api/v2/agent/*` 切到第六阶段入口 |
| `src/main/java/com/example/aiagent/service/PendingActionService.java` | 修改 | confirm 后可分发到 Spring AI 版恢复 |
| `src/test/java/com/example/aiagent/springai/advisor/ApprovalRequiredAdvisorTest.java` | 新增 | 验证动作型工具会被阻断并创建 `pending_action` |
| `src/test/java/com/example/aiagent/springai/advisor/SpringAiMessageSnapshotCodecTest.java` | 新增 | 验证 Message 快照可完整 round-trip |

---

## 5. 验收结果

### 5.1 自动化验证

命令：

```powershell
mvn "-Dtest=SpringAiMessageSnapshotCodecTest,ApprovalRequiredAdvisorTest" test
```

真实输出：

```text
[INFO] Running com.example.aiagent.springai.advisor.ApprovalRequiredAdvisorTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.892 s -- in com.example.aiagent.springai.advisor.ApprovalRequiredAdvisorTest
[INFO] Running com.example.aiagent.springai.advisor.SpringAiMessageSnapshotCodecTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.010 s -- in com.example.aiagent.springai.advisor.SpringAiMessageSnapshotCodecTest
[INFO] Results:
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

结论：

- `ApprovalRequiredAdvisor` 阻断逻辑：通过
- Spring AI Message 快照恢复协议：通过

### 5.2 同步接口联调

启动命令：

```powershell
mvn -DskipTests spring-boot:run "-Dspring-boot.run.arguments=--server.port=8083"
```

启动关键输出：

```text
Tomcat started on port 8083 (http) with context path '/'
Started AiAgentApplication in 4.63 seconds
```

#### 用例 A：触发人工审批阻断

命令：

```powershell
$body = @{ message = '请给用户 user:1 发送一条站内通知，内容是：这是一条第六阶段人工审批测试消息。'; conversationId = $null } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8083/api/v2/agent/chat -ContentType 'application/json; charset=utf-8' -Body $body | ConvertTo-Json -Depth 8
```

真实输出：

```json
{
  "conversationId": "1db0a838-f576-42c4-b92c-d2e24d3a455d",
  "runId": 35,
  "traceId": "springai-approval-35",
  "answer": "即将执行发送通知操作：\n  接收人：user:1\n  渠道：IN_APP\n  内容：这是一条第六阶段人工审批测试消息。\n请确认是否执行？",
  "steps": [
    {
      "stepIndex": 1,
      "thought": "",
      "actionType": "ACTION_TOOL_BLOCKED",
      "toolName": "sendNotification",
      "arguments": {
        "recipient": "user:1",
        "channel": "IN_APP",
        "templateCode": "GENERAL_NOTICE",
        "message": "这是一条第六阶段人工审批测试消息。"
      },
      "observation": "等待用户确认后执行",
      "durationMs": 0,
      "success": true
    }
  ],
  "finished": false,
  "truncated": false,
  "stopReason": "BLOCKED_ON_CONFIRM",
  "requiresConfirmation": true,
  "pendingActionId": 12
}
```

结论：**通过**

- 动作型工具未自动执行
- 返回了 `pendingActionId`
- `stopReason=BLOCKED_ON_CONFIRM`

#### 用例 B：确认后恢复执行

命令：

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8083/api/v2/agent/confirm/12 -ContentType 'application/json; charset=utf-8' | ConvertTo-Json -Depth 8
```

真实输出：

```json
{
  "conversationId": "1db0a838-f576-42c4-b92c-d2e24d3a455d",
  "runId": 35,
  "traceId": "springai-approval-35",
  "answer": "通知已成功模拟发送给用户 user:1，通知渠道为站内信（IN_APP），模板类型为通用通知（GENERAL_NOTICE），内容为“这是一条第六阶段人工审批测试消息”。当前处于学习阶段，未调用真实服务。",
  "steps": [
    {
      "stepIndex": 1,
      "thought": "",
      "actionType": "ACTION_TOOL_BLOCKED",
      "toolName": "sendNotification",
      "arguments": {
        "recipient": "user:1",
        "channel": "IN_APP",
        "templateCode": "GENERAL_NOTICE",
        "message": "这是一条第六阶段人工审批测试消息。"
      },
      "observation": "等待用户确认后执行",
      "durationMs": 0,
      "success": true
    },
    {
      "stepIndex": 2,
      "thought": "通知已成功模拟发送给用户 user:1，通知渠道为站内信（IN_APP），模板类型为通用通知（GENERAL_NOTICE），内容为“这是一条第六阶段人工审批测试消息”。当前处于学习阶段，未调用真实服务。",
      "actionType": "FINAL",
      "toolName": null,
      "arguments": null,
      "observation": "通知已成功模拟发送给用户 user:1，通知渠道为站内信（IN_APP），模板类型为通用通知（GENERAL_NOTICE），内容为“这是一条第六阶段人工审批测试消息”。当前处于学习阶段，未调用真实服务。",
      "durationMs": 0,
      "success": true
    }
  ],
  "finished": true,
  "truncated": false,
  "stopReason": "FINAL_ANSWER",
  "requiresConfirmation": false,
  "pendingActionId": null
}
```

结论：**通过**

- confirm 后真实执行了 `sendNotification`
- Agent 没有从头重跑，而是基于快照继续完成回答

### 5.3 流式接口联调

命令：

```powershell
$body = @{ message = '请给用户 user:1 发送一条站内通知，内容是：这是一条第六阶段流式人工审批测试消息。' } | ConvertTo-Json
Invoke-WebRequest -Method Post -Uri http://127.0.0.1:8083/api/v2/agent/stream -ContentType 'application/json; charset=utf-8' -Body $body -TimeoutSec 25 | Select-Object -ExpandProperty Content
```

真实输出（节选）：

```text
event:conversation
data:{"conversationId":"14b79614-921b-412b-846c-0951abf7b427","runId":38,"traceId":"springai-approval-38"}

event:approval-required
data:{"pendingActionId":13,"confirmMessage":"...","stopReason":"BLOCKED_ON_CONFIRM"}

data:[DONE]
```

结论：**通过**

- SSE 接口能先返回 `conversation` 事件
- 命中动作型工具后能返回 `approval-required` 事件
- 最后能用 `[DONE]` 正常收尾，不是直接 500 断流

提醒：

- 终端里看到的 `confirmMessage` 中文乱码，**属于 PowerShell 显示编码问题，服务端 UTF-8 数据本身未坏**
- 用浏览器前端或正确 UTF-8 客户端消费 SSE，内容是正常中文

#### 用例 C：流式触发后的 confirm 恢复

命令：

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8083/api/v2/agent/confirm/13 -ContentType 'application/json; charset=utf-8' | ConvertTo-Json -Depth 8
```

真实输出（节选）：

```json
{
  "runId": 38,
  "answer": "已成功模拟向用户 user:1 发送站内通知。通知内容为“这是一条第六阶段流式人工审批测试消息”，渠道为 IN_APP，模板编码为 GENERAL_NOTICE。当前为学习阶段模拟发送，未调用真实服务。",
  "finished": true,
  "stopReason": "FINAL_ANSWER"
}
```

结论：**通过**

### 5.4 额外环境结论

本地环境检测命令：

```powershell
Invoke-WebRequest -UseBasicParsing http://127.0.0.1:8080/v1/models -TimeoutSec 5
Test-NetConnection 127.0.0.1 -Port 5432
```

真实结果：

```text
200

ComputerName RemotePort TcpTestSucceeded
------------ ---------- ----------------
127.0.0.1          5432             True
```

结论：

- 本地模型服务可用
- PostgreSQL 可用

提醒：本地 PG 当前**没有** `agent_step` 表，所以本轮把 `agent_step` 明细落库降级成可选项，只保留 `agent_run.steps_snapshot` 作为主恢复账本。

---

## 6. ★ 一道面试常问八股文题目

### 题目

**为什么高风险动作不能让 Agent 自动执行？如果框架没有原生人工审批机制，你会怎么做？**

### 标准答案

1. 高风险动作有副作用
   - 发通知、改订单状态、删数据、扣款都不是“说错了再改文案”那么简单
   - 一旦执行错误，损失已经发生

2. 模型并不天然可信
   - 可能误解用户意图
   - 可能被 Prompt 注入诱导
   - 可能基于不完整信息做过早决策

3. 生产系统需要把“提议动作”和“执行动作”拆开
   - 模型只能提议
   - 后端把提议持久化
   - 用户或人工审批节点确认后，才真正执行

4. 如果框架没有原生 interrupt 机制，就自己做一层中断协议
   - 在工具执行前拦截
   - 保存当前上下文快照
   - 返回待确认动作 ID
   - confirm 后补 Observation，从快照恢复，不从头跑

### 本项目如何体现

本阶段对应实现：

- `ApprovalRequiredAdvisor` 继承 `ToolCallingAdvisor`
- 在 `doAfterCall()` / `doAfterStream()` 里识别动作型工具
- 调 `PendingActionService.createPendingForRun(...)`
- 抛 `ApprovalRequiredInterruptionException`
- `SpringAiApprovalAgentService` 捕获后保存：
  - `pending_action`
  - `agent_run.messages_snapshot`
  - `agent_run.steps_snapshot`
- `POST /api/v2/agent/confirm/{pendingActionId}` 里：
  - 真正执行工具
  - 追加 `ToolResponseMessage`
  - 从快照恢复 Spring AI Agent

### 加分点 / 深挖追问

追问 1：为什么恢复时不能从头跑？

- 从头跑会让模型重新规划，路径可能变
- 用户确认的是“那一次具体动作”，不是“请你再想一遍”
- 从快照恢复才能保证审批对象和恢复上下文一一对应

追问 2：为什么你把 `agent_step` 降级了？

- 因为它是明细账，不是主恢复账本
- 在事务内强依赖一个本地缺失的可选表，会把主链路也拖死
- 主链路应该优先保证 `pending_action + agent_run` 两张核心表可用

追问 3：这和 LangGraph `interrupt()` 有什么关系？

- 本质一样：都在动作前暂停，把状态交给外部系统确认，再恢复
- 区别是 LangGraph 原生有 interrupt / checkpointer
- Spring AI 没有，所以这里用 Advisor + 快照 + confirm 接口手工复刻

---

## 7. 当前结论

本轮结论很明确：

- **同步 Human Approval 闭环：通过**
- **确认后从快照恢复：通过**
- **流式输出优雅中断：通过**

如果按当前主纲验收，第六阶段主链路已经具备勾选条件。
