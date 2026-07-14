# 第九阶段总结：Multi-Agent（最小 supervisor 模式）

当前状态：**第九阶段最小 supervisor 模式已落地：`springai/multiagent/` 新增 LangGraph4j supervisor 图、Planner/Retriever/Tool/Reviewer 四个受控 worker、协作 trace、轮数/token 成本刹车、独立验收接口全部已接上。**

---

## 1. 本阶段做了什么

按执行顺序：

1. 新增 `springai/multiagent/` 包，定义第九阶段请求/响应 DTO、共享状态对象、协作 trace 结构
2. 复用 `agent_run` 作为第九阶段总账，新增 `MultiAgentCheckpointStore` / `MultiAgentCheckpointSaver`，把 LangGraph4j checkpoint 和多 Agent trace 落回既有字段
3. 新增 `MultiAgentToolFacade`，把 `queryOrderStatus`、`queryUserById`、`queryKnowledge` 封装成多 Agent 可复用的门面
4. 新增 `MultiAgentLlmService`，把 Supervisor / Planner / Reviewer 三类局部智能节点约束成稳定 JSON 协议
5. 新增 `MultiAgentSupervisorService`，实现 `Supervisor -> Worker -> Supervisor` 的最小协作图，并加入：
   - 最大协作轮数约束
   - 估算 token 成本上限
   - 每个 Agent 的白名单边界
   - 最终答案只能由 Supervisor / Reviewer 收口
6. 新增 `/api/v2/multi-agent/supervisor` 独立验收接口，方便 Apifox 和断点观察第九阶段主链路
7. 新增 `MultiAgentSupervisorServiceTest`，验证：
   - reviewer 能产出最终答案并正常收口
   - 超过最大协作轮数时 supervisor 会主动刹车
8. 跑命令验证：`mvn -Dtest=MultiAgentSupervisorServiceTest test`

涉及文件：

- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorController.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorService.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentLlmService.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentToolFacade.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorState.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointStore.java`
- `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointSaver.java`
- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorRequest.java`
- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorResponse.java`
- `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentTraceStep.java`
- `src/test/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorServiceTest.java`
- `docs/study-notes/stage-09-multi-agent-supervisor-summary.md`
- `docs/study-notes/stage-09-multi-agent-supervisor-code-reading-guide.md`
- `docs/agent-production-master-plan-v2.md`

---

## 2. 为什么要做

这一阶段解决的是：**如何把“Multi-Agent 很炫”这件事收敛成一个可以讲清成本、边界、治理手段的工程实现。**

如果不做这一阶段：

- 面试里很容易把 Multi-Agent 讲成“多个 Prompt 套娃”
- 无法说明为什么很多业务其实不该上 Multi-Agent
- 无法对比：
  - 单 Agent 适合什么
  - Workflow 适合什么
  - Multi-Agent 什么时候才值得引入
- 也无法落地“Supervisor 怎么防止系统失控”这个关键治理点

第九阶段的真正目标不是“做一个更复杂的智能系统”，而是：

```text
用最小 supervisor 模式把多 Agent 的收益和代价都讲清楚
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么只做“最小 supervisor 模式”，而不是直接上自由协作群聊

因为自由协作型 Multi-Agent 最容易失控：

- 每个 agent 都能继续扩写上下文
- 谁该停、谁该继续没有硬规则
- token 成本会快速膨胀
- 最终责任出口不清楚

所以第九阶段刻意收缩成：

```text
Supervisor
  -> Planner
  -> Retriever
  -> Tool
  -> Reviewer
```

而不是让 4 个 agent 任意互聊。

这样做的好处是：

1. 角色边界清楚
2. trace 可读
3. 可以明确加入上线约束
4. 能和第七阶段 Workflow 对比讲差异

### 3.2 为什么继续复用 LangGraph4j + `agent_run`，不新开一套多 Agent 基础设施

推荐原因：

1. 第七阶段已经证明 `StateGraph + checkpoint + agent_run` 这套基础设施可用
2. 第九阶段重点应该放在“多 Agent 编排边界”，而不是再分散精力造新表
3. 这样能明确表达一个重要观点：

```text
单 Agent / Workflow / Multi-Agent
虽然编排层不同，
但运行总账可以统一。
```

这对面试很加分，因为说明你理解的是“抽象复用”，不是每换一种模式就重搭一遍底座。

