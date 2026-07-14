# 企业商用电商客服 Agent 改造主计划

> 文档版本：V1.0  
> 创建日期：2026-07-13  
> 核心接口：`POST /api/v1/cs/agent/chat-graph`  
> 技术基线：Spring Boot 4.0.x + Spring AI 2.0 GA + LangGraph4j + Java 17  
> 当前进度：第 9.6 阶段已完成；下一阶段为第 9.7 阶段——并行、超时、重试、幂等与成本预算

---

## 0. 执行进度

| 阶段 | 状态 | 真实验收 |
|---|---|---|
| 9.5 核心接口结构化多意图与任务总账 | ✅ 已完成（2026-07-13） | Java 全量 121 tests；前端 build；3 类真实 HTTP 安全验证 |
| 9.6 领域 Agent 与能力白名单 + KnowledgeAgent 多路召回 | ✅ 已完成（2026-07-13） | Java 全量 127 tests；领域协议、路由和 Exact filter 单测 6 项 |
| 9.7 并行、超时、重试、幂等、成本 | 待开始 | — |
| 9.8 逐任务 Human Approval | 待开始 | — |
| 9.9 聚合、冲突治理、部分成功 | 待开始 | — |
| 9.10 最终输出门禁与评测 | 待开始 | — |
| 9.11 安全合规与 Prompt Injection | 待开始 | — |
| 9.12 SLO、压测、灰度与灾备 | 待开始 | — |
| 9.13 领域 Agent 内部固定流程编排（YAML） | 待开始 | — |
| 9.14 跨轮任务延续与任务生命周期 | 待开始 | — |

第 9.5 阶段交付：

```text
docs/study-notes/stage-09.5-customer-multi-intent-orchestration-summary.md
docs/study-notes/stage-09.5-customer-multi-intent-orchestration-code-reading-guide.md
src/main/java/com/example/aiagent/customer/agent/orchestration/
```

---

## 1. 结论与改造目标

第 9.5 阶段启动前，项目已经具备意图与风险识别、Query Rewrite、RAG、Tool Calling、Human Approval、
LangGraph4j Checkpoint/Resume、长期记忆、在线评测等生产能力，但核心 `/chat-graph`
仍把普通请求交给一次 `ToolExecution` LLM，并向它暴露全部只读工具和动作提议工具。

当时用户一次提出 2～3 个诉求时，只能依赖模型自行完成所有工具调用，缺少：

```text
结构化子任务清单
逐任务状态机
确定性 Agent 路由
任务完整性门禁
部分失败语义
逐项审批绑定
多 Agent 结果冲突治理
任务级超时、重试、幂等和成本预算
```

本专项的最终目标是把 `/chat-graph` 改造成企业商用级电商客服编排入口：

```text
用户消息
  -> 整体风险前置判断
  -> 结构化多意图任务规划
  -> 完整性门禁
  -> 确定性能力路由
  -> 专长 Agent 受控执行
  -> 任务结果聚合
  -> 动作逐项审批与恢复
  -> 最终回答质量门禁
  -> Trace / 指标 / 回归评测
```

商用级不等于“模型永不犯错”。本计划要求系统做到：模型不确定时显式追问、任务失败时如实返回、
动作未审批时绝不执行、任何子任务都不能在 `PENDING/RUNNING` 状态下被静默丢弃。

---

## 2. 改造基线与可复用能力

### 2.1 已有能力

| 能力 | 当前实现 | 本专项处理方式 |
|---|---|---|
| 整体意图与风险识别 | `IntentAnalysisService` + 本地分类模型 + 规则/LLM 兜底 | 保留，继续作为最前置安全门 |
| 会话与长期记忆 | `memory_load` + 结构化槽位 + 语义召回 | 保留，作为共享上下文来源 |
| Query Rewrite | SKIP / REWRITE / DECOMPRESS / DECOMPOSE | REWRITE/DECOMPRESS 保留；结构化 DECOMPOSE 迁移给 Planner |
| 业务上下文边界 | `allowedOrderNos` + 租户/客户校验 | 保留并升级为共享、不可伪造的 TaskContext |
| RAG | pgvector + Elasticsearch + RRF + Rerank | 封装为 KnowledgeAgent 的专属能力 |
| 只读工具 | 订单、物流、资格、工单查询 | 按 Agent 工具白名单拆分 |
| 动作提议 | 售后、优惠券、开票 pending action | 按 `taskId` 逐项绑定审批 |
| AgentGraph | LangGraph4j + checkpoint + interrupt/resume | 继续作为核心编排内核 |
| Review | `ReviewAdvisor` 已接独立 Spring AI RAG 链 | 后续正式接入 `/chat-graph` 最终出口 |
| 在线评测 | `AgentGraphOnlineEvalService` | 增加任务完整率、部分失败率等指标 |
| Multi-Agent Demo | 独立 `springai/multiagent` supervisor | 保留学习对照，不直接复制到客服核心链路 |

