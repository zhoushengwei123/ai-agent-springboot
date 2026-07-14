# 第 9.5 阶段总结：`/chat-graph` 结构化多意图与任务总账

> 完成日期：2026-07-13  
> 核心接口：`POST /api/v1/cs/agent/chat-graph`  
> 阶段范围：结构化任务协议、完整性门禁、确定性能力路由、逐任务执行、终态聚合  
> 后续阶段：领域 Agent 深化、多路召回补强、并行治理、多动作审批屏障、最终 ReviewGate

---

## 1. 本阶段做了什么

按实际执行顺序：

1. 新增企业商用改造主计划，明确最终 Graph、领域 Agent、RAG 多路召回、审批和非功能指标。
2. 定义 `CustomerTaskPlan / CustomerTaskSpec / CustomerTaskResult` 强类型协议及任务状态机。
3. 新增 Spring AI Structured Output Planner，并加入 1.5 秒超时和规则 fail-open。
4. 新增规则 Planner，覆盖电商常见 1～3 意图，超过上限时生成显式追问任务。
5. 新增 `CustomerTaskCompletenessGate`，用独立规则结果校验 LLM 是否遗漏显式诉求。
6. 新增 `CustomerTaskDispatcher`，使用 Java `taskType -> AgentRole -> ToolCallback` 确定性映射。
7. 修改 AgentGraph，在 `context_load` 后插入：

   ```text
   multi_intent_planner
     -> task_completeness_gate
     -> task_dispatcher
     -> plan
     -> tool_execution（逐 task 执行）
     -> task_aggregator
   ```

8. 修改 ToolExecution：每个 task 独立设置/清理 `CustomerAgentToolContext`，只注入 Dispatcher 下发的 ToolCallback 白名单。
9. 新增 TaskAggregator：逐 `taskId` 核对结果，缺失结果转 `FAILED_FINAL`，生成部分成功/追问/待审批 outcome。
10. 修复现有三个安全与一致性问题：
    - 入口和 IntentRisk 节点重复调用意图识别；
    - `AgentGraphRequest.orderNo` 没有进入 Graph State；
    - `/chat-graph/resume` 接收 tenantId 却没有校验。
11. 增加订单归属校验：候选订单必须属于当前 `tenantId + customerId` 才进入工具白名单。
12. 扩展接口和前端：响应新增 `taskPlan/taskResults/taskSummary/outcome`，工作台可展开查看任务总账。
13. 新增 9 个稳定单测，执行全量 Maven 测试、前端构建和真实 HTTP 冒烟验证。

---

## 2. 为什么要做

原 `/chat-graph` 在多意图场景中只有一次 ToolExecution 调用：

```text
用户：能退吗？退款多久到账？再帮我开票
  -> 一个 LLM
  -> 暴露全部只读和动作工具
  -> 期望模型自行全部处理
```

这个方式的问题不是“模型一定做不到”，而是后端无法证明：

- 用户到底提出了几项诉求；
- 哪项被处理、哪项缺参数、哪项失败；
- 模型是否漏调某个工具；
- 最终回答是否覆盖了全部诉求；
- 某个 Agent 是否拿到了不属于它的动作工具。

如果不改：模型偶尔漏掉“开发票”，最终回答仍可能语言流畅地返回，系统没有任何机器可读信号发现遗漏。
生产环境最危险的正是这种“看起来成功、实际漏办”。

本阶段把问题转换成后端可验证状态：

```text
每个用户诉求 -> 一个 taskId
每个 taskId   -> 一个 TaskResult
每个结果       -> 一个明确终态
```

只要缺少结果或残留非终态，Aggregator 就不允许把整轮标成全部成功。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么整体 IntentRisk 仍在最前面

前置意图识别负责“整体分诊和风控”，多意图 Planner 负责“列具体待办”。两者不是互相替代：

```text
IntentRisk：这整条消息是否包含投诉、监管、诉讼等高风险？
Planner：普通路径中具体有订单查询、政策咨询、开票等几个任务？
```

高风险请求必须在任何领域 Agent 和动作提议前拦截。

### 3.2 为什么 Query Rewrite 不再是最终多意图任务协议

原 `DECOMPOSE` 只返回一个字符串；并且 QueryRewriteRouter 先匹配订单编号再判断多意图，
带 `RO-000001` 的组合请求可能直接 SKIP。

所以保留 Query Rewrite 的规范化/指代消解能力，但真正任务拆分改为强类型 `CustomerTaskPlan`。

