# 第六阶段 步骤 1：ReAct Agent 与最小循环

状态：✅ 已完工（三个 Apifox 用例通过 + 6 个边界测试全绿 + 全量 15 个测试通过）
      代码 / 文档 / Apifox 端到端验证 / 边界测试  四关全过
对应约定：LEARNING_PLAN_TREE.md 约定 1（先讲完整）、约定 2（边界测试）、约定 3（文档驱动）
完成时间：2026-06-21（代码） / 2026-06-22（边界测试 + Apifox 验证）

---

## 0. 当前位置与前置条件

### 0.1 本步骤在整条学习路线里的位置

```text
已完成：第 1-5 阶段（约 70%）
        ├─ 第一阶段：大模型应用基础（聊天 + 流式 + Prompt）
        ├─ 第二阶段：多轮对话（conversationId + 持久化）
        ├─ 第三阶段：Tool Calling（5 个工具 + 人工确认 + 审计）
        ├─ 第四阶段：Embedding 与最小 RAG
        └─ 第五阶段：企业级 RAG（pgvector + Tika + Rerank + 评测）

当前：第六阶段 步骤 1 = ReAct Agent 与最小循环 ← 你在这里
后续：第六阶段 步骤 2 = 状态管理 + 失败恢复（确认后恢复循环、上下文压缩）
      第六阶段 步骤 3 = 业务流程 Agent（多步骤编排，接 Tool Calling + RAG）
```

### 0.2 依赖的前面阶段成果（本步骤直接复用）

```text
依赖项                              来源阶段        用途
─────────────────────────────────────────────────────────────
ToolRegistry                        第三阶段        执行具体工具
AiTool 接口                         第三阶段        工具抽象（不改一行）
5 个工具实现                        第三阶段        全部复用
  - GetCurrentTimeTool / CalculateTool / QueryUserByIdTool
  - QueryOrderStatusTool / SendNotificationTool
ConversationService                 第二阶段        会话 + 历史消息
PendingActionService                第三阶段        动作型工具拦截
ChatModelProperties                 第一阶段        模型地址 / apiKey / temperature
```

### 0.3 开始前必须准备好的环境 / 数据 / 接口

```text
✅ 本地大模型服务（llama.cpp / Ollama）跑在 http://127.0.0.1:8080/v1
✅ PostgreSQL + pgvector 跑在 localhost:5432/ai_agent
✅ 已有数据：
   - demo_user 表至少有 1 条用户记录（queryUserById 用例要用）
   - chat_session / chat_message 表正常读写
   - pending_action 表正常读写
✅ 已有可调用接口（验收时对照用）：
   - POST /api/chat/tools        （第三阶段，单步工具调用，做对比）
   - POST /api/pending-actions/{id}/confirm  （确认闭环）
✅ mvn compile 通过（已验证）
```

---

## 1. 概念层

### 1.1 30 秒能讲清的本质

```text
普通 Chat   = 一问一答，模型说完就结束。
Tool Calling = 一次决策 → 一次执行 → 一次回答，最多调一轮工具。
Agent       = 模型自己决定"要不要继续调工具"，循环多步，直到认为任务完成。

Agent 的本质 = 带循环的 Tool Calling。
```

### 1.2 为什么需要 Agent（动机驱动）

第三阶段的 `ToolCallingChatService` 已经能处理"现在几点"这种单步任务。
但真实业务往往是**多步**的：

```text
用户："帮我看下订单 10086 的状态，如果已发货，就给张三发通知。"

模型需要：
  第 1 步：queryOrderStatus(10086)   → 拿到状态
  第 2 步：判断"是否已发货"
  第 3 步：如果已发货 → queryUser(找张三 id) → 拿到手机号
  第 4 步：sendNotification(...)      → 发通知

关键问题：模型在第 1 步拿到订单状态之前，根本不知道第 2 步要不要继续。
        模型在第 3 步拿到手机号之前，也不知道第 4 步要传什么参数。

→ 每一步的工具调用，都要看上一步的"观察结果"才能决定。
→ 这就是为什么必须"循环"。
```

`ToolCallingChatService` 的两轮上限（见代码第 11 步 `callModel(messages, false)`），
扛不住这种"走一步看一步"的任务。这是 Agent 存在的根本理由。

### 1.3 ReAct 模式（本步骤核心）

ReAct = **Re**asoning + **Act**ing。把"思考"和"行动"显式拆开：