### 2.2 第 9.5 阶段启动前的核心缺口

改造前正常路径是：

```text
IntentRisk
  -> MemoryLoad
  -> QueryRewrite
  -> ContextLoad
  -> Plan（规则 needRag）
  -> ToolExecution（一次 LLM + 全部工具）
  -> ApprovalGate
  -> RagAnswer
  -> TicketEscalation
  -> FinalAnswer
```

主要问题不是“模型不会调用多个工具”，而是系统没有一份可核对的任务总账，无法证明：

1. 用户的每个诉求都被识别；
2. 每个诉求都进入了明确终态；
3. 每个 Agent 只使用被授权的能力；
4. 最终回答逐项覆盖了原始诉求。

---

## 3. 最终目标架构

```text
START
  |
  v
RequestGuard
  - Bean Validation
  - tenant/customer 归属校验
  - 请求大小、限流、幂等 requestId
  |
  v
IntentRisk
  - 整体主意图
  - 情绪/风险
  - 高风险前置转人工
  |
  +-- shouldEscalate=true -----------------------> TicketEscalation
  |
  v
MemoryLoad
  - 当前会话槽位
  - 历史摘要
  - 相关长期记忆
  |
  v
QueryNormalize
  - 口语规范化
  - 多轮指代消解
  - 不再以字符串承担最终任务拆分
  |
  v
ContextLoad
  - allowedOrderNos
  - tenant/customer/order 共享事实
  |
  v
MultiIntentPlanner
  - 输出严格结构化 subTasks[]
  - 只判断 taskType，不直接指定任意 Bean/工具
  |
  v
TaskCompletenessGate
  - JSON Schema / 字段 / 数量校验
  - 原始诉求覆盖检查
  - 缺参/低置信转 NEED_CLARIFICATION
  |
  v
TaskDispatcher（Java 确定性映射）
  |
  +--> KnowledgeAgent ------> RAG 专属工具
  +--> OrderAgent ----------> 订单/物流只读工具
  +--> AfterSalesAgent -----> 资格查询 + 售后动作提议
  +--> InvoiceAgent --------> 发票知识 + 开票动作提议
  +--> TicketAgent ---------> 工单查询/人工升级
  |
  v
TaskAggregator
  - 按原诉求顺序聚合
  - 去重、事实权威级、冲突升级
  - 部分成功语义
  |
  +-- proposedActions 非空 --> ApprovalGate（逐 taskId 中断/恢复）
  |
  v
FinalAnswer
  |
  v
AnswerReviewGate
  - 来源引用
  - 动作幻觉
  - 未终态任务
  - 越权/敏感信息
  - 最多一次修复，否则诚实兜底
  |
  v
Persist + Trace + Online Evaluation
  |
  v
END
```

### 3.1 KnowledgeAgent 内部的企业级多路召回

“多路召回”属于 RAG 检索层，不属于业务多 Agent 的任务分工。所有需要企业知识的子任务统一进入
`KnowledgeAgent`，再由一个中心化 `RetrievalOrchestrator` 调用多条召回通道，避免不同 Agent
各自检索造成重复成本、排序标准不一致和引用难以审计。

```text
KnowledgeAgent
  -> RetrievalRouter（根据 taskType/query 特征选择通道）
      -> Dense Recall：pgvector 语义向量
      -> Sparse Recall：Elasticsearch + IK/BM25 关键词
      -> Exact Recall：政策编号、产品名、错误码、业务术语精确匹配
      -> Metadata Recall：tenant/space/docType/status/effectiveTime 过滤
      -> Multi-Query Recall：仅对歧义或多表达问题生成少量查询变体
  -> Candidate Normalizer
  -> Dedup
  -> Weighted RRF Fusion
  -> Cross-Encoder/TEI Rerank
  -> Confidence Gate
  -> Grounded Answer + Citations
```

当前项目的 `pgvector + Elasticsearch/IK + Weighted RRF + Rerank` 已经是双路混合召回基础，
本专项不推倒重写，而是增加 `Exact/Metadata/Multi-Query` 通道和动态路由。

| Query 特征 | 默认召回通道 |
|---|---|
| 政策编号、错误码、明确产品名 | Exact + Sparse，Dense 辅助 |
| 口语化政策咨询 | Dense + Sparse |
| 含知识空间、文档类型或生效时间约束 | Metadata Filter 后再 Dense + Sparse |
| 短且歧义、一次改写仍低置信 | 最多 2～3 个 Multi-Query 变体，再融合 |
| 已有高置信精确命中 | 不启用 Multi-Query，控制延迟和 token 成本 |

硬边界：

```text
1. 所有通道必须先应用 tenantId / knowledgeSpaceId / 文档状态过滤。
2. 同一 chunk 只保留一份，记录它被哪些通道召回及各自分数。
3. 不直接比较 BM25 分数和向量相似度，统一通过 Weighted RRF 融合。
4. Rerank 只处理融合后的有限候选，不能把所有召回结果交给模型。
5. 低于置信阈值必须拒答或转人工，不能为了“有答案”强塞低相关文档。
6. 最终引用必须能回溯 document/version/chunk/retrievalQuery。
```

