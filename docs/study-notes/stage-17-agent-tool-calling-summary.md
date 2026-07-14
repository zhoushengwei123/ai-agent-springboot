# Stage 17 Spring AI Tool Calling 自主工具编排阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 5.5  
> 本阶段目标：把 `/api/v1/cs/agent/chat` 的确定性规则编排升级出一个 Spring AI Tool Calling 版入口，让模型在受控边界内自主选择 RAG、订单、物流、退款资格、工单分流等工具。

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 阅读 Spring AI Tool Calling 官方机制：ChatClient + @Tool + ToolCallingAdvisor 自动执行工具循环。
2. 阅读项目已有 springai/tool 学习代码，确认当前 Spring AI 2.0 API 用法。
3. 新增 CustomerAgentToolContext，用 ThreadLocal 保存后端校验过的 tenantId/customerId/conversationId/allowedOrderNos。
4. 新增 CustomerAgentTools，把 RAG、订单详情、物流、退款资格、工单分流封装成 @Tool，并对订单类工具增加白名单授权校验。
5. 新增 CustomerAgentToolCallingService，负责会话消息落库、前置风控、设置工具上下文、调用 ChatClient.tools(...)。
6. 修改 CustomerAgentChatController，新增 `/api/v1/cs/agent/chat-tool-calling`。
7. 编译验证。
8. 启动 18081 临时进程完成物流、RAG 政策、高风险投诉三条接口验证。
9. 修正无订单号场景下模型可能幻觉调用物流工具的问题，并复测通过。
10. 停止 18081 测试进程。
11. 补齐阶段总结、阅读指南，并同步主计划。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/agent/chat-tool-calling` | Spring AI Tool Calling 版客服 Agent 入口 |

---

## 2. 为什么要做

阶段 4.5 的 `agent/chat` 只是规则编排：

```text
Java if/else 判断 intent -> 调 RAG 或 retail service -> 拼回答。
```

这能打通统一入口，但不是“AI 自主处理事情”。

阶段 5.5 的核心变化：

```text
1. 业务能力被封装成 @Tool。
2. 模型看到工具 schema 后，自主决定是否调用工具、调用哪个工具、按什么顺序调用。
3. ToolCallingAdvisor 自动执行工具并把结果喂回模型。
4. 模型基于工具结果生成最终回答。
```

因此本阶段才真正开始进入“AI 客服智能体”的形态。

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 新入口 | `/chat-tool-calling` | 直接覆盖 `/chat` | 保留阶段 4.5 规则编排作为对照，便于学习和回滚 |
| 工具上下文 | ThreadLocal 后端注入 | 让模型传 tenantId/customerId | 模型输出不能作为权限边界，防止跨租户越权 |
| 订单号授权 | request.orderNo/messageText 抽取 allowedOrderNos | 只校验订单号格式 | 防止模型凭空生成订单号后查询用户私域数据 |
| 工具结果收集 | ThreadLocal 保存本轮 toolResults | 单例 Bean 成员变量 List | 防止并发请求之间工具调用摘要串数据 |
| 工具范围 | RAG、订单、物流、退款资格、工单分流 | 退款、发券、开票 | 有副作用动作必须等阶段 5.6 pending_action |
| 风控 | 前置意图识别和高风险建单分流 | 完全交给模型判断 | 高风险投诉必须确定性拦截 |
| RAG 政策 | 提示词强制政策类先调 `searchCustomerKnowledge` | 允许模型凭常识回答 | 客服政策回答必须 grounded |
| 多轮上下文 | 读取最近 12 条 cs_message | 只传当前消息 | 支持“继续查这个订单”等上下文表达 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentToolContext.java` | 新增 | 保存工具调用安全上下文和 allowedOrderNos，防止模型伪造权限参数 |
| `src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentTools.java` | 新增 | 定义客服 Agent 的 Spring AI `@Tool` 工具集合，并实现订单号授权校验 |
| `src/main/java/com/example/aiagent/customer/agent/CustomerAgentToolCallingService.java` | 新增 | Tool Calling 版客服 Agent 主编排服务，负责抽取订单号白名单并调用 ChatClient |
| `src/main/java/com/example/aiagent/customer/agent/dto/CustomerAgentToolCallingResponse.java` | 新增 | Tool Calling 版响应 DTO |
| `src/main/java/com/example/aiagent/customer/agent/CustomerAgentChatController.java` | 修改 | 新增 `/chat-tool-calling` 接口 |
| `docs/study-notes/stage-17-agent-tool-calling-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-17-agent-tool-calling-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 5.5 完成状态和下一步 |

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
Total time:  11.790 s
Finished at: 2026-07-02T17:19:54+08:00
```

