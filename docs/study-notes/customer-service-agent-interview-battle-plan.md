# 智能客服 Agent 平台面试战斗力文档

> 使用方式：这份文档不是继续开发计划，而是面试准备稿。
> 目标是把已经完成的智能客服 Agent 平台，转成能在面试里讲清楚、讲深入、讲出取舍的表达材料。

---

## 0. 先给结论

你当前项目已经足够支撑面试。

接下来重点不是继续堆新功能，而是把项目讲成下面这条主线：

```text
我做了一个基于 Spring Boot 4 + Spring AI 2.0 + LangGraph4j 的智能客服 Agent 平台。
它不是普通聊天 Demo，而是以电商售后客服为主线，把 RAG、Tool Calling、Human Approval、AgentGraph、工单分流、Copilot 和投诉风控串成了可审计、可恢复、可演示的后端闭环。
预约、主动服务和质检绩效是同一客服平台下的独立业务模块，目前不是统一 Agent 工具链自动编排的一部分。
```

面试时最核心的 5 件事：

```text
1. 3 分钟项目介绍
2. 10 分钟深挖讲解：RAG、Tool Calling、pending_action、AgentGraph
3. 阶段八股题整理成题库
4. 5 个高频追问标准回答
5. Apifox 演示链路
```

### 0.1 代码对齐后的真实边界

下面这些点是按当前代码校准后的面试口径：

```text
1. /api/v1/cs/agent/chat 是规则编排版：Java if/else 按意图路由 RAG、订单/物流/退款资格和最小工单。
2. /api/v1/cs/agent/chat-tool-calling 是 Spring AI @Tool 版：通过 ChatClient.tools(...) 注册客服工具，由模型自主选择工具。
3. /api/v1/cs/agent/chat-with-actions 是 Human Approval 版：模型只能 proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice，生成 pending_action，不直接执行业务。
4. /api/v1/cs/agent/chat-graph 是 LangGraph4j 版：8 个节点编排，ApprovalGate 支持中断，审批执行后用 updateState + invoke(null) 恢复。
5. 意图识别当前是 RuleBasedIntentRouter 规则实现，不是 LLM intent classifier。
6. 预约、主动提醒、质检绩效是独立 Controller/Service，可作为平台化加分项，不要说成已经接入 Agent 工具链。
```

---

## 1. 3 分钟项目介绍

### 1.1 推荐背诵版

```text
我这个项目是一个智能客服 Agent 平台，技术栈是 Spring Boot 4、Spring AI 2.0、LangGraph4j、MyBatis-Plus、MySQL、PostgreSQL/pgvector 和 Elasticsearch。

一开始它是一个学习型 AI Agent 后端项目，后来我把它产品化成客服业务平台。当前主线围绕电商售后客服，已经完成客服会话、规则意图识别、知识库 RAG、电商订单/物流/售后接口、统一 Agent Chat、工单自动分流、Spring AI Tool Calling、Human Approval、AgentGraph、客服 Copilot 和投诉风控。

预约业务、主动服务提醒和质检绩效分析也已经作为独立业务模块完成，但它们目前不是统一 Agent 的 @Tool 工具链，不要在面试里说成“模型会自动编排预约、主动提醒、质检”。

项目的重点不是简单调大模型接口，而是解决生产级 Agent 后端的几个核心问题。

第一，RAG 不能只做向量搜索，所以我做了 pgvector 语义召回、Elasticsearch 关键词召回、Weighted RRF 融合、Rerank 精排和 citation 引用溯源。RAG 命中时才返回引用，低置信度时返回兜底话术或让上层转人工。

第二，Tool Calling 不能让模型随便调用工具，所以我把只读查询工具和动作提议工具分开。知识库、订单、物流、退款资格等工具可以由模型自主调用；创建售后单、发券、开票这些有副作用动作只能通过 propose 工具生成 pending_action，等待用户确认或主管审批后再执行。

第三，复杂客服任务不能只靠单轮 ReAct，所以我引入 LangGraph4j，把多步任务拆成 IntentRisk、ContextLoad、Plan、ToolExecution、ApprovalGate、RagAnswer、TicketEscalation、FinalAnswer 8 个节点。当前 PlanNode 是规则兜底计划，ToolExecution 仍复用 Spring AI 工具调用，ApprovalGate 支持中断和恢复。

第四，平台不仅服务终端用户，也服务人工客服和运营管理，所以我做了 Copilot 推荐回复、会话摘要、相似工单、投诉升级，以及独立的预约改约、主动提醒、质检评分和知识库缺口分析模块。

所以这个项目能体现我对 Agent 后端的理解：模型负责理解、规划和生成，业务系统负责权限、状态、审批、审计和恢复。
```