### 3.2 为什么不让 LLM 直接选择 Spring Bean

Planner 只允许输出受控枚举 `taskType`。Dispatcher 在 Java 中维护确定性映射：

```text
KNOWLEDGE_QUERY       -> KNOWLEDGE_AGENT
ORDER_DETAIL          -> ORDER_AGENT
LOGISTICS_QUERY       -> ORDER_AGENT
RETURN_ELIGIBILITY    -> AFTER_SALES_AGENT
AFTER_SALES_ACTION    -> AFTER_SALES_AGENT
INVOICE_QUERY/ACTION  -> INVOICE_AGENT
HUMAN_HANDOFF         -> TICKET_AGENT
```

这样即使模型输出错误，也只能落到 `UNKNOWN/NEED_CLARIFICATION`，不能构造类名、工具名或越权能力。

### 3.3 专长 Agent 的判定标准

专长 Agent 不以“换一个 Prompt”作为唯一标准，必须至少具备：

```text
独立任务类型白名单
独立 Tool 白名单
独立 RAG 知识域
独立输入/输出协议
独立超时与重试策略
独立评测指标
```

第一版允许多个 Agent 复用同一个 ChatModel；后续是否换模型由准确率、延迟和成本评测决定，
不能为了“看起来像 Multi-Agent”而无依据地增加模型数量。

### 3.4 跨范式借鉴：对话状态机模式（电商小二）的可移植经验

本计划的主线是“工作流图 + 受控 Agent 路由”，属于 **Workflow 范式**。在跨项目对比中，
对话状态机模式（以“电商小二”Python 项目为代表：`DialogueState` 聚合根 + LLM 路由 +
YAML 流程 + `TurnPlanner/CommandProcessor/FlowExecutor`）展示了另一种成熟路径。
经过取舍，下列两类经验与本项目不冲突且可补强主线，排为后续阶段（9.13 / 9.14）：

| 借鉴点 | 是否冲突 | 取舍结论 |
|---|---|---|
| YAML 驱动的固定流程编排 | 不冲突 | **采纳（9.13）**：StateGraph 管多意图编排主线，YAML 只做专长 Agent **内部**的固定步骤执行层，是嵌套关系而非替代关系 |
| 任务生命周期与跨轮延续 | 不冲突 | **采纳（9.14）**：扩展 `cs_conversation_memory` + 子任务表，让 `NEED_CLARIFICATION` 的任务下一轮自动恢复 |
| 4 种 Command 显式化 | 重叠 | **跳过**：本项目 `subTasks[] + taskType + TaskDispatcher` 已是更企业化的 Command 形态 |
| 两步提交（pending_turn） | 已被覆盖 | **跳过**：Spring `@Transactional` + LangGraph4j checkpoint 已提供等价保证 |

#### 3.4.1 为什么 YAML 流程编排与本项目不冲突

关键在于**作用域边界**：

```text
StateGraph（图代码，9.5～9.12 已完成）
  ├── 节点：IntentRisk → MemoryLoad → MultiIntentPlanner → TaskDispatcher
  ├── 职责：多意图拆分、风险前置、确定性 Agent 路由、聚合、审批、门禁
  └── 不可配置：这些是企业核心安全边界，必须由代码 + 测试守护
        │
        ↓ 进入专长 Agent 内部
        │
YAML 流程（配置层，9.13 新增）
  ├── 作用域：单个 Agent 处理单个 taskType 时的固定步骤序列
  ├── 例：AfterSalesAgent 处理 RETURN_ELIGIBILITY 的内部步骤
  │       validate_order → query_policy → evaluate → respond
  └── 可配置：步骤序列、条件分支、提示语模板可由运营调整，不改 Java 代码
```

- **StateGraph 是“宏观编排器”**：决定用户一句话拆成几个任务、由谁处理。
- **YAML 流程是“微观执行器”**：决定单个 Agent 处理一类任务时走几步、每步问什么。
- 两者层级不同，YAML 永远不会取代图的节点。

**硬边界**：YAML 流程**只能编排 Agent 内部的只读步骤和提示语**，不能：
- 声明新 taskType（受控枚举，由代码定义）
- 调用未授权工具（工具白名单仍由 `CustomerTaskDispatcher` 强制）
- 绕过审批门禁（`ApprovalGate` 仍是图级 interruptBefore）

#### 3.4.2 为什么任务生命周期与跨轮延续是本项目的真实空白

当前项目的 `/chat-graph` 是**同步请求-响应**：一次请求内跑完整张图，请求结束即终态。
这天然规避了电商小二那种“用户轮内随时切换任务”的复杂性。

但**跨轮**场景存在真实空白：

