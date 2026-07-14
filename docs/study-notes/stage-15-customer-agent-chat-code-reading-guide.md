# Stage 15 统一 Agent Chat 最小入口代码阅读指南

> 阅读目标：读懂 `/api/v1/cs/agent/chat` 如何把意图识别、客服 RAG、电商售后业务查询、会话消息落库和最小工单创建串成一次真实客服对话。

---

## 1. 阅读前整体认知

本阶段代码有 4 条线：

```text
接口入口线：
CustomerAgentChatController

统一编排线：
CustomerAgentChatService

请求响应协议线：
CustomerAgentChatRequest / CustomerAgentChatResponse

意图规则修正线：
RuleBasedIntentRouter
```

推荐阅读顺序：

```text
1. 先看 CustomerAgentChatRequest，明确调用方必须传什么。
2. 再看 CustomerAgentChatResponse，明确接口会返回什么。
3. 再看 CustomerAgentChatController，确认 HTTP 入口很薄。
4. 再看 CustomerAgentChatService#chat，按 13 个步骤读主流程。
5. 再看 routeAndExecute，理解高风险、物流、退款、政策咨询怎么路由。
6. 再看 handlePolicyWithRag，理解 agent/chat 如何复用阶段 3 RAG。
7. 最后看 RuleBasedIntentRouter 的退款关键词修正，理解为什么这次回归要改阶段 2 规则。
```

阶段总调用链：

```text
POST /api/v1/cs/agent/chat
  -> CustomerAgentChatController#chat
  -> CustomerAgentChatService#chat
     -> requireTenantExists
     -> requireCustomerInTenant
     -> findOrCreateConversation
     -> IntentAnalysisService#analyzeText
     -> insertMessage(CUSTOMER)
     -> updateConversationAnalysis
     -> resolveOrderNo
     -> routeAndExecute
        -> 高风险：createTicketIfNeeded
        -> LOGISTICS：RetailAfterSalesService#getLogistics
        -> REFUND + orderNo：getOrderDetail + evaluateReturnEligibility
        -> REFUND 无 orderNo：CustomerKnowledgeRagService#chat
        -> POLICY/INVOICE/COUPON：CustomerKnowledgeRagService#chat
        -> 未支持意图：createTicketIfNeeded
     -> insertMessage(AI)
     -> touchConversation
     -> CustomerAgentChatResponse
```

---

## 2. 基础知识

### 2.1 Agent Chat 和 RAG Chat 的区别

```text
RAG Chat：
只负责“根据知识库回答问题”，核心是检索、融合、精排、生成、引用。

Agent Chat：
负责“根据用户消息选择能力”，RAG 只是其中一个工具，还可能调用订单、物流、退款资格、工单、人审、通知。
```

本阶段的关键结论：

```text
/api/v1/cs/rag/chat 是 RAG 子系统调试入口。
/api/v1/cs/agent/chat 是最终客服对话入口。
```

### 2.2 为什么当前不用完整 LangGraph4j

当前阶段只有一个最小统一入口，核心路由还比较确定：

```text
高风险 -> 工单
物流 -> 物流查询
退款有订单号 -> 资格判断
退款无订单号 -> RAG 政策
政策类 -> RAG 政策
未知能力 -> 工单
```

这些规则用普通 Service 更直观。LangGraph4j 更适合后续：

```text
退款审批 Workflow
预约改约取消 Workflow
理赔材料补全 Workflow
pending_action 恢复链路
多节点失败重试和状态恢复
```

### 2.3 为什么不自动创建售后单

创建售后单、退款、发券、改约都属于有副作用动作。

本阶段只允许自动执行只读动作：

```text
查询物流
查询订单
判断退款资格
查询/生成政策回答
创建高风险最小工单
```

不允许自动执行：

```text
直接退款
直接发券
直接开票
直接取消预约
直接变更金融/保险状态
```

原因：

