# Stage 15 统一 Agent Chat 最小入口阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 4.5  
> 本阶段目标：把阶段 2 意图识别、阶段 3 客服 RAG、阶段 4 电商售后业务查询和最小工单创建串成一个统一对话入口。

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 读取产品化主计划中阶段 4.5 的目标：新增 /api/v1/cs/agent/chat。
2. 新增 customer.agent 包，定义统一 Agent Chat 的 Controller、Service、Request、Response。
3. 在 Service 中串联租户校验、客户校验、会话创建或复用、意图识别、消息落库、路由执行、AI 消息落库。
4. 对高风险投诉执行最小工单创建，避免 Agent 直接承诺退款、赔偿或处罚。
5. 对物流意图复用阶段 4 RetailAfterSalesService 查询订单物流。
6. 对退款/退货意图按是否有订单号分流：有订单号查资格，无订单号走阶段 3 RAG 售后政策。
7. 对发票、优惠券、政策咨询等暂走 RAG 政策说明，不直接执行有副作用动作。
8. 优化阶段 2 规则：补充退款质量问题关键词，避免“材料”误命中保险理赔。
9. 编译验证并使用 18081 临时进程完成三条核心接口回归。
10. 补齐阶段总结、阅读指南，并同步产品化主计划。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/agent/chat` | 统一客服 Agent Chat 入口，内部自动完成意图识别、RAG、售后查询、工单接管 |

---

## 2. 为什么要做

阶段 2、3、4 分别解决了“识别用户想干什么”“根据知识库回答政策”“查询或办理电商售后业务”，但真实客服入口不能让前端分别调用三个接口。

统一 Agent Chat 的价值是：

```text
1. 用户只发一条自然语言消息，后端自己决定走 RAG、业务工具还是人工接管。
2. 会话、用户消息、AI 回复、意图、风险和工单在同一条事务链路里被记录。
3. 后续 agent/chat 可以继续接 LangGraph4j、pending_action、工单分流和 Copilot，而不用推翻入口协议。
4. 面试时能讲清“RAG 只是 Agent 的一个能力，不是最终业务入口”。
```

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 入口设计 | 新增 `/api/v1/cs/agent/chat` | 让前端分别调 intent、rag、retail | 真实产品应隐藏内部编排，外部只调用统一入口 |
| 编排方式 | Java Service 确定性编排 | 立刻引入完整 LangGraph4j | 当前还没有退款审批、预约、理赔等复杂状态机，先避免 demo 级图节点 |
| RAG 调用 | 复用 `CustomerKnowledgeRagService#chat` | 在 agent 包重新实现检索 | RAG 内核已经完成混合检索、RRF、rerank、grounded answer，应复用 |
| RAG 会话写入 | Agent Chat 自己写消息，RAG 请求不传 conversationId | RAG 和 Agent 都写消息 | 避免一条用户消息被重复落库 |
| 高风险处理 | 直接创建或复用最小 OPEN 工单 | 继续自动回答或办理 | 投诉、监管、威胁等场景必须人工接管 |
| 退款动作 | 只查政策或资格，不自动创建售后单 | 直接调用创建售后单 | 创建售后单属于有副作用动作，后续要接 pending_action 或人工确认 |
| RAG 响应字段 | 返回 `ragQueryId`、`ragHitStatus`、`citations` | 默认返回完整 RAG trace | 完整 trace 已入库，业务入口不应默认吐出候选池和长 trace |
| 意图规则修正 | 补充质量问题退款关键词 | 保持阶段 2 规则不动 | 回归发现“需要什么材料”会误命中保险理赔，必须修正 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/agent/CustomerAgentChatController.java` | 新增 | 暴露 `/api/v1/cs/agent/chat` HTTP 入口 |
| `src/main/java/com/example/aiagent/customer/agent/CustomerAgentChatService.java` | 新增 | 统一编排意图识别、RAG、售后查询、消息落库、最小工单创建 |
| `src/main/java/com/example/aiagent/customer/agent/dto/CustomerAgentChatRequest.java` | 新增 | 定义统一 Agent Chat 请求参数 |
| `src/main/java/com/example/aiagent/customer/agent/dto/CustomerAgentChatResponse.java` | 新增 | 定义统一 Agent Chat 响应字段 |
| `src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java` | 修改 | 补充质量问题退款关键词，降低误分类风险 |
| `docs/study-notes/stage-15-customer-agent-chat-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-15-customer-agent-chat-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 4.5 完成状态和下一步 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