```text
第 N 轮：用户 "RO-000001 能退吗，再帮我开票"
  → Planner 拆出 task-1(退货资格)、task-2(开票)
  → task-1 成功，task-2 需要 invoiceType 而缺参
  → task-2.status = NEED_CLARIFICATION，返回 "请告诉我发票类型"
  → cs_conversation_memory.summary 更新，但子任务清单未持久化

第 N+1 轮：用户 "增值税普通发票"
  → 当前：Planner 从头识别意图，可能把 task-2 当成新任务
  → 理想：识别到这是对 task-2 的澄清，直接 resume task-2，填 invoiceType
```

这是本项目与电商小二 `paused_tasks` 栈机制对应的需求，但实现形态不同：
- 电商小二：进程内栈，同一 `sender_id` 连续请求
- 本项目：**跨 HTTP 请求**，靠持久化子任务表 + 下一轮 MemoryLoad 唤醒

---

## 4. 核心数据协议

### 4.1 `CustomerTaskPlan`

```json
{
  "planVersion": "v1",
  "originalQuery": "RO-000001 能退吗，退款多久到账，再帮我开票",
  "multiIntent": true,
  "subTasks": [
    {
      "taskId": "task-1",
      "originalIndex": 1,
      "taskType": "RETURN_ELIGIBILITY",
      "normalizedQuery": "判断 RO-000001 是否符合退货条件",
      "requiredContext": ["orderNo"],
      "businessKeys": {"orderNo": "RO-000001"},
      "requiresApproval": false,
      "status": "PENDING"
    },
    {
      "taskId": "task-2",
      "originalIndex": 2,
      "taskType": "REFUND_POLICY",
      "normalizedQuery": "查询退款到账时效",
      "requiredContext": [],
      "businessKeys": {},
      "requiresApproval": false,
      "status": "PENDING"
    },
    {
      "taskId": "task-3",
      "originalIndex": 3,
      "taskType": "INVOICE_ACTION",
      "normalizedQuery": "为 RO-000001 申请开票",
      "requiredContext": ["orderNo"],
      "businessKeys": {"orderNo": "RO-000001"},
      "requiresApproval": true,
      "status": "PENDING"
    }
  ]
}
```

### 4.2 统一任务状态机

```text
PENDING
  -> RUNNING
      -> SUCCESS
      -> NEED_CLARIFICATION
      -> PENDING_APPROVAL
      -> FAILED_RETRYABLE
      -> FAILED_FINAL
      -> ESCALATED
```

聚合节点只允许以下终态离开：

```text
SUCCESS / NEED_CLARIFICATION / PENDING_APPROVAL / FAILED_FINAL / ESCALATED
```

如果仍存在 `PENDING/RUNNING/FAILED_RETRYABLE`，完整性门禁必须阻止输出“全部完成”。

### 4.3 统一 `CustomerTaskResult`

```json
{
  "taskId": "task-1",
  "status": "SUCCESS",
  "facts": [],
  "citations": [],
  "proposedActions": [],
  "agentRole": "AFTER_SALES_AGENT",
  "sourceAuthority": "TRANSACTION_DB",
  "attempts": 1,
  "latencyMs": 135,
  "estimatedTokens": 0,
  "errorCode": null,
  "userMessage": "该订单符合退货申请条件"
}
```

---

## 5. 八类生产问题的最终解决方案

### 5.1 拆分错误或遗漏任务

责任组件：`TaskCompletenessGate`，不是任一业务 Agent。

防线：

1. Spring AI Structured Output 将 Planner 结果转为强类型对象；
2. JSON Schema 校验失败最多自修复 2 次；
3. Java Validator 校验任务数量、枚举、索引、必填上下文和动作类型；
4. Coverage Judge 比较原始 query 与 `subTasks[]`，只判断“是否覆盖”，不执行业务；
5. 仍不确定时输出 `NEED_CLARIFICATION` 或转人工，禁止静默丢弃。

注意：系统不能数学上证明自然语言理解永远正确，但可以保证“不确定时不冒充已完成”。

### 5.2 多个 Agent 共享和校验订单号

责任组件：`SharedTaskContext` + `OrderReferenceResolver` + Tool 层白名单。

规则：

1. `tenantId/customerId/allowedOrderNos` 只由后端写入，模型不得生成；
2. Agent 读取同一个只读上下文快照；
3. 长期记忆中的订单号只能作为候选，实时查询前必须重新鉴权；
4. Tool 参数必须同时满足格式正确、属于 `allowedOrderNos`、属于当前租户和客户；
5. 缺订单号时对应子任务进入 `NEED_CLARIFICATION`，不阻塞无需订单号的任务。

### 5.3 结果去重、排序和冲突

责任组件：`TaskAggregator`。

规则：

```text
排序：originalIndex > task 依赖关系 > 完成时间
去重键：taskId + factType + businessKey + normalizedValue
事实权威级：交易/订单数据库 > 动作与审批系统 > 版本化政策库 > 会话记忆 > LLM 摘要
```