### 3.3 为什么同时保留 LLM Planner 和规则 Planner

只用规则：自然语言泛化有限。  
只用 LLM：超时、非法 JSON、遗漏和不稳定不可避免。

本阶段采用：

```text
LLM Structured Output 负责语义泛化
+ Rule Planner 负责常见场景和故障兜底
+ CompletenessGate 用两条独立路径交叉核对
```

Planner 超时 1.5 秒后立即规则降级，不让辅助智能拖垮核心客服接口。

### 3.4 为什么模型不能直接输出 Agent Bean 或 Tool 名

模型只输出 `CustomerTaskType` 枚举。Dispatcher 在 Java 中决定：

```text
REFUND_POLICY       -> KNOWLEDGE_AGENT -> searchCustomerKnowledge
ORDER_DETAIL        -> ORDER_AGENT     -> getRetailOrderDetail
AFTER_SALES_ACTION  -> AFTER_SALES_AGENT
                     -> evaluateReturnEligibility + proposeCreateAfterSales
INVOICE_ACTION      -> INVOICE_AGENT
                     -> searchCustomerKnowledge + proposeCreateInvoice
```

执行时使用真实 `ToolCallback` 列表，而不是只在 Prompt 里说“请不要越权”。

### 3.5 为什么第一版逐任务串行执行

现有工具结果使用 ThreadLocal 收集，Graph State 又没有并行 List reducer。如果直接做动态 fan-out，
多个分支可能覆盖 `toolResults/taskResults/trace`，并出现上下文串线。

本阶段先保证正确性和完整性；第 9.7 阶段再用有界线程池、显式 TaskExecutionContext 和 deadline
并行只读任务。

### 3.6 为什么当前一轮最多创建一个动作申请

现有恢复状态只有单个 `approvalResult`，确认任意一个动作就会恢复 Graph。若同时创建售后和开票两个动作，
确认第一个后可能提前结束，第二个仍未确认。

因此本阶段安全降级：第一个动作可以生成 pending action；后续动作任务明确返回
`NEED_CLARIFICATION/MULTIPLE_ACTIONS_DEFERRED`。第 9.8 阶段再落地数据库级
`taskId -> pendingActionId -> approvalResult` 屏障。

### 3.7 为什么 RAG 多路召回不做成多个业务 Agent

多路召回属于 KnowledgeAgent 内部检索策略。当前已有：

```text
pgvector Dense Recall
+ Elasticsearch/IK Sparse Recall
+ Weighted RRF
+ Rerank
```

后续增加 Exact/Metadata/Multi-Query 通道，但仍由统一 RetrievalOrchestrator 融合、去重和引用审计，
不能让多个 Agent 各查一遍知识库。

### 3.8 Spring AI 2.0 API 决策

Planner 使用官方 `ChatClient.call().entity(...)` Structured Output，并启用 `validateSchema()`。
Tool 执行继续通过 ChatClient 的 ToolCallingAdvisor 生命周期，按任务注入 ToolCallback。

官方参考：