### 1.2 30 秒压缩版

```text
这是一个基于 Spring Boot 4 + Spring AI 2.0 + LangGraph4j 的智能客服 Agent 平台。
主链路围绕电商售后客服，实现了 RAG 知识库、受控 Tool Calling、Human Approval、可恢复 AgentGraph、工单分流、Copilot 和投诉风控。
预约、主动服务和质检分析是平台化独立模块。项目重点是把模型能力接进企业后端：可引用、可审批、可中断、可恢复、可审计，而不是简单套一层 Chat API。
```

### 1.3 简历项目描述

```text
智能客服 Agent 平台：基于 Spring Boot 4、Spring AI 2.0、LangGraph4j、MySQL、PostgreSQL/pgvector、Elasticsearch 实现企业级客服 Agent 后端，主链路支持 RAG 知识库问答、业务 Tool Calling、Human-in-the-loop 审批、可中断可恢复 AgentGraph、工单分流、客服 Copilot 和投诉风控；平台侧补充预约服务、主动提醒和质检绩效分析模块。
```

### 1.4 简历 bullet 推荐写法

```text
- 设计并实现客服知识库 RAG 链路，集成 pgvector 语义召回、Elasticsearch BM25/phrase/exact 关键词召回、Weighted RRF 融合、Rerank 精排和 citation 引用溯源，降低客服回答幻觉风险。
- 基于 Spring AI @Tool 构建受控工具调用体系，将订单、物流、知识库、退款资格等查询能力开放给模型自主调用，将创建售后单、发券、开票等副作用动作收敛到 pending_action 审批链路。
- 基于 LangGraph4j 实现客服 AgentGraph，将多步任务拆分为意图风控、订单号白名单加载、规则计划、工具执行、审批闸门、RAG 结果提取、工单分流和最终回复等节点，支持中断恢复与审计回放。
- 实现客服 Copilot、投诉升级、预约改约、主动服务提醒和质检绩效分析模块，覆盖终端用户对话、人工协同、风控升级和运营分析，但面试时要区分 Agent 主链路和独立业务模块。
```

---

## 2. 10 分钟深挖讲解

这一部分面试官一般会在你介绍完项目后追问：

```text
你挑一个核心模块展开讲讲。
```

推荐你按下面 4 个模块讲，顺序不要乱：

```text
RAG -> Tool Calling -> pending_action -> AgentGraph
```

原因：

```text
RAG 解决“回答有没有依据”。
Tool Calling 解决“模型怎么查业务系统”。
pending_action 解决“模型不能直接干高风险动作”。
AgentGraph 解决“多步任务如何中断、恢复、审计”。
```

### 2.1 第一段：RAG 怎么做

推荐说法：

```text
在统一 Agent 主链路里，RAG 不是用户消息进来后的第一步。
真正的入口第一步是规则意图识别和风险识别，先判断用户是在问售后政策、查订单物流、申请退款/售后、投诉升级，还是当前主链路暂不自动处理的其它业务。

我的链路是：
1. 用户消息先进入统一 Agent Chat；
2. IntentAnalysisService 通过 RuleBasedIntentRouter 识别 intent、sentiment、riskLevel 和 businessType；
3. 如果是政策咨询、售后规则、材料说明这类知识型问题，再进入 RAG；
4. 如果是订单、物流这类事实查询，就优先走业务工具；
5. 如果是退款资格、能否退、超过七天、质量问题这类“事实 + 政策”混合判断，就同时需要业务工具和 RAG：业务工具查订单状态、支付金额、可退数量、物流签收时间，RAG 检索售后政策、质量问题规则、时效条件，再由模型或规则层综合判断；
6. 如果是投诉、监管、起诉、曝光威胁，就优先进入工单接管；AgentGraph 的 TicketEscalation 节点还会调用风险服务落 risk_event、complaint_case 和 risk_escalation；
7. 如果综合判断后需要创建售后单、发券、开票这类副作用动作，不能直接执行，而是通过 propose 工具进入 pending_action，等待用户确认或主管审批。

所以 RAG 在项目里不是孤立模块，而是被规则 Agent Chat、Tool Calling、AgentGraph 和 Copilot 复用的知识回答内核。
工单分流和质检当前不直接调用 RAG：工单分流是确定性队列规则，质检主要扫描会话/工单/知识缺口表。

RAG 自身的核心不是简单相似度搜索，而是答案必须可追溯、低置信度不能编造。

我把知识库按 tenant、space、document、version、chunk 组织，chunk 有 stable_chunk_key，便于文档更新后做增量 diff。

检索链路分成几步：
1. 先根据意图路由结果确定是否需要查知识库；
2. 当前没有做真正 query rewrite，retrieval_log.rewritten_query 仍保存原问题；基础过滤主要是 tenantId、knowledgeSpaceId、active version 和 chunkTypes；
3. pgvector 做语义召回，适合“意思相近但词不一样”的问题；
4. Elasticsearch 做关键词召回，适合政策条款、专有名词、短语和固定话术；
5. 用 Weighted RRF 融合两路候选，避免单路召回偏科；
6. 再用 Rerank 做精排；
7. 最后用 CustomerKnowledgeRagAnswerService 基于最终候选生成 grounded answer，并返回 citations。

如果没有可靠 citation，RAG 服务返回固定兜底答案；统一 Agent 再根据 hitStatus 决定是否提示转人工。
```