### 3.3 为什么 worker 不直接拿 `SpringAiTools`，而要加 `MultiAgentToolFacade`

因为第九阶段要强调的是：

```text
worker 关心语义动作
门面处理 JSON / 细节 / 测试隔离
```

如果让 worker 节点自己去调 `@Tool` 并手拆 JSON，会有几个问题：

1. 节点代码会被解析细节污染
2. 单测很难只 mock “查订单” 这种语义动作
3. 读代码时很难区分“编排逻辑”和“工具协议细节”

所以这里和第七阶段 `OrderRefundWorkflowToolFacade` 保持同一设计。

### 3.4 为什么 supervisor 每轮先检查“轮数上限”和“估算 token 成本”

这是第九阶段最关键的治理点。

如果不在 supervisor 节点先做硬刹车：

- worker 可能把系统拖进长循环
- reviewer 一直不给结论时会无限补上下文
- token 成本会比单 Agent / Workflow 明显更高

所以当前实现里，supervisor 每轮优先检查：

```text
1. currentRound 是否超过 maxCollaborationRounds
2. estimatedTokens 是否超过 maxTokenBudget
```

这对应的工程结论是：

**Multi-Agent 不是“让模型更自由”，而是“让治理更严格”。**

### 3.5 为什么最终答案只能由 Supervisor 或 Reviewer 收口

这是为了防止出现：

- Planner 顺手开始答题
- Retriever 把检索结果直接当最终结论
- ToolAgent 把查询事实和业务判断混在一起

第九阶段故意把最终出口限制为：

```text
Reviewer：证据齐全后给出最终结论
Supervisor：达到上限/预算后负责安全收口
```

这也是主纲里“最终答案只能由 Supervisor 或 Reviewer 汇总”的具体落地。

### 3.6 为什么 `ToolAgent` 白名单只允许 `queryOrderStatus` 和 `queryUserById`

因为第九阶段当前要讲的是：

```text
多 Agent 的治理边界
```

不是：

```text
动作型工具的人审恢复
```

动作型工具这件事，第六阶段已经重点实现过；第七阶段也有审批 + 恢复工作流。

如果第九阶段再把 `sendNotification` 直接加进 ToolAgent：

- 范围会扩散
- 调试重点会偏掉
- 容易把“多 Agent 协作”又变成“动作工具审批演示”

所以当前 ToolAgent 只负责补事实：

- 订单事实
- 客户事实

动作型执行故意不纳入本阶段主链路。

### 3.7 为什么第九阶段结论要明确强调“很多业务不该用 Multi-Agent”

因为这是实际工程判断，不是保守说法。

很多企业业务任务：

- 输入结构明确
- 流程稳定
- 所需工具有限
- 风险点可枚举

这种任务通常更适合：

```text
单 Agent + Workflow + 多工具
```

而不是：

```text
多 Agent 反复讨论
```

Multi-Agent 真正值得上的场景，通常是：

1. 子任务之间确实异构，单个 agent 的 prompt 很难同时兼顾
2. 需要明确的角色隔离和互审机制
3. 任务价值足够高，能覆盖额外 token 成本和调试复杂度

第九阶段落地的代码，就是为了把这套判断讲实，而不是只停留在概念层。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorController.java` | 新增 | 暴露 `/api/v2/multi-agent/supervisor` |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorService.java` | 新增 | 第九阶段 supervisor 图主服务 |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentLlmService.java` | 新增 | Supervisor / Planner / Reviewer 的局部智能节点 |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentToolFacade.java` | 新增 | 屏蔽工具 JSON 细节的多 Agent 门面 |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorState.java` | 新增 | 第九阶段共享状态对象 |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointStore.java` | 新增 | 多 Agent checkpoint 与 trace 的 `agent_run` 持久化适配 |
| `src/main/java/com/example/aiagent/springai/multiagent/MultiAgentCheckpointSaver.java` | 新增 | LangGraph4j checkpoint saver 适配器 |
| `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorRequest.java` | 新增 | 第九阶段请求体 |
| `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentSupervisorResponse.java` | 新增 | 第九阶段响应体 |
| `src/main/java/com/example/aiagent/springai/multiagent/dto/MultiAgentTraceStep.java` | 新增 | 多 Agent 单步协作 trace |
| `src/test/java/com/example/aiagent/springai/multiagent/MultiAgentSupervisorServiceTest.java` | 新增 | 验证正常收口和上限刹车 |
| `docs/study-notes/stage-09-multi-agent-supervisor-summary.md` | 新增 | 第九阶段总结文档 |
| `docs/study-notes/stage-09-multi-agent-supervisor-code-reading-guide.md` | 新增 | 第九阶段代码阅读指南 |
| `docs/agent-production-master-plan-v2.md` | 修改 | 把第九阶段标记为已完成并补充落地说明 |

