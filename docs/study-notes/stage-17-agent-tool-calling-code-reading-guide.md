# Stage 17 Spring AI Tool Calling 自主工具编排代码阅读指南

> 阅读目标：读懂 `/api/v1/cs/agent/chat-tool-calling` 如何让模型自主调用 RAG、物流、订单、退款资格、工单分流工具，并理解生产环境为什么仍要保留前置风控和权限上下文。

---

## 1. 阅读前整体认知

本阶段代码有 5 条线：

```text
HTTP 入口线：
CustomerAgentChatController#chatWithToolCalling

Tool Calling 编排线：
CustomerAgentToolCallingService

工具集合线：
CustomerAgentTools

工具安全上下文线：
CustomerAgentToolContext

响应协议线：
CustomerAgentToolCallingResponse
```

推荐阅读顺序：

```text
1. 先看 CustomerAgentToolContext，理解为什么工具不接收 tenantId，也不信任模型随口生成的订单号。
2. 再看 CustomerAgentTools，理解有哪些 @Tool。
3. 再看 CustomerAgentToolCallingService#chat，按步骤看 ChatClient 调用前后做了什么。
4. 再看 CustomerAgentChatController#chatWithToolCalling，确认新接口路径。
5. 最后对比阶段 4.5 的 CustomerAgentChatService，理解规则编排和 Tool Calling 的区别。
```

阶段总调用链：

```text
POST /api/v1/cs/agent/chat-tool-calling
  -> CustomerAgentChatController#chatWithToolCalling
  -> CustomerAgentToolCallingService#chat
     -> requireTenantExists
     -> requireCustomerInTenant
     -> findOrCreateConversation
     -> IntentAnalysisService#analyzeText
     -> insertMessage(CUSTOMER)
     -> updateConversationAnalysis
     -> 高风险：createTicketIfNeeded + TicketRoutingService#routeTicket
     -> resolveAllowedOrderNos
     -> CustomerAgentTools#clearToolResults
     -> CustomerAgentToolContext#set
     -> ChatClient.prompt()
        -> messages(最近会话上下文)
        -> user(本轮任务上下文)
        -> tools(CustomerAgentTools)
        -> call()
        -> ToolCallingAdvisor 自动执行 @Tool
     -> CustomerAgentToolContext#clear
     -> insertMessage(AI)
     -> CustomerAgentToolCallingResponse
```

---

## 2. 基础知识

### 2.1 Tool Calling 是什么

```text
Tool Calling 是让模型看到一组工具 schema。
模型根据用户问题决定是否调用工具、调用哪个工具、传哪些参数。
工具执行结果再返回给模型，模型基于结果生成最终回答。
```

在 Spring AI 2.0 中：

```text
@Tool：声明一个工具。
@ToolParam：描述工具参数。
ChatClient.tools(bean)：把工具注册给本次模型调用。
ToolCallingAdvisor：负责“模型请求工具 -> 执行工具 -> 结果喂回模型 -> 再次调用模型”的循环。
```

### 2.2 和阶段 4.5 的区别

阶段 4.5：

```text
Java if/else 决定调用什么。
模型主要负责 RAG grounded answer。
```

阶段 5.5：

```text
Java 提供工具边界和安全上下文。
模型自主决定调用哪些工具。
ToolCallingAdvisor 自动执行工具循环。
```

### 2.3 为什么仍然要前置风控

```text
AI 自主不等于把安全交给模型。
高风险投诉、监管、起诉、辱骂、退款威胁必须确定性拦截并进入人工接管。
所以 CustomerAgentToolCallingService 在调用 ChatClient 前仍然先做 IntentAnalysisService。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 工具上下文：`CustomerAgentToolContext`

核心代码：

```java
private static final ThreadLocal<Context> CONTEXT_HOLDER = new ThreadLocal<>();
```

逐步讲解：

```text
第 1 步：Service 在调用 ChatClient 前 set Context。
第 2 步：@Tool 方法执行时 require Context。
第 3 步：工具从 Context 读取 tenantId/customerId/conversationId/allowedOrderNos。
第 4 步：Service 在 finally 中 clear。
```

为什么这样设计：

```text
模型生成的工具参数不能作为权限边界。
如果让模型传 tenantId，用户可能诱导模型查询其它租户。
ThreadLocal 上下文来自后端校验后的请求，更安全。
allowedOrderNos 来自 request.orderNo 或 messageText 抽取结果。
订单、物流、退款资格工具只能使用 allowedOrderNos 中出现的订单号。
这样可以防止模型在用户没给订单号时凭空生成 RO-000001 并查询私域数据。
```

### 3.2 工具集合：`CustomerAgentTools`

工具列表：

```text
searchCustomerKnowledge：查询客服知识库。
getRetailOrderDetail：查询订单详情。
getRetailLogistics：查询物流。
evaluateReturnEligibility：判断退款资格。
routeCustomerTicket：分流已有工单。
```

订单类工具的共同安全规则：

```text
1. 先校验 orderNo 是否为空。
2. 再校验格式是否类似 RO-000001。
3. 再校验 orderNo 是否存在于 CustomerAgentToolContext.allowedOrderNos。
4. 如果未授权，不抛 500，而是记录 toolResults = SKIPPED，并返回“请用户提供订单号”的 JSON。
```

为什么不直接抛异常：

```text
工具调用失败不应该让整个客服接口 500。
生产客服更合理的行为是：把工具拒绝结果喂回模型，让模型追问订单号或转人工。
```

边界：

```text
没有直接退款工具。
没有发券工具。
没有开票工具。
没有创建售后单工具。
```

原因：

```text
这些动作有副作用，必须进入阶段 5.6 pending_action。
```

### 3.3 Tool Calling Service：`CustomerAgentToolCallingService#chat`