面试时可以补一句：

```text
意图识别解决“这类问题要走哪些能力”，RAG 解决“政策依据是什么”，业务工具解决“当前订单事实是什么”，pending_action 解决“符合条件后能不能安全执行动作”。
```

退款资格这类问题要单独讲清楚：

```text
我不会把“能不能退”简单理解成一个纯数据库查询。
真实判断至少有两类信息：
1. 订单事实：订单状态、签收时间、支付金额、已退数量、商品是否可售后，这些来自业务工具；
2. 政策依据：7 天无理由、质量问题、特殊品类、发票/优惠券影响，这些来自 RAG。

当前代码要分入口讲：
1. 规则版 /api/v1/cs/agent/chat：有订单号时调用 evaluateReturnEligibility，返回稳定模板答案；没有订单号时走 RAG 解释售后政策。
2. Tool Calling / AgentGraph 版：模型可以同时调用 searchCustomerKnowledge、getRetailOrderDetail、evaluateReturnEligibility，再基于工具结果生成回答。
3. 如果要真正创建售后单，只能调用 proposeCreateAfterSales 生成 pending_action；确认或审批后才由 BusinessActionExecutor 调 RetailAfterSalesService.createAfterSales。
```

面试官可能追问：

```text
为什么不用单纯向量检索？
```

回答：

```text
单纯向量检索对语义相似问题效果好，但对客服里的精确条件不稳定，比如“7 天无理由”“发票抬头”“RO-000001”“政策第几条”。
这些内容关键词命中更可靠，所以要结合 Elasticsearch。
向量负责语义，关键词负责精确，RRF 负责融合，Rerank 负责最终排序。
```

项目体现：

```text
src/main/java/com/example/aiagent/customer/intent/
src/main/java/com/example/aiagent/customer/rag/
docs/study-notes/stage-12-intent-routing-summary.md
docs/study-notes/stage-12-intent-routing-code-reading-guide.md
docs/study-notes/stage-13-customer-knowledge-rag-summary.md
docs/study-notes/stage-13-customer-knowledge-rag-code-reading-guide.md
```

### 2.2 第二段：Tool Calling 怎么做

推荐说法：

```text
Tool Calling 的核心不是“模型会调工具”，而是“后端怎么安全地让模型调工具”。

我把客服工具分成两类：
1. 查询类工具：searchCustomerKnowledge、getRetailOrderDetail、getRetailLogistics、evaluateReturnEligibility；
2. 受控动作提议工具：proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice。

查询类工具可以交给 Spring AI Tool Calling，让模型根据用户自然语言自主选择。
动作提议工具不能直接执行业务，只能创建 cs_business_action + cs_pending_action。

另外还有一个 routeCustomerTicket 工具，它会对“已有工单”执行自动分流，属于受限副作用工具：
它不新建工单、不退款、不发券，只是在高风险或人工接管场景里复用工单分流能力。

工具层还做了几个约束：
1. 订单号白名单，当前请求可用 orderNo 作为授权种子，避免模型编造订单号；
2. tenantId 和 conversationId 贯穿，避免越权；
3. 工具上下文通过 CustomerAgentToolContext 的 ThreadLocal 注入，模型不能把 tenantId/customerId 当参数伪造；
4. toolResults 记录工具名、状态、摘要、payload、开始时间和结束时间；
5. 高风险投诉前置拦截，优先建单并分流。
```

面试官可能追问：

```text
Spring AI ToolCallingAdvisor 和你手写 ToolGateway 有什么关系？
```

回答：

```text
手写 ToolGateway 是学习版底层机制，负责工具注册、参数解析、权限校验、执行和错误归一化。
客服 Agent 当前用的是 Spring AI 的 ChatClient.tools(...) + @Tool 方法注册工具，框架内部负责 tool calling 循环。
两者思想一致：模型只提出工具调用和参数，真正的租户边界、订单白名单、风险拦截、pending_action 和审计都在后端。
```

项目体现：