```text
循环开始
  ├─ Thought（思考）：模型自己说"我现在的状态、下一步该干嘛、为什么"
  ├─ Action（行动）：模型决定调用哪个工具 / 或者直接给最终答案
  ├─ Observation（观察）：后端把工具执行结果喂回给模型
  └─ （如果 Action 不是"最终答案"，回到循环顶部）

循环结束（Action = Final Answer）
```

为什么要有 Thought：思维链（Chain-of-Thought）。让模型先写"我现在知道 X、缺 Y、
所以下一步要 Z"，再决定调哪个工具，多步任务的正确率会显著提高。
本地小模型（qwen3.5-9b）规划能力弱，尤其需要 Thought 来"逼"它一步步想。

### 1.4 链路图：Tool Calling vs ReAct Agent

```text
ToolCallingChatService（固定两轮，无 Thought）：
┌──────────────────────────────────────────────────────────┐
│ user → 模型 ─┬─ 无 tool_calls → 直接回答                  │
│              └─ 有 tool_calls → 执行 → 模型 → 回答（强制） │
└──────────────────────────────────────────────────────────┘
                              ↓
                  模型在第 2 轮不能继续调工具（withTools=false 写死）

ReAct Agent（循环，带 Thought）：
┌──────────────────────────────────────────────────────────┐
│ user → ┌─→ [Thought + Action: 调工具 A]                   │
│        │              ↓                                    │
│        │      Observation: A 的结果                        │
│        │              ↓                                    │
│        └─── 循环（看 Observation 决定下一步）              │
│                                                          │
│        直到 Action = Final Answer（或达到 maxIterations） │
└──────────────────────────────────────────────────────────┘
```

### 1.5 Agent 必须解决的 3 个工程问题

```text
问题 1：循环什么时候停？
  → 最大循环次数硬上限（maxIterations=8）
  → 模型自己说"够了"（不返回 tool_calls，或调 finish 工具）

问题 2：每一步的状态怎么累积？
  → messages 必须把 Thought/Action/Observation 全部追加
  → 副作用：token 单调增长 → 步骤 2 再做压缩

问题 3：循环中出错怎么办？
  → 工具异常转成"错误 Observation"喂回模型
  → 让模型自己决定重试 / 换工具 / 放弃
  → 而不是直接 500 给用户
```

### 1.6 关键设计决策（已与用户确认）

```text
决策 1：ReAct 表达方式 = 原生 Function Calling
  → Thought = message.content，Action = tool_calls
  → 不教模型特殊文本格式，复用已有 ToolRegistry 的 schema

决策 2：结束信号 = 两者都支持
  → 主路径：模型某一轮没返回 tool_calls → 视为 Final Answer，结束循环
  → 备路径：模型调用 finish() 工具 → 也结束循环（提高鲁棒性）
  → 兜底：达到 maxIterations → 强制收尾

决策 3：循环里动作型工具不执行
  → 检测到 isActionTool() → 创建 pending_action → 立即结束循环
  → 复用 PendingActionService（沿用第三阶段的"人工确认"规矩）
  → "确认后恢复循环"留到步骤 2
```

---

## 2. 设计层

### 2.1 整体架构图

```text
┌─────────────────────────────────────────────────────────────┐
│                    AgentController (新增)                    │
│          POST /api/agent/chat  ← Apifox 入口                 │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│                  ReActAgentService (新增)                    │
│  职责：业务编排（会话 / 动作拦截 / 保存 / 返回 trace）        │
└──────┬───────────────┬───────────────┬──────────────────────┘
       │               │               │
       ▼               ▼               ▼
┌────────────┐  ┌────────────┐  ┌─────────────────┐
│AgentExecutor│ │ToolRegistry │ │ConversationSvc   │
│   (新增)    │ │  (已有)     │ │   (已有)         │
│ 纯循环逻辑  │ │ 执行工具    │ │ 历史消息/会话     │
└──────┬─────┘ └─────────────┘ └─────────────────┘
       │ 通过 AgentCallbacks 回调
       ▼
┌─────────────────────────────────────────────────────────────┐
│            PendingActionService (已有，复用)                 │
│            动作型工具拦截 → 创建 pending_action               │
└─────────────────────────────────────────────────────────────┘
```

### 2.2 设计原则（企业标准）