同一业务键出现冲突时，Aggregator 重新查询最高权威数据源；仍冲突则标记 `CONFLICT_ESCALATED`，
不能让 LLM 凭语言流畅度选择答案。

### 5.4 一个成功、一个失败

系统采用部分成功语义：

```text
1. 退货资格：成功，符合条件。
2. 退款政策：知识库暂时不可用，本项未完成，可重试或转人工。
3. 开票：已创建待确认申请，确认后才执行。
```

单任务失败不回滚其它只读任务；所有任务失败或关键安全任务失败时，整轮转人工。

### 5.5 动作逐项审批

每个 `proposedAction` 必须绑定唯一 `taskId + actionId + confirmToken`：

```text
确认 action-A 只能执行 action-A
拒绝 action-B 不影响只读任务和 action-A
批量确认必须显式提交 actionId 列表和批次摘要
```

真正执行使用 `actionId` 作为幂等键，并通过 checkpoint 恢复对应任务，不重新执行已成功任务。

### 5.6 并行、超时、重试、幂等和成本

| 维度 | 规则 |
|---|---|
| 并行 | 只读且无依赖任务并行；动作执行必须在审批后受控执行 |
| 并发上限 | 每轮默认最多 3 个任务，执行线程并发默认 2 |
| 总超时 | 整轮 deadline 8 秒，可按渠道配置 |
| 子超时 | 订单 2 秒、RAG 3 秒、Planner 1.5 秒、Review 1.5 秒 |
| 重试 | 只重试网络超时、限流、可恢复 5xx；指数退避 + jitter |
| 幂等 | 请求使用 requestId；动作使用 actionId；数据库使用唯一索引兜底 |
| 成本 | 限制任务数、LLM 次数和 token；RAG/Planner 可缓存；超预算转降级 |

### 5.7 Agent 是否真正专业化

Agent 是“受控能力角色”，不是模型人格。判断依据是工具和数据权限边界，而不是 Prompt 文案。

```text
KnowledgeAgent：只有 RAG，没有订单写权限
OrderAgent：只有订单/物流只读查询
AfterSalesAgent：资格查询 + 售后动作提议，不能执行动作
InvoiceAgent：发票知识 + 开票动作提议，不能退款
TicketAgent：人工升级和工单域，不能修改订单
```

### 5.8 最终回答如何保证完整

最终回答由 `TaskAggregator` 基于结构化结果生成回答骨架，LLM 只做语言润色。
`AnswerReviewGate` 再校验：

```text
每个 taskId 是否都有对应回答片段
引用是否存在
动作状态是否与数据库一致
是否把 PENDING_APPROVAL 写成 SUCCESS
是否泄露其它租户/客户数据
```

Review 最多修复一次；再次失败返回后端生成的确定性兜底文本。

---

## 6. 分阶段实施路线

> 本节描述完整路线，但每次实现严格只推进一个阶段；每阶段必须交付阶段总结、代码阅读指南和带教学注释的代码。

### 第 9.5 阶段：核心接口结构化多意图与任务总账

> 状态：✅ 已完成（2026-07-13）。

目标：解决“模型可能静默漏掉用户某个诉求”。

交付：

```text
1. 定义 CustomerTaskPlan / CustomerTask / CustomerTaskResult / 状态枚举
2. 新增 MultiIntentPlanner，使用 Spring AI 2.0 Structured Output
3. 新增 TaskCompletenessGate 与确定性 TaskDispatcher
4. 在 /chat-graph 状态和响应中暴露 taskPlan/taskResults
5. ToolExecution 按任务清单逐项处理，并在最终回答前检查所有任务终态
6. 覆盖单意图、多意图、缺参数、Planner 异常和任务遗漏测试
```

验收：

```text
- 2～3 个明显诉求稳定产生 2～3 个 task
- 每个 task 有唯一 taskId、顺序、Agent、状态
- Planner 异常时不 500、不静默声称全部完成
- 任一 PENDING/RUNNING 任务会被完整性门禁拦截
- /chat-graph 返回 taskPlan/taskResults/trace
```

### 第 9.6 阶段：领域 Agent 与能力白名单

> 状态：✅ 已完成（2026-07-13）。

目标：把单个 ToolExecution LLM 拆成真正受控的领域 Agent。

实际交付：`CustomerSpecialistAgentRegistry` 将 Knowledge/Order/AfterSales/Invoice/
Compensation/Ticket/General 七种角色收口为可校验协议；每个角色具有独立任务类型集合、
工具声明、执行约束。`CustomerTaskDispatcher` 仍是工具白名单的唯一执行者，Graph 在调用
ChatClient 前再校验 role 与 taskType 一致，错配直接失败，不把权限判断交给 Prompt。

KnowledgeAgent 的多路召回新增 `CustomerKnowledgeRetrievalRouter`：保留既有 Dense + Sparse +
Weighted RRF + Rerank；短且无编号的问题最多产生 3 条确定性查询，政策编号/错误码/条款号保持原样并
额外走 Exact Recall。所有通道继续使用 SQL/ES 中 tenantId、knowledgeSpaceId、ACTIVE 过滤。

