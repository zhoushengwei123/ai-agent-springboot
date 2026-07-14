# 前后端接口契约（阶段 1-3）

> 前端 `frontend/` 访问后端 `/api/v1/cs/*` 接口的完整契约。
> 含：路径、方法、请求体、响应体、枚举值、调用顺序、可直接复制的 JSON 示例。
>
> 后端基址：`http://localhost:8081`（无 context-path）。
> 前端通过 Vite 代理访问，代码里写 `/api`。

---

## 0. 通用约定

### 0.1 成功与失败的响应结构（不对称，重要）

```text
成功（2xx）：直接返回业务对象，无统一壳。
            GET /tenants -> CsTenant[]   （数组本体）
            GET /conversations -> PageResponse<CsConversation>   （分页本体）
失败（4xx/5xx）：GlobalExceptionHandler 统一返回：
            {
              "timestamp": "2026-07-01T10:00:00",
              "status": 400,
              "error": "Bad Request",
              "message": "message 不能为空"
            }
```

前端 `api/request.ts` 已处理：成功剥壳返 `data`，失败弹 `message`。

### 0.2 分页结构 PageResponse\<T\>

所有分页接口（customers/conversations/tickets）返回：

```json
{
  "pageNo": 1,
  "pageSize": 20,
  "total": 123,
  "records": [ /* T 数组 */ ]
}
```

分页 query 参数：`pageNo`（默认 1）、`pageSize`（默认 20）。

### 0.3 时间格式

所有 `LocalDateTime` 字段统一序列化为 `yyyy-MM-dd HH:mm:ss`（Asia/Shanghai），如 `"2026-07-01 14:30:00"`。

### 0.4 多租户

**所有接口的 `tenantId` 必填**。前端从全局租户 store 取，禁止跨租户裸查。

---

## 1. 阶段 1：客服基础域 `/api/v1/cs/foundation`

### 1.1 GET `/tenants` —— 查询启用租户

- 用途：**工作台入口**，拿到 `tenantId` 才能调其它接口。
- 参数：无
- 返回：`CsTenant[]`

示例响应：

```json
[
  {
    "id": 1,
    "tenantCode": "RETAIL_CORP",
    "tenantName": "零售集团",
    "tenantStatus": "ACTIVE",
    "industryType": "RETAIL",
    "contactName": "张三",
    "contactEmail": "zhangsan@example.com",
    "createdAt": "2026-06-01 09:00:00"
  }
]
```

### 1.2 GET `/customers` —— 分页查客户

- 参数（query）：`tenantId`（必填）、`pageNo`、`pageSize`、`keyword`（可选，模糊搜编号/名称）
- 返回：`PageResponse<CsCustomer>`

示例请求 URL：

```text
GET /api/v1/cs/foundation/customers?tenantId=1&pageNo=1&pageSize=20&keyword=张
```

### 1.3 GET `/conversations` —— 分页查会话

- 参数（query）：`tenantId`（必填）、`pageNo`、`pageSize`、`status`、`riskLevel`、`currentIntent`（均可选过滤）
- 返回：`PageResponse<CsConversation>`

示例请求 URL：

```text
GET /api/v1/cs/foundation/conversations?tenantId=1&pageNo=1&pageSize=20&riskLevel=HIGH
```

`CsConversation` 关键字段（阶段 2 回写）：

```json
{
  "id": 101,
  "tenantId": 1,
  "conversationNo": "CS20260701001",
  "customerId": 5001,
  "channelType": "WEB",
  "conversationStatus": "OPEN",
  "currentIntent": "REFUND",      // 阶段2回写
  "sentiment": "ANGRY",           // 阶段2回写
  "riskLevel": "HIGH",            // 阶段2回写
  "assignedQueueId": null,
  "assignedAgentId": null,
  "lastMessageAt": "2026-07-01 14:30:00",
  "createdAt": "2026-07-01 14:00:00"
}
```

### 1.4 GET `/conversations/{conversationId}` —— 会话详情

- 参数（path）：`conversationId`；（query）：`tenantId`（必填）、`recentMessageLimit`（可选）
- 返回：`ConversationDetail { conversation, recentMessages[] }`

