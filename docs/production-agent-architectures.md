# 生产级智能体架构设计

更新时间：2026-06-27

## 结论

你要学的不是“写一个 Agent Demo”，而是学会搭一套可上线的智能体运行系统。

最推荐你先掌握这一套：

```text
Workflow Orchestrator + Agent Runtime + Tool Gateway + Memory + Trace + Human Approval
```

原因：它最接近企业真实项目，也最匹配你的 Java 后端背景。

## 架构 1：单 Agent + Tool Gateway

适合场景：

- 智能客服
- 内部知识助手
- 简单业务查询助手
- 工具数量少于 20 个

核心结构：

```text
User
-> AgentController
-> AgentRuntime
-> LlmClient
-> ToolGateway
-> Business Tools / RAG / Internal APIs
-> AgentRuntime
-> Final Answer
```

关键模块：

```text
agent/runtime/AgentRuntime.java
agent/runtime/AgentRunContext.java
agent/runtime/AgentStepRecorder.java
agent/tool/ToolGateway.java
agent/tool/ToolDefinition.java
agent/tool/ToolPolicy.java
agent/memory/ConversationMemory.java
agent/trace/AgentTraceService.java
```

核心原则：

- AgentRuntime 只负责循环，不直接写业务逻辑
- ToolGateway 是所有工具调用的唯一入口
- 工具必须有白名单、参数校验、权限校验、超时、审计
- Agent 每一步必须落 trace

优点：

- 简单
- 容易 debug
- 适合第一阶段落地

缺点：

- 复杂任务容易失控
- 工具多了以后模型选择不稳定
- 业务流程可控性不够

## 架构 2：Workflow Orchestrator + Agent Runtime

适合场景：

- 报销审批
- 售后工单
- 订单处理
- 风控审核
- 企业内部流程自动化

这是最推荐你学习的架构。

核心结构：

```text
User
-> WorkflowController
-> WorkflowOrchestrator
   -> Step 1: Load Business Data
   -> Step 2: RAG Policy Retrieval
   -> Step 3: Agent Decision
   -> Step 4: Human Approval
   -> Step 5: Execute Action Tool
   -> Step 6: Final Summary
-> Response
```

关键模块：

```text
workflow/WorkflowOrchestrator.java
workflow/WorkflowDefinition.java
workflow/WorkflowRun.java
workflow/WorkflowStep.java
workflow/WorkflowStateStore.java
agent/runtime/AgentRuntime.java
agent/tool/ToolGateway.java
agent/approval/HumanApprovalService.java
agent/trace/TraceService.java
```

设计重点：

```text
Workflow 控制主流程
Agent 负责局部智能判断
Tool 负责实际执行
Human 负责高风险确认
Trace 负责全链路可观测
```

示例：订单发货通知流程

```text
1. 查询订单状态
2. 查询用户信息
3. RAG 查询通知规范
4. Agent 判断是否应该通知
5. 如果需要通知，创建 pending_action
6. 用户确认后执行 sendNotification
7. Agent 总结处理结果
```

为什么生产环境更推荐它：

- 主流程稳定
- 高风险步骤可控
- 容易排查问题
- 容易做权限和审计
- 不依赖模型每次都规划正确

面试表达：

```text
我不会让 Agent 完全自由执行企业流程，而是用 Workflow 管住主流程，
Agent 只负责意图识别、规则解释、工具选择和局部决策。
```

## 架构 3：Supervisor + Worker 多智能体

适合场景：

- 复杂研究任务
- 自动生成报告
- 代码审查
- 数据分析
- 多角色协作任务

核心结构：

```text
User
-> SupervisorAgent
   -> PlannerAgent
   -> RetrieverAgent
   -> ToolAgent
   -> ReviewerAgent
-> SupervisorAgent
-> Final Answer
```

角色设计：

| Agent | 职责 |
|---|---|
| SupervisorAgent | 总控、分派任务、决定是否结束 |
| PlannerAgent | 拆解任务计划 |
| RetrieverAgent | RAG 检索资料 |
| ToolAgent | 调用业务工具 |
| ReviewerAgent | 校验结果质量和风险 |

