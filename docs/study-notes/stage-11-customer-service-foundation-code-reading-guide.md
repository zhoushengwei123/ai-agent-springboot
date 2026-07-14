# Stage 11 客服基础域接口代码阅读指南

> 阅读目标：读懂“租户、客户、会话、消息、工单”基础接口如何落到 PostgreSQL，并理解为什么这是后续智能客服 Agent 的业务底座。

---

## 1. 阅读前整体认知

本阶段代码有 4 条线：

```text
HTTP 入口线：
CustomerFoundationController

业务规则线：
CustomerFoundationService

数据访问线：
CsTenantMapper / CsCustomerMapper / CsConversationMapper / CsMessageMapper / CsTicketMapper

数据结构线：
Entity 映射数据库表，DTO 映射接口请求和响应
```

建议阅读顺序：

```text
1. AiAgentApplication：确认 customer.mapper 被扫描。
2. CustomerFoundationController：先看暴露了哪些接口。
3. CreateConversationRequest / AddMessageRequest：看写接口需要哪些参数。
4. CustomerFoundationService：重点看多租户校验、事务、分页上限、消息写入。
5. Entity：对照数据库表理解字段含义。
6. Mapper：理解为什么当前阶段只用 BaseMapper。
```

阶段总调用链：

```text
Apifox / 前端
  -> CustomerFoundationController
     -> CustomerFoundationService
        -> requireTenantExists / requireCustomerInTenant / requireConversationInTenant
        -> MyBatis-Plus Mapper
           -> PostgreSQL cs_* 表
        -> Entity 转 DTO
     -> JSON 响应
```

---

## 2. 基础知识

### 2.1 为什么这里还使用 MyBatis-Plus

MyBatis / MyBatis-Plus 是 Java ORM / SQL 映射框架，PostgreSQL 是数据库。

两者不是替代关系：

```text
MyBatis-Plus 负责在 Java 中执行 SQL、映射 Entity、分页查询。
PostgreSQL 负责真正存储 cs_ 表和执行业务查询。
```

所以“换成 PostgreSQL”不等于“不用 MyBatis”。本项目当前组合是：

```text
Spring Boot 4 + MyBatis-Plus + PostgreSQL + pgvector
```

### 2.2 为什么多租户放在 Service 显式校验

阶段 1 没有使用全局租户拦截器，而是在 Service 中显式写：

```java
wrapper.eq(CsCustomerEntity::getTenantId, tenantId);
```

原因：

