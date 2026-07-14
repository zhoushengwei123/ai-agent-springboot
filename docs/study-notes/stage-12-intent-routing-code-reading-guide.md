# Stage 12 意图识别与路由代码阅读指南

> 阅读目标：读懂用户消息如何从“普通文本”变成可路由的 intent、businessType、sentiment、riskLevel，并写回数据库。

---

## 1. 阅读前整体认知

阶段 12 有 4 条线：

```text
接口调试线：
IntentAnalysisController

分析服务线：
IntentAnalysisService

规则路由线：
IntentRouter -> RuleBasedIntentRouter -> IntentRule

自动触发线：
CustomerFoundationService#createConversation
CustomerFoundationService#addMessage
```

建议阅读顺序：

```text
1. IntentAnalysisResponse：先看识别结果长什么样。
2. IntentRouter：看意图识别的抽象契约。
3. RuleBasedIntentRouter：看规则如何命中、如何判断风险和升级。
4. IntentAnalysisService：看结果如何写回 cs_message / cs_conversation / cs_ticket。
5. IntentAnalysisController：看 Apifox 如何调试。
6. CustomerFoundationService：看创建会话和追加消息如何自动触发分析。
```

阶段总调用链：

```text
纯文本调试：
Apifox
  -> POST /api/v1/cs/intent/analyze-text
  -> IntentAnalysisController
  -> IntentAnalysisService#analyzeText
  -> IntentRouter#analyze
  -> RuleBasedIntentRouter
  -> IntentAnalysisResponse

消息写回：
POST /api/v1/cs/intent/analyze-message
  -> IntentAnalysisService#analyzeMessageAndPersist
  -> select cs_message
  -> select cs_conversation
  -> RuleBasedIntentRouter#analyze
  -> update cs_message
  -> update cs_conversation
  -> update open cs_ticket if exists

自动触发：
POST /api/v1/cs/foundation/conversations 或 /messages
  -> 写入 cs_message
  -> IntentAnalysisService#analyzeMessageAndPersist
  -> 返回已带 intent/risk 的响应
```

---

## 2. 基础知识

### 2.1 什么是意图识别

意图识别就是把用户自然语言归类成系统能处理的业务类型。

例子：

```text
“物流三天没更新” -> LOGISTICS
“我要退款退货” -> REFUND
“我要投诉到 12315” -> COMPLAINT + HIGH risk
“系统一直 500” -> TECH_SUPPORT
“我想办理补贴材料” -> POLICY_CONSULT
```

### 2.2 为什么还要识别 sentiment 和 riskLevel

同样是退款，风险完全不同：

```text
“我想申请退款” -> REFUND / NEUTRAL / NONE
“再不退款我就投诉到 12315” -> COMPLAINT 或 REFUND / ANGRY / HIGH
```

生产客服系统不能只识别“要退款”，还要知道是否需要升级人工、主管或合规处理。

### 2.3 为什么规则优先

规则优先不是低级做法，而是生产系统常见的安全底座：