```text
src/main/java/com/example/aiagent/customer/agent/
src/main/java/com/example/aiagent/customer/agent/tool/
docs/study-notes/stage-17-agent-tool-calling-summary.md
docs/study-notes/stage-17-agent-tool-calling-code-reading-guide.md
```

### 2.3 第三段：pending_action 怎么做

推荐说法：

```text
pending_action 是这个项目里非常关键的安全闸门。

客服 Agent 经常会遇到有副作用的动作，比如退款、发优惠券、开票、创建售后单。
这些动作不能因为模型说要执行就直接落库，否则会有资损和合规风险。

我的设计是：
1. 模型通过 proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice 提出动作意图；
2. 后端不直接执行业务动作，而是创建 cs_business_action 和 cs_pending_action；
3. cs_business_action 保存动作类型、参数快照、风险等级、actionStatus 和可选 agent_run_id；
4. cs_pending_action 保存 approvalStatus、approvalReason、requestedBy、expiresAt 等审批状态；
5. confirmToken 不是 pending_action 独立字段，而是写在 cs_business_action.request_payload._confirmToken；
6. 低风险动作可以用户确认，高风险/中风险/大额动作走主管审批；
7. 确认或审批通过后，BusinessActionExecutor 按 request_payload 快照执行同一个动作；
8. 执行结果回写 response_payload、errorMessage 和审计日志。
```

重点讲三事务隔离：

```text
我这里还处理了一个 Spring 事务坑：如果业务执行失败，不能因为外层事务 rollback-only，导致 FAILED 状态也回滚掉。
所以 BusinessActionExecutor 用非事务编排器串三个 REQUIRES_NEW 事务：
1. advanceToApproved：把 pending_action 推到 APPROVED，把 business_action 推到 EXECUTING，并写审批审计；
2. executeBusinessInTx：独立事务调用 RetailAfterSalesService.createAfterSales / issueCouponCompensation / createInvoiceRequest；
3. recordSucceeded 或 recordFailed：无论业务成功失败，都再开独立事务落 SUCCEEDED 或 FAILED。

这样即使业务失败，失败状态和错误原因也能留在数据库里，便于审计和排查。
```

面试官可能追问：

```text
为什么确认后不能重新问一遍模型？
```

回答：

```text
因为用户确认的是上一次模型提出的具体动作。
如果确认后重新问模型，模型可能重新规划，参数、工具、路径都可能变化，导致用户确认对象和实际执行对象不一致。
所以必须保存动作参数快照，确认后执行同一个动作，再把执行结果作为 Observation 或恢复信号交回 Agent。

当前代码还有一个演示边界：
pendingActions 列表和详情接口不会再次暴露 confirmToken；
token 只在 propose 工具创建动作时作为工具返回 JSON 交给模型读取。
所以 Apifox 演示最稳的是走主管 approve 接口；如果演示用户 confirm，要先确认模型最终 answer 是否回显了 confirmToken。
```

项目体现：

```text
src/main/java/com/example/aiagent/customer/approval/
src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentActionTools.java
docs/study-notes/stage-18-human-approval-summary.md
docs/study-notes/stage-18-human-approval-code-reading-guide.md
```

### 2.4 第四段：AgentGraph 怎么做

推荐说法：

```text
单轮 Tool Calling 能解决“模型要不要查工具”，但不能很好表达复杂客服任务。
比如用户说：我这个订单质量有问题，想退货，如果能退就帮我处理，不行就投诉。
这里面有意图识别、风险判断、订单号白名单加载、订单查询、退款资格判断、审批中断、RAG 结果提取、必要时工单分流等多个步骤。

所以我引入 LangGraph4j，把客服 Agent 做成 StateGraph。

核心节点包括：
1. IntentRiskNode：识别意图、情绪、风险；
2. ContextLoadNode：抽取本轮允许使用的订单号白名单；
3. PlanNode：当前用规则兜底判断 needRag，并把计划摘要写入 trace；
4. ToolExecutionNode：执行只读工具或 propose 动作；
5. ApprovalGateNode：遇到 pending_action 时中断；
6. RagAnswerNode：从 ToolExecution 的 searchCustomerKnowledge 工具结果里提取 RAG 摘要；
7. TicketEscalationNode：高风险或动作失败/拒绝时建单分流；
8. FinalAnswerNode：汇总最终回复。

它的关键价值是可中断、可恢复、可审计。
执行到需要用户确认或主管审批时，AgentGraph 会停在 ApprovalGate。
确认或审批后，BusinessActionExecutor 执行动作，并通过 AgentGraphResumeCallback 自动触发 resumeAfterApproval。
恢复时通过 updateState(config, approvalResult, ApprovalGate) + invoke(null, config) 从 checkpoint 继续，不从头重跑。

注意两个代码细节：
1. 当前 AgentGraph 的 orderNo 字段在 DTO 中存在，但白名单实际只从 messageText 抽取 RO-000001 这种订单号；
2. RagAnswerNode 不重新调用 RAG 服务，如果 ToolExecution 没调 searchCustomerKnowledge，ragAnswer 会是 NOT_CALLED。
```