- [Spring AI ChatClient](https://docs.spring.io/spring-ai/reference/api/chatclient.html)
- [Spring AI Tool Calling](https://docs.spring.io/spring-ai/reference/api/tools.html)

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/customer-service-agent-enterprise-commercialization-master-plan.md` | 新增 | 企业商用最终架构和第 9.5～9.12 路线 |
| `customer/agent/orchestration/CustomerTaskType.java` | 新增 | 受控客服任务类型 |
| `customer/agent/orchestration/CustomerAgentRole.java` | 新增 | 领域 Agent 能力角色 |
| `customer/agent/orchestration/CustomerTaskStatus.java` | 新增 | 子任务状态机与终态判断 |
| `customer/agent/orchestration/CustomerTaskSpec.java` | 新增 | 单个子任务协议 |
| `customer/agent/orchestration/CustomerTaskPlan.java` | 新增 | 一轮任务总账协议 |
| `customer/agent/orchestration/CustomerTaskResult.java` | 新增 | 单任务执行结果协议 |
| `customer/agent/orchestration/CustomerTaskAggregation.java` | 新增 | 聚合输出协议 |
| `customer/agent/orchestration/CustomerMultiIntentProperties.java` | 新增 | Planner 开关、超时和任务上限配置 |
| `customer/agent/orchestration/LlmCustomerTaskPlanner.java` | 新增 | Spring AI Structured Output 语义拆分 |
| `customer/agent/orchestration/RuleBasedCustomerTaskPlanner.java` | 新增 | 电商常见多意图规则兜底 |
| `customer/agent/orchestration/MultiIntentPlanningService.java` | 新增 | LLM 超时、异常和规则降级编排 |
| `customer/agent/orchestration/CustomerTaskCompletenessGate.java` | 新增 | 遗漏、重复、越权订单和缺参门禁 |
| `customer/agent/orchestration/CustomerTaskDispatcher.java` | 新增 | 确定性 Agent/ToolCallback 白名单 |
| `customer/agent/orchestration/CustomerTaskAggregator.java` | 新增 | 结果一一对应、部分成功和回答骨架 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 接入四个多意图节点、逐任务执行和安全修复 |
| `customer/agent/graph/CustomerServiceAgentState.java` | 修改 | 新增 taskPlan/taskResults/taskSummary/outcome 状态 |
| `customer/agent/graph/dto/AgentGraphResponse.java` | 修改 | 向调用方暴露任务总账和业务 outcome |
| `customer/agent/CustomerAgentChatController.java` | 修改 | 更新说明并把 tenantId 传入手动恢复校验 |
| `src/main/resources/application.yml` | 修改 | 新增 `customer.agent.multi-intent.*` 配置 |
| `frontend/src/types/agent.ts` | 修改 | 增加任务计划与结果 TypeScript 类型 |
| `frontend/src/views/agent/CustomerAgentChatView.vue` | 修改 | 展示 outcome 和逐任务结果 |
| `RuleBasedCustomerTaskPlannerTest.java` | 新增 | 三意图、缺订单和任务上限测试 |
| `CustomerTaskCompletenessGateTest.java` | 新增 | 遗漏恢复和订单白名单测试 |
| `CustomerTaskDispatcherTest.java` | 新增 | Agent ToolCallback 真白名单测试 |
| `CustomerTaskAggregatorTest.java` | 新增 | 缺结果、部分成功和审批 outcome 测试 |
| `docs/agent-production-master-plan-v2.md` | 修改 | 登记第 9.5 阶段 |

---

## 5. 验收结果

### 5.1 Java 编译

```powershell
mvn -DskipTests compile
```

真实结果：

```text
Compiling 572 source files
BUILD SUCCESS
Total time: 18.812 s
```

已有 Jackson/Kafka deprecation warning 保留，本阶段未新增编译错误。

### 5.2 本阶段定向测试

```powershell
mvn "-Dtest=RuleBasedCustomerTaskPlannerTest,CustomerTaskCompletenessGateTest,CustomerTaskDispatcherTest,CustomerTaskAggregatorTest" test
```

真实结果：

```text
Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

测试过程中曾真实发现并修复：超过 maxTasks 时第 4 项替换第 3 项、导致第 3 项静默丢失的问题。

### 5.3 全量后端回归

```powershell
mvn test
```

真实结果：

```text
Tests run: 121, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 32.024 s
```

### 5.4 前端生产构建

```powershell
cd frontend
npm run build
```

真实结果：

```text
vue-tsc --noEmit && vite build
2382 modules transformed
built in 21.57s
Exit code: 0
```

存在既有 Sass legacy API 和 bundle size warning，不影响本次构建成功。

### 5.5 `/chat-graph` 真实 HTTP：双意图缺订单号

验证时本机没有 Chat LLM、意图模型和 API Key，因此使用真实安全降级配置：

```powershell
$env:CUSTOMER_AGENT_MULTI_INTENT_LLM_ENABLED='false'
$env:CUSTOMER_INTENT_MODEL_MODE='HYBRID'
$env:CUSTOMER_INTENT_LLM_ENABLED='false'
$env:CUSTOMER_RAG_QUERY_REWRITE_ENABLED='false'
mvn spring-boot:run
```

请求：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "我要退货，另外帮我开票",
  "knowledgeSpaceId": 12
}
```

真实关键响应：

```json
{
  "status": "DONE",
  "outcome": "NEED_CLARIFICATION",
  "taskSummary": {
    "total": 2,
    "needClarification": 2,
    "terminalComplete": true
  },
  "taskResults": [
    {"taskId":"task-1","taskType":"AFTER_SALES_ACTION","status":"NEED_CLARIFICATION"},
    {"taskId":"task-2","taskType":"INVOICE_ACTION","status":"NEED_CLARIFICATION"}
  ]
}
```

Trace 真实出现：

```text
multi_intent_planner      候选任务 2 个，source=RULE_ONLY
task_completeness_gate    任务=2，覆盖=true，需追问=2
task_dispatcher           task-1=AFTER_SALES_AGENT, task-2=INVOICE_AGENT
tool_execution            逐项执行任务 2 个
task_aggregator           outcome=NEED_CLARIFICATION，terminalComplete=true
```

### 5.6 request.orderNo 与客户归属验证

场景 A：`customerId=1`、正文不写订单号、body 传 `RO-000001`：

```text
ContextTrace = 候选订单 1 个，客户归属校验后授权 1 个：[RO-000001]
TaskStatus   = FAILED_FINAL
ErrorCode    = TASK_EXECUTION_FAILED
```

失败原因是本机 Chat LLM 未启动；系统如实标记失败，没有伪造订单答案。

场景 B：`customerId=6` 尝试使用属于客户 1 的 `RO-000001`：

```text
ContextTrace = 候选订单 1 个，客户归属校验后授权 0 个
Outcome      = NEED_CLARIFICATION
BusinessKeys = {}
```

### 5.7 手动恢复跨租户验证

租户 2 尝试恢复租户 1 的 `pendingActionId=127`：

```text
HTTP 400 Bad Request
Rejected = true
```

### 5.8 未完成的真实环境验证

当前没有可用 Chat LLM/API Key，因此未真实验证：

- ACTIVE LLM Planner 的外部模型响应质量；
- 真实 RAG/订单 Tool 的模型自主调用；
- 单个动作 pending action 的本轮创建与审批恢复。

这些不能写成“已通过”。本阶段已用编译、ToolCallback 白名单单测和安全降级 HTTP 链路验证代码协议；
下一次具备模型环境时必须补 ACTIVE 回归样本。

---

## 6. ★ 一道面试常问八股文题目

### 题目

生产级 Multi-Agent 系统如何避免多意图任务被静默遗漏？

### 标准答案

1. **先建立任务总账**：把自然语言解析为带 `taskId` 的结构化 `TaskSpec[]`，不能只生成一段计划文本。
2. **强类型输出**：使用 JSON Schema/Structured Output 限制字段、枚举和任务数量，但不能把“格式正确”等同于“语义完整”。
3. **独立完整性门禁**：用规则、第二模型或覆盖算法比较原始 query 与任务清单，发现未覆盖片段就补任务或追问。
4. **确定性路由**：LLM 只输出任务类型，后端映射 Agent 和 Tool 白名单，防止模型越权。
5. **逐任务状态机**：每个任务必须进入 SUCCESS、NEED_CLARIFICATION、PENDING_APPROVAL、FAILED 或 ESCALATED 等终态。
6. **结果一一对应**：Aggregator 检查每个 taskId 都有 TaskResult；缺失即失败，不能用一段最终回答掩盖。
7. **部分成功语义**：一个任务失败不抹掉其它成功结果，但最终回答必须逐项说明。
8. **可观测与评测**：记录 taskCount、coverage、agentRole、tool、status、latency，并用多意图数据集做回归门禁。

### 本项目如何体现

```text
LlmCustomerTaskPlanner / RuleBasedCustomerTaskPlanner
  -> CustomerTaskCompletenessGate
  -> CustomerTaskDispatcher
  -> ToolExecution（按 taskId）
  -> CustomerTaskAggregator
```

`CustomerTaskAggregator` 遇到缺失结果会生成 `TASK_RESULT_MISSING + FAILED_FINAL`；
前端和接口可以直接看到哪个任务没有完成。

### 加分点 / 深挖追问

**追问 1：JSON Schema 能保证不遗漏吗？**  
不能。它只能保证结构，不能保证语义覆盖，因此还需要独立 Coverage Gate。

**追问 2：为什么不让 Supervisor LLM 直接选择 Agent？**  
生产权限不能由概率模型决定。模型输出受控 taskType，后端做确定性能力映射。

**追问 3：多个 Agent 是不是一定要使用不同模型？**  
不是。Agent 的本质是能力和权限边界；相同模型配不同 Tool 白名单、数据域、协议和评测也可以形成不同 Agent。
只换 Prompt、仍暴露全部工具，不算真正专业化。

**追问 4：如何处理四个以上诉求？**  
设置任务上限，保留原始未处理片段并生成 NEED_CLARIFICATION，让用户确认后分批处理，不能截断丢弃。