```text
1. 投诉、监管、起诉、辱骂等高风险词必须硬拦截。
2. 规则命中可以解释，方便运营和面试讲解。
3. LLM 后续用于泛化表达，但不能替代高风险硬规则。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 结果模型：`src/main/java/com/example/aiagent/customer/intent/IntentAnalysisResponse.java`

关键代码：

```java
public record IntentAnalysisResponse(
        String intentCode,
        String businessType,
        String sentiment,
        String riskLevel,
        String routeTarget,
        boolean shouldEscalate,
        double confidence,
        List<String> matchedKeywords,
        String analysisSource,
        String explanation
) {
}
```

逐项讲解：

```text
intentCode：主意图，例如 REFUND、LOGISTICS、COMPLAINT。
businessType：行业或业务域，例如 RETAIL、SAAS_IT、GOVERNMENT。
sentiment：情绪，例如 NEUTRAL、NEGATIVE、ANGRY。
riskLevel：风险等级，例如 NONE、MEDIUM、HIGH。
routeTarget：建议路由目标，例如 SELF_SERVICE、HUMAN_QUEUE、ESCALATION_QUEUE。
shouldEscalate：是否建议升级人工或主管。
confidence：规则置信度，便于区分强命中和弱命中。
matchedKeywords：命中的关键词，便于调试和审计。
analysisSource：分析来源，阶段 12 为 RULE，后续可扩展 LLM。
explanation：可读解释，方便 Apifox 和日志排查。
```

为什么不只返回 `intentCode`：

```text
真实客服系统需要的不只是分类，还需要风险、路由、解释和置信度。
只返回 intentCode 无法支撑投诉升级、人工分流、质检审计。
```

### 3.2 抽象接口：`src/main/java/com/example/aiagent/customer/intent/IntentRouter.java`

关键代码：

```java
public interface IntentRouter {
    IntentAnalysisResponse analyze(Long tenantId, String messageText);
}
```

讲解：

```text
第 1 步：定义稳定契约，输入 tenantId 和 messageText。
第 2 步：输出统一的 IntentAnalysisResponse。
第 3 步：Service 只依赖接口，不关心底层是规则、LLM、Embedding 还是混合策略。
```

设计意义：

```text
后续可以新增 LlmIntentRouter 或 HybridIntentRouter，而不用重写 Controller 和写回 Service。
```

### 3.3 规则定义：`src/main/java/com/example/aiagent/customer/intent/IntentRule.java`

关键代码：

```java
public record IntentRule(
        String intentCode,
        String businessType,
        String routeTarget,
        double baseConfidence,
        List<String> keywords
) {
}
```

讲解：

```text
第 1 步：intentCode 决定命中后的主意图。
第 2 步：businessType 决定后续走哪个行业能力。
第 3 步：routeTarget 决定默认进入自助、人工还是升级队列。
第 4 步：baseConfidence 是该规则的基础置信度。
第 5 步：keywords 是可运营的命中条件。
```

### 3.4 规则路由器：`src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java`

#### 3.4.1 规则列表

关键代码：

```java
private final List<IntentRule> intentRules = List.of(
        new IntentRule("LOGISTICS", "RETAIL", ROUTE_SELF_SERVICE, 0.86,
                List.of("物流", "快递", "运单", "配送", "派送", "没收到", "签收", "包裹", "发货")),
        new IntentRule("REFUND", "RETAIL", ROUTE_HUMAN_QUEUE, 0.88,
                List.of("退款", "退钱", "退货", "换货", "退换", "售后", "赔付", "补偿")),
        new IntentRule("COMPLAINT", "COMPLAINT", ROUTE_ESCALATION_QUEUE, 0.92,
                List.of("投诉", "举报", "差评", "监管", "消协", "12315", "曝光", "起诉", "律师"))
);
```

讲解：

```text
第 1 步：把高频客服场景拆成明确规则。
第 2 步：每条规则同时给出 intentCode、businessType 和 routeTarget。
第 3 步：投诉类默认进入 ESCALATION_QUEUE，不走普通自助。
第 4 步：这些规则当前写在代码里，后续可以迁移到数据库或配置中心。
```

#### 3.4.2 主分析流程

关键代码：

```java
public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
    String normalizedText = normalizeText(messageText);
    List<IntentRuleMatch> matches = matchIntentRules(normalizedText);

    if (matches.isEmpty()) {
        return buildUnknownResult(normalizedText);
    }

    IntentRuleMatch bestMatch = matches.get(0);
    String riskLevel = detectRiskLevel(normalizedText);
    String sentiment = detectSentiment(normalizedText, riskLevel);
    boolean shouldEscalate = shouldEscalate(bestMatch.rule(), riskLevel);
    String routeTarget = shouldEscalate ? ROUTE_ESCALATION_QUEUE : bestMatch.rule().routeTarget();

    return new IntentAnalysisResponse(...);
}
```

逐步讲解：

```text
第 1 步：normalizeText 统一大小写和空白，降低匹配误差。
第 2 步：matchIntentRules 找出所有命中的意图规则。
第 3 步：没有命中时返回 UNKNOWN，并建议人工兜底。
第 4 步：命中多条规则时取最强命中。
第 5 步：风险识别单独执行，因为风险可能跨意图存在。
第 6 步：情绪识别依赖风险，高风险直接进入 ANGRY。
第 7 步：投诉或高风险强制升级到 ESCALATION_QUEUE。
```

#### 3.4.3 为什么风险独立于意图

关键代码：

```java
private String detectRiskLevel(String normalizedText) {
    if (containsAny(normalizedText, criticalRiskKeywords)) {
        return RISK_CRITICAL;
    }
    if (containsAny(normalizedText, highRiskKeywords)) {
        return RISK_HIGH;
    }
    if (containsAny(normalizedText, angryKeywords)) {
        return RISK_MEDIUM;
    }
    return RISK_NONE;
}
```

讲解：

```text
第 1 步：监管、投诉、起诉、曝光优先识别为高风险。
第 2 步：辱骂、强烈不满识别为中风险。
第 3 步：没有风险词才返回 NONE。
第 4 步：风险不绑定某个业务，因为“退款 + 投诉”和“理赔 + 投诉”都需要升级。
```

### 3.5 写回服务：`src/main/java/com/example/aiagent/customer/intent/IntentAnalysisService.java`

#### 3.5.1 纯文本分析

关键代码：

```java
@Transactional(readOnly = true)
public IntentAnalysisResponse analyzeText(Long tenantId, String messageText) {
    requireTenantExists(tenantId);
    return intentRouter.analyze(tenantId, messageText);
}
```

讲解：

```text
第 1 步：先校验 tenantId 存在。
第 2 步：调用 IntentRouter 执行分析。
第 3 步：不写数据库，适合 Apifox 直接验证规则效果。
```

#### 3.5.2 分析消息并写回

关键代码：

```java
@Transactional
public AnalyzeMessageResponse analyzeMessageAndPersist(Long tenantId, Long messageId) {
    requireTenantExists(tenantId);
    CsMessageEntity message = requireMessageInTenant(tenantId, messageId);
    CsConversationEntity conversation = requireConversationInTenant(tenantId, message.getConversationId());

    IntentAnalysisResponse result = intentRouter.analyze(tenantId, message.getContentText());

    message.setIntentCode(result.intentCode());
    message.setRiskLevel(result.riskLevel());
    message.setMetadata(buildAnalysisMetadata(result));
    messageMapper.updateById(message);

    conversation.setCurrentIntent(result.intentCode());
    conversation.setSentiment(result.sentiment());
    conversation.setRiskLevel(result.riskLevel());
    conversation.setMetadata(buildAnalysisMetadata(result));
    conversation.setUpdatedAt(LocalDateTime.now());
    conversationMapper.updateById(conversation);

    updateOpenTicketIfExists(tenantId, conversation.getId(), result);

    return new AnalyzeMessageResponse(...);
}
```

逐步讲解：

```text
第 1 步：校验租户，防止无租户边界的写回。
第 2 步：根据 tenantId + messageId 校验消息归属。
第 3 步：根据消息的 conversationId 校验会话归属。
第 4 步：调用 IntentRouter 分析消息文本。
第 5 步：写回消息级 intentCode/riskLevel/metadata。
第 6 步：写回会话级 currentIntent/sentiment/riskLevel/metadata。
第 7 步：如果有未关闭工单，同步更新工单分类、风险、情绪和升级标记。
第 8 步：返回 messageId、conversationId 和完整分析结果。
```

为什么同时写消息和会话：

```text
消息记录保存“这条消息当时被识别为什么”。
会话记录保存“当前会话主状态是什么”。
两者用途不同，不能只写其中一个。
```

### 3.6 Controller：`src/main/java/com/example/aiagent/customer/intent/IntentAnalysisController.java`

关键代码：

```java
@PostMapping(value = "/analyze-text", consumes = MediaType.APPLICATION_JSON_VALUE)
public IntentAnalysisResponse analyzeText(@Valid @RequestBody IntentAnalysisRequest request) {
    return intentAnalysisService.analyzeText(request.tenantId(), request.messageText());
}
```

讲解：

```text
第 1 步：接收文本分析请求。
第 2 步：@Valid 校验 tenantId 和 messageText。
第 3 步：转交 Service，不在 Controller 写业务规则。
```

关键代码：

```java
@PostMapping(value = "/analyze-message", consumes = MediaType.APPLICATION_JSON_VALUE)
public AnalyzeMessageResponse analyzeMessage(@Valid @RequestBody AnalyzeMessageRequest request) {
    return intentAnalysisService.analyzeMessageAndPersist(request.tenantId(), request.messageId());
}
```

讲解：

```text
第 1 步：接收 messageId。
第 2 步：Service 根据 messageId 读取数据库消息。
第 3 步：分析后写回数据库。
第 4 步：适合补跑、重跑或排查某条消息分类结果。
```

### 3.7 自动触发：`src/main/java/com/example/aiagent/customer/service/CustomerFoundationService.java`

创建会话关键代码：

```java
messageMapper.insert(message);