示例请求 URL：

```text
GET /api/v1/cs/foundation/conversations/101?tenantId=1&recentMessageLimit=50
```

### 1.5 POST `/conversations` —— 创建会话（写入首条消息）

- body：`CreateConversationRequest`
- 返回：`CsConversation`
- ★ 咬合点：首条消息会被阶段 2 意图识别自动分析并写回。

示例 body：

```json
{
  "tenantId": 1,
  "customerId": 5001,
  "channelType": "WEB",
  "firstMessage": "我的订单物流三天没更新了，麻烦帮我看看"
}
```

### 1.6 POST `/messages` —— 追加消息 ★核心咬合点

- body：`AddMessageRequest`
- 返回：`CsMessage`
- ★ **内部自动调用** `IntentAnalysisService.analyzeMessageAndPersist`：把意图/情绪/风险写回 `cs_message` 和 `cs_conversation`。

示例 body（客服发言）：

```json
{
  "tenantId": 1,
  "conversationId": 101,
  "senderType": "AGENT",
  "senderId": 1,
  "contentText": "好的，我帮您查一下物流，请稍等"
}
```

示例 body（客户发言，用于演示意图识别触发）：

```json
{
  "tenantId": 1,
  "conversationId": 101,
  "senderType": "CUSTOMER",
  "contentText": "你们再不处理我就投诉到 12315"
}
```

发完这条，会话的 `currentIntent` 会变成 `COMPLAINT`，`riskLevel` 变成 `HIGH`。

### 1.7 GET `/tickets` —— 分页查工单（只读）

- 参数（query）：`tenantId`（必填）、`pageNo`、`pageSize`、`status`、`ticketType`、`riskLevel`
- 返回：`PageResponse<CsTicket>`

---

## 2. 阶段 2：意图识别 `/api/v1/cs/intent`

### 2.1 POST `/analyze-text` —— 纯文本分析（不落库）

- body：`{ tenantId, messageText }`
- 返回：`IntentAnalysisResponse`
- 用途：调试规则分类效果。

示例 body：

```json
{
  "tenantId": 1,
  "messageText": "物流三天没更新了，再不处理我就投诉到 12315"
}
```

示例响应（命中投诉关键词，高风险）：

```json
{
  "intentCode": "COMPLAINT",
  "businessType": "COMPLAINT",
  "sentiment": "ANGRY",
  "riskLevel": "HIGH",
  "routeTarget": "ESCALATION_QUEUE",
  "shouldEscalate": true,
  "confidence": 0.95,
  "matchedKeywords": ["投诉", "12315"],
  "analysisSource": "RULE",
  "explanation": "命中投诉关键词；风险升级"
}
```

### 2.2 POST `/analyze-message` —— 分析已入库消息（写回）

- body：`{ tenantId, messageId }`
- 返回：`AnalyzeMessageResponse { tenantId, messageId, conversationId, result }`
- 说明：通常不需手动调（`addMessage` 已自动触发），用于补分析历史消息。

---

## 3. 阶段 3：客服知识库 RAG `/api/v1/cs/rag`

### 3.1 POST `/spaces` —— 创建知识空间

示例 body：

```json
{
  "tenantId": 1,
  "spaceCode": "RETAIL_POLICY",
  "spaceName": "零售售后政策库",
  "spaceType": "POLICY"
}
```

### 3.2 POST `/documents/import-text` —— 导入文本文档