```text
1. 学习项目更需要把租户条件暴露出来，方便读代码和面试讲解。
2. 当前所有基础接口都能清楚看到 tenantId 从请求进入数据库查询。
3. 后续如果要生产强化，可以再加 MyBatis 拦截器或 PostgreSQL RLS 作为第二层防线。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 启动类：`src/main/java/com/example/aiagent/AiAgentApplication.java`

关键代码：

```java
@MapperScan({
        "com.example.aiagent.mapper",
        "com.example.aiagent.pgmapper",
        "com.example.aiagent.customer.mapper"
})
```

讲解：

```text
第 1 步：Spring Boot 启动时扫描 Mapper 接口。
第 2 步：新增 customer.mapper 后，CsTenantMapper 等接口才会被注册成 Spring Bean。
第 3 步：如果漏掉这个路径，Service 注入 Mapper 时会启动失败。
```

为什么不把 Mapper 放回旧包：

```text
产品化客服代码需要和历史学习代码分开，避免后续阶段越来越多 cs_ 表后包结构失控。
```

### 3.2 Controller：`src/main/java/com/example/aiagent/customer/controller/CustomerFoundationController.java`

关键代码：

```java
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/foundation", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerFoundationController {
```

逐块讲解：

```text
第 1 步：@RestController 表示返回 JSON，不走页面渲染。
第 2 步：@RequiredArgsConstructor 自动注入 CustomerFoundationService。
第 3 步：统一 API 前缀 /api/v1/cs/foundation，用来和旧学习接口区分。
第 4 步：显式声明 charset=UTF-8，避免中文响应在部分客户端显示异常。
```

关键接口：

```java
@PostMapping(value = "/conversations", consumes = MediaType.APPLICATION_JSON_VALUE)
public CsConversationResponse createConversation(@Valid @RequestBody CreateConversationRequest request) {
    return customerFoundationService.createConversation(request);
}
```

讲解：

```text
第 1 步：Controller 只接收 HTTP 请求，不直接写数据库。
第 2 步：@Valid 会触发 DTO 上的 @NotNull / @NotBlank 校验。
第 3 步：真正的租户校验、客户归属校验、事务写入全部交给 Service。
第 4 步：这样 Controller 保持薄层，业务规则集中在 CustomerFoundationService。
```

和其它文件的关系：

```text
CreateConversationRequest 决定请求体字段。
CustomerFoundationService.createConversation 决定业务规则。
CsConversationResponse 决定响应字段。
GlobalExceptionHandler 决定校验失败后的错误 JSON。
```

### 3.3 请求 DTO：`src/main/java/com/example/aiagent/customer/dto/CreateConversationRequest.java`

关键代码：

```java
public record CreateConversationRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "customerId 不能为空")
        Long customerId,

        @NotBlank(message = "channelType 不能为空")
        String channelType,

        @NotBlank(message = "firstMessage 不能为空")
        String firstMessage
) {
}
```

讲解：

```text
第 1 步：tenantId 是强制租户边界，不能从前端省略。
第 2 步：customerId 表示会话归属客户，Service 会校验客户是否属于该租户。
第 3 步：channelType 表示渠道，例如 WEB / APP / WECHAT。
第 4 步：firstMessage 是首条用户消息，没有首条消息的会话没有业务意义。
```

### 3.4 请求 DTO：`src/main/java/com/example/aiagent/customer/dto/AddMessageRequest.java`

关键代码：

```java
public record AddMessageRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "conversationId 不能为空")
        Long conversationId,

        @NotBlank(message = "senderType 不能为空")
        String senderType,

        Long senderId,

        @NotBlank(message = "contentText 不能为空")
        String contentText
) {
}
```

讲解：

```text
第 1 步：tenantId + conversationId 一起传，避免只凭全局 ID 访问其它租户会话。
第 2 步：senderType 表示 CUSTOMER / AGENT / AI / SYSTEM。
第 3 步：senderId 可以是客户 ID、客服 ID，也可以为空表示系统消息。
第 4 步：contentText 是后续 RAG、Copilot、质检、意图识别的事实输入。
```

### 3.5 Service：`src/main/java/com/example/aiagent/customer/service/CustomerFoundationService.java`

#### 3.5.1 分页查询客户

关键代码：

```java
requireTenantExists(tenantId);

LambdaQueryWrapper<CsCustomerEntity> wrapper = new LambdaQueryWrapper<>();
wrapper.eq(CsCustomerEntity::getTenantId, tenantId);
wrapper.and(StringUtils.hasText(keyword), nested -> nested
        .like(CsCustomerEntity::getCustomerNo, keyword)
        .or()
        .like(CsCustomerEntity::getCustomerName, keyword));