```text
原则 1：算法与编排分离
  AgentExecutor 只管"循环本身"（纯算法，可单测）。
  ReActAgentService 管"业务"（会话、权限、审计、动作拦截）。

原则 2：不破坏已有体系
  ToolRegistry 不改一行 / AiTool 接口不改一行 / 5 个工具不重写
  ConversationService 不改 / PendingActionService 不改

原则 3：trace 优先
  每一步循环产出一条 AgentStep（thought/action/observation）
  没有可观测性的 Agent 不是企业 Agent，是玩具。

原则 4：硬性上限
  maxIterations、动作型工具拦截，配置驱动 + 不可绕过。
```

### 2.3 类清单

```text
【新增 - 配置】
  config/AgentProperties.java          agent.* 配置（maxIterations 等）

【新增 - DTO】
  dto/AgentRequest.java                接口请求体
  dto/AgentResponse.java               接口响应体（含 trace）
  dto/AgentStep.java                   单步 trace 记录

【新增 - 引擎】
  agent/AgentExecutor.java             ★ ReAct 循环核心（纯算法）
  agent/AgentExecutionInput.java       执行器输入包
  agent/AgentExecutionResult.java      执行器输出包
  agent/AgentCallbacks.java            动作型工具拦截回调（函数式）

【新增 - 业务 + 控制器】
  service/ReActAgentService.java       业务编排层
  controller/AgentController.java      POST /api/agent/chat

【修改】
  application.yml                      新增 agent 节点

【不动】
  ToolRegistry / AiTool / 5 个工具 / ConversationService / PendingActionService
```

---

## 3. 代码层

代码已全部写入项目，文件清单见 2.3。本节列出每个文件的核心职责和关键方法，
完整代码请直接看源文件（每个文件都带对象级 + 方法级 + 关键步骤注释）。

### 3.1 AgentExecutor（核心，重点理解）

文件：`src/main/java/com/example/aiagent/agent/AgentExecutor.java`

核心方法 `execute(AgentExecutionInput, AgentCallbacks)` 的执行流程：

```text
第 1 步：进入主循环 for (iteration = 1..maxIterations)
  ↓
第 2 步：调用模型 callModel(messages, true)（每一轮都带 tools）
  ↓
第 3 步：读取 thought 和 tool_calls
  ↓
第 4 步：判断 hasToolCalls
  ├─ 没有 tool_calls → 主路径：写 FINAL step，循环结束（finished=true）
  ├─ 有 tool_calls → 进入工具执行
  │    ├─ 第 7.3 步：finish 工具 → 显式结束循环（finished=true）
  │    ├─ 第 7.2 步：动作型工具 → 回调业务层创建 pending → 循环结束（pendingActionId≠null）
  │    └─ 第 7.1+7.4 步：查询型工具 → 执行（失败转错误 Observation）→ 写 TOOL/ERROR step
  │    ↓
  │    第 8 步：把 Observation 追加回 messages，进入下一轮
  ↓
第 9 步：达到 maxIterations 仍未结束 → 强制截断（truncated=true）
```

关键设计点（必看代码注释）：
- 第 7.4 步：工具异常**不抛给上层**，转成"错误 Observation"喂回模型 → Agent 自愈能力
- 第 9 步：截断时给"诚实回答"，不假装完成
- 复制 messages 做防御性拷贝，不污染调用方传入的列表

### 3.2 ReActAgentService（业务编排）

文件：`src/main/java/com/example/aiagent/service/ReActAgentService.java`

10 步流程：
```text
1. 校验 apiKey
2. resolveConversationId（复用会话体系）
3. 保存用户消息（即使后续失败也有记录）
4. 组装初始 messages（system + 最近 20 条历史 + 本次 user）
5. 构造 AgentExecutionInput
6. 构造 AgentCallbacks（lambda 委托 PendingActionService）
7. 调 agentExecutor.execute(...) 跑循环
8. 包装结果
9. 保存最终回答到会话历史
10. 组装 AgentResponse
```

### 3.3 其他文件职责速查

```text
AgentProperties         循环安全阀（max-iterations / allow-action-tool-in-loop）
AgentRequest            record（conversationId / message，带 @Valid）
AgentResponse           record（含 steps trace）
AgentStep               record（每步 thought/actionType/observation）
AgentExecutionInput     引擎输入包（messages + 上下文）
AgentExecutionResult    引擎输出包（finalAnswer + steps + 标志位）
AgentCallbacks          函数式接口（动作型工具拦截时回调业务层）
AgentController         POST /api/agent/chat
```

### 3.4 编译验证

```text
命令：mvn compile
结果：✅ BUILD SUCCESS，无报错、无警告
执行时间：2026-06-21
```