关键模块：

```text
multiagent/SupervisorAgent.java
multiagent/AgentRole.java
multiagent/AgentMessageBus.java
multiagent/AgentTask.java
multiagent/AgentResult.java
multiagent/ConflictResolver.java
```

生产限制：

- 必须限制最大协作轮数
- 必须限制 token 成本
- 每个 Agent 只能访问自己的工具白名单
- 最终答案只能由 Supervisor 或 Reviewer 汇总
- 每个 Agent 的输入输出都要 trace

不建议你现在第一套就做它。

原因：

- 调试复杂
- 成本高
- 延迟高
- 容易互相甩锅
- 如果单 Agent 和 Workflow 没打牢，多 Agent 只会更乱

## 架构 4：事件驱动 Agent 集群

适合场景：

- 异步长任务
- 批量处理
- 监控告警
- 自动运营
- 定时巡检

核心结构：

```text
Event
-> Message Queue
-> Agent Worker
-> Tool Gateway
-> State Store
-> Result Event
```

典型例子：

```text
订单已发货事件
-> Agent Worker 消费事件
-> 查询客户通知偏好
-> RAG 查询通知策略
-> 判断是否需要通知
-> 创建待审批动作
-> 审批通过后发送通知
```

关键模块：

```text
event/AgentEvent.java
event/AgentEventConsumer.java
event/AgentJob.java
event/AgentJobStore.java
event/RetryPolicy.java
event/DeadLetterHandler.java
```

生产重点：

- 幂等
- 重试
- 死信队列
- 状态机
- 任务超时
- 分布式锁
- 可观测性

这套适合后期学，不适合一开始。

## 推荐学习顺序

不要从多智能体开始。

推荐顺序：

```text
1. Tool Gateway
2. Agent Runtime
3. Trace
4. Memory
5. Human Approval
6. Workflow Orchestrator
7. Supervisor Multi-Agent
8. Event-driven Agent Cluster
```

## 第一阶段真正要落的代码

第一阶段不要再写新 Controller。

先重构核心模块：

```text
com.example.aiagent.agent.runtime
com.example.aiagent.agent.tool
com.example.aiagent.agent.trace
com.example.aiagent.agent.memory
com.example.aiagent.agent.approval
com.example.aiagent.workflow
```

第一批接口：

```java
public interface AgentRuntime {
    AgentRunResult run(AgentRunRequest request);
}

public interface ToolGateway {
    ToolExecutionResult execute(ToolExecutionRequest request);
}

public interface MemoryStore {
    List<MemoryItem> load(MemoryQuery query);
    void save(MemoryItem item);
}

public interface WorkflowOrchestrator {
    WorkflowRunResult run(WorkflowRunRequest request);
}
```

第一批实体：

```text
AgentRun
AgentStep
ToolExecution
MemoryItem
WorkflowRun
WorkflowStepRun
ApprovalTask
```

第一批表：

```text
agent_run
agent_step
tool_execution_log
agent_memory
workflow_run
workflow_step_run
approval_task
```

## 你后面怎么 Debug

不再 debug 教学 Controller。

以后每一课都 debug 生产模块：

```text
ToolGateway.execute()
-> ToolPolicyChecker.check()
-> ToolArgumentValidator.validate()
-> ToolExecutor.execute()
-> ToolExecutionLogService.save()
```

再 debug：

```text
WorkflowOrchestrator.run()
-> WorkflowStateStore.create()
-> WorkflowStepRunner.run()
-> AgentRuntime.run()
-> HumanApprovalService.create()
```

这才是生产环境里的智能体工程链路。

## 默认选择

后续建议我们从这套开始：

```text
架构 2：Workflow Orchestrator + Agent Runtime
```

第一步先落：

```text
ToolGateway
```

原因：

- 所有 Agent 都离不开工具
- 工具安全是生产环境第一道门
- 你 Java 后端经验能直接迁移过来
- Debug 链路清晰

ToolGateway 做完，再接 AgentRuntime 和 Workflow。