intentAnalysisService.analyzeMessageAndPersist(request.tenantId(), message.getId());

CsConversationEntity analyzedConversation = conversationMapper.selectById(conversation.getId());
return toConversationResponse(analyzedConversation == null ? conversation : analyzedConversation);
```

讲解：

```text
第 1 步：先写入首条消息。
第 2 步：拿到 message.id 后才能执行按消息 ID 的分析写回。
第 3 步：分析会更新 cs_conversation。
第 4 步：重新读取会话，确保创建接口响应直接带 currentIntent/riskLevel。
```

追加消息关键代码：

```java
messageMapper.insert(message);

conversation.setLastMessageAt(now);
conversation.setUpdatedAt(now);
conversationMapper.updateById(conversation);

intentAnalysisService.analyzeMessageAndPersist(request.tenantId(), message.getId());

CsMessageEntity analyzedMessage = messageMapper.selectById(message.getId());
if (analyzedMessage != null) {
    message = analyzedMessage;
}

return toMessageResponse(message);
```

讲解：

```text
第 1 步：先插入消息事实记录。
第 2 步：更新会话 lastMessageAt，保证客服工作台排序正确。
第 3 步：同步执行意图识别写回。
第 4 步：重新读取消息，确保接口返回已带 intentCode/riskLevel。
```

---

## 4. Apifox 调试指南

本地默认接口地址：

```text
http://localhost:8081
```

如果 8081 被占用，可以临时使用：

```text
http://localhost:18081
```

### 4.1 推荐调用顺序

```text
1. POST /api/v1/cs/intent/analyze-text
2. POST /api/v1/cs/foundation/conversations
3. POST /api/v1/cs/foundation/messages
4. GET /api/v1/cs/foundation/conversations/{conversationId}?tenantId=1&recentMessageLimit=5
5. POST /api/v1/cs/intent/analyze-message
6. POST /api/v1/cs/intent/analyze-message 使用错误 tenantId 做反向测试
```

### 4.2 纯文本分析：投诉升级

```text
POST http://localhost:8081/api/v1/cs/intent/analyze-text
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "messageText": "物流三天没更新了，再不处理我就投诉到 12315"
}
```

预期响应：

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
  "explanation": "命中意图 COMPLAINT，关键词=[投诉, 12315]，风险=HIGH，升级=true"
}
```