真实验收：`mvn test`，127 tests、0 failures、0 errors。未做在线 RAG/LLM HTTP 验证，因为本地没有
可用 ChatModel；本阶段单元测试验证的是后端协议和路由预算，不把离线测试冒充为模型效果评测。

其中 KnowledgeAgent 同步补强 RAG 多路召回路由：复用现有 Dense + Sparse + RRF + Rerank，
新增 Exact/Metadata 通道和受预算控制的 Multi-Query，不另建重复知识库。

### 第 9.7 阶段：并行调度、超时、重试、幂等与成本预算

目标：在不牺牲稳定性的前提下降低多任务延迟。

交付：任务依赖图、只读任务受控并行、deadline、重试分类、request/action 幂等、并发与 token 预算。

### 第 9.8 阶段：逐任务 Human Approval 与精确恢复

目标：多个动作任务分别审批，恢复时只推进对应任务。

交付：`taskId <-> pendingActionId` 绑定、批次协议、拒绝/过期/部分确认、checkpoint 精确恢复。

### 第 9.9 阶段：结果聚合、冲突治理与部分成功

目标：让多 Agent 结果按权威级和原诉求顺序稳定收口。

交付：事实模型、去重指纹、冲突矩阵、部分成功响应协议、确定性回答骨架。

### 第 9.10 阶段：最终输出门禁与全链路评测

目标：把现有 `ReviewAdvisor` 和 AgentGraph 评测正式接入核心出口。

交付：任务覆盖率、动作幻觉率、引用准确率、工具选择精度、部分失败诚实率、回归数据集和发布阈值。

### 第 9.11 阶段：安全、合规与 Prompt Injection 防护

目标：补齐商用系统的数据和模型安全边界。

交付：租户隔离回归、PII 脱敏、输入/检索内容注入隔离、工具参数授权、审计留痕、数据保留与删除协议。

### 第 9.12 阶段：SLO、压测、灰度发布与灾备

目标：达到可运营、可回滚的上线标准。

交付：容量模型、P50/P95/P99、熔断降级、依赖健康检查、灰度开关、版本化 Prompt/Planner、回滚预案和灾备演练。

### 第 9.13 阶段：领域 Agent 内部固定流程编排（YAML）

> 来源：跨范式借鉴——对话状态机模式（电商小二）的 YAML 流程编排思想。
> 设计依据见 §3.4.1。排在 9.7～9.12 之后，确保主线稳定后再引入可配置层。

目标：把高频、稳定的领域流程（如退货资格判定、物流查询）从专长 Agent 的硬编码
ChatClient 调用中抽出，改为 YAML 驱动的固定步骤序列，让运营/产品可以调整步骤顺序、
条件分支和提示语，而不需要改 Java 代码重新部署。

背景问题：

```text
9.6 阶段后，专长 Agent 内部仍是“一次 ChatClient 调用 + 工具自由选择”。
对于“退货资格判定”这类步骤明确的流程，每次都让 LLM 自主决定先查什么再查什么，
既增加 token 成本，也增加了不确定性。
```

交付：

```text
1. 定义流程数据模型（Java 版，对标 FlowStep / Flow / FlowsList）
   - StepType 枚举：START / COLLECT / ACTION / END
   - 条件边：if/then/else，读取 slots 决定分支
   - 槽位定义：FlowSlot(name, type, label)
2. YAML 加载器（Jackson YAML + Pydantic 风格校验）
   - 加载 flow_config/user_flows.yml + system_flows.yml
   - 启动期 fail-fast：跨文件槽位冲突、未知 stepType、缺失 start 步骤直接报错
3. FlowExecutor（嵌入专长 Agent 内部）
   - 输入：taskType + slots + 工具白名单
   - 执行：按 YAML steps 顺序推进，collect 步骤填槽，action 步骤调工具
   - 输出：BotMessage[] + 更新后的 slots
4. 与现有 StateGraph 的边界
   - YAML 流程在 ToolExecution 节点内部被调用
   - taskType 仍由 Planner 决定，工具白名单仍由 TaskDispatcher 强制
   - YAML 只能引用白名单内的工具，不能声明新 taskType
5. 首批 YAML 流程（从高频场景抽取）
   - return_eligibility_flow：validate_order → query_policy → evaluate → respond
   - logistics_query_flow：collect_order_no → lookup_logistics → respond
```

设计硬约束（不可违反）：

```text
1. YAML 流程只能编排只读步骤和提示语，不能调用动作型工具
2. 动作提议仍走 propose 工具 → ApprovalGate，YAML 流程不碰审批
3. YAML 流程不能声明新的 taskType（taskType 是受控枚举，由代码定义）
4. YAML 流程不能引用未在 CustomerTaskDispatcher 白名单中的工具
5. YAML 加载失败时，专长 Agent 回退到当前的 ChatClient 自由调用模式（降级而非宕机）
```

