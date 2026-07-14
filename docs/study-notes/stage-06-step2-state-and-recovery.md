# 第六阶段 步骤 2：状态管理 + 失败恢复（已实施版本）

状态：✅ 已完工（代码 + 9 个边界测试全绿 + 前端可视化配套）
对应约定：LEARNING_PLAN_TREE.md 约定 1/2/3
完成时间：2026-06-22

---

## 0. 当前位置与学完能掌握什么

### 0.1 本步骤在整条学习路线里的位置

```text
✅ 第六阶段 步骤 1：ReAct Agent 与最小循环（拦截即停止）
⬇ 你在这里
✅ 第六阶段 步骤 2：状态管理 + 失败恢复（拦截 → 持久化 → 确认 → 恢复）
⬇ 之后
⬜ 第六阶段 步骤 3：业务流程 Agent（接入 RAG + 多工具编排）
```

### 0.2 ★ 学完本步骤你能掌握什么（最重要）

```text
能力 1：Agent 状态机设计
  能讲清楚 5 个状态（RUNNING / BLOCKED_ON_CONFIRM / DONE / TRUNCATED / FAILED）
  的流转条件，能用一句话回答"Agent 怎么暂停、怎么恢复"。
  → 这是面试高频题："你的 Agent 怎么处理人工确认环节？"

能力 2：messages 快照持久化
  能把 Agent 内存里的 messages 序列化到数据库，
  下次恢复时反序列化回来继续跑。
  → 这是所有"长流程 Agent"的基础（订单审批、工单处理、多步业务流程）。

能力 3：滑动窗口上下文压缩
  能讲清楚 OpenAI 协议铁律（assistant tool_calls 必须和 tool 结果成对），
  能讲清楚为什么 system 和原始 user 永远不能压缩，
  能用代码实现一个简单但可用的压缩策略。
  → 这是"Agent 不爆 token"的核心，企业面试加分项。

能力 4：循环依赖处理
  能讲清楚 Spring 循环依赖的根因和 @Lazy 的原理，
  能讲清楚为什么不用 @Async（学习阶段简化）。
  → 这是 Spring 工程化的真实考点。

能力 5：iteration_offset 设计
  能讲清楚为什么恢复时不能从 0 重新跑（会重复扣 maxIterations 配额）。
  → 这体现"工程细节决定 Agent 可用性"。
```

### 0.3 前置条件

```text
✅ 步骤 1 已完工（AgentExecutor / ReActAgentService / /api/agent/chat）
✅ PostgreSQL 可写
✅ pending_action 表已存在（第三阶段已建）
✅ mvn test 全绿
```

### 0.4 本步骤要解决的 2 个核心问题（步骤 1 的遗留坑）

```text
问题 A：动作型工具拦截后无法恢复
  步骤 1 行为：拦截 sendNotification → 创建 pending_action → 等用户确认 → 执行工具 → END
  问题：循环没恢复，用户问"那现在事情办完了？" → Agent 又要从头想一遍
  本步骤目标：拦截 → 持久化 messages → confirm 后恢复循环 → Agent 接着跑后续步骤

问题 B：token 爆炸（步骤 1 的坑 3）
  AgentExecutor 每轮把 Thought/Action/Observation 追加到 messages，
  第 N 轮的 messages 包含前 N-1 轮全部内容。
  本地 qwen3.5-9b 上下文窗口有限，多步循环容易 context length exceeded。
  本步骤目标：滑动窗口压缩，只保留最近 K 轮。
```

---

## 1. 概念层

### 1.1 30 秒能讲清的本质

```text
状态管理 = Agent 把"当前进行到哪一步"持久化到数据库。
          进程崩溃能恢复，人工确认后能接着跑。
失败恢复 = Agent 能从中断点继续，而不是从零重头开始。
滑动窗口 = 只给模型看最近 K 轮上下文，老的上下文成对丢弃。

三者关系：
  状态管理是"基础设施"（存什么、怎么存）
  失败恢复是"基础设施的应用"（恢复什么、怎么恢复）
  滑动窗口是"基础设施的优化"（存的东西怎么压缩）
```