```text
这些动作涉及钱、权益、合规和审计，后续必须接 pending_action、权限校验、人工确认或完整 Workflow。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 请求 DTO：`src/main/java/com/example/aiagent/customer/agent/dto/CustomerAgentChatRequest.java`

关键代码：

```java
public record CustomerAgentChatRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "customerId 不能为空")
        Long customerId,

        Long conversationId,

        String channelType,

        @NotBlank(message = "messageText 不能为空")
        String messageText,

        Long knowledgeSpaceId,

        String orderNo,

        Integer topK,

        Double minSimilarity
) {
}
```

逐行讲解：

```text
tenantId：租户边界，所有会话、订单、知识库、工单查询都必须带它。
customerId：客户边界，没有 conversationId 时用它创建新会话。
conversationId：可选，传了表示续聊，不传表示新建会话。
channelType：可选，创建新会话时写入 WEB、APP、WECHAT 等渠道。
messageText：用户原始问题，是意图识别、RAG 检索、订单号抽取的核心输入。
knowledgeSpaceId：可选，政策类问题走 RAG 时使用；当前售后政策库示例为 12。
orderNo：可选，有订单号时优先查业务系统；不传时 Service 会从 messageText 里抽取 RO-000001 这种格式。
topK：可选，传给阶段 3 RAG 控制召回数量。
minSimilarity：可选，传给阶段 3 RAG 控制低置信度阈值。
```

### 3.2 响应 DTO：`src/main/java/com/example/aiagent/customer/agent/dto/CustomerAgentChatResponse.java`

关键代码：

```java
public record CustomerAgentChatResponse(
        String answer,
        Long conversationId,
        Long userMessageId,
        Long aiMessageId,
        IntentAnalysisResponse intent,
        String routeDecision,
        boolean handoffRequired,
        Long ticketId,
        String ticketNo,
        String ragQueryId,
        String ragHitStatus,
        List<CustomerRagChatResponse.Citation> citations,
        List<ToolResult> toolResults,
        Map<String, Object> trace
) {
}
```

字段解释：

```text
answer：最终展示给用户或客服的回答。
conversationId：本次对话所属会话 ID。
userMessageId：用户消息落库后的 ID。
aiMessageId：AI 回复落库后的 ID，字段名不是 assistantMessageId。
intent：阶段 2 意图识别结果。
routeDecision：本次 Agent 选择的路由，例如 RAG_POLICY、RETAIL_LOGISTICS、HANDOFF_TICKET。
handoffRequired：是否需要人工接管。
ticketId / ticketNo：创建或复用工单时返回。
ragQueryId：走 RAG 时返回检索日志 queryId，可用它查完整 trace_json。
ragHitStatus：HIT、LOW_CONFIDENCE、NO_HIT。
citations：RAG 引用来源。
toolResults：业务工具调用摘要。
trace：编排调试信息，解释为什么这样路由。
```

为什么不直接返回完整 RAG trace：

```text
统一 agent/chat 是业务入口，不是 RAG 调试入口。
完整 RAG 候选池和 trace 已经写入 cs_knowledge_retrieval_log.trace_json。
接口只返回 queryId、hitStatus、citations，避免响应过大。
```

### 3.3 Controller：`src/main/java/com/example/aiagent/customer/agent/CustomerAgentChatController.java`

关键代码：

```java
@PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
public CustomerAgentChatResponse chat(@Valid @RequestBody CustomerAgentChatRequest request) {
    CustomerAgentChatRequest command = request;
    CustomerAgentChatResponse response = agentChatService.chat(command);
    return response;
}
```

逐步讲解：

```text
第 1 步：Spring 把 HTTP JSON body 反序列化成 CustomerAgentChatRequest。
第 2 步：@Valid 触发 tenantId、customerId、messageText 的基础校验。
第 3 步：Controller 不写业务逻辑，只把 command 交给 CustomerAgentChatService。
第 4 步：Service 返回统一响应，Controller 原样返回。
```

为什么 Controller 要薄：

```text
HTTP 层只处理协议。
业务编排必须放 Service，方便事务、测试、复用和后续替换为 LangGraph4j。
```

### 3.4 Service 主流程：`CustomerAgentChatService#chat`

主流程按代码注释分成 13 步：

```text
第 1 步：requireTenantExists 校验租户。
第 2 步：requireCustomerInTenant 校验客户属于当前租户。
第 3 步：findOrCreateConversation 获取或创建会话。
第 4 步：IntentAnalysisService#analyzeText 做意图识别。
第 5 步：创建 trace 容器。
第 6 步：insertMessage 写入用户消息。
第 7 步：updateConversationAnalysis 把意图、情绪、风险写回会话。
第 8 步：初始化 toolResults。
第 9 步：resolveOrderNo 解析订单号。
第 10 步：routeAndExecute 执行编排。
第 11 步：insertMessage 写入 AI 消息。
第 12 步：touchConversation 更新时间。
第 13 步：组装 CustomerAgentChatResponse。
```