- 流程：切分 -> embedding -> pgvector，`activate=true` 时切 ACTIVE 并归档旧版本。
- 示例 body：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 1,
  "documentKey": "refund-policy-v1",
  "title": "退款政策",
  "sourceType": "MANUAL",
  "sourceUri": "manual://refund-policy",
  "content": "7 天无理由退款政策正文...",
  "activate": true
}
```

### 3.3 POST `/chat` —— 知识库问答 ★

- 硬规则：`hitStatus=HIT` 时 `citations` 必非空；`NO_HIT` 时返兜底不编造。
- 示例 body：

```json
{
  "tenantId": 1,
  "knowledgeSpaceId": 1,
  "conversationId": 101,
  "question": "退款需要什么条件",
  "topK": 5,
  "minSimilarity": 0.6
}
```

示例响应（命中）：

```json
{
  "answer": "根据退款政策，支持 7 天无理由退款...",
  "hitStatus": "HIT",
  "queryId": "q-abc123",
  "userMessageId": 2001,
  "aiMessageId": 2002,
  "citations": [
    {
      "chunkId": 10,
      "documentTitle": "退款政策",
      "sectionTitle": "退款条件",
      "pageStart": 1,
      "pageEnd": 1,
      "score": 0.89,
      "citationText": "7 天无理由退款..."
    }
  ],
  "retrievedChunks": [ /* 召回摘要列表 */ ]
}
```

---

## 4. 枚举值速查（前端 `constants/enums.ts` 已维护）

### 4.1 intentCode（11 个）

| 值 | businessType | routeTarget | 关键词示例 |
|---|---|---|---|
| LOGISTICS | RETAIL | SELF_SERVICE | 物流/快递/运单/配送 |
| REFUND | RETAIL | HUMAN_QUEUE | 退款/退货/换货/售后 |
| INVOICE | RETAIL | SELF_SERVICE | 发票/开票/抬头 |
| COUPON | RETAIL | SELF_SERVICE | 优惠券/补券/折扣 |
| COMPLAINT | COMPLAINT | ESCALATION_QUEUE | 投诉/监管/12315/曝光/起诉 |
| APPOINTMENT | APPOINTMENT | SELF_SERVICE | 预约/改约/挂号 |
| INSURANCE_CLAIM | FINANCE_INSURANCE | HUMAN_QUEUE | 理赔/保单/保险 |
| TECH_SUPPORT | SAAS_IT | HUMAN_QUEUE | 报错/故障/500/崩溃 |
| POLICY_CONSULT | GOVERNMENT | SELF_SERVICE | 政策/办理/政务/窗口 |
| PROACTIVE_NOTICE | NOTIFICATION | SELF_SERVICE | 提醒/到期/续费 |
| UNKNOWN | GENERAL | HUMAN_QUEUE | （兜底，未命中） |

### 4.2 riskLevel（5 档，实际产出 4 档）

`NONE` / `LOW`（当前不产出，保留）/ `MEDIUM` / `HIGH` / `CRITICAL`

### 4.3 sentiment（实际产出 3 种）

`NEUTRAL` / `NEGATIVE` / `ANGRY`（`POSITIVE` 文档预留，当前不产出）

### 4.4 routeTarget

`SELF_SERVICE`（自助）/ `HUMAN_QUEUE`（人工队列）/ `ESCALATION_QUEUE`（升级主管）

### 4.5 conversationStatus

`OPEN` / `PENDING_CUSTOMER` / `PENDING_INTERNAL` / `RESOLVED` / `CLOSED` / `CANCELLED`

### 4.6 hitStatus

`HIT` / `LOW_CONFIDENCE` / `NO_HIT`

---

## 5. 推荐调试顺序（端到端验证链路）

```text
1. GET  /tenants                                  → 选定 tenantId=1
2. GET  /customers?tenantId=1                     → 选定 customerId
3. POST /conversations                            → 创建会话得 conversationId
   body: {tenantId:1, customerId, channelType:"WEB", firstMessage:"物流三天没更新"}
4. GET  /conversations/{id}?tenantId=1            → 看会话 + 首条消息
   ★ 观察 currentIntent 是否已是 LOGISTICS（阶段2自动回写）
5. POST /messages (senderType:CUSTOMER)           → 发一条"再不处理我投诉12315"
   body: {tenantId:1, conversationId, senderType:"CUSTOMER", contentText:"..."}
6. GET  /conversations/{id}?tenantId=1            → 观察 riskLevel 变 HIGH, currentIntent 变 COMPLAINT
   ★ 这就是阶段1→阶段2的咬合点
7. POST /rag/chat                                 → 知识库问答（需先建空间+导文档）
   body: {tenantId:1, knowledgeSpaceId, conversationId, question:"退款条件"}
   ★ 这是阶段1→阶段3的咬合点
```