### 1.2 为什么需要状态持久化（动机驱动）

```text
问题 1：进程崩溃 = Agent 状态全丢
  步骤 1 的 messages 是 ReActAgentService.chat() 的局部变量。
  JVM 崩溃重启 → messages 全没 → 用户问"刚才那事怎么样了"，Agent 不知道。

问题 2：动作型工具拦截后无法恢复
  步骤 1 的 confirm 只执行工具，不恢复循环。
  企业场景这是不可接受的：
    → 浪费 token（重跑已跑过的步骤）
    → 体验差（用户要重述上下文）
    → 不一致（两次跑可能给出不同结论）
```

### 1.3 状态机视角（本步骤核心模型）

引入新实体 **AgentRun**（一次完整的 Agent 执行）。5 个状态：

```text
                          用户调用 /api/agent/chat
                                   │
                                   ▼
                            ┌─────────────┐
                            │  RUNNING    │  Agent 正在跑循环
                            └─────────────┘
                                   │
              ┌────────────────────┼────────────────────┐
              │                    │                    │
              ▼                    ▼                    ▼
        ┌─────────┐         ┌────────────┐         ┌─────────┐
        │ DONE    │         │BLOCKED_ON_ │         │TRUNCATED│
        │(正常完成)│        │  CONFIRM   │         │(达到上限)│
        └─────────┘         └────────────┘         └─────────┘
                                   │
                       用户调 /api/pending-actions/{id}/confirm
                                   │
                                   ▼
                            ┌─────────────┐
                            │  RUNNING    │  ← 恢复循环，继续跑
                            └─────────────┘
                                   │
                                   ▼
                              (DONE 或再次 BLOCKED)

  五种状态：
    RUNNING          正在执行 ReAct 循环
    BLOCKED_ON_CONFIRM  等待用户确认某个动作型工具
    DONE             正常完成（Final Answer）
    TRUNCATED        达到 maxIterations 被截断
    FAILED           不可恢复异常（DB 错误、模型连续失败）
```

### 1.4 滑动窗口压缩原理

```text
messages 结构：
  [0] system          ← 永远保留（任务定义不能丢）
  [1] user 原始问题    ← 永远保留
  [2..] Thought/Action/Observation 各轮追加

压缩策略（keepLastTurns=4 默认）：
  设当前跑到第 7 轮，messages 长度 = 14
  压缩后：[system, user原始问题] + 最近 4 轮 = 10 条

OpenAI 协议铁律：
  assistant 消息里的 tool_calls 有几个，后面就必须紧跟几条 role=tool 消息。
  压缩时不能"留 assistant tool_calls 却删掉它的 tool 结果"，
  也不能反过来。必须成对处理。
```

### 1.5 恢复循环的完整链路（本步骤重点）

```text
步骤 1 的链路（拦截即停止）：
  用户问 → AgentExecutor 跑循环 → 拦截动作型工具 → 返回确认提示 → END

步骤 2 的链路（拦截 → 持久化 → 确认 → 恢复）：
  用户问
    → ReActAgentService.chat()
    → AgentExecutor 跑循环 → 拦截动作型工具
    → 创建 agent_run（status=BLOCKED_ON_CONFIRM）
    → 保存 messages 快照
    → 创建 pending_action（关联 agent_run_id）
    → 返回确认提示给用户

  用户调 POST /api/pending-actions/{id}/confirm
    → PendingActionService.confirm 执行工具
    → 调 ReActAgentService.resumeWithObservation(runId, toolCallId, toolName, result)
    → 从 agent_run 读出 messages 快照
    → 把工具结果作为 role=tool 消息追加到末尾（关键！）
    → 标记 agent_run 为 RUNNING
    → 继续 AgentExecutor 循环
    → 可能再次 BLOCKED（多步任务多个动作型工具）
    → 或 DONE
```

### 1.6 本步骤必须解决的工程问题