关键设计：

```text
本类没有调用 CustomerFoundationService#addMessage。
原因是 addMessage 会自动做一次意图分析；Agent Chat 已经先分析过，如果再调用会重复分析和重复更新会话。
```

### 3.5 路由方法：`CustomerAgentChatService#routeAndExecute`

路由顺序：

```text
1. intent.shouldEscalate() 为 true：优先创建最小工单。
2. intentCode = LOGISTICS：查物流。
3. intentCode = REFUND：有订单号查资格，无订单号走 RAG 政策。
4. intentCode = INVOICE / COUPON：当前只走 RAG 政策，不直接执行动作。
5. intentCode = POLICY_CONSULT / PROACTIVE_NOTICE：走 RAG。
6. 其它未支持意图：创建最小工单。
```

为什么高风险优先：

```text
投诉、监管、起诉、辱骂等问题不能让 Agent 继续执行退款、赔偿或发券。
先拦截再转人工，是合规和风控优先级高于自动化效率。
```

### 3.6 物流分支：`CustomerAgentChatService#handleLogistics`

有订单号：

```text
1. 调用 RetailAfterSalesService#getLogistics。
2. toolResults 增加 RETAIL_LOGISTICS:SUCCESS。
3. 直接基于结构化字段拼接回答，不调用 LLM。
```

无订单号：

```text
1. 调用 handlePolicyWithRag 回答物流异常政策。
2. 追加提示：请补充订单号，例如 RO-000001。
```

为什么物流回答不用 LLM：

```text
物流状态是结构化事实。
LLM 容易把状态解释得过度或错误，直接拼接更稳定。
```

### 3.7 退款分支：`CustomerAgentChatService#handleRefund`

有订单号：

```text
1. 调用 RetailAfterSalesService#getOrderDetail 查询订单事实。
2. 调用 RetailAfterSalesService#evaluateReturnEligibility 判断资格。
3. 返回“能否申请”和原因。
4. 不自动创建售后单。
```

无订单号：

```text
1. 调用 handlePolicyWithRag 回答售后政策。
2. 返回 citation。
3. 提示用户补充订单号继续判断具体订单。
```

为什么 eligible=true 也不自动创建售后：

```text
资格判断是只读动作。
创建售后单是写动作，必须等用户确认或 pending_action。
```

### 3.8 RAG 分支：`CustomerAgentChatService#handlePolicyWithRag`

关键逻辑：

```text
1. 取 knowledgeSpaceId；如果调用方没传，默认用 12。
2. 构造 CustomerRagChatRequest。
3. conversationId 故意传 null，避免 RAG 服务重复写消息。
4. 调用 CustomerKnowledgeRagService#chat。
5. toolResults 只保存 queryId、hitStatus、citationCount、retrievedCount 摘要。
6. HIT 时返回答案，非 HIT 时 handoffRequired=true。
```

为什么 conversationId 传 null：

```text
agent/chat 已经统一写用户消息和 AI 消息。
如果 RAG 子系统也写，会导致一条用户消息在同一会话里出现两份。
```

### 3.9 最小工单：`CustomerAgentChatService#createTicketIfNeeded`

关键逻辑：

```text
1. 先查当前会话是否已有 OPEN / ASSIGNED / PENDING_CUSTOMER / PENDING_INTERNAL 工单。
2. 有则复用，避免重复创建。
3. 没有则创建 ticketNo = TK-AGENT-{tenantId}-{timestamp}。
4. ticketStatus = OPEN。
5. priority 根据 shouldEscalate 决定 HIGH 或 NORMAL。
```

当前不做：

```text
不做队列分配。
不做 SLA。
不写 ticket_event。
不通知人工客服。
```

这些属于阶段 5 工单自动分流。

### 3.10 意图规则修正：`src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java`

本阶段补充了退款质量问题关键词：

```text
能退
还能退
质量问题
七天
超过七天
签收超过
```

原因：