结果摘要：

```text
BUILD SUCCESS
Total time:  18.923 s
Finished at: 2026-07-02T09:56:23+08:00
```

### 5.2 接口验证：高风险投诉转人工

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

结果摘要：

```text
conversationId = 3514
userMessageId = 7027
aiMessageId = 7028
routeDecision = HANDOFF_TICKET
handoffRequired = true
intentCode = COMPLAINT
riskLevel = HIGH
ticketNo = TK-AGENT-1-20260702095955431
routeReason = intent.shouldEscalate=true
```

### 5.3 接口验证：物流查询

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

结果摘要：

```text
conversationId = 3515
userMessageId = 7029
aiMessageId = 7030
routeDecision = RETAIL_LOGISTICS
handoffRequired = false
intentCode = LOGISTICS
riskLevel = NONE
toolResults = ["RETAIL_LOGISTICS:SUCCESS"]
answer = 订单 RO-000001 当前物流状态为：DELIVERED。最新节点：用户已签收。承运商：京东物流，运单号：LG-RO-000001。如果物流超过 72 小时未更新，可发起物流异常工单并按政策考虑安抚补偿。
```

### 5.4 接口验证：无订单号退款政策 RAG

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

结果摘要：

```text
conversationId = 3516
userMessageId = 7031
aiMessageId = 7032
routeDecision = RAG_POLICY
handoffRequired = false
intentCode = REFUND
riskLevel = NONE
ragQueryId = cs-rag-3f696ba5-46e6-4fc5-b456-8ecc1cc1352d
ragHitStatus = HIT
citationCount = 5
toolResults = ["CUSTOMER_RAG:SUCCESS"]
routeReason = refund without orderNo -> rag policy
```

---

## 6. ★ 一道面试常问八股文题目

题目：

```text
智能客服 Agent 为什么要设计统一 agent/chat 入口，而不是让前端分别调用意图识别、RAG、业务接口？
```

标准答案：

```text
1. 统一入口能把自然语言对话、业务工具、RAG、工单、人审等能力封装成一个产品协议。
2. 前端不应该知道内部路由细节，否则每新增一种意图或工具都要改前端。
3. 统一入口便于做会话落库、审计、trace、权限、多租户隔离和失败降级。
4. Agent 需要根据风险等级动态决策，高风险投诉不能继续自动办理，必须人工接管。
5. RAG 只能回答知识，不能直接完成退款、发券、改约等有副作用动作，所以需要 Agent 编排层。
```

本项目如何体现：

```text
1. /api/v1/cs/agent/chat 接收一条 messageText。
2. Service 先调用 IntentAnalysisService 得到 intent、sentiment、riskLevel。
3. 高风险 COMPLAINT 直接创建最小工单。
4. LOGISTICS 复用 RetailAfterSalesService 查询物流。
5. REFUND 无订单号时调用 CustomerKnowledgeRagService 回答售后政策，有订单号时查资格。
6. 响应统一返回 answer、intent、routeDecision、toolResults、ragQueryId、citations、ticketNo、trace。
```

加分点 / 深挖追问：

```text
1. 如果后续引入 LangGraph4j，agent/chat 入口不变，只把内部 Service 路由升级成图编排。
2. 对有副作用动作要接 pending_action 或人工审批，不能让 LLM 直接执行。
3. RAG 低置信度时要返回人工接管或资料不足，不能编造答案。
4. 工具调用结果要可审计，最好记录 toolName、status、payload、traceId。
5. 统一入口要支持多租户隔离，所有查询必须显式带 tenantId。
```