```text
工程问题 1：怎么"暂停"一个正在跑的 Agent？
  答案：拦截动作型工具时立即 return，把 messages 持久化。
       纯靠状态持久化实现"逻辑暂停"，不用协程 / 线程挂起。

工程问题 2：怎么"恢复"？
  答案：从 agent_run 表读 messages 快照，
       把工具结果作为 Observation 追加，再跑一次 AgentExecutor.execute。

工程问题 3：滑动窗口在哪一层做？
  答案：在 AgentExecutor.callModel 之前，对 messages 做压缩。
       不在 ReActAgentService 里做（业务层不管算法）。

工程问题 4：恢复后还能再拦一次吗？
  答案：能。多步任务里可能有多个动作型工具，
       每拦一次保存一次状态、创建一个 pending_action。

工程问题 5：循环依赖怎么处理？
  PendingActionService 注入 ReActAgentService（confirm 后要触发恢复）
  ReActAgentService 注入 PendingActionService（拦截时要创建 pending）
  → 形成 Spring 循环依赖，用 @Lazy 解决。
```

---

## 2. 设计层

### 2.1 整体架构图（步骤 1 vs 步骤 2）

```text
步骤 1 架构：
  AgentController → ReActAgentService.chat() → AgentExecutor.execute()
  → 动作型工具拦截 → 创建 pending_action（不关联 run）→ 返回
  → confirm 只执行工具，不恢复

步骤 2 架构（★ 新增/修改）：
  AgentController
    POST /api/agent/chat        （新建 run）
    GET  /api/agent/runs/{id}   （查询 run 状态）★
    POST /api/agent/runs/{id}/resume ★
        ↓
  ReActAgentService ★ 加 resume/resumeWithObservation
    - chat()：跑完创建 agent_run + 持久化状态
    - resumeWithObservation()：从快照恢复继续跑 ★
        ↓
  AgentRunService ★ 新增
    - createRun / saveSnapshot / markBlockedOnConfirm / markFinished
        ↓
  agent_run 表 ★ 新增
    id, conversation_id, status, messages_snapshot, iteration_offset
        ↓
  PendingActionService ★ 改造
    - createPendingForRun（带 agentRunId）
    - confirm 执行工具后调 ReActAgentService.resumeWithObservation
    - 用 @Lazy 注入 ReActAgentService（破循环依赖）

  PendingActionEntity 加 agentRunId ★
  PendingActionResponse 加 agentRunId ★
```

### 2.2 设计原则（企业标准）

```text
原则 1：状态机驱动，不用线程/协程
  Agent 的"暂停"靠状态持久化实现，不靠 Thread.suspend。
  好处：进程崩溃能恢复；天然支持人工确认流程；无并发问题。

原则 2：算法（AgentExecutor）不直接依赖持久化
  AgentExecutor.execute 仍然只接收 messages、产出 result。
  持久化由业务层（ReActAgentService + AgentRunService）负责。

原则 3：滑动窗口是引擎内部的优化，对外透明
  调用方传进来的 messages 不变。
  压缩只在 callModel 之前对"传给模型"的那份 messages 做。
  → 业务层无感知，向后兼容。

原则 4：恢复入口复用，不写两套循环
  AgentExecutor.execute 支持从 iterationOffset 开始循环，
  不写 resumeExecute 这种重复方法。
```

### 2.3 类清单（实际代码）

```text
【新增】
  docs/sql/postgresql-agent-schema.sql   agent_run 表 + pending_action 字段 DDL
  entity/AgentRunEntity.java             agent_run 表 Entity
  mapper/AgentRunMapper.java             Mapper（继承 BaseMapper）
  service/AgentRunService.java           状态持久化服务
  dto/AgentRunResponse.java              run 查询 DTO

【修改】
  AgentExecutor.java          ★ 加 compressMessages + iterationOffset 支持
  AgentExecutionInput.java    ★ 加 iterationOffset 字段（兼容旧构造）
  ReActAgentService.java      ★ 加 resume / resumeWithObservation / persistRunResult
  PendingActionService.java   ★ 加 createPendingForRun + confirm 触发恢复 + @Lazy
  PendingActionEntity.java    ★ 加 agentRunId 字段
  PendingActionResponse.java  ★ 加 agentRunId 字段
  PendingActionController.java ★ toResponse 补 agentRunId
  AgentController.java        ★ 加 GET /runs/{id} 和 POST /runs/{id}/resume
  AgentProperties.java        ★ 加 keepLastTurns
  application.yml             ★ 加 keep-last-turns

【不动】
  ToolRegistry / AiTool / 5 个工具 / ConversationService
```