```text
测试问题“签收超过七天但是商品有质量问题还能退吗？需要什么材料？”
如果只看“材料”，容易误命中 INSURANCE_CLAIM。
补充退款关键词后，能正确命中 REFUND。
```

---

## 4. Apifox 调试示例

### 4.1 高风险投诉转人工

接口：http://localhost:18081/api/v1/cs/agent/chat

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "物流三天没更新了，再不处理我就投诉到 12315",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期响应字段：

```text
routeDecision = HANDOFF_TICKET
handoffRequired = true
intent.intentCode = COMPLAINT
intent.riskLevel = HIGH
ticketNo 不为空
trace.routeReason = intent.shouldEscalate=true
```

### 4.2 订单物流查询

接口：http://localhost:18081/api/v1/cs/agent/chat

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "帮我查一下订单 RO-000001 的物流到哪里了",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12
}
```

预期响应字段：

```text
routeDecision = RETAIL_LOGISTICS
handoffRequired = false
intent.intentCode = LOGISTICS
toolResults[0].toolName = RETAIL_LOGISTICS
toolResults[0].status = SUCCESS
answer 包含物流状态、最新节点、承运商、运单号
```

### 4.3 无订单号退款政策 RAG

接口：http://localhost:18081/api/v1/cs/agent/chat

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "签收超过七天但是商品有质量问题还能退吗？需要什么材料？",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期响应字段：

```text
routeDecision = RAG_POLICY
handoffRequired = false
intent.intentCode = REFUND
ragHitStatus = HIT
citations.length > 0
toolResults[0].toolName = CUSTOMER_RAG
toolResults[0].payload.queryId 不为空
answer 包含质量问题售后规则和所需材料
```

### 4.4 有订单号退款资格判断

接口：http://localhost:18081/api/v1/cs/agent/chat

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "帮我看看订单 RO-000010 还能不能退货退款",
  "orderNo": "RO-000010",
  "knowledgeSpaceId": 12
}
```

预期响应字段：

```text
routeDecision = RETAIL_REFUND_ADVICE
intent.intentCode = REFUND
toolResults 包含 RETAIL_ORDER_DETAIL 和 RETAIL_RETURN_ELIGIBILITY
answer 包含是否满足售后申请条件、最大可退金额、可退数量
```

---

## 5. 推荐 Debug 顺序和断点

推荐调用顺序：

```text
1. 先调高风险投诉，验证 intent.shouldEscalate 和 createTicketIfNeeded。
2. 再调物流查询，验证业务工具只读调用。
3. 再调无订单号退款政策，验证 RAG、citation 和 queryId。
4. 最后调有订单号退款资格，验证订单详情和资格判断工具链。
```

断点 1：`CustomerAgentChatController#chat`

观察变量：

```text
request.tenantId = 1
request.customerId = 1
request.messageText 不为空
request.knowledgeSpaceId = 12
```

断点 2：`CustomerAgentChatService#chat`

观察变量：

```text
customer.getId() 应等于 request.customerId
conversation.getId() 不为空
intent.intentCode 根据场景分别是 COMPLAINT / LOGISTICS / REFUND
intent.riskLevel 高风险场景是 HIGH，普通场景是 NONE
orderNo 物流和有订单退款场景应为 RO-000001 或 RO-000010
```

断点 3：`CustomerAgentChatService#routeAndExecute`

观察变量：

```text
intent.shouldEscalate 高风险场景为 true
intent.intentCode 控制进入哪个 if 分支
trace.routeTarget 来自阶段 2 意图路由
toolResults 初始为空
```

断点 4：`CustomerAgentChatService#handleLogistics`

观察变量：

```text
orderNo 不为空时进入 retailAfterSalesService.getLogistics
logistics.size() 正常应大于 0
toolResults[0].toolName = RETAIL_LOGISTICS
trace.routeReason = LOGISTICS with orderNo
```

断点 5：`CustomerAgentChatService#handleRefund`

观察变量：

```text
无 orderNo 时应进入 handlePolicyWithRag
有 orderNo 时应先拿到 RetailOrderDetailResponse
eligibility.eligible 表示是否满足售后申请条件
toolResults 应包含订单详情和资格判断两个工具结果
```

断点 6：`CustomerAgentChatService#handlePolicyWithRag`

观察变量：

