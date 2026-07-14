# Agent 核心机制实战落地路线

更新时间：2026-06-27

## 结论

这个项目后续要按“企业 Agent 内核”落地，不按 Demo 写法继续堆接口。

核心目标：

```text
Agent = LLM + Planning + Tool Calling + Memory + Workflow + Trace + Safety + Human-in-the-loop
```

第一阶段已经开始落地：执行结果带完整 `messagesSnapshot`、停止原因 `stopReason`、动作型工具拦截后可恢复上下文。

## 非 Demo 标准

满足下面条件，才算实战落地：

- 每次 Agent 执行有 `runId`
- 每一步有 `trace`
- 每次停止有明确 `stopReason`
- 工具调用必须经过注册、白名单、参数校验
- 动作型工具必须支持人工确认
- 中断后能从快照恢复
- Memory 要区分短期会话、长期记忆、业务数据、向量记忆
- Workflow 控制主流程，Agent 只做局部智能决策
- 关键操作可审计、可重试、可兜底

## 阶段 1：Agent 执行内核

目标：把 ReAct 循环从“能跑”升级成“可追踪、可恢复、可控制”。

已落地：

- `AgentExecutionResult.messagesSnapshot`
- `AgentExecutionResult.stopReason`
- `AgentExecutor` 所有退出路径返回完整执行快照
- `ReActAgentService` 使用真实执行快照保存 `agent_run`
- 单测覆盖 `FINAL_ANSWER`、`MAX_ITERATIONS`、`BLOCKED_ON_CONFIRM`、`FINISH_TOOL`

下一步继续补：

- `traceId`
- `runId` 下沉到每一步工具调用
- `AgentStep` 增加 `toolCallId`
- `AgentStep` 增加 `errorCode`
- `AgentStep` 增加 `retryable`
- `agent_run` 增加 `stop_reason`
- `agent_run` 增加 `token_usage`

## 阶段 2：Tool Calling 工程化

目标：工具不是几个 Java 方法，而是一套受控执行系统。

要落地的模块：

- `ToolDefinition`：工具元信息
- `ToolPolicy`：工具策略
- `ToolPermissionService`：权限校验
- `ToolArgumentValidator`：参数校验
- `ToolExecutionContext`：执行上下文
- `ToolExecutionResult`：标准执行结果
- `ToolExecutionLog`：工具执行日志

工具分类：

| 类型 | 说明 | 是否需要确认 |
|---|---|---|
| READ_ONLY | 查询型工具 | 否 |
| ACTION | 有副作用工具 | 是 |
| HIGH_RISK | 高风险工具 | 必须人工审批 |
| INTERNAL | 系统内部工具 | 不暴露给模型 |

工具执行标准流程：

```text
模型选择工具
-> 校验工具是否存在
-> 校验工具是否对当前用户可用
-> 校验 JSON 参数
-> 校验业务权限
-> 判断是否需要人工确认
-> 执行工具
-> 记录耗时、结果、错误
-> 返回 Observation
```

## 阶段 3：Planning 任务规划

目标：复杂任务不能让模型随意跑，必须先形成计划。

要落地：

- `PlanStep`
- `TaskPlan`
- `PlanService`
- `PlanValidator`
- `PlanExecutor`

执行方式：

```text
用户任务
-> 生成任务计划
-> 后端校验计划
-> 执行每个步骤
-> 步骤失败时重试或终止
-> 汇总最终结果
```

适合面试表达：

```text
我不会让 Agent 直接进入无限 ReAct 循环，而是对复杂任务先做 planning，
生成结构化步骤后由后端校验并执行，降低失控风险。
```

## 阶段 4：Memory 记忆系统

目标：Memory 不是简单聊天记录，而是分层数据体系。

要落地四类 Memory：

- `ConversationMemory`：当前会话上下文
- `UserProfileMemory`：用户偏好和长期信息
- `BusinessMemory`：订单、工单、客户、审批等业务状态
- `VectorMemory`：历史语义内容向量检索

推荐表：

```text
agent_memory
- id
- user_id
- memory_type
- memory_key
- memory_value
- embedding_id
- expires_at
- created_at
- updated_at
```

必须注意：

- Memory 必须按用户隔离
- 业务 Memory 不要只存自然语言
- 长期 Memory 要有过期策略
- 写入 Memory 前要做人工或规则校验

## 阶段 5：Workflow 控制主流程

目标：企业项目不要让 Agent 完全自由发挥。

推荐架构：

```text
Workflow 控制主流程
Agent 做意图识别、工具选择、局部决策
Tool 执行业务动作
Human 处理高风险确认
```

优先落地两个工作流：

1. 知识库问答工作流
2. 业务操作审批工作流

业务操作审批流程：

```text
用户提出操作
-> Agent 识别意图
-> 生成工具调用参数
-> 后端校验
-> 创建 pending_action
-> 用户确认
-> 执行动作工具
-> Agent 恢复并总结结果
```

## 阶段 6：Reflection 结果校验

目标：Agent 输出前要做校验，不是模型说完就结束。

要落地：

- 答案是否引用了检索来源
- 工具结果是否为空
- JSON 输出是否合法
- 是否触发敏感词或越权内容
- 是否存在“我已经执行了”但实际没执行的幻觉

推荐实现：

```text
Agent 生成结果
-> Rule Checker
-> LLM Judge
-> 必要时二次修正
-> 最终返回用户
```

## 阶段 7：Multi-Agent

目标：最后再做，不要过早引入。

推荐只落地一种真实场景：

```text
Planner Agent：拆任务
Retriever Agent：查知识库
Tool Agent：执行业务工具
Reviewer Agent：检查结果
```

上线前必须有这些限制：

- 最大协作轮数
- 最大 token 成本
- 每个 Agent 的工具白名单
- 最终答案只能由一个 Reviewer 汇总
- 全链路 trace

## 当前代码下一步建议

最推荐继续做这 3 个任务：

1. 给 `agent_run` 表增加 `stop_reason`、`trace_id`、`token_usage`
2. 把 `AiTool` 升级成带 `riskLevel`、`requiredPermissions`、`timeoutMs` 的工具定义
3. 给 `ToolRegistry.execute` 增加统一参数校验和 `ToolExecutionResult`

完成这 3 个后，这个项目的 Agent 核心机制就能从学习项目明显升级成面试可讲的工程项目。