核心步骤：

```text
第 1 步：校验租户和客户。
第 2 步：获取或创建会话。
第 3 步：前置意图识别。
第 4 步：写入用户消息。
第 5 步：更新会话主状态。
第 6 步：高风险先创建并分流工单。
第 7 步：抽取 allowedOrderNos。
第 8 步：构造 trace。
第 9 步：清空工具摘要并写入工具安全上下文。
第 10 步：调用 ChatClient + tools。
第 11 步：finally 清理 ToolContext。
第 12 步：兜底空回答。
第 13 步：读取 toolResults 并移除工具结果 ThreadLocal。
第 14 步：写入 AI 消息。
第 15 步：更新会话时间并返回响应。
```

allowedOrderNos 的来源：

```text
request.orderNo：结构化入参，适合前端在订单详情页调用 agent/chat。
request.messageText：自然语言抽取，例如“帮我查订单 RO-000001”。
```

### 3.4 ChatClient 调用

关键代码：

```java
answer = buildChatClient()
        .prompt()
        .messages(loadRecentMessages(conversation.getId()))
        .user(buildUserPrompt(request, intent, handoffTicket, routeResponse, allowedOrderNos))
        .tools(customerAgentTools)
        .call()
        .content();
```

逐行讲解：

```text
buildChatClient：构造客服 Agent 专用 system prompt。
prompt：开始一次 ChatClient 调用。
messages：带入最近会话上下文。
user：带入本轮任务上下文，其中包含 allowedOrderNos。
tools：注册 CustomerAgentTools 上的 @Tool 方法。
call：执行模型调用，ToolCallingAdvisor 会在内部处理工具循环。
content：读取最终文本回答。
```

### 3.5 为什么政策问题要强制 RAG

系统提示中写了：

```text
只要用户询问售后政策、退货条件、退款材料、物流异常规则、发票规则、优惠券补偿规则，
必须先调用 searchCustomerKnowledge，不能凭常识直接回答。
```

原因：

```text
客服政策必须 grounded。
模型常识即使看起来正确，也不能作为生产客服答案依据。
```

### 3.6 高风险路径

执行顺序：

```text
1. IntentAnalysisService 识别 COMPLAINT / HIGH / shouldEscalate=true。
2. createTicketIfNeeded 创建 TK-TOOL-* 工单。
3. TicketRoutingService#routeTicket 分流到风险队列。
4. prompt 中带入 handoffTicketId 和 handoffQueueCode。
5. 如果用户没有提供订单号，allowedOrderNos 为空。
6. 模型回复时说明已人工接管，并提示缺少订单号不能直接查物流。
```

---

## 4. Apifox 调试示例

### 4.1 物流工具调用

接口：http://localhost:18081/api/v1/cs/agent/chat-tool-calling

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "帮我查一下订单 RO-000001 的物流到哪里了",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

预期响应：

```text
mode = SPRING_AI_TOOL_CALLING
intent.intentCode = LOGISTICS
trace.allowedOrderNos = ["RO-000001"]
toolResults[0].toolName = getRetailLogistics
toolResults[0].status = SUCCESS
answer 包含物流状态、承运商、最新节点
```

### 4.2 RAG 政策工具调用

接口：http://localhost:18081/api/v1/cs/agent/chat-tool-calling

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

预期响应：

```text
mode = SPRING_AI_TOOL_CALLING
intent.intentCode = REFUND
trace.allowedOrderNos = []
toolResults[0].toolName = searchCustomerKnowledge
toolResults[0].status = SUCCESS
answer 基于售后政策回答
```

### 4.3 高风险投诉接管

接口：http://localhost:18081/api/v1/cs/agent/chat-tool-calling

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

预期响应：

```text
intent.intentCode = COMPLAINT
intent.riskLevel = HIGH
handoffRequired = true
trace.handoffTicketId 不为空
trace.handoffRoutingStatus = ROUTED
trace.allowedOrderNos = []
toolResults = []
answer 说明已进入人工处理，并提示缺少订单号不能直接查物流
```

---

## 5. 推荐 Debug 顺序和断点

推荐调用顺序：