```text
knowledgeSpaceId = 12
ragRequest.conversationId = null
ragResponse.hitStatus = HIT 时才说明资料足以回答
ragResponse.queryId 不为空，可用于查 cs_knowledge_retrieval_log
ragResponse.citations.size() 应大于 0
```

断点 7：`CustomerAgentChatService#createTicketIfNeeded`

观察变量：

```text
existing 为空表示创建新工单
existing 不为空表示复用当前会话已有未关闭工单
ticket.ticketStatus = OPEN
ticket.priority 高风险场景为 HIGH
ticket.ticketNo 以 TK-AGENT- 开头
```

断点 8：`RuleBasedIntentRouter#matchIntentRules`

观察变量：

```text
messageText 包含“质量问题”“超过七天”“还能退”时，应匹配 REFUND。
如果只命中“材料”而走 INSURANCE_CLAIM，说明退款关键词权重不足。
```

---

## 6. 阶段总流程图

```text
用户消息
  |
  v
/api/v1/cs/agent/chat
  |
  v
校验 tenantId / customerId
  |
  v
创建或复用 cs_conversation
  |
  v
IntentAnalysisService
  |
  +-- 高风险投诉 -----------> createTicketIfNeeded -> HANDOFF_TICKET
  |
  +-- LOGISTICS + orderNo --> RetailAfterSalesService#getLogistics -> RETAIL_LOGISTICS
  |
  +-- REFUND + orderNo ----> getOrderDetail + evaluateReturnEligibility -> RETAIL_REFUND_ADVICE
  |
  +-- REFUND 无 orderNo ---> CustomerKnowledgeRagService#chat -> RAG_POLICY
  |
  +-- POLICY/INVOICE/COUPON -> CustomerKnowledgeRagService#chat -> RAG_POLICY
  |
  +-- 未支持意图 -----------> createTicketIfNeeded -> UNSUPPORTED
  |
  v
写入 cs_message(AI)
  |
  v
返回 answer / intent / routeDecision / toolResults / citations / ticketNo / trace
```

---

## 7. 阅读完成自测题

### 题 1：为什么 agent/chat 不直接让前端调用 rag/chat？

答案：

```text
rag/chat 只负责知识库问答，不能处理订单、物流、退款资格、工单和人工接管。
agent/chat 是最终客服入口，RAG 只是它内部可调用的一种能力。
```

### 题 2：为什么 `handlePolicyWithRag` 里 `conversationId` 传 null？

答案：

```text
agent/chat 已经统一写用户消息和 AI 消息。
如果 RAG 服务也写消息，会造成重复消息落库。
```

### 题 3：高风险投诉为什么优先于物流查询？

答案：

```text
监管投诉、起诉、辱骂等场景属于风控优先级最高的场景。
即使用户同时提到物流，也不能继续自动办理或承诺补偿，必须先人工接管。
```

### 题 4：有订单号的退款问题为什么不自动创建售后单？

答案：

```text
资格判断是只读动作，可以自动做。
创建售后单是有副作用动作，会改变业务状态，后续必须接用户确认、pending_action 或人工审批。
```

### 题 5：`routeDecision` 和 `intent.intentCode` 有什么区别？

答案：

```text
intent.intentCode 表示用户想做什么，例如 REFUND、LOGISTICS、COMPLAINT。
routeDecision 表示 Agent 实际选择怎么处理，例如 RAG_POLICY、RETAIL_LOGISTICS、HANDOFF_TICKET。
同一个 intent 可能因为有无订单号、风险等级不同，走不同 routeDecision。
```

### 题 6：为什么 `aiMessageId` 很重要？

答案：

```text
它证明 AI 回复已经写入 cs_message。
后续 citation、质检、Copilot、会话回放都需要绑定 AI 消息 ID。
接口字段名是 aiMessageId，不是 assistantMessageId。
```

### 题 7：RAG HIT 是否一定代表可以自动办理业务？

答案：

```text
不是。
HIT 只代表知识库资料足以回答政策问题。
办理退款、发券、开票等动作还需要权限、状态机、审批和审计。
```

### 题 8：为什么要补充“质量问题”“超过七天”等退款关键词？

答案：

```text
用户问“需要什么材料”时，材料这个词可能误命中保险理赔。
补充退款领域关键词后，规则路由能正确识别成 REFUND。
```