wrapper.orderByDesc(CsCustomerEntity::getId);
```

逐块讲解：

```text
第 1 步：先确认租户存在，避免对不存在的 tenantId 做无意义查询。
第 2 步：所有客户查询必须带 tenant_id，这是共享表多租户隔离的最低要求。
第 3 步：keyword 同时匹配 customerNo 和 customerName，方便客服用编号或名称搜索。
第 4 步：按 id 倒序返回，便于先看到较新的客户数据。
```

#### 3.5.2 创建会话

关键代码：

```java
@Transactional
public CsConversationResponse createConversation(CreateConversationRequest request) {
    requireTenantExists(request.tenantId());
    requireCustomerInTenant(request.tenantId(), request.customerId());

    LocalDateTime now = LocalDateTime.now();
    String conversationNo = generateConversationNo(request.tenantId(), now);

    CsConversationEntity conversation = new CsConversationEntity();
    conversation.setTenantId(request.tenantId());
    conversation.setConversationNo(conversationNo);
    conversation.setCustomerId(request.customerId());
    conversation.setChannelType(normalizeUpper(request.channelType()));
    conversation.setConversationStatus(CONVERSATION_STATUS_OPEN);
    conversation.setSentiment(DEFAULT_SENTIMENT);
    conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
    conversation.setLastMessageAt(now);
    conversation.setMetadata(EMPTY_JSON);
    conversation.setCreatedAt(now);
    conversation.setUpdatedAt(now);

    conversationMapper.insert(conversation);

    CsMessageEntity message = buildMessage(
            request.tenantId(),
            conversation.getId(),
            SENDER_TYPE_CUSTOMER,
            request.customerId(),
            request.firstMessage(),
            false,
            now
    );
    messageMapper.insert(message);

    return toConversationResponse(conversation);
}
```

逐块讲解：

```text
第 1 步：@Transactional 保证会话和首条消息要么同时成功，要么同时回滚。
第 2 步：requireTenantExists 校验租户存在。
第 3 步：requireCustomerInTenant 校验客户属于当前租户，这是防越权关键点。
第 4 步：生成 conversationNo，方便日志、接口、业务排查。
第 5 步：初始化会话默认状态 OPEN、情绪 NEUTRAL、风险 NONE。
第 6 步：先 insert 会话，因为消息需要 conversation_id。
第 7 步：再 insert 首条 CUSTOMER 消息，形成完整会话事实链路。
第 8 步：返回会话 DTO，不直接返回 Entity，避免暴露内部字段。
```

#### 3.5.3 追加消息

关键代码：

```java
@Transactional
public CsMessageResponse addMessage(AddMessageRequest request) {
    requireTenantExists(request.tenantId());
    CsConversationEntity conversation = requireConversationInTenant(request.tenantId(), request.conversationId());

    LocalDateTime now = LocalDateTime.now();
    String senderType = normalizeUpper(request.senderType());

    CsMessageEntity message = buildMessage(
            request.tenantId(),
            conversation.getId(),
            senderType,
            request.senderId(),
            request.contentText(),
            "AI".equals(senderType),
            now
    );
    messageMapper.insert(message);

    conversation.setLastMessageAt(now);
    conversation.setUpdatedAt(now);
    conversationMapper.updateById(conversation);

    return toMessageResponse(message);
}
```

逐块讲解：

```text
第 1 步：先校验租户。
第 2 步：再校验 conversationId 是否属于当前租户，防止跨租户追加消息。
第 3 步：构造消息事实记录，保留 senderType、senderId、contentText。
第 4 步：判断 senderType 是否为 AI，并写入 llmGenerated。
第 5 步：插入消息后更新会话 lastMessageAt。
第 6 步：lastMessageAt 用于客服工作台按最近消息排序，不能省略。
```

#### 3.5.4 会话详情

关键代码：

```java
CsConversationEntity conversation = requireConversationInTenant(tenantId, conversationId);

LambdaQueryWrapper<CsMessageEntity> wrapper = new LambdaQueryWrapper<>();
wrapper.eq(CsMessageEntity::getTenantId, tenantId);
wrapper.eq(CsMessageEntity::getConversationId, conversationId);
wrapper.orderByDesc(CsMessageEntity::getCreatedAt);
wrapper.orderByDesc(CsMessageEntity::getId);