### 4.3 纯文本分析：SaaS 故障

```text
POST http://localhost:8081/api/v1/cs/intent/analyze-text
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "messageText": "系统登录不了，接口一直 500，日志里都是超时"
}
```

预期响应：

```json
{
  "intentCode": "TECH_SUPPORT",
  "businessType": "SAAS_IT",
  "sentiment": "NEUTRAL",
  "riskLevel": "NONE",
  "routeTarget": "HUMAN_QUEUE",
  "shouldEscalate": false,
  "matchedKeywords": ["登录不了", "超时", "500", "日志"],
  "analysisSource": "RULE"
}
```

### 4.4 创建会话并自动识别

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
  "firstMessage": "我要退货退款，这个商品质量太差了"
}
```

预期响应：

```json
{
  "id": 3502,
  "tenantId": 1,
  "currentIntent": "REFUND",
  "sentiment": "NEGATIVE",
  "riskLevel": "MEDIUM",
  "conversationStatus": "OPEN"
}
```

### 4.5 追加消息并自动升级风险

```text
POST http://localhost:8081/api/v1/cs/foundation/messages
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "conversationId": 3502,
  "senderType": "CUSTOMER",
  "senderId": 1,
  "contentText": "再不处理我就去 12315 投诉并曝光"
}
```

预期响应：

```json
{
  "id": 7004,
  "tenantId": 1,
  "conversationId": 3502,
  "senderType": "CUSTOMER",
  "contentText": "再不处理我就去 12315 投诉并曝光",
  "riskLevel": "HIGH",
  "intentCode": "COMPLAINT"
}
```

### 4.6 查询会话详情确认写回

```text
GET http://localhost:8081/api/v1/cs/foundation/conversations/3502?tenantId=1&recentMessageLimit=5
```

预期响应重点字段：

```json
{
  "conversation": {
    "id": 3502,
    "currentIntent": "COMPLAINT",
    "sentiment": "ANGRY",
    "riskLevel": "HIGH"
  },
  "recentMessages": [
    {
      "id": 7004,
      "intentCode": "COMPLAINT",
      "riskLevel": "HIGH"
    },
    {
      "id": 7003,
      "intentCode": "REFUND",
      "riskLevel": "MEDIUM"
    }
  ]
}
```

### 4.7 手动分析已入库消息

```text
POST http://localhost:8081/api/v1/cs/intent/analyze-message
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 1,
  "messageId": 7004
}
```

预期响应：

```json
{
  "tenantId": 1,
  "messageId": 7004,
  "conversationId": 3502,
  "result": {
    "intentCode": "COMPLAINT",
    "businessType": "COMPLAINT",
    "sentiment": "ANGRY",
    "riskLevel": "HIGH",
    "routeTarget": "ESCALATION_QUEUE",
    "shouldEscalate": true
  }
}
```

### 4.8 租户隔离反向测试

```text
POST http://localhost:8081/api/v1/cs/intent/analyze-message
Content-Type: application/json
```

Body：

```json
{
  "tenantId": 2,
  "messageId": 7004
}
```

预期响应：

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "消息不存在或不属于当前租户 messageId=7004"
}
```