面试官可能追问：

```text
为什么不用纯 ReAct？
```

回答：

```text
纯 ReAct 适合开放式探索，但企业业务流程需要稳定、可控、可审计。
退款、审批、投诉升级这些流程，哪些节点能自动化、哪些节点要人工介入、失败后怎么处理，都应该由后端 Workflow 控制。
预约改约当前是独立业务模块，后续可以按同样思路接入 AgentGraph 或 pending_action。
Agent 只负责局部智能判断，主流程不能完全交给模型自由发挥。
```

项目体现：

```text
src/main/java/com/example/aiagent/customer/agent/graph/
src/main/java/com/example/aiagent/customer/approval/service/AgentGraphResumeCallback.java
docs/study-notes/stage-19-agent-graph-summary.md
docs/study-notes/stage-19-agent-graph-code-reading-guide.md
```

---

## 3. 阶段八股题题库

这部分建议你按“每天 10 题”的方式读。

### 3.1 Spring Boot 4 + Spring AI 2.0

问题：

```text
为什么项目要升级到 Spring Boot 4 + Spring AI 2.0？
```

标准回答：

```text
因为 Spring AI 2.0 GA 基于 Spring Boot 4 和 Spring Framework 7，是当前更贴近 2026 企业技术栈的选择。
Spring AI 2.0 里 ToolCallingAdvisor、ChatClient、Advisor、ChatMemory 等抽象已经比较稳定。
升级过程本身也能体现后端工程能力，比如依赖兼容、MyBatis-Plus Boot4 starter、Jackson 2/3 兼容等问题。
```

项目体现：

```text
项目已完成 Boot 4 + Spring AI 2.0 升级，并保留手写版与 Spring AI 版双轨对照。
```

### 3.2 Tool Calling

问题：

```text
Tool Calling 的完整链路是什么？
```

标准回答：

```text
用户输入进入 ChatClient 后，模型根据工具 schema 判断是否需要调用工具。
如果需要，模型返回 tool_calls，包括 toolName 和 arguments。
后端根据工具名找到对应 ToolCallback 或 @Tool 方法，做参数校验、权限校验、业务执行和错误归一化。
工具结果作为 Observation 返回给模型，模型再继续推理或生成最终答案。
```

项目体现：

```text
客服 Agent 支持 searchCustomerKnowledge、getRetailOrderDetail、getRetailLogistics、evaluateReturnEligibility、routeCustomerTicket 等工具调用，并通过 toolResults/trace 展示本轮工具链。
```

### 3.3 工具安全

问题：

```text
为什么不能让模型直接执行所有工具？
```

标准回答：

```text
因为工具分只读和写操作。
只读工具风险低，主要问题是权限和数据范围；
写操作有副作用，比如创建售后单、发券、开票，可能造成资损或合规风险。
所以动作型工具必须进入 Human Approval，由用户确认或主管审批后再执行。
```

项目体现：

```text
CustomerAgentActionTools 只 propose 动作，不直接完成副作用业务。
```

### 3.4 RAG

问题：

```text
RAG 如何降低幻觉？
```

标准回答：

```text
RAG 不能完全消灭幻觉，但可以通过证据约束降低幻觉。
核心做法是检索可靠知识片段，将 citation 注入提示词，要求模型只基于引用回答。
如果没有足够证据，就拒答、追问或转人工。
同时用 Rerank、低置信度阈值和输出门禁检查回答是否有来源。
```

项目体现：

```text
客服知识库 RAG 返回 citations、retrievedChunks 和 trace，并在 cs_knowledge_retrieval_log.trace_json 中记录向量召回、关键词召回、RRF 融合和 Rerank 精排过程。
```

### 3.5 Hybrid Search

问题：

```text
为什么要做向量检索 + 关键词检索？
```

标准回答：

```text
向量检索适合语义相似，关键词检索适合精确匹配。
客服知识库同时存在自然语言问题和精确条款、专有名词、品类名、固定话术短语。
单路召回容易漏结果，所以需要 pgvector + Elasticsearch 双路召回，再用 RRF 融合和 Rerank 精排。
```

项目体现：

```text
阶段 13 已完成 pgvector、Elasticsearch、Weighted RRF、Rerank 的客服 RAG 增强版。
```

### 3.6 Human Approval

问题：

```text
Human Approval 的核心数据结构是什么？
```

标准回答：