### 5.2 物流 Tool Calling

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

结果摘要：

```text
conversationId = 3525
userMessageId = 7048
aiMessageId = 7049
mode = SPRING_AI_TOOL_CALLING
intentCode = LOGISTICS
riskLevel = NONE
allowedOrderNos = ["RO-000001"]
toolResults = ["getRetailLogistics:SUCCESS"]
answer 包含京东物流、已签收、最新节点、签收时间
```

### 5.3 RAG 政策 Tool Calling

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

结果摘要：

```text
conversationId = 3526
userMessageId = 7050
aiMessageId = 7051
mode = SPRING_AI_TOOL_CALLING
intentCode = REFUND
riskLevel = NONE
allowedOrderNos = []
toolResults = ["searchCustomerKnowledge:SUCCESS"]
answer 包含质量问题售后规则、材料要求、下一步建议
```

### 5.4 高风险投诉 Tool Calling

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

结果摘要：

```text
conversationId = 3527
userMessageId = 7052
aiMessageId = 7053
mode = SPRING_AI_TOOL_CALLING
intentCode = COMPLAINT
riskLevel = HIGH
handoffRequired = true
handoffTicketId = 3009
handoffRoutingStatus = ROUTED
allowedOrderNos = []
toolResults = []
answer 明确高风险工单已创建并进入人工处理，且提示缺少订单号不能查询物流
```

测试完成后已停止 18081 进程。

---

## 6. ★ 一道面试常问八股文题目

题目：

```text
Spring AI Tool Calling 和普通 RAG/规则编排有什么区别？生产系统里怎么保证工具调用安全？
```

标准答案：

```text
1. 普通规则编排是后端 if/else 决定调用哪个能力，模型只负责生成回答。
2. Tool Calling 是模型看到工具 schema 后，自主决定是否调用工具、调用哪个工具、传什么业务参数。
3. ToolCallingAdvisor 负责执行工具，并把工具结果作为 tool message 喂回模型继续生成。
4. 生产安全不能只靠 prompt，必须限制工具范围、校验参数、控制权限上下文。
5. tenantId、customerId、权限、风险等级不能让模型自己传，必须由后端上下文注入。
6. 有副作用动作不能直接暴露为自动执行工具，必须接 pending_action 或人工审批。
```

本项目如何体现：

```text
1. CustomerAgentTools 定义 searchCustomerKnowledge、getRetailLogistics、evaluateReturnEligibility 等 @Tool。
2. CustomerAgentToolCallingService 使用 chatClient.prompt().tools(customerAgentTools).call()。
3. CustomerAgentToolContext 用 ThreadLocal 注入 tenantId/customerId/conversationId。
4. CustomerAgentToolCallingService 抽取 allowedOrderNos，订单类工具只允许使用本轮显式提供的订单号。
5. 高风险投诉仍由前置 IntentAnalysisService 创建并分流工单。
6. 退款、发券、开票没有作为可直接执行工具暴露。
```

加分点 / 深挖追问：

```text
1. Spring AI 2.0 中直接 ChatModel 不自动执行工具，ChatClient 才会通过 ToolCallingAdvisor 管理工具循环。
2. Tool Calling 不是放弃后端规则，而是在受控工具边界内给模型选择权。
3. 对政策类问题必须强制 grounded，不允许模型凭常识回答。
4. 后续 LangGraph4j 解决的是多步任务状态、中断恢复和审计，不替代 Tool Calling。
```