---

## 5. 断点调试指南

### 5.1 纯文本识别

断点：

```text
IntentAnalysisController#analyzeText
IntentAnalysisService#analyzeText
RuleBasedIntentRouter#analyze
RuleBasedIntentRouter#matchIntentRules
RuleBasedIntentRouter#detectRiskLevel
```

重点观察变量：

```text
request.messageText：原始输入。
normalizedText：标准化后的文本。
matches：命中的规则列表。
bestMatch.rule.intentCode：最终主意图。
bestMatch.matchedKeywords：命中关键词。
riskLevel：是否因为投诉、12315、曝光等词升高。
routeTarget：高风险时应为 ESCALATION_QUEUE。
```

正常值示例：

```text
messageText = 物流三天没更新了，再不处理我就投诉到 12315
bestMatch.rule.intentCode = COMPLAINT
riskLevel = HIGH
shouldEscalate = true
```

### 5.2 消息写回

断点：

```text
IntentAnalysisService#analyzeMessageAndPersist
IntentAnalysisService#requireMessageInTenant
IntentAnalysisService#requireConversationInTenant
IntentAnalysisService#updateOpenTicketIfExists
```

重点观察变量：

```text
tenantId：请求租户。
message.tenantId：数据库消息真实租户，必须等于 tenantId。
message.contentText：被分析文本。
conversation.currentIntent：写回前后是否变化。
message.intentCode：写回后是否等于 result.intentCode。
message.metadata：是否包含 intentAnalysis、analyzedAt、analysisVersion。
ticket：没有未关闭工单时可以为 null。
```