### 2.4 关键设计决策（已实施）

```text
决策 1：恢复机制 = 完整恢复循环（不是简化版）
  动作型工具拦截 → 持久化 messages 快照 → 用户确认 →
  把工具结果作为 Observation 追加 → 继续跑 AgentExecutor 循环。
  能力完整：恢复后可再走 N 步，也可再次拦截。

决策 2：上下文压缩 = 滑动窗口（不做摘要压缩）
  只保留最近 K 轮（默认 4），更早的成对丢弃。
  system 和原始 user 永远保留。
  摘要压缩留到后续（需要额外调模型，复杂度上升）。

决策 3：循环依赖用 @Lazy（不用 @Async）
  PendingActionService 注入 ReActAgentService 用 @Lazy。
  confirm 后同步触发 resume（学习阶段简化）。
  生产建议事件驱动 + @Async 异步化。

决策 4：resume 失败不影响 confirm 已完成的事务
  confirm 里用 try-catch 自捕获 resume 异常，
  避免恢复失败导致工具执行结果回滚。
```

### 2.5 数据模型：agent_run 表

```sql
CREATE TABLE agent_run (
    id                BIGSERIAL PRIMARY KEY,
    conversation_id   VARCHAR(64)  NOT NULL,
    status            VARCHAR(30)  NOT NULL DEFAULT 'RUNNING',
    messages_snapshot TEXT,                                  -- messages JSON 快照
    steps_snapshot    TEXT,                                  -- steps JSON 快照
    iteration_offset  INT          NOT NULL DEFAULT 0,       -- 恢复时跳过多少轮
    final_answer      TEXT,
    error_message     TEXT,
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_agent_run_status CHECK (
        status IN ('RUNNING', 'BLOCKED_ON_CONFIRM', 'DONE', 'TRUNCATED', 'FAILED')
    )
);

-- pending_action 加字段（关联到 agent_run）
ALTER TABLE pending_action ADD COLUMN agent_run_id BIGINT;
```

---

## 3. 代码层（对照源码学习）

每个文件都带对象级 + 方法级 + 关键步骤注释，本节列出关键改动点。

### 3.1 AgentRunService：状态持久化（核心新增）

文件：`src/main/java/com/example/aiagent/service/AgentRunService.java`

```text
状态常量：
  STATUS_RUNNING / STATUS_BLOCKED / STATUS_DONE / STATUS_TRUNCATED / STATUS_FAILED

核心方法：
  createRun(conversationId)                       → 创建 run，status=RUNNING
  saveSnapshot(runId, messages, steps, offset)    → 保存 messages/steps 快照
  markBlockedOnConfirm(runId)                     → 拦截动作型工具时调
  markRunning(runId)                              → 恢复开始时调
  markFinished(runId, status, answer, errorMsg)   → 终态更新
  getById(runId)                                  → 恢复时读快照
  deserializeMessages(snapshot)                   → JSON → List<Map>（用 TypeReference）
  deserializeSteps(snapshot)                      → JSON → List<AgentStep>
```

### 3.2 AgentExecutor：加滑动窗口 + iterationOffset

文件：`src/main/java/com/example/aiagent/agent/AgentExecutor.java`

**改动 1：execute 方法支持 iterationOffset**

```java
int startIteration = input.iterationOffset() != null ? input.iterationOffset() : 0;
int maxIterationsTotal = startIteration + agentProperties.getMaxIterations();
for (int iteration = startIteration + 1; iteration <= maxIterationsTotal; iteration++) {
    // 循环体完全不变
}
```

**改动 2：callModel 之前压缩**

```java
private JsonNode callModel(List<Map<String, Object>> messages, boolean withTools) {
    // ★ 压缩是副本操作，不污染原 messages（业务层还要用原 messages 做快照保存）
    List<Map<String, Object>> messagesToSend = compressMessages(messages);
    // ... 其余不变，用 messagesToSend 发给模型
}
```