```text
核心是 pending_action。
当前实现里，cs_business_action 保存动作类型、动作参数快照、风险等级、执行状态、响应/错误和可选 agent_run_id；
cs_pending_action 保存审批状态、过期时间、审批人等信息；
confirmToken 写在 business_action.request_payload._confirmToken。
两张表一起把“模型想做的动作”和“系统真正执行动作”隔离开。
```

项目体现：

```text
阶段 18 已实现用户确认、主管审批、拒绝、过期、业务失败落库等场景。
```

### 3.7 AgentGraph

问题：

```text
LangGraph4j 解决了什么问题？
```

标准回答：

```text
它解决复杂 Agent 任务的状态编排问题。
Spring AI Tool Calling 更偏单轮或线性工具调用，而 LangGraph4j 可以把任务拆成节点和边，支持条件分支、中断、恢复和状态持久化。
适合退款、审批、投诉升级这类企业流程。预约改约当前在独立预约 Service 中实现，后续可以接入同样的图编排模式。
```

项目体现：

```text
客服 AgentGraph 已实现 8 个命名节点：intent_risk、context_load、plan、tool_execution、approval_gate、rag_answer、ticket_escalation、final_answer，并和 pending_action 恢复链路集成。
```

### 3.8 Copilot

问题：

```text
Copilot 和 Agent 有什么区别？
```

标准回答：

```text
Agent 面向终端用户，目标是自动完成或推进任务。
Copilot 面向人工客服，目标是辅助人，比如生成摘要、推荐回复、知识引用、下一步动作、相似工单。
Copilot 不直接代替客服做最终决策，更强调辅助和反馈闭环。
```

项目体现：

```text
阶段 20 已实现会话摘要、推荐回复、知识引用、下一步动作、相似工单和反馈闭环。
```

### 3.9 风控升级

问题：

```text
投诉和舆情为什么要单独做风险链路？
```

标准回答：

```text
高风险投诉不能让 AI 自行处理。
涉及监管投诉、起诉、曝光、辱骂、重大赔偿时，系统要优先识别风险、记录 risk_event、创建 complaint_case，并升级主管处理。
这样可以避免模型错误安抚或越权承诺。
```

项目体现：

```text
阶段 21 已实现规则 + LLM 两层风险判断，以及主管 accept/resolve/cancel 工作流。
```

### 3.10 质检绩效

问题：

```text
自动质检的价值是什么？
```

标准回答：

```text
客服系统不能只看单次对话是否回答成功，还要看长期运营质量。
当前项目的质检是规则版运营分析：扫描会话风险等级和情绪，发现高风险未升级、负面情绪等问题；
同时提供客服绩效、知识库缺口和主管日报查询。
这些结果可以反向优化知识库、培训客服和调整 Agent 策略。
```

项目体现：

```text
阶段 24 已实现质检扫描、客服绩效查询、知识库缺口查询和主管日报。
```

---

## 4. 5 个高频追问标准回答

### 4.1 为什么不用纯 ReAct Agent？

推荐回答：

```text
纯 ReAct 适合开放式推理和工具探索，但企业业务流程不能完全交给模型自由发挥。

比如退款、发券、开票、投诉升级这些流程，哪些步骤必须查库、哪些动作必须审批、失败后怎么落状态，都应该由后端控制。

所以我的设计是：
1. 简单查询和工具选择交给 Tool Calling；
2. 有固定业务状态的流程交给 Workflow / AgentGraph；
3. 高风险动作交给 pending_action 审批；
4. 模型只负责理解、规划和生成，不负责最终业务状态可信落库。
```

一句话收口：

```text
ReAct 解决智能性，Workflow 解决确定性，审批链路解决安全性。
```

### 4.2 为什么要 Workflow？

推荐回答：

```text
Workflow 的价值是让复杂任务可控。

如果只靠 prompt 让模型自己处理多步任务，过程很难审计，也很难恢复。
Workflow 把任务拆成节点，每个节点输入输出明确，失败可以定位，中断可以恢复。

在我的项目里，客服 AgentGraph 把任务拆成意图风控、订单号白名单加载、规则计划、工具执行、审批闸门、RAG 结果提取、必要时工单分流和最终回复。
这样既保留模型的理解能力，又保证企业流程可控。
```

一句话收口：

```text
企业系统里，Agent 应该嵌入 Workflow，而不是替代 Workflow。
```

### 4.3 如何防止工具乱调？

推荐回答：

```text
我从四层控制。

第一层是工具分类：
只读工具可以自主调用，动作型工具只能 propose pending_action。

第二层是参数约束：
比如订单号白名单、tenantId、customerId、conversationId，避免模型编造或越权。

第三层是执行前校验：
后端重新校验订单归属、状态机、风险等级、审批要求，不信任模型参数。

第四层是审计：
记录 toolName、arguments、result、status、duration、error 和 agent_run_id，方便回放。
```