正常值示例：

```text
messageId = 7004
result.intentCode = COMPLAINT
message.riskLevel = HIGH
conversation.currentIntent = COMPLAINT
conversation.sentiment = ANGRY
```

### 5.3 自动触发

断点：

```text
CustomerFoundationService#createConversation
CustomerFoundationService#addMessage
IntentAnalysisService#analyzeMessageAndPersist
```

重点观察变量：

```text
message.id：必须先 insert 后才有。
analyzedConversation.currentIntent：创建会话后重新读取的会话状态。
analyzedMessage.intentCode：追加消息后重新读取的消息状态。
```

异常判断：

```text
message.id 为 null：说明主键回填失败，不能执行 analyzeMessageAndPersist。
analyzedMessage.intentCode 为空：说明分析没有写回消息。
conversation.currentIntent 还是旧值：说明会话聚合状态没有更新。
```

### 5.4 租户隔离

断点：

```text
IntentAnalysisService#requireMessageInTenant
GlobalExceptionHandler#handleIllegalArgument
```

反向请求：

```json
{
  "tenantId": 2,
  "messageId": 7004
}
```

重点观察变量：

```text
message.tenantId = 1
tenantId = 2
```

预期：

```text
抛 IllegalArgumentException。
HTTP 400。
不会执行 messageMapper.updateById。
```

---

## 6. 阶段总流程图

```text
用户发消息
  -> CustomerFoundationService 写 cs_message
  -> IntentAnalysisService#analyzeMessageAndPersist
     -> requireTenantExists
     -> requireMessageInTenant
     -> requireConversationInTenant
     -> IntentRouter#analyze
        -> RuleBasedIntentRouter
           -> normalizeText
           -> matchIntentRules
           -> detectRiskLevel
           -> detectSentiment
           -> shouldEscalate
     -> update cs_message.intent_code / risk_level / metadata
     -> update cs_conversation.current_intent / sentiment / risk_level / metadata
     -> update open cs_ticket if exists
  -> 返回带 intentCode/riskLevel 的响应
```

---

## 7. 阅读完成自测题

### 题 1：为什么要把 `IntentRouter` 做成接口？

答案：

```text
为了让 Service 依赖稳定契约，而不是依赖具体规则实现。后续可以新增 LLM 或混合路由器，不需要改 Controller 和写回服务。
```

### 题 2：为什么风险识别不直接绑定某个意图？

答案：

```text
因为高风险可能出现在任何业务里，例如退款投诉、理赔投诉、政务投诉。风险应该作为独立维度识别，再影响路由和升级。
```

### 题 3：为什么分析结果要写回 `cs_message`？

答案：

```text
消息表保存单条消息当时的识别结果，后续质检、回放、训练样本、人工改判都依赖这个事实记录。
```

### 题 4：为什么分析结果还要写回 `cs_conversation`？

答案：

```text
会话表保存当前聚合状态，客服工作台需要按 currentIntent、riskLevel、sentiment 筛选和排序。
```

### 题 5：为什么阶段 12 不自动创建工单？

答案：

```text
意图识别只负责分类和路由建议。自动建单、队列分配、SLA、工单事件属于工单自动分流阶段，过早混在一起会让职责边界混乱。
```

### 题 6：什么情况下 `routeTarget` 会变成 `ESCALATION_QUEUE`？

答案：

```text
命中投诉规则，或者 riskLevel 为 HIGH/CRITICAL 时，会强制进入 ESCALATION_QUEUE。
```

### 题 7：如何证明租户隔离在意图写回里生效？

答案：

```text
用 tenantId=1 创建消息，得到 messageId；再用 tenantId=2 调用 analyze-message。系统返回 400，提示消息不存在或不属于当前租户，并且不会写回数据库。
```

### 题 8：规则路由的不足是什么？

答案：

```text
规则依赖关键词，泛化能力有限，容易漏掉复杂表达。后续应接入 LLM 或语义检索作为补充，并保留规则层做高风险兜底。
```