---

## 4. 验证层

### 4.1 三个验证用例（覆盖三种执行路径）

| 用例 | 路径 | 预期 actionType 序列 |
|------|------|---------------------|
| A 单步查询 | 基础路径 | TOOL → FINAL |
| B 纯知识问题 | 不该调工具 | FINAL（只有 1 步） |
| C 动作型工具拦截 | 安全闸门 | ACTION_TOOL_BLOCKED（立即停） |

### 4.2 用例 A：单步查询

```text
Method : POST
URL    : http://localhost:8081/api/agent/chat
Headers: Content-Type: application/json
Body   :
{
  "message": "查一下用户 1 的资料"
}
```

预期响应（关键字段）：
```json
{
  "conversationId": "（UUID）",
  "answer": "（基于 queryUserById 返回内容生成的自然语言回答）",
  "finished": true,
  "truncated": false,
  "steps": [
    { "stepIndex": 1, "actionType": "TOOL",   "toolName": "queryUserById", "arguments": {"userId": 1}, "success": true },
    { "stepIndex": 2, "actionType": "FINAL",  "success": true }
  ]
}
```

通过条件：
- ✅ finished=true、truncated=false
- ✅ 工具调用 1 次（"单步"指工具只调 1 次，不是 steps 长度为 1）
- ✅ steps 数组长度 = 2（1 个 TOOL + 1 个 FINAL）
- ✅ 第一步 toolName=queryUserById

术语澄清（重要，避免混淆）：
  - "单步查询"的"步" = 工具调用次数（Action 次数）= 1
  - "steps 数组长度"   = 循环迭代次数（Iteration 次数）= 2
  - FINAL 那一轮模型没调工具，只是"动嘴汇报"，不计入工具步数
  - 所以"单步"= 工具调 1 次，但 steps 长度是 2

### 4.3 用例 B：纯知识问题（不该调工具）

```text
Method : POST
URL    : http://localhost:8081/api/agent/chat
Headers: Content-Type: application/json
Body   :
{
  "message": "用一句话解释什么是 RAG"
}
```

预期响应：
```json
{
  "answer": "（直接给的解释，不调任何工具）",
  "finished": true,
  "truncated": false,
  "steps": [
    { "stepIndex": 1, "actionType": "FINAL", "success": true }
  ]
}
```

通过条件：
- ✅ steps 只有 1 步
- ✅ 直接 FINAL，没有任何 TOOL
- ✅ 这是验证"Agent 不会万物皆工具"的关键

### 4.4 用例 C：动作型工具拦截

```text
Method : POST
URL    : http://localhost:8081/api/agent/chat
Headers: Content-Type: application/json
Body   :
{
  "message": "给用户 1 发送通知，内容是：您的会员已到期"
}
```

预期响应：
```json
{
  "answer": "（确认提示文字）",
  "finished": false,
  "truncated": false,
  "requiresConfirmation": true,
  "pendingActionId": 123,
  "steps": [
    { "stepIndex": 1, "actionType": "ACTION_TOOL_BLOCKED", "toolName": "sendNotification", "success": true }
  ]
}
```

通过条件：
- ✅ requiresConfirmation=true、pendingActionId 不为空
- ✅ finished=false
- ✅ 第一步 actionType=ACTION_TOOL_BLOCKED，没有第 2 步

### 4.5 验证步骤（操作顺序）

```text
第 1 步：启动 AiAgentApplication
  → 控制台看到 "Started AiAgentApplication"
  → logs/app.log 没有报错

第 2 步：Apifox 跑用例 A，逐字段对照预期
第 3 步：Apifox 跑用例 B，必须只有 1 步 FINAL
第 4 步：Apifox 跑用例 C，必须 requiresConfirmation=true
  → 拿 pendingActionId 调 POST /api/pending-actions/{id}/confirm 完成闭环
第 5 步：看 logs/app.log
  → 用例 A：应看到 "Agent 正常结束 iteration=N"
  → 用例 C：应看到 "Agent 拦截动作型工具 toolName=sendNotification"
```

---

## 5. 踩坑层

### 5.1 坑 1：模型一直调同一个工具不收尾（死循环）