Page<CsMessageEntity> page = messageMapper.selectPage(
        Page.of(1, normalizeRecentMessageLimit(recentMessageLimit)),
        wrapper
);
```

逐块讲解：

```text
第 1 步：先校验会话租户归属。
第 2 步：查消息时仍然带 tenantId，不能只依赖 conversationId。
第 3 步：按 createdAt 和 id 倒序取最近消息。
第 4 步：recentMessageLimit 最大 100，避免长会话一次返回全部历史消息。
```

### 3.6 Entity：`src/main/java/com/example/aiagent/customer/entity/*.java`

重点实体：

```text
CsTenantEntity -> cs_tenant
CsCustomerEntity -> cs_customer
CsConversationEntity -> cs_conversation
CsMessageEntity -> cs_message
CsTicketEntity -> cs_ticket
```

阅读重点：

```text
1. 每个实体都只映射数据库字段，不写业务逻辑。
2. JSONB 字段通过 JsonbTypeHandler 映射为 String，避免 PostgreSQL jsonb 和 Java 字符串类型不兼容。
3. Entity 不做多租户判断，多租户规则放在 Service。
4. Controller 不直接返回 Entity，而是返回 DTO。
```

### 3.7 Mapper：`src/main/java/com/example/aiagent/customer/mapper/*.java`

关键代码：

```java
public interface CsConversationMapper extends BaseMapper<CsConversationEntity> {
}
```

讲解：

```text
第 1 步：BaseMapper 已经提供 insert、selectById、selectPage、updateById。
第 2 步：阶段 1 没有复杂联表查询，所以不写 XML。
第 3 步：后续做工单统计、知识库召回、质检聚合时，再补充自定义 SQL。
```

---

## 4. Apifox 调试指南

本地默认接口地址：

```text
http://localhost:8081
```

如果 8081 被占用，可以临时用：

```text
http://localhost:18081
```

### 4.1 推荐调用顺序

```text
1. GET /api/v1/cs/foundation/tenants
2. GET /api/v1/cs/foundation/customers?tenantId=1&pageNo=1&pageSize=10&keyword=CUST
3. POST /api/v1/cs/foundation/conversations
4. POST /api/v1/cs/foundation/messages
5. GET /api/v1/cs/foundation/conversations/{conversationId}?tenantId=1&recentMessageLimit=5
6. GET /api/v1/cs/foundation/conversations/{conversationId}?tenantId=2&recentMessageLimit=5
7. GET /api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=10&ticketType=ORDER_AFTERSALE
```

第 6 步是反向测试，预期返回 400。

### 4.2 查询租户

```text
GET http://localhost:8081/api/v1/cs/foundation/tenants
```

无 body。

预期响应字段：

```json
[
  {
    "id": 1,
    "tenantCode": "tenant_demo_retail",
    "tenantName": "华东精品电商平台",
    "tenantStatus": "ACTIVE",
    "industryType": "RETAIL",
    "contactName": "张运营",
    "contactEmail": "retail-ops@example.com",
    "createdAt": "2026-06-30 21:11:44"
  }
]
```

### 4.3 查询客户

```text
GET http://localhost:8081/api/v1/cs/foundation/customers?tenantId=1&pageNo=1&pageSize=10&keyword=CUST
```

Query 参数：

```text
tenantId=1
pageNo=1
pageSize=10
keyword=CUST
```

预期响应字段：

```json
{
  "pageNo": 1,
  "pageSize": 10,
  "total": 1000,
  "records": [
    {
      "id": 4996,
      "tenantId": 1,
      "customerNo": "CUST-RETAIL_MALL-01000",
      "customerName": "华东精品电商平台客户1000",
      "customerLevel": "VIP",
      "customerStatus": "ACTIVE",
      "phoneMasked": "139****1000",
      "emailMasked": "user1000@masked.example.com",
      "createdAt": "2026-06-30 21:11:44"
    }
  ]
}
```

### 4.4 创建会话

```text
POST http://localhost:8081/api/v1/cs/foundation/conversations
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "firstMessage": "我想查询订单物流进度"
}
```

预期响应字段：

```json
{
  "id": 3501,
  "tenantId": 1,
  "conversationNo": "CV-API-1-20260701053642924",
  "customerId": 1,
  "channelType": "WEB",
  "conversationStatus": "OPEN",
  "currentIntent": null,
  "sentiment": "NEUTRAL",
  "riskLevel": "NONE",
  "assignedQueueId": null,
  "assignedAgentId": null,
  "lastMessageAt": "2026-07-01 05:36:42",
  "createdAt": "2026-07-01 05:36:42"
}
```

字段对应核心概念：

```text
conversationNo：业务排查编号。
conversationStatus：会话状态，阶段 1 默认 OPEN。
sentiment：情绪，阶段 1 默认 NEUTRAL，后续由意图识别阶段更新。
riskLevel：风险等级，阶段 1 默认 NONE，后续由投诉舆情阶段更新。
lastMessageAt：客服工作台排序字段。
```

### 4.5 追加消息

```text
POST http://localhost:8081/api/v1/cs/foundation/messages
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "conversationId": 3501,
  "senderType": "CUSTOMER",
  "senderId": 1,
  "contentText": "物流已经三天没有更新了，请帮我看一下"
}
```

预期响应字段：

```json
{
  "id": 7002,
  "tenantId": 1,
  "conversationId": 3501,
  "senderType": "CUSTOMER",
  "senderId": 1,
  "messageType": "TEXT",
  "contentText": "物流已经三天没有更新了，请帮我看一下",
  "llmGenerated": false,
  "riskLevel": "NONE",
  "intentCode": null,
  "createdAt": "2026-07-01 05:36:59"
}
```

### 4.6 查询会话详情

```text
GET http://localhost:8081/api/v1/cs/foundation/conversations/3501?tenantId=1&recentMessageLimit=5
```

预期响应字段：

```json
{
  "conversation": {
    "id": 3501,
    "tenantId": 1,
    "conversationStatus": "OPEN",
    "lastMessageAt": "2026-07-01 05:36:59"
  },
  "recentMessages": [
    {
      "id": 7002,
      "conversationId": 3501,
      "senderType": "CUSTOMER",
      "contentText": "物流已经三天没有更新了，请帮我看一下"
    }
  ]
}
```

### 4.7 租户隔离反向测试

```text
GET http://localhost:8081/api/v1/cs/foundation/conversations/3501?tenantId=2&recentMessageLimit=5
```

预期响应：

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "会话不存在或不属于当前租户 conversationId=3501"
}
```

这个测试说明：

```text
即使 conversationId 是真实存在的，只要 tenantId 不匹配，也不能返回数据。
```

### 4.8 查询工单

```text
GET http://localhost:8081/api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=10&ticketType=ORDER_AFTERSALE
```

Query 参数：

```text
tenantId=1
pageNo=1
pageSize=10
ticketType=ORDER_AFTERSALE
```

预期响应字段：

```json
{
  "pageNo": 1,
  "pageSize": 10,
  "total": 120,
  "records": [
    {
      "ticketNo": "TK-RETAIL_MALL-00600",
      "ticketType": "ORDER_AFTERSALE",
      "ticketStatus": "RESOLVED",
      "priority": "NORMAL",
      "riskLevel": "NONE",
      "assignedQueueId": 6,
      "assignedAgentId": 36,
      "escalated": false
    }
  ]
}
```

---

## 5. 断点调试指南

### 5.1 创建会话

断点：

```text
CustomerFoundationController#createConversation
CustomerFoundationService#createConversation
CustomerFoundationService#requireCustomerInTenant
CustomerFoundationService#buildMessage
```

重点观察变量：

```text
request.tenantId：正常应为 1。
request.customerId：必须属于 tenantId=1。
conversation.id：insert 后应由数据库回填。
conversation.conversationStatus：应为 OPEN。
conversation.sentiment：应为 NEUTRAL。
conversation.riskLevel：应为 NONE。
message.conversationId：必须等于 conversation.id。
```

什么值算异常：

```text
conversation.id 为 null：说明 insert 后主键没有回填。
message.conversationId 为 null：说明先写消息或主键回填失败。
customer.tenantId != request.tenantId：必须抛 400，不能继续写入。
```

### 5.2 追加消息

断点：

```text
CustomerFoundationController#addMessage
CustomerFoundationService#addMessage
CustomerFoundationService#requireConversationInTenant
```

重点观察变量：

```text
request.conversationId：目标会话 ID。
conversation.tenantId：必须等于 request.tenantId。
senderType：应被 normalizeUpper 转成大写。
message.llmGenerated：senderType=AI 时为 true，其它为 false。
conversation.lastMessageAt：应更新成当前消息时间。
```

### 5.3 会话详情和租户隔离

断点：

```text
CustomerFoundationService#getConversationDetail
CustomerFoundationService#requireConversationInTenant
GlobalExceptionHandler#handleIllegalArgument
```

重点观察变量：

```text
tenantId：接口传入租户。
conversationId：路径上的会话 ID。
conversation.tenantId：数据库真实租户。
recentMessageLimit：超过 100 时应被限制到 100。
```

反向场景：

```text
GET /api/v1/cs/foundation/conversations/3501?tenantId=2
```

预期：

```text
requireConversationInTenant 抛 IllegalArgumentException。
GlobalExceptionHandler#handleIllegalArgument 返回 HTTP 400。
```

### 5.4 工单查询

断点：

```text
CustomerFoundationService#pageTickets
```

重点观察变量：

```text
tenantId：必须进入 wrapper.eq(CsTicketEntity::getTenantId, tenantId)。
ticketType：传 ORDER_AFTERSALE 时会 normalizeUpper。
riskLevel：为空时不会追加风险过滤。
page.getTotal：tenantId=1 且 ticketType=ORDER_AFTERSALE 时应为 120。
```

---

## 6. 阶段总流程图

```text
创建会话：

POST /api/v1/cs/foundation/conversations
  -> Controller 校验请求体
  -> Service.requireTenantExists
  -> Service.requireCustomerInTenant
  -> 生成 conversationNo
  -> insert cs_conversation
  -> buildMessage
  -> insert cs_message
  -> 返回 CsConversationResponse

追加消息：

POST /api/v1/cs/foundation/messages
  -> Controller 校验请求体
  -> Service.requireTenantExists
  -> Service.requireConversationInTenant
  -> buildMessage
  -> insert cs_message
  -> update cs_conversation.last_message_at
  -> 返回 CsMessageResponse

查询详情：

GET /api/v1/cs/foundation/conversations/{id}?tenantId=1
  -> Service.requireTenantExists
  -> Service.requireConversationInTenant
  -> select cs_message where tenant_id=? and conversation_id=?
  -> 返回 conversation + recentMessages
```

---

## 7. 阅读完成自测题

### 题 1：为什么创建会话时要同时写入首条消息？

答案：

```text
因为没有首条消息的会话没有业务意义。把 cs_conversation 和首条 cs_message 放在同一事务里，可以保证会话主记录和消息事实记录一致。
```

### 题 2：为什么查询会话详情时，消息查询还要带 tenantId？

答案：

```text
不能只依赖 conversationId。多租户共享表场景下，所有核心查询都必须显式带 tenantId，形成第二层保护。
```

### 题 3：`lastMessageAt` 的作用是什么？

答案：

```text
客服工作台通常按最近消息排序。追加消息后如果不更新 lastMessageAt，新会话不会浮到列表顶部。
```

### 题 4：为什么 Controller 不直接调用 Mapper？

答案：

```text
因为多租户校验、分页上限、事务、状态默认值都属于业务规则。放在 Service 能集中管理，避免 Controller 分散拼查询导致漏 tenantId。
```

### 题 5：`requireConversationInTenant` 解决什么问题？

答案：

```text
它确认 conversationId 存在且属于当前 tenantId。否则即使会话 ID 真实存在，也不能查询详情或追加消息。
```

### 题 6：为什么阶段 1 不调用 LLM？

答案：

```text
阶段 1 的目标是打基础业务链路。LLM 意图识别、RAG、Copilot、自动分流依赖稳定的会话和消息数据，应该在基础链路验证后再接入。
```

### 题 7：为什么要限制 pageSize 最大 100？

答案：

```text
防止客户端一次拉取过多客户、会话、工单数据，影响接口响应和数据库性能。
```

### 题 8：如果面试官问“如何证明多租户隔离生效”，应该怎么回答？

答案：

```text
先用 tenantId=1 创建会话，得到 conversationId；再用 tenantId=2 查询这个 conversationId。项目会返回 HTTP 400，message 为“会话不存在或不属于当前租户”。这说明代码不是只按 ID 查，而是校验了租户归属。
```