**改动 3：compressMessages 实现**

```java
private List<Map<String, Object>> compressMessages(List<Map<String, Object>> messages) {
    int keepLastTurns = agentProperties.getKeepLastTurns();
    int keepTail = keepLastTurns * 2;
    int threshold = 2 + keepTail;

    if (messages.size() <= threshold) {
        return new ArrayList<>(messages);  // 不需要压缩，返回副本
    }

    List<Map<String, Object>> compressed = new ArrayList<>();
    compressed.add(messages.get(0));  // system 永远保留
    if (messages.size() > 1) {
        compressed.add(messages.get(1));  // 原始 user 永远保留
    }
    int startFrom = messages.size() - keepTail;
    for (int i = startFrom; i < messages.size(); i++) {
        compressed.add(messages.get(i));  // 保留最近 K 轮
    }
    return compressed;
}
```

### 3.3 ReActAgentService：加 resume + resumeWithObservation

文件：`src/main/java/com/example/aiagent/service/ReActAgentService.java`

```text
chat() 改造：
  - 创建 agent_run（createRun）
  - 跑完调 persistRunResult 更新状态
  - 拦截时通过 createPendingForRun 关联 runId

resume(runId)：
  从快照恢复，不带 Observation（手动恢复用）

resumeWithObservation(runId, toolCallId, toolName, observation)：
  ★ confirm 调用入口
  - 从 agent_run 读 messages 快照
  - 把工具结果作为 role=tool 消息追加到末尾（关键！符合 OpenAI 协议）
  - 标记为 RUNNING
  - 从 iterationOffset 继续 AgentExecutor 循环

resumeInternal(runId, toolCallId, toolName, observation)：
  公共实现，resume 和 resumeWithObservation 都调它
```

### 3.4 PendingActionService：confirm 触发恢复

文件：`src/main/java/com/example/aiagent/service/PendingActionService.java`

```text
新增方法 createPendingForRun（带 agentRunId）

confirm 改造（执行工具成功后）：
  if (entity.getAgentRunId() != null) {
      try {
          reactAgentService.resumeWithObservation(
              entity.getAgentRunId(),
              entity.getToolCallId(),
              entity.getToolName(),
              result
          );
      } catch (Exception resumeEx) {
          // resume 失败不影响 confirm 已完成的事务
          log.error("Agent 恢复失败", resumeEx);
      }
  }

构造方法改造：
  去掉 @RequiredArgsConstructor，手写构造方法
  reactAgentService 字段加 @Lazy（破循环依赖）
```

### 3.5 AgentController：加查询和恢复接口

```java
@GetMapping("/runs/{id}")           // 查询 run 状态
@PostMapping("/runs/{id}/resume")    // 手动恢复（调试用，通常 confirm 自动触发）
```

### 3.6 编译验证

```text
命令：mvn compile
结果：BUILD SUCCESS
全量测试：mvn test
  Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
```

---

## 4. 验证层

### 4.1 验证用例（覆盖核心场景）

| # | 用例 | 验证点 |
|---|------|--------|
| D | 单步查询（回归） | 不触发恢复路径，验证步骤 1 功能没坏 |
| E | 动作型工具拦截 + 确认后恢复 ★ | BLOCKED → confirm → resume → DONE |
| F | 多步循环触发压缩 | 跑 5+ 轮，确认 messages 被压缩，不报 context length |
| G | 手动恢复接口 | POST /api/agent/runs/{id}/resume |

### 4.2 用例 E：动作型工具拦截 + 确认后恢复（核心）

**步骤 E-1：发起请求**

```text
POST http://localhost:8081/api/agent/chat
Body:
{
  "message": "查一下用户 1 的资料，然后给他发会员到期通知"
}
```

预期响应 E-1：

```json
{
  "conversationId": "...",
  "answer": "（确认提示）",
  "finished": false,
  "truncated": false,
  "requiresConfirmation": true,
  "pendingActionId": 123,
  "steps": [
    { "stepIndex": 1, "actionType": "TOOL", "toolName": "queryUserById" },
    { "stepIndex": 2, "actionType": "ACTION_TOOL_BLOCKED", "toolName": "sendNotification" }
  ]
}
```