```text
1. 先调物流场景，验证模型会调用 getRetailLogistics。
2. 再调政策场景，验证模型会调用 searchCustomerKnowledge。
3. 最后调高风险场景，验证前置工单创建和分流，并确认没有订单号时不会调用物流工具。
```

断点 1：`CustomerAgentChatController#chatWithToolCalling`

观察变量：

```text
request.tenantId = 1
request.messageText 是用户原文
```

断点 2：`CustomerAgentToolCallingService#chat`

观察变量：

```text
intent.intentCode
intent.riskLevel
conversation.id
handoffTicket
routeResponse
allowedOrderNos
```

断点 3：`CustomerAgentToolContext#set / clear`

观察变量：

```text
Context.tenantId = 1
Context.conversationId 不为空
Context.allowedOrderNos 物流场景包含 RO-000001
Context.allowedOrderNos 高风险无订单号场景为空集合
finally 必须执行 clear
```

断点 4：`CustomerAgentTools#getRetailLogistics`

观察变量：

```text
orderNo = RO-000001
context.tenantId = 1
context.allowedOrderNos 包含 RO-000001
response.size() > 0
toolResults 新增 getRetailLogistics
```

断点 4.1：`CustomerAgentTools#checkOrderNo`

观察变量：

```text
物流成功场景 normalized = RO-000001
物流成功场景 allowedOrderNos 包含 RO-000001
高风险无订单号场景如果模型误调用工具，allowedOrderNos 为空，应返回 ORDER_NO_NOT_PROVIDED_BY_USER
未授权订单号时 toolResults 状态应是 SKIPPED，不应该查询 retailAfterSalesService
```

断点 5：`CustomerAgentTools#searchCustomerKnowledge`

观察变量：

```text
question 是用户政策问题
response.hitStatus = HIT
response.citations.size() > 0
toolResults 新增 searchCustomerKnowledge
```

断点 6：`TicketRoutingService#routeTicket`

观察变量：

```text
高风险场景 ticket.ticketStatus = OPEN
targetQueueCode = RISK_ESCALATION
response.routingStatus = ROUTED
```

---

## 6. 阶段总流程图

```text
用户消息
  |
  v
/api/v1/cs/agent/chat-tool-calling
  |
  v
前置租户/客户/会话校验
  |
  v
意图风险识别
  |
  +-- 高风险 --> 创建工单 -> 自动分流
  |
  v
写用户消息
  |
  v
设置 CustomerAgentToolContext
  |
  v
订单类工具只能使用 allowedOrderNos 中的订单号
  |
  v
ChatClient + ToolCallingAdvisor
  |
  +-- searchCustomerKnowledge
  +-- getRetailOrderDetail
  +-- getRetailLogistics
  +-- evaluateReturnEligibility
  +-- routeCustomerTicket
  |
  v
模型基于工具结果生成最终回答
  |
  v
清理 ToolContext
  |
  v
写 AI 消息并返回响应
```

---

## 7. 阅读完成自测题

### 题 1：为什么工具方法不允许模型传 tenantId？

答案：

```text
模型输出不能作为权限边界。
tenantId 必须来自后端校验过的请求，并通过 CustomerAgentToolContext 注入工具。
```

### 题 2：阶段 5.5 和阶段 4.5 最大区别是什么？

答案：

```text
阶段 4.5 是 Java if/else 决定调用什么。
阶段 5.5 是模型在工具边界内自主决定调用什么。
```

### 题 3：为什么仍要前置 IntentAnalysisService？

答案：

```text
Tool Calling 不替代风控。
高风险投诉必须确定性创建工单并分流，不能让模型自己判断是否转人工。
```

### 题 4：为什么政策类问题必须调用 RAG 工具？

答案：

```text
生产客服答案必须有来源依据。
模型常识不能作为售后政策依据。
```

### 题 5：为什么不暴露直接退款工具？

答案：

```text
退款是有副作用动作，涉及钱和审计。
阶段 5.5 只能判断资格，真正动作必须进入阶段 5.6 pending_action。
```

### 题 6：ToolCallingAdvisor 在这里做了什么？

答案：

```text
它管理工具循环：模型请求工具 -> 执行 @Tool -> 把结果作为 tool message 喂回模型 -> 模型继续生成最终回答。
```

### 题 7：为什么要在 finally 中 clear ThreadLocal？

答案：

```text
Tomcat 线程会复用。
如果不 clear，下一个请求可能读到上一个用户的 tenantId，造成严重越权风险。
```

### 题 8：阶段 5.5 和阶段 5.7 LangGraph4j 的关系是什么？

答案：

```text
阶段 5.5 解决模型自主选择工具。
阶段 5.7 解决多步任务状态、中断、恢复、checkpoint 和审计。
二者互补，不互相替代。
```

### 题 9：为什么订单类工具不能只校验订单号格式？

答案：

```text
因为格式正确不代表用户授权。
模型可能在没有订单号时生成一个看起来正确的 RO-000001。
订单、物流、退款资格都是用户私域数据，所以工具必须校验订单号来自当前请求的 request.orderNo 或 messageText。
```