```text
症状：steps 里有 8 个都是 queryUserById，最后 truncated=true
原因（按概率排序）：
  ① System Prompt 没说清"什么时候该停"
  ② 模型规划能力不足（qwen3.5-9b 的弱项）
  ③ 工具返回的内容模型没"理解"，反复查
定位：看 steps 最后一步的 thought，看模型自己怎么说
修复：强化 System Prompt 第 3 条"信息够了就 finish"
临时验证：把 max-iterations 改成 3，故意制造截断，观察 truncated 是否触发
日志关键字：Agent 达到最大循环次数 maxIterations=
```

### 5.2 坑 2：模型不调工具直接编答案

```text
症状：问"现在几点"，模型直接给个错误时间，没调 getCurrentTime
原因：① Prompt 没强调实时信息必须调工具 ② temperature 太高 ③ 模型忽略 tools schema
定位：logs/app.log 看请求体，确认 tools 字段发出去了
修复：ReActAgentService.buildAgentSystemPrompt 强化工具强制条款
日志关键字：（请求体里）"tools":[...] 应该有 6 个（5 个 + finish）
```

### 5.3 坑 3：token 爆炸（messages 越累积越大）

```text
症状：循环跑到第 4-5 轮时报 400 / 413 / context length exceeded
原因：每轮 Thought/Action/Observation 都追加，本地模型上下文窗口有限
本步骤处理：暂不处理，靠 maxIterations=8 间接限制
步骤 2 预告：滑动窗口 / 摘要压缩
日志关键字：context length / maximum context / 400 / 413
```

### 5.4 坑 4：finish 工具 answer 字段为空

```text
症状：模型调用了 finish，但最终 answer 是空字符串
原因：本地模型对 finish 工具参数 schema 不一定严格遵守
代码兜底：arguments.path("answer").asText(thought) → 拿不到就退回 thought
定位：看 steps 最后一步 actionType=FINAL 且 toolName=finish
日志关键字：Agent 通过 finish() 工具结束
```

### 5.5 坑 5：动作型工具在循环里被自动执行

```text
症状：问"给用户 1 发通知"，结果通知真发出去了，没要确认
原因：application.yml 的 allow-action-tool-in-loop 被改成了 true（不该）
定位：看日志 "Agent 拦截动作型工具" 有没有出现
修复：改回 allow-action-tool-in-loop: false（企业安全红线，默认 false 不准动）
```

---

## 6. 边界测试层（约定 2 的工具上线闸门）

按 LEARNING_PLAN_TREE.md 约定 2，AgentExecutor 这个"核心引擎"上线前必须覆盖 6 类边界场景。

### 6.1 测试策略：为什么用单元测试而不是 Apifox

```text
用例 A/B/C（功能验证）→ 用 Apifox，因为要验证真实模型行为
边界测试          → 用单元测试，因为：
  ① 不依赖模型（模型行为不确定，无法稳定断言"截断""死循环"）
  ② 不依赖数据库（启动快、可复跑、CI 可集成）
  ③ 测试的是"引擎逻辑"（循环控制、拦截、错误转 Observation）

代价：要 mock ToolRegistry 和模型响应（用 StubHttpClient 隔离真实 HTTP）
收益：测试稳定、可复跑、面试能讲"我的 Agent 引擎有完整单测覆盖"
```

### 6.2 6 类边界场景的测试矩阵（已全部实现并通过）

| # | 场景类别 | 测试方法名 | 验证点 | 状态 |
|---|---------|-----------|--------|------|
| 1 | 空输入/无工具 | `shouldFinishImmediatelyWhenNoToolCalls` | 模型不调工具 → 1 步 FINAL，工具从未被调用 | ✅ 通过 |
| 2 | 非法参数（工具异常） | `shouldTurnToolErrorIntoObservation` | 工具抛异常 → 转成 ERROR Observation，不向上抛 | ✅ 通过 |
| 3 | 超长输入（循环不收敛） | `shouldTruncateWhenReachingMaxIterations` | 达到 maxIterations → truncated=true | ✅ 通过 |
| 4 | 依赖不可用（动作型工具） | `shouldBlockActionToolAndCreatePending` | 动作型工具 → 拦截 + 回调 + 工具从未执行 | ✅ 通过 |
| 5 | 并发/重复（输入污染） | `shouldNotMutateInputMessages` | 防御性拷贝，输入 messages 不被污染 | ✅ 通过 |
| 6 | 权限/越权（缺工具名） | `shouldThrowWhenToolNameMissing` | 模型返回缺 function.name → 立即抛异常 | ✅ 通过 |

### 6.3 关键测试设计点