---

## 5. 验收结果

### 5.1 第九阶段定向测试

命令：

```powershell
mvn -Dtest=MultiAgentSupervisorServiceTest test
```

真实输出：

```text
[INFO] Running com.example.aiagent.springai.multiagent.MultiAgentSupervisorServiceTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

覆盖点：

- reviewer 已产出最终答案时，supervisor 会正常收口，不会被轮数上限误杀
- reviewer 不收口时，supervisor 会在超过最大协作轮数后主动停止

### 5.2 本阶段实际未做的验收

本 turn **没有**再额外启动完整应用并调用 `/api/v2/multi-agent/supervisor` 做 HTTP 联调。

如实说明：

- 代码编译通过
- 第九阶段针对性单测已通过
- 但 HTTP 层的真实接口联调，本 turn 还没跑

这意味着：

```text
第九阶段主逻辑已被代码级验证
但 Apifox 联调结果还需要你下一步起应用后亲自走一遍
```

### 5.3 当前可直接用于 Apifox 的接口

接口：

```powershell
POST /api/v2/multi-agent/supervisor
```

建议请求体：

```json
{
  "conversationId": null,
  "orderNo": "O1001",
  "userMessage": "帮我分析订单 O1001 当前是否满足退款条件，并给出处理建议。"
}
```

预期关键响应字段：

- `runId`
- `answer`
- `collaborationRounds`
- `estimatedTokenCost`
- `finalAgent`
- `agentWhitelist`
- `trace`

---

## 6. 一道面试常问八股文题目

### 题目

**什么场景才值得上 Multi-Agent？Multi-Agent 和单 Agent + Workflow 应该怎么选？**

### 标准答案

1. **先看任务结构是不是稳定**
   - 如果主流程稳定、分支有限、步骤可枚举，优先单 Agent + Workflow
   - Workflow 对状态、失败处理、审计、恢复更友好

2. **再看子任务是否真的异构**
   - 如果确实存在不同角色的目标函数差异很大，例如“规划、检索、事实校验、代码生成”冲突明显，Multi-Agent 才有价值

3. **再看成本能不能接受**
   - Multi-Agent 通常意味着更多轮对话、更多上下文复制、更多 token 成本
   - 还会带来更难的调试和治理复杂度

4. **最后看治理手段是否完备**
   - 没有 supervisor、轮数上限、白名单、trace、审计时，不建议上 Multi-Agent

5. **推荐结论**
   - 默认优先：单 Agent + Workflow + 多工具
   - 只有当单 Agent 的 prompt 已明显过载，且角色隔离能带来实质收益时，才考虑 Multi-Agent

### 本项目如何体现

第九阶段当前不是做“自由协作群聊”，而是故意实现最小 supervisor 模式：

```text
Supervisor
  -> Planner
  -> Retriever
  -> Tool
  -> Reviewer
```

并且强制加上：

- 最大协作轮数
- 最大 token 成本
- 每个 Agent 的能力白名单
- 最终答案只能由 Supervisor / Reviewer 收口
- 每一轮都写 trace

这说明项目结论不是“Multi-Agent 越多越好”，而是：

**只有在治理边界清楚、角色差异真实存在时，Multi-Agent 才值得引入。**

### 加分点 / 深挖追问

1. **为什么第九阶段 ToolAgent 不直接放开动作型工具？**
   - 因为动作审批和恢复已经在第六、七阶段重点实现过
   - 第九阶段重点是讲清多 Agent 的治理边界，而不是重复把动作审批再包一层

2. **为什么 reviewer 收口后还要回一次 supervisor？**
   - 因为 reviewer 负责“给出可收口结论”，supervisor 负责“作为系统总控正式结束图”
   - 这样 trace 和职责边界更清晰

3. **多 Agent 最大的隐性成本是什么？**
   - 不是只多花 token
   - 更大的成本是可控性下降、排查链路变长、失败责任边界模糊