★ 数据库验证：
```text
agent_run 表应该有一条 status=BLOCKED_ON_CONFIRM 的记录
pending_action 表 agent_run_id 字段应该非空
```

**步骤 E-2：确认**

```text
POST http://localhost:8081/api/pending-actions/123/confirm
```

预期响应 E-2：

```json
{
  "id": 123,
  "status": "EXECUTED",
  "resultJson": "{\"sent\":true,...}",
  "agentRunId": 456
}
```

★ 关键验证：
```text
1. confirm 触发了 resumeWithObservation
2. agent_run 表 status 从 BLOCKED_ON_CONFIRM 变成 RUNNING 再变成 DONE
3. 步骤 2 与步骤 1 的区别：
   步骤 1：confirm 只执行工具，返回 tool 结果
   步骤 2：confirm 执行工具 + 触发 resume，Agent 给出自然语言最终回答
```

**步骤 E-3：查询 run 状态（确认恢复完成）**

```text
GET http://localhost:8081/api/agent/runs/456
```

预期响应 E-3：

```json
{
  "id": 456,
  "status": "DONE",
  "finalAnswer": "已为用户 1 发送会员到期通知...",
  "iterationOffset": 0
}
```

### 4.3 用例 F：压缩验证

```text
POST /api/agent/chat
Body: {"message": "依次查询用户 1、2、3、4、5 的资料"}

预期：会跑 5 次 queryUserById + 1 次 FINAL = 6 轮循环

验证压缩生效：
  1. logs/app.log 看 "Agent 正常结束 iteration=6"
  2. 不报 context length exceeded
  3. 把 application.yml 的 agent.keep-last-turns 改成 2，再跑一次
     → 应该还能跑通（更激进压缩）
```

### 4.4 验证步骤（操作顺序）

```text
第 1 步：跑 DDL（创建 agent_run 表 + pending_action 加字段）
  docker exec -i ai-pgvector psql -U aiagent -d ai_agent ^
    < docs/sql/postgresql-agent-schema.sql

第 2 步：mvn compile + mvn test 全绿
第 3 步：启动应用
第 4 步：Apifox 或 agent.html 跑用例 D（回归）
第 5 步：Apifox 或 agent.html 跑用例 E（核心）
第 6 步：查 agent_run 和 pending_action 表数据
第 7 步：Apifox 跑用例 F（压缩）
```

---

## 5. 踩坑层

### 5.1 坑 1：循环依赖（PendingActionService ↔ ReActAgentService）

```text
症状：启动报 BeanCurrentlyInCreationException
原因：PendingActionService 注入 ReActAgentService，
      ReActAgentService 又注入 PendingActionService，形成环。
修复：用 @Lazy 注入
  在 PendingActionService 构造方法的 reactAgentService 参数加 @Lazy。
  Spring 会注入一个代理，首次使用时才真正初始化。
日志关键字：BeanCurrentlyInCreationException
```

### 5.2 坑 2：messages 反序列化后类型丢失

```text
症状：恢复时跑 AgentExecutor 抛 ClassCastException
原因：messages 从 JSON 反序列化回来后是 List<LinkedHashMap>，
      嵌套结构（tool_calls 里的 List<Map>）需要用 TypeReference。
修复：AgentRunService.deserializeMessages 用：
  objectMapper.readValue(snapshot, new TypeReference<List<Map<String, Object>>>() {})
日志关键字：ClassCastException / LinkedHashMap cannot be cast
```

### 5.3 坑 3：压缩破坏 OpenAI 协议

```text
症状：压缩后调模型报 400 "tool message without preceding tool_calls"
原因：压缩时只删了 tool 结果，没删对应的 assistant tool_calls（或反过来）
修复：
  压缩逻辑按"对"删除（本步骤简化实现：保留前 2 + 后 K*2）
  企业级实现可以用专门的 MessageWindow 工具类做精确配对
日志关键字：tool message / without preceding / 400
```