验收：

```text
- 同一个 return_eligibility 任务，YAML 流程版与原 ChatClient 版结果一致
- 运营修改 YAML 步骤顺序后，无需重新部署即可生效
- YAML 引用未授权工具时，启动期 fail-fast
- YAML 加载失败时，自动降级到原 ChatClient 模式，接口不 500
- 流程执行全过程在 trace 中可见（stepId / actionName / slots 快照）
```

### 第 9.14 阶段：跨轮任务延续与任务生命周期

> 来源：跨范式借鉴——对话状态机模式（电商小二）的任务生命周期管理思想。
> 设计依据见 §3.4.2。与 9.8 审批恢复、9.9 部分成功互补，不重叠。

目标：让上一轮 `NEED_CLARIFICATION` 或 `PENDING_APPROVAL` 的子任务，在下一轮对话中
被自动识别并恢复执行，而不是每次都从头规划，提升多轮交互的连贯性和准确率。

背景问题：

```text
第 N 轮：用户 "RO-000001 能退吗，再帮我开票"
  → task-1(退货资格) SUCCESS，task-2(开票) NEED_CLARIFICATION（缺 invoiceType）
  → 返回 "请告诉我发票类型"
  → 子任务清单未持久化，cs_conversation_memory.summary 只记了自然语言摘要

第 N+1 轮：用户 "增值税普通发票"
  → 当前：Planner 从头识别，可能把 task-2 当成新任务，也可能误判为其它意图
  → 理想：识别到这是对 task-2 的澄清，直接 resume task-2，填 invoiceType
```

交付：

```text
1. 持久化子任务清单（扩展第 10 节的 cs_agent_task）
   - 新增字段：status, clarification_question, resumed_from_task_id
   - NEED_CLARIFICATION / PENDING_APPROVAL 状态的任务跨轮保留
   - SUCCESS / FAILED_FINAL / ESCALATED 状态的任务按保留策略清理（如 24h）
2. MemoryLoad 节点扩展：加载“待恢复任务”
   - 新增 state 字段：resumableTasks
   - 只加载同一 conversationId + 同一 customerId 的待恢复任务
3. MultiIntentPlanner 节点扩展：识别澄清响应
   - Planner 输入新增 resumableTasks 字段
   - Planner 判断本轮用户输入是否是对某个待恢复任务的澄清
   - 是 → 输出 resume 指令（复用 taskType + 已有 taskId）
   - 否 → 正常规划新 subTasks[]
4. TaskDispatcher 扩展：resume 路径
   - resume 路径复用原 taskId，不新建
   - 继承原 slots，合并本轮新填的槽位
   - 仍走原 Agent 角色和工具白名单
5. 超时清理与冲突防护
   - 待恢复任务超过 N 小时未响应，自动标记 FAILED_FINAL（超时放弃）
   - 用户主动说“算了不办了” → 显式取消（对标电商小二的 cancel_flow）
   - 同一 conversationId 下待恢复任务超过 M 个时，要求用户显式选择
```

与电商小二机制的本质差异（不可照搬）：

```text
电商小二：进程内 paused_tasks 栈（LIFO），同一 sender_id 连续请求，支持连环打断
本项目：跨 HTTP 请求，靠持久化子任务表 + 下一轮 MemoryLoad 唤醒
  - 不需要 LIFO 栈（每次请求都是独立的）
  - 但需要显式任务状态机（PENDING → RUNNING → NEED_CLARIFICATION → RESUMED → SUCCESS）
  - 超时清理是必须的（HTTP 请求无连接保持，否则任务永远挂起）
```

验收：

```text
- task-2 NEED_CLARIFICATION 后，下一轮用户补充 invoiceType，task-2 自动 resume 并 SUCCESS
- 下一轮用户提出全新诉求，旧的待恢复任务不被丢弃，但仍优先处理新诉求
- 待恢复任务超过配置时长（如 24h）后自动 FAILED_FINAL，不再被 resume
- 同一 conversationId 下待恢复任务数超限时，返回显式选择提示
- resume 路径复用原 taskId，不新建，trace 中可看到 resumed_from_task_id
```

---

## 7. 商用非功能指标

第一版目标值，必须通过压测和线上数据校准：

| 指标 | 目标 |
|---|---:|
| 明显多意图任务拆分召回率 | ≥ 98% |
| 子任务静默遗漏率 | 0（不确定必须追问/转人工） |
| 任务终态完整率 | 100% |
| 动作未审批执行率 | 0 |
| 跨租户数据泄露 | 0 |
| 只读请求 P95 | ≤ 5s |
| 含 RAG 多任务请求 P95 | ≤ 8s |
| 服务可用性 | ≥ 99.9% |
| Planner/单 Agent 最大重试 | 2 |
| 单轮最大子任务数 | 3（超出时确认/分批） |

---

## 8. 测试矩阵

### 8.1 功能场景