一句话收口：

```text
模型只能建议调什么工具，能不能调、怎么调、调完怎么落库都由后端决定。
```

### 4.4 RAG 怎么防胡答？

推荐回答：

```text
我主要做了五件事。

第一，检索阶段用 pgvector + Elasticsearch 双路召回，减少漏召回。
第二，用 Weighted RRF 和 Rerank 提高证据质量。
第三，回答时强制带 citation，让模型基于来源回答。
第四，低置信度时拒答或转人工。
第五，trace_json 记录召回和精排过程，方便排查为什么答错。
```

一句话收口：

```text
RAG 防胡答的核心不是相信模型，而是用证据、阈值、引用和审计约束模型。
```

### 4.5 Agent 如何恢复？

推荐回答：

```text
恢复不能简单重新跑，因为重新跑可能导致工具参数变化、审批对象变化或重复执行业务动作。

我的项目里恢复分两类。

第一类是 pending_action 恢复：
创建 pending_action 时保存动作参数快照；如果动作来自 AgentGraph，还会把 agent_run_id 写到 cs_business_action。
用户确认或主管审批后，后端执行同一份 request_payload 快照，再把执行结果写回状态。

第二类是 AgentGraph 恢复：
Graph 执行到 ApprovalGate 时中断，状态保存在 agent_run / messages_snapshot。
确认或审批执行后，BusinessActionExecutor 回调 resumeAfterApproval，通过 updateState + invoke(null) 从中断点继续，而不是从头重跑。
```

一句话收口：

```text
Agent 恢复的关键是保存状态快照和动作快照，恢复同一个任务，而不是重新生成一个任务。
```

---

## 5. Apifox 演示链路

面试演示不要贪多。

推荐只演示 3 条主线：

```text
1. RAG 有引用
2. Tool Calling 能自主查业务
3. pending_action / AgentGraph 能中断恢复
```

### 5.1 演示前准备

确认服务启动：

```powershell
D:\anaconda3\envs\gms-2026-960\python.exe --version
mvn -DskipTests compile
mvn spring-boot:run
```

提醒：

```text
如果本地依赖 MySQL、PostgreSQL、Elasticsearch 或模型服务，面试前必须提前启动。
现场不要临时排环境问题。
```

### 5.2 演示链路一：客服 RAG 有引用

接口：

```text
POST http://localhost:8081/api/v1/cs/rag/chat
```

请求体示例：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 12,
  "conversationId": 1001,
  "question": "超过 7 天的商品还能退货吗？",
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期讲解：

```text
这里演示的是客服知识库 RAG。
系统会同时走 pgvector 语义召回和 Elasticsearch 关键词召回，再做 RRF、Rerank，最后返回带 citation 的 grounded answer。
如果没有可靠来源，系统不会编造答案。
```

重点看响应字段：

```text
answer
hitStatus
queryId
citations
retrievedChunks
trace.vectorCandidates
trace.keywordCandidates
trace.rrfCandidates
trace.rerankCandidates
```

### 5.3 演示链路二：Tool Calling 自主查物流/订单

接口：

```text
POST http://localhost:8081/api/v1/cs/agent/chat-tool-calling
```

请求体示例：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "conversationId": 1001,
  "channelType": "WEB",
  "messageText": "帮我查一下订单 RO-000001 现在物流到哪里了",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期讲解：

```text
这里演示的是 Spring AI Tool Calling。
用户没有点按钮，只是自然语言提问，模型会自主选择物流工具。
但后端会基于请求里的 orderNo 构造订单号授权边界，防止模型编造或越权查询。
```

重点看响应字段：

```text
answer
conversationId
userMessageId
aiMessageId
intent
mode
handoffRequired
toolResults
trace
```

### 5.4 演示链路三：pending_action 安全动作

接口：

```text
POST http://localhost:8081/api/v1/cs/agent/chat-with-actions
```

请求体示例：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "conversationId": 1001,
  "channelType": "WEB",
  "messageText": "这个订单有质量问题，如果符合条件就帮我创建售后单",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期讲解：

```text
这里演示动作型工具不会直接执行。
模型可以判断需要创建售后单，但后端只生成 pending_action。
用户确认或主管审批后，系统才真正执行业务动作。
```

重点看响应字段：

```text
answer
mode
toolResults
pendingActions[].pendingActionId
pendingActions[].businessActionId
pendingActions[].actionNo
pendingActions[].actionType
pendingActions[].riskLevel
pendingActions[].requiresHumanApproval
trace.pendingActionCount
```

审批接口（演示最稳，低风险/高风险都可走主管审批）：