### 5.4 坑 4：恢复时 maxIterations 用尽

```text
症状：恢复后立刻被截断，truncated=true
原因：恢复时 iterationOffset=7，maxIterations=8，只剩 1 轮可用
本步骤处理：
  AgentExecutor.execute 支持 iterationOffset，从 N+1 开始循环
  maxIterationsTotal = startIteration + maxIterations
  → 恢复后还能跑完整 maxIterations 轮
```

### 5.5 坑 5：resume 失败导致 confirm 事务回滚

```text
症状：confirm 里调 resume，resume 抛异常，
      confirm 的事务回滚，工具执行结果也回滚了
      → 用户看到 confirm 失败，但工具其实执行了
修复：
  在 confirm 里用 try-catch 自捕获 resume 异常，
  resume 失败只记日志，不影响 confirm 已完成的事务。
日志关键字：UnexpectedRollbackException
```

---

## 6. 边界测试层（约定 2 的工具上线闸门）

### 6.1 测试矩阵（步骤 2 新增 3 个，叠加步骤 1 的 6 个共 9 个）

| # | 场景类别 | 测试方法名 | 验证点 |
|---|---------|-----------|--------|
| 1-6 | （沿用步骤 1）| | 步骤 2 改动不破坏步骤 1 的 6 个测试 |
| 7 | 压缩：system 不丢 | `shouldKeepSystemAndOriginalUserWhenCompressing` | 压缩后能正常跑完不报协议错 |
| 8 | 压缩：不足时不压 | `shouldNotCompressWhenBelowThreshold` | messages 少于阈值时不压缩 |
| 9 | iterationOffset 恢复 | `shouldResumeFromIterationOffset` | 从 offset=2 恢复，stepIndex 从 3 开始 |

### 6.2 测试结果

```text
命令：mvn test -Dtest=AgentExecutorTest
结果：Tests run: 9, Failures: 0, Errors: 0
全量回归：Tests run: 25, Failures: 0, Errors: 0
```

---

## 7. 验收清单 + 下一步预告

### 7.1 本步骤交付物清单

```text
【新增】
  - agent_run 表（DDL + Entity + Mapper + Service）
  - AgentRunResponse DTO
  - GET /api/agent/runs/{id} 接口
  - POST /api/agent/runs/{id}/resume 接口
  - 3 个新增边界测试

【修改】
  - AgentExecutor：加 compressMessages + iterationOffset
  - ReActAgentService：加 resume / resumeWithObservation
  - PendingActionService：加 createPendingForRun + confirm 触发恢复（@Lazy）
  - PendingActionEntity / Response：加 agentRunId
  - AgentProperties：加 keepLastTurns
  - application.yml：加 keep-last-turns

【不破坏】
  - 步骤 1 的 6 个边界测试仍然全绿
  - 步骤 1 的 Apifox 三个用例仍然通过
```

### 7.2 复用检查

```text
- ToolRegistry / AiTool / 5 个工具零修改
- AgentExecutor 的核心循环逻辑零修改（只在外层加压缩和 offset）
- ConversationService 不变
```

### 7.3 下一步预告（步骤 3）

```text
步骤 3：业务流程 Agent（多步骤编排）
  - 接入 RAG：Agent 能调 queryKnowledge 工具查知识库
  - 真实业务场景：查用户 → 查年假政策 → 整合回答
  - 第六阶段收官，可以写进简历
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. Agent 的"暂停"和"恢复"怎么实现（状态持久化，不用线程挂起）
2. 状态机的 5 个状态：RUNNING/BLOCKED_ON_CONFIRM/DONE/TRUNCATED/FAILED
3. 滑动窗口压缩的 OpenAI 协议约束（assistant tool_calls 和 tool 结果必须成对）
4. 循环依赖怎么处理（@Lazy 或事件驱动）
5. iteration_offset 的作用（恢复时不重复扣 maxIterations 配额）
6. 为什么 system 和原始 user 永远不压缩（任务定义不能丢）
7. confirm 触发恢复时为什么要把工具结果作为 Observation 追加（OpenAI 协议要求）
```