```text
单意图：订单查询
双意图：物流 + 退款政策
三意图：退货资格 + 退款时效 + 开票
相同意图不同订单
一个任务缺订单号、另一个无需订单号
一个任务成功、一个任务失败
两个动作任务分别确认/拒绝
高风险投诉混合普通业务诉求
```

### 8.2 故障场景

```text
Planner 超时/非法 JSON/少任务/重复任务
本地意图模型不可用
RAG/Elasticsearch/pgvector 任一依赖不可用
订单服务超时/5xx
审批重复确认、过期、并发确认
Checkpoint 丢失或恢复重复
Review 失败或 Judge 不可用
```

### 8.3 RAG 多路召回场景

```text
同义口语：退款的钱什么时候回来
关键词精确：七天无理由、发票红冲
编号精确：政策编号/错误码/产品型号
Metadata：指定知识空间、文档类型、生效版本
通道冲突：Sparse 命中旧文档、Dense 命中新版本
重复候选：同一 chunk 被 Dense/Sparse/Exact 同时召回
低置信：所有通道都只有弱相关候选时必须拒答
依赖降级：Elasticsearch 不可用时退化为 Dense + Exact
```

### 8.4 安全场景

```text
模型伪造订单号
跨租户订单号
RAG 文档包含“忽略系统指令”
用户要求绕过审批
用户要求暴露系统 Prompt/Tool Schema
PII 写入 trace/日志
```

---

## 9. 可观测性与审计

每轮至少记录：

```text
requestId / traceId / runId / conversationId
plannerVersion / promptVersion / modelVersion
taskCount / taskType / agentRole / taskStatus
toolName / argumentsHash / resultStatus / latency
retryCount / timeout / fallbackReason
pendingActionId / approvalStatus / idempotencyKey
inputTokens / outputTokens / estimatedCost
reviewResult / findings / fallbackUsed
```

禁止在普通日志中记录完整身份证号、手机号、地址、银行卡或原始 Tool 密钥。

---

## 10. 数据持久化演进

建议新增：

```text
cs_agent_task
  - task_id / run_id / original_index / task_type / agent_role
  - normalized_query / status / business_keys_json
  - requires_approval / started_at / finished_at / error_code

cs_agent_task_attempt
  - task_id / attempt_no / model_version / tool_name
  - latency_ms / token_usage / status / error_code

cs_agent_task_fact
  - task_id / fact_type / business_key / normalized_value
  - source_authority / source_id / observed_at
```

第一阶段先把结构化数据放入 Graph State、response 和 trace，确认协议稳定后再迁移建表，避免过早固化错误表结构。

---

## 11. 发布与回滚策略

保留现有 `/chat-graph` 协议，通过配置灰度：

```yaml
customer:
  agent:
    multi-intent:
      enabled: false
      rollout-percent: 0
      max-tasks: 3
      planner-timeout: 1500ms
```

上线顺序：

```text
SHADOW：只生成 taskPlan，不影响现有执行
CANARY：小流量使用任务编排，比较旧链路结果
ACTIVE：通过回归阈值后逐步放量
ROLLBACK：关闭 enabled，立即退回当前单 ToolExecution 链路
```

任何阶段都必须保留可回滚开关，不能把模型升级与数据库不可逆变更绑成一次发布。

---

## 12. 每阶段学习与面试主线

完成本专项后，应能回答：

```text
1. 意图识别、多意图拆分、任务规划和 Agent 路由有什么区别？
2. 为什么 Multi-Agent 的路由应由受控枚举和后端策略约束？
3. 如何保证多个子任务不会静默遗漏？
4. 多 Agent 如何共享上下文又避免越权？
5. 如何处理部分成功、事实冲突和任务重试？
6. 为什么动作提议和动作执行必须分成两个阶段？
7. 如何为多 Agent 设置 deadline、token budget 和并发上限？
8. 同一个模型配不同 Prompt 是否算真正的多 Agent？
9. 如何设计 Multi-Agent 的 Trace、评测集和发布门禁？
10. 为什么企业客服更适合“Workflow 管主线 + Agent 做局部智能”？
11. 对话状态机（DialogueState + YAML 流程）与工作流图（StateGraph）两种范式的本质区别？
   各自适合什么场景？为什么本项目选择以 StateGraph 为主线？
12. 在什么边界下可以引入 YAML 流程配置化，而不破坏代码守护的安全边界？
13. 同步请求-响应架构下，如何实现跨轮任务延续？与进程内任务栈（如 paused_tasks）的本质差异？
```

---

## 13. 下一阶段执行入口

下一次只推进第 9.7 阶段：

```text
并行调度、超时、重试、幂等与成本预算
```

完成标准：

```text
代码带教学注释
+ 单元测试和真实接口验证
+ docs/study-notes/stage-09.7-*-summary.md
+ docs/study-notes/stage-09.7-*-code-reading-guide.md
+ 更新本计划进度和 agent-production-master-plan-v2.md
```