```text
POST http://localhost:8081/api/v1/cs/pending-actions/{pendingActionId}/approve
```

请求体示例：

```json
{
  "tenantId": 1,
  "supervisorId": 1001,
  "comment": "演示审批通过，允许执行该动作"
}
```

审批后讲解：

```text
审批后执行的是之前保存的 request_payload 动作参数快照，不会重新问模型。
这样可以保证用户确认的动作和系统执行的动作一致。
```

用户自助确认接口也存在：

```text
POST http://localhost:8081/api/v1/cs/pending-actions/{pendingActionId}/confirm
```

但当前代码里 confirmToken 不在 pendingActions 列表和详情接口中再次暴露；
它只在 propose 工具返回给模型的 JSON 里出现。
所以现场演示 confirm 前，必须先确认模型 answer 是否回显了 confirmToken；否则优先演示 approve。

### 5.5 演示链路四：AgentGraph 中断恢复

接口：

```text
POST http://localhost:8081/api/v1/cs/agent/chat-graph
```

请求体示例：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "conversationId": 1001,
  "channelType": "WEB",
  "messageText": "我买的商品有质量问题，帮我看看能不能退，如果能退就创建售后单",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期讲解：

```text
这里演示的是 LangGraph4j 客服 AgentGraph。
它不是单次工具调用，而是按 8 个节点推进：意图风控、订单号白名单加载、规则计划、工具执行、审批闸门、RAG 结果提取、必要时工单分流、最终回复。
遇到售后单这类动作，会停在 ApprovalGate，等待确认。
注意：AgentGraph 当前订单号白名单实际从 messageText 抽取，所以示例消息里要写出 RO-000001。
```

正常恢复方式：

```text
先调用 /api/v1/cs/pending-actions/{pendingActionId}/approve 或 confirm。
BusinessActionExecutor 执行动作后会自动回调 AgentGraphResumeCallback，触发 resumeAfterApproval。
```

手动恢复接口（备用/补偿）：

```text
POST http://localhost:8081/api/v1/cs/agent/chat-graph/resume
```

请求体示例：

```json
{
  "tenantId": 1,
  "pendingActionId": 121
}
```

恢复后讲解：

```text
恢复不是从头再跑一遍，而是 updateState(config, approvalResult, ApprovalGate) + invoke(null, config) 从中断点继续。
这样能避免重复调用工具，也能保证审批前后的任务一致。
```

### 5.6 演示链路五：Copilot / 质检作为加分项

如果面试官继续感兴趣，再演示这个。

Copilot 接口：

```text
POST http://localhost:8081/api/v1/cs/copilot/replies
POST http://localhost:8081/api/v1/cs/copilot/summaries
POST http://localhost:8081/api/v1/cs/copilot/knowledge
```

质检接口：

```text
POST http://localhost:8081/api/v1/cs/quality/check
GET  http://localhost:8081/api/v1/cs/quality/performance?tenantId=1
GET  http://localhost:8081/api/v1/cs/quality/knowledge-gaps?tenantId=1
GET  http://localhost:8081/api/v1/cs/quality/daily-report?tenantId=1
```

预约 / 主动服务独立模块：

```text
GET  http://localhost:8081/api/v1/cs/appointments/slots?tenantId=1&serviceCode=xxx
POST http://localhost:8081/api/v1/cs/appointments
POST http://localhost:8081/api/v1/cs/appointments/reschedule
POST http://localhost:8081/api/v1/cs/appointments/cancel
POST http://localhost:8081/api/v1/cs/proactive/events/trigger
POST http://localhost:8081/api/v1/cs/proactive/notifications/send
```

推荐讲法：

```text
前面几条线展示的是 Agent 自动处理用户问题。
Copilot、预约、主动服务和质检展示的是平台化能力：服务人工客服、主管和运营。
这说明项目不是单点 Demo，而是覆盖客服业务闭环。
```

---

## 6. 阅读顺序建议

第一遍只读这 5 节：

```text
1. 1.1 推荐背诵版
2. 2.1 RAG 怎么做
3. 2.2 Tool Calling 怎么做
4. 2.3 pending_action 怎么做
5. 2.4 AgentGraph 怎么做
```

第二遍读：

```text
1. 第 4 章 5 个高频追问
2. 第 5 章 Apifox 演示链路
```

第三遍再背题库：

```text
第 3 章阶段八股题题库
```

最终目标：

```text
你不需要把所有接口和所有表都背下来。
你要能稳定讲清：
1. 为什么这么设计；
2. 模型负责什么；
3. 后端控制什么；
4. 高风险动作怎么拦；
5. 出问题怎么查；
6. 为什么这不是普通 ChatGPT 套壳。
```