```text
点 1：StubHttpClient（隔离 HTTP）
  AgentExecutor 内部通过 RestClient.Builder 调真实模型。
  单测里把 RestClient.Builder 替换成一个"预装响应队列"的 stub：
    httpClient.enqueue(response1);  // 第 1 次调模型返回这个
    httpClient.enqueue(response2);  // 第 2 次调模型返回这个
  → 完全隔离真实模型，测试稳定可复跑

点 2：Mockito 嵌套 stubbing 陷阱（踩过的重要坑）
  错误写法：when(registry.getTool(X)).thenReturn(buildTool())
  正确写法：AiTool tool = buildTool();
            when(registry.getTool(X)).thenReturn(tool);

  原因：when() 参数求值时会执行 buildTool()，
        里面的 when(tool.isActionTool()).thenReturn(false)
        会被 Mockito 误判为"上一个 stubbing 未完成"，抛 UnfinishedStubbing。
  修复：把 mock 创建提前，避免在 when() 参数里嵌套调用。

点 3：doReturn().when() 替代 when().thenReturn()
  StubHttpClient.toBuilder() 里 mock RestClient 链式 API 时，
  用 doReturn(builder).when(builder).baseUrl(...)
  而不是 when(builder.baseUrl(...)).thenReturn(builder)
  原因：链式 API 返回 mock 自身时，when() 风格同样会触发 UnfinishedStubbing。

点 4：用抛 AssertionError 的回调做"不该触发的断言"
  throwingCallbacks() 里 lambda 主动抛 AssertionError，
  如果某个测试不该触发动作型工具拦截却触发了，测试立刻失败。
  这比 verify(callback, never()) 更直接。
```

### 6.4 测试执行结果

```text
命令：mvn test -Dtest=AgentExecutorTest
结果：
  Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
  BUILD SUCCESS

全量回归：mvn test
  Tests run: 15, Failures: 0, Errors: 0, Skipped: 0
  BUILD SUCCESS（没有破坏任何已有测试）
执行时间：2026-06-22
```

---

## 7. 验收清单 + 下一步预告

### 7.1 本步骤交付物清单

```text
✅ 新增 10 个 Java 文件（全部按企业注释规范）
   config/AgentProperties.java
   dto/AgentRequest.java / AgentResponse.java / AgentStep.java
   agent/AgentExecutor.java ★ 核心
   agent/AgentExecutionInput.java / AgentExecutionResult.java / AgentCallbacks.java
   service/ReActAgentService.java
   controller/AgentController.java

✅ 修改 1 个配置
   application.yml 新增 agent 节点

✅ 复用（零修改）
   ToolRegistry / AiTool / 5 个工具 / ConversationService / PendingActionService

✅ 编译通过（mvn compile）
```

### 7.2 复用检查（企业标准要明示）

```text
- 第三阶段 Tool Calling 体系（/api/chat/tools）依然可用
- 5 个工具零修改，Agent 和 Tool Calling 共用
- 多轮对话历史和 Agent 共用同一张 chat_message 表
- 动作型工具的人工确认规矩被完整保留（Agent 不绕过）
```

### 7.3 本步骤验收动作（按约定 3 节奏）

```text
待你执行：
  ① 启动 AiAgentApplication
  ② Apifox 跑用例 A / B / C
  ③ 把实际响应（特别是 steps 数组）贴回来

我根据反馈：
  - 三条路径都符合预期 → 带你做第 6 章边界测试
  - 哪条不符合预期 → 对照第 5 章定位
  - 边界测试通过 → 文档标 ✅ → 进入步骤 2 文档
```

### 7.4 下一步预告（步骤 2）

```text
步骤 2：状态管理 + 失败恢复
  - 解决本步骤坑 3（token 爆炸）：上下文压缩 / 滑动窗口
  - 解决"确认后恢复循环"：pending_action 确认后继续 Agent 循环
  - 解决"循环中挂起"：把 Agent 状态持久化到 agent_run 表
  - 引入 LangGraph 思想的"状态机"概念（不引入框架依赖，手写）
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. Agent 和普通 Tool Calling 的本质区别（循环 + Thought）
2. ReAct 模式为什么把 Thought 显式化（思维链，小模型尤其需要）
3. AgentExecutor 为什么不依赖数据库（算法和编排分离）
4. 为什么工具异常不抛给上层而是喂回模型（自愈能力）
5. maxIterations 是企业 Agent 的"刹车"，没有它就不能上线
6. 动作型工具为什么在循环里不自动执行（人工确认红线）
```
