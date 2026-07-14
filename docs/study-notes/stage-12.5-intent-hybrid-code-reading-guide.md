# Stage 12.5 Hybrid 意图识别代码阅读指南

阅读时间：约 90-120 分钟  
阅读方法：本文档严格按“代码执行顺序”讲解，从接口进入到规则直通 / LLM 补充 / 保守合并完成。  
建议：在 IDEA 中同时打开 `customer.intent` 包，对照本文档逐段断点阅读。

---

## 阅读前先建立的整体认知

阶段 12.5 不是推翻阶段 12，而是在原有规则路由上再补一层语义分类。

整个阶段只有 3 条核心线：

```text
第一条线：规则层
IntentRouter -> RuleBasedIntentRouter
作用：快、稳、可解释，负责硬规则和兜底

第二条线：LLM 结构化分类层
LlmIntentRouter
作用：处理 UNKNOWN、泛化词弱命中、多规则冲突、主诉求修正

第三条线：双路编排层
HybridIntentRouter -> IntentAnalysisService
作用：决定何时信规则、何时调 LLM、何时回退规则，并把最终结果写回数据库
```

建议阅读顺序：

```text
1. IntentAnalysisResponse：先看最终想得到的结果长什么样。
2. CustomerIntentProperties：看 Hybrid 的阈值和开关放在哪里。
3. RuleIntentAnalysisSnapshot：看为什么单靠 IntentAnalysisResponse 不够。
4. RuleBasedIntentRouter：看规则层怎么输出“结果 + 诊断快照”。
5. LlmIntentRouter：看 Spring AI Structured Output 怎么把自然语言收敛成 Java record。
6. HybridIntentRouter：看双路编排的真正核心。
7. IntentAnalysisService：看最终结果如何写回 message / conversation / ticket。
8. application.yml：看哪些参数是可调的。
```

阶段总调用链：

```text
POST /api/v1/cs/intent/analyze-text
  -> IntentAnalysisController#analyzeText
  -> IntentAnalysisService#analyzeText
  -> HybridIntentRouter#analyze
     -> RuleBasedIntentRouter#analyzeWithDiagnostics
        -> normalizeText
        -> matchIntentRules
        -> detectRiskLevel
        -> detectSentiment
     -> shouldAcceptRuleDirectly?
        -> 是：直接返回 HYBRID_RULE_ACCEPTED
        -> 否：调用 LlmIntentRouter
              -> ChatClient.prompt().call().entity(...)
              -> 得到结构化 IntentClassification
              -> 转成 IntentAnalysisResponse
     -> mergeRuleAndLlm / buildRuleFallbackResponse
  -> Controller 返回 JSON
```

---

# 第一部分：基础知识（先理解这些再读代码）

## 知识点 1：为什么阶段 12 的纯规则还不够

规则能解决：

```text
“我要退款退货” -> REFUND
“系统一直 500” -> TECH_SUPPORT
“我要投诉到 12315” -> COMPLAINT
```

但下面这种句子只靠规则就开始难了：

```text
“物流三天没更新，再不处理我就投诉到12315”
```

为什么难：

```text
1. 这句话同时包含业务诉求（物流异常）和风险威胁（12315 投诉）。
2. 规则会把“投诉、12315”这种高风险词排得很靠前。
3. 但业务主诉求其实是“查物流 / 处理物流问题”，不是“我要发起投诉工单”。
```

所以更合理的最终结果应该是：

```text
intentCode = LOGISTICS
riskLevel = HIGH
routeTarget = ESCALATION_QUEUE
```

而不是简单：

```text
intentCode = COMPLAINT
```

这就是阶段 12.5 要补的能力：**把“主诉求识别”和“风险升级”拆开处理。**

## 知识点 2：什么是 Structured Output

Structured Output 不是“模型尽量给 JSON”，而是：

```text
我先定义一个 Java 类型（record / class / enum）
  -> Spring AI 根据这个类型生成 JSON Schema
  -> 模型按这个 schema 输出
  -> Spring AI 再把响应反序列化回 Java 对象
```

本阶段在 `LlmIntentRouter` 里用的是：

```java
chatClient.prompt()
    .call()
    .entity(IntentClassification.class, spec -> spec.validateSchema())
```

你要重点记住两个开关：

```text
1. .entity(...)
   让返回值直接变成 Java 对象，不再手写 JsonNode 解析。

2. validateSchema()
   如果模型返回的结构不符合 schema，Spring AI 会把错误追加进 Prompt 自动重试。
```

## 知识点 3：为什么还要后端二次规范化

就算模型已经按 schema 返回了 Java 对象，也不能直接信。

原因：

```text
1. schema 只保证“结构像不像”，不保证“业务是不是足够保守”。
2. 模型可能给出 riskLevel=HIGH 但 routeTarget=SELF_SERVICE 这种自相矛盾组合。
3. 模型可能把 matchedKeywords 填太多，或者 explanation 为空。
```

所以本阶段又做了一层后端收敛：

```text
1. confidence 限制在 0~1
2. matchedKeywords 去空、去重、截断
3. HIGH/CRITICAL 风险强制 routeTarget=ESCALATION_QUEUE
4. 情绪字段如果过轻，会按风险抬高
```

---

# 第二部分：按执行顺序逐文件精读

## 文件 1：`src/main/java/com/example/aiagent/customer/intent/IntentAnalysisResponse.java`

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

先别急着看路由器，先看最终要输出什么。

逐项理解：

```text
intentCode：主诉求是什么
businessType：后续走哪个行业能力
sentiment：用户情绪
riskLevel：风险等级
routeTarget：进自助队列 / 人工队列 / 升级队列
shouldEscalate：是否建议升级人工或主管
confidence：这次分类自己有多确定
matchedKeywords：这次分类抓住了哪些词
analysisSource：规则直通 / LLM 确认 / LLM 改写 / 规则回退
explanation：给开发和运营看的可读解释
```

为什么 `analysisSource` 这次很重要：

```text
阶段 12 只有 RULE。
阶段 12.5 开始，这个字段会明确告诉你：
  HYBRID_RULE_ACCEPTED
  HYBRID_LLM_CONFIRMED
  HYBRID_LLM_OVERRIDE
  HYBRID_RULE_FALLBACK
```

也就是说，从这个字段你就能直接看出本轮到底是“信规则”还是“信模型”。

---

## 文件 2：`src/main/java/com/example/aiagent/customer/intent/CustomerIntentProperties.java`

这个类是阶段 12.5 的参数面板。

关键代码：

```java
@ConfigurationProperties(prefix = "customer.intent")
public class CustomerIntentProperties {

    private boolean llmEnabled = true;
    private double ruleDirectAcceptConfidence = 0.88;
    private int ruleAmbiguityKeywordGap = 1;
    private int maxKeywords = 5;
    private double llmTemperature = 0.1;
    private boolean useProviderStructuredOutput = false;
    private List<String> forceLlmIntents = ...
    private List<String> genericAmbiguousKeywords = ...
}
```

逐项讲：

### 2.1 `llmEnabled`

```text
true  -> 规则不稳时继续调 LLM
false -> 整个系统退回旧版纯规则
```

这个开关是生产降级的关键。

### 2.2 `ruleDirectAcceptConfidence`

```text
规则结果置信度 >= 0.88
并且没有冲突 / 没有泛化词弱命中 / 不是强制走 LLM 的意图
=> Hybrid 直接放行规则结果
```

这体现的是：**不是所有请求都值得花一次模型调用成本。**

### 2.3 `ruleAmbiguityKeywordGap`

```text
第一名关键词命中数 - 第二名关键词命中数 <= 1
=> 说明领先不明显，应该让 LLM 补语义
```

例子：

```text
规则候选 = [COMPLAINT, LOGISTICS]
第一名命中 2 个词
第二名命中 1 个词
差值 = 1
=> 不算稳，交给 LLM 看主诉求
```

### 2.4 `forceLlmIntents`

默认包含：

```text
UNKNOWN
POLICY_CONSULT
PROACTIVE_NOTICE
```

为什么：

```text
UNKNOWN：规则已经承认没看懂
POLICY_CONSULT / PROACTIVE_NOTICE：经常只靠“材料/流程/通知/异常”这类泛化词命中，误判概率高
```

### 2.5 `genericAmbiguousKeywords`

默认：

```text
材料 / 流程 / 资格 / 办理 / 通知 / 异常
```

只靠单个这种词命中时，不直接信规则。

---

## 文件 3：`src/main/java/com/example/aiagent/customer/intent/RuleIntentAnalysisSnapshot.java`

关键代码：

```java
public record RuleIntentAnalysisSnapshot(
        IntentAnalysisResponse result,
        int matchedRuleCount,
        List<String> candidateIntentCodes,
        int bestKeywordHitCount,
        Integer secondKeywordHitCount
) {
}
```

这是阶段 12.5 补出来的关键诊断对象。

为什么只靠 `IntentAnalysisResponse` 不够：

```text
IntentAnalysisResponse 只告诉你“最终第一名是谁”。
但 Hybrid 决策还需要知道：
1. 总共命中了几条规则？
2. 第二名是谁？
3. 第一名和第二名差距大不大？
```

这三个问题决定是否继续调用 LLM。

例如：

```text
result.intentCode = COMPLAINT
matchedRuleCount = 2
candidateIntentCodes = [COMPLAINT, LOGISTICS]
bestKeywordHitCount = 2
secondKeywordHitCount = 1
```

看到这里，Hybrid 才能判断：

```text
规则并不是完全没争议，只是 COMPLAINT 暂时排第一。
这时继续调 LLM，是有信息增益的。
```

---

## 文件 4：`src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java`

阶段 12 的老类没有被删除，这一点很重要。

### 4.1 `analyze()` 仍然保留

关键代码：

```java
@Override
public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
    return analyzeWithDiagnostics(tenantId, messageText).result();
}
```

为什么这样改：

```text
1. 旧调用方只关心最终结果，不能因为加了 Hybrid 就被迫改代码。
2. 新调用方（HybridIntentRouter）又确实需要额外诊断信息。
3. 所以最稳的方式是：保留老 analyze()，新增 analyzeWithDiagnostics()。
```

### 4.2 真正的新入口：`analyzeWithDiagnostics()`

关键代码：

```java
public RuleIntentAnalysisSnapshot analyzeWithDiagnostics(Long tenantId, String messageText) {
    String normalizedText = normalizeText(messageText);
    List<IntentRuleMatch> matches = matchIntentRules(normalizedText);

    if (matches.isEmpty()) {
        return buildUnknownSnapshot(normalizedText);
    }

    IntentRuleMatch bestMatch = matches.get(0);
    ...
    IntentAnalysisResponse result = new IntentAnalysisResponse(...);
    return new RuleIntentAnalysisSnapshot(
            result,
            matches.size(),
            matches.stream().map(match -> match.rule().intentCode()).toList(),
            bestMatch.matchedKeywords().size(),
            matches.size() > 1 ? matches.get(1).matchedKeywords().size() : null
    );
}
```

逐步讲：

```text
第 1 步：规则层仍然先做标准化和规则匹配。
第 2 步：没有命中时，不再只返回 UNKNOWN，而是返回 UNKNOWN + 诊断快照。
第 3 步：命中后先生成和阶段 12 一样的 IntentAnalysisResponse。
第 4 步：再把 matches.size / candidateIntentCodes / 第一名第二名命中数打包成 Snapshot。
```

也就是说，阶段 12.5 不是重写规则算法，而是把原规则算法“结果之外的信息”也暴露出来。

### 4.3 `buildUnknownSnapshot()`

关键代码：

```java
private RuleIntentAnalysisSnapshot buildUnknownSnapshot(String normalizedText) {
    ...
    IntentAnalysisResponse result = new IntentAnalysisResponse(...);
    return new RuleIntentAnalysisSnapshot(result, 0, List.of(), 0, null);
}
```

这里的关键不是 `IntentAnalysisResponse`，而是：

```text
matchedRuleCount = 0
candidateIntentCodes = []
bestKeywordHitCount = 0
secondKeywordHitCount = null
```

Hybrid 看到这个快照，就会知道：

```text
规则完全没抓到东西
=> 应优先进入 LLM 语义补充
```

---

## 文件 5：`src/main/java/com/example/aiagent/customer/intent/LlmIntentRouter.java`

这个类是阶段 12.5 的第二层语义分类器。

### 5.1 构造函数：固定意图识别专用 ChatClient

关键代码：

```java
public LlmIntentRouter(CustomerIntentProperties intentProperties,
                       ChatClient.Builder chatClientBuilder) {
    this.intentProperties = intentProperties;
    this.chatClient = chatClientBuilder
            .defaultSystem(buildSystemPrompt())
            .build();
}
```

为什么这里直接固定 system prompt：

```text
意图识别不是普通聊天，而是一个长期稳定的分类能力。
把 prompt 放在构造期固定住，业务层调用 analyze() 时就不会每次自己临时拼一段分类规则。
```

### 5.2 `analyze()`：真正的 Structured Output 调用

关键代码：

```java
IntentClassification classification = chatClient.prompt()
        .user(buildUserPrompt(messageText))
        .options(OpenAiChatOptions.builder()
                .temperature(intentProperties.getLlmTemperature()))
        .call()
        .entity(IntentClassification.class, spec -> {
            spec.validateSchema();
            if (intentProperties.isUseProviderStructuredOutput()) {
                spec.useProviderStructuredOutput();
            }
        });
```

这一段是整个阶段最值得背下来的代码。

逐块讲：

#### `user(buildUserPrompt(messageText))`

不是把用户消息原样喂进去聊天，而是明确告诉模型：

```text
“你不是来回答用户的，你只是在做分类。”
```

#### `options(OpenAiChatOptions.builder().temperature(...))`

分类任务要稳定，不要发散，所以温度固定成低值。

#### `.call().entity(IntentClassification.class, ...)`

这一步把“自由文本模型”收口成“Java 结构化对象”：

```text
1. Spring AI 根据 IntentClassification record 生成 schema
2. schema 里 enum 自动变成可选标签集合
3. 模型返回后，Spring AI 自动反序列化为 record
```

#### `validateSchema()`

这一步很关键。

它的作用不是校验失败就报错，而是：

```text
1. 如果模型第一次返回结构不合法
2. Spring AI 会把错误信息补进 Prompt
3. 再自动重试
```

所以它比手写 JSON repair 更贴合当前项目的学习目标。

#### `useProviderStructuredOutput()`

这里是可选开关，默认关。

为什么默认关：

```text
本地 OpenAI-compatible 服务未必完整支持 provider-native schema 参数。
所以当前先默认依赖 validateSchema() 这一层响应侧校验，更稳。
```

### 5.3 为什么 `IntentClassification` 要用 enum

关键代码：

```java
private record IntentClassification(
        IntentCode intentCode,
        BusinessType businessType,
        Sentiment sentiment,
        RiskLevel riskLevel,
        RouteTarget routeTarget,
        boolean shouldEscalate,
        double confidence,
        List<String> matchedKeywords,
        String explanation
) {
}
```

这里如果全部写成 `String`，模型虽然能返回对象，但 schema 只能约束“类型是 string”，不能约束“值必须是 LOGISTICS / REFUND / ...”。

而 enum 的好处是：

```text
模型只能在我们给定的标签里选
```

这就避免了：

```text
refund_request
物流查询
policy_qa
```

这种项目里根本不存在的标签。

### 5.4 `toResponse()`：模型对象不是终点

关键代码：

```java
String intentCode = classification.intentCode() == null ? INTENT_UNKNOWN : classification.intentCode().name();
...
boolean shouldEscalate = classification.shouldEscalate()
        || ROUTE_ESCALATION_QUEUE.equals(routeTarget)
        || RISK_HIGH.equals(riskLevel)
        || RISK_CRITICAL.equals(riskLevel);

if (shouldEscalate) {
    routeTarget = ROUTE_ESCALATION_QUEUE;
}
```

这说明：**模型返回对象后，后端还要做一次业务规范化。**

为什么：

```text
模型可能会给：
riskLevel = HIGH
routeTarget = SELF_SERVICE
```

这种结构上合法、业务上冲突的结果。

所以后端再强制做：

```text
只要 shouldEscalate / riskLevel / routeTarget 任一侧表明高风险
=> routeTarget 统一提升到 ESCALATION_QUEUE
```

这就是“结构化输出 ≠ 放弃后端治理”。

---

## 文件 6：`src/main/java/com/example/aiagent/customer/intent/HybridIntentRouter.java`

这是阶段 12.5 的真正核心。

### 6.1 为什么它是 `@Primary`

关键代码：

```java
@Primary
@Component
public class HybridIntentRouter implements IntentRouter {
```

原因：

```text
IntentAnalysisService 只注入 IntentRouter 接口。
标记 @Primary 后，全项目主链路默认都走 HybridIntentRouter。
这样 CustomerAgentChatService / ToolCalling / AgentGraph 不用逐个改注入点。
```

### 6.2 总入口：`analyze()`

关键代码：

```java
RuleIntentAnalysisSnapshot ruleSnapshot = ruleBasedIntentRouter.analyzeWithDiagnostics(tenantId, messageText);

if (shouldAcceptRuleDirectly(ruleSnapshot)) {
    return buildRuleAcceptedResponse(ruleSnapshot.result());
}

if (!intentProperties.isLlmEnabled()) {
    return buildRuleFallbackResponse(ruleSnapshot.result(), "当前关闭了 LLM 意图补充，回退规则结果");
}

try {
    IntentAnalysisResponse llmResult = llmIntentRouter.analyze(tenantId, messageText);
    return mergeRuleAndLlm(ruleSnapshot, llmResult);
} catch (Exception exception) {
    return buildRuleFallbackResponse(ruleSnapshot.result(), "LLM 分类失败，回退到规则结果");
}
```

这 4 个分支就是整套模块的骨架：

```text
先跑规则
  -> 规则够稳？直接返回
  -> LLM 开关关着？直接回规则
  -> LLM 成功？合并结果
  -> LLM 失败？回规则
```

这比“规则里直接 if/else 调一下模型”清晰很多。

### 6.3 `shouldAcceptRuleDirectly()`

关键代码：

```java
if (INTENT_UNKNOWN.equalsIgnoreCase(ruleResult.intentCode())) {
    return false;
}

if (containsIgnoreCase(intentProperties.getForceLlmIntents(), ruleResult.intentCode())) {
    return false;
}

if (isGenericWeakHit(ruleResult)) {
    return false;
}

if (isAmbiguous(snapshot)) {
    return false;
}

return ruleResult.confidence() >= intentProperties.getRuleDirectAcceptConfidence();
```

逐项理解：

#### 规则 UNKNOWN 不直通

规则层自己都说看不懂了，没有理由还直接放行。

#### `forceLlmIntents`

像 `POLICY_CONSULT`、`PROACTIVE_NOTICE` 这种经常被泛化词误命中的意图，就算规则命中了，也先别急着信。

#### `isGenericWeakHit()`

关键代码：

```java
return ruleResult.matchedKeywords().size() == 1
        && containsIgnoreCase(intentProperties.getGenericAmbiguousKeywords(), ruleResult.matchedKeywords().get(0));
```

意思是：

```text
如果只命中了一个“材料/流程/资格/通知”这种词
=> 这条规则不够稳，不直接放行
```

#### `isAmbiguous()`

关键代码：

```java
return snapshot.bestKeywordHitCount() - snapshot.secondKeywordHitCount()
        <= intentProperties.getRuleAmbiguityKeywordGap();
```

如果第一名和第二名差距很小，说明这条消息天然有多个解释路径，应给 LLM 一次机会。

### 6.4 `mergeRuleAndLlm()`

关键代码：

```java
String intentCode = llmResult.intentCode();
String businessType = llmResult.businessType();

String mergedRisk = moreSevereRisk(ruleResult.riskLevel(), llmResult.riskLevel());
String mergedSentiment = moreSevereSentiment(ruleResult.sentiment(), llmResult.sentiment(), mergedRisk);
boolean shouldEscalate = ruleResult.shouldEscalate()
        || llmResult.shouldEscalate()
        || RISK_HIGH.equals(mergedRisk)
        || RISK_CRITICAL.equals(mergedRisk);
String mergedRoute = shouldEscalate
        ? ROUTE_ESCALATION_QUEUE
        : moreConservativeRoute(ruleResult.routeTarget(), llmResult.routeTarget());
```

这一段体现了阶段 12.5 的最重要取舍：

```text
主意图可以让 LLM 改写
风险、路由、升级标记不能让 LLM 把规则层识别出的高风险降掉
```

也就是说：

```text
规则：COMPLAINT + HIGH + ESCALATION
LLM：LOGISTICS + NONE + SELF_SERVICE
最终：LOGISTICS + HIGH + ESCALATION
```

这正是“主诉求修正”和“风险保守合并”同时成立的效果。

### 6.5 为什么有 `HYBRID_LLM_CONFIRMED` 和 `HYBRID_LLM_OVERRIDE`

关键代码：

```java
String source = ruleResult.intentCode().equalsIgnoreCase(llmResult.intentCode())
        ? SOURCE_LLM_CONFIRMED
        : SOURCE_LLM_OVERRIDE;
```

区别：

```text
HYBRID_LLM_CONFIRMED
  -> LLM 看完后，和规则同意，只是补了更多语义证据

HYBRID_LLM_OVERRIDE
  -> LLM 真正改写了主意图
```

这让你在日志里一下就能看出：

```text
模型这次只是确认了规则，还是实际推翻了规则排序
```

### 6.6 为什么还有 `HYBRID_RULE_FALLBACK`

关键代码：

```java
catch (Exception exception) {
    return buildRuleFallbackResponse(ruleSnapshot.result(), "LLM 分类失败，回退到规则结果");
}
```

这个分支是生产可靠性的关键。

否则一旦模型端抖动：

```text
UNKNOWN / 冲突命中场景
  -> 规则不直通
  -> LLM 又挂了
  -> 接口直接 500
```

那整个客服入口就会被模型可用性拖死。

现在的设计是：

```text
最差也能退回规则
```

这很像阶段 7 风险模块里的“规则优先 + LLM 补盲区 + 失败降级”。

---

## 文件 7：`src/main/java/com/example/aiagent/customer/intent/IntentAnalysisService.java`

本阶段这个类没有改流程，只改了一个很关键的小地方：`analysisVersion`。

关键代码：

```java
metadata.put("analysisVersion", "stage-12.5-hybrid-v1");
```

为什么这个字段重要：

```text
以后线上排查误判时，必须知道这条 message / conversation 的分类结果
到底来自：
1. 阶段 12 的纯规则版本
2. 阶段 12.5 的 Hybrid 版本
```

不写版本号，后续看库里 metadata 就没法分辨。

---

## 文件 8：`src/main/resources/application.yml`

关键配置块：

```yaml
customer:
  intent:
    llm-enabled: true
    rule-direct-accept-confidence: 0.88
    rule-ambiguity-keyword-gap: 1
    max-keywords: 5
    llm-temperature: 0.1
    use-provider-structured-output: false
    force-llm-intents:
      - UNKNOWN
      - POLICY_CONSULT
      - PROACTIVE_NOTICE
    generic-ambiguous-keywords:
      - 材料
      - 流程
      - 资格
      - 办理
      - 通知
      - 异常
```

这里最值得你记的是：

```text
“什么时候调 LLM”不是写死在代码里的魔法逻辑，而是显式参数。
```

这让你后面做 debug / A-B 对比时能直接改配置观察结果，而不是改一堆 if/else 再重新猜。

---

## 第三部分：Apifox 调试指南

本地默认接口地址：

```text
http://localhost:8081
```

临时烟测端口：

```text
http://localhost:18081
```

### 推荐调用顺序

```text
1. 先调“规则直通”场景，确认 Hybrid 不会无脑调 LLM。
2. 再调“泛化词材料”场景，确认会进入 LLM 并返回 HYBRID_LLM_CONFIRMED。
3. 再调“物流 + 投诉威胁”场景，确认主意图会被改成 LOGISTICS，但风险仍保留 HIGH。
4. 最后打断点看 shouldAcceptRuleDirectly() 和 mergeRuleAndLlm()。
```

### 1. 规则直通：退款退货

接口：

```text
POST http://localhost:18081/api/v1/cs/intent/analyze-text
```

Body：

```json
{
  "tenantId": 1,
  "messageText": "我要退款退货"
}
```

预期重点：

```text
intentCode = REFUND
analysisSource = HYBRID_RULE_ACCEPTED
不会进入 LlmIntentRouter
```

### 2. LLM 确认：材料这种泛化词

接口：

```text
POST http://localhost:18081/api/v1/cs/intent/analyze-text
```

Body：

```json
{
  "tenantId": 1,
  "messageText": "质量问题退货需要什么材料"
}
```

预期重点：

```text
规则候选会同时出现 REFUND / INSURANCE_CLAIM / POLICY_CONSULT
最终 intentCode = REFUND
analysisSource = HYBRID_LLM_CONFIRMED
```

### 3. LLM 改写：物流异常 + 投诉威胁

接口：

```text
POST http://localhost:18081/api/v1/cs/intent/analyze-text
```

Body：

```json
{
  "tenantId": 1,
  "messageText": "物流三天没更新，再不处理我就投诉到12315"
}
```

预期重点：

```text
规则第一名可能是 COMPLAINT
LLM 主意图修正为 LOGISTICS
最终 riskLevel 仍是 HIGH
routeTarget 仍是 ESCALATION_QUEUE
analysisSource = HYBRID_LLM_OVERRIDE
```

---

## 第四部分：断点调试指南

### 断点 1：`HybridIntentRouter#analyze`

重点看：

```text
ruleSnapshot.result.intentCode
ruleSnapshot.matchedRuleCount
ruleSnapshot.candidateIntentCodes
```

这能先判断这条消息规则层到底稳不稳。

### 断点 2：`HybridIntentRouter#shouldAcceptRuleDirectly`

重点看：

```text
ruleResult.confidence
forceLlmIntents
genericAmbiguousKeywords
isGenericWeakHit(ruleResult)
isAmbiguous(snapshot)
```

这是最核心的“要不要调 LLM”闸门。

### 断点 3：`LlmIntentRouter#analyze`

重点看：

```text
buildUserPrompt(messageText)
IntentClassification classification
```

这里要验证：

```text
1. LLM 到底返回了什么结构化对象
2. explanation 写了什么
3. matchedKeywords 有没有乱编
```

### 断点 4：`LlmIntentRouter#toResponse`

重点看：

```text
classification.routeTarget
classification.riskLevel
shouldEscalate
routeTarget 最终是否被强制提升到 ESCALATION_QUEUE
```

这是 Structured Output 之后的后端规范化。

### 断点 5：`HybridIntentRouter#mergeRuleAndLlm`

重点看：

```text
ruleResult.intentCode
llmResult.intentCode
mergedRisk
mergedRoute
source
```

这里最值得观察的是：

```text
主意图改了没有
风险有没有被保守保留
```

### 断点 6：`IntentAnalysisService#buildAnalysisMetadata`

重点看：

```text
metadata.analysisVersion
metadata.intentAnalysis.analysisSource
```

确认数据库里能看出这条结果来自 stage-12.5-hybrid-v1。

---

## 第五部分：阶段总流程图

```text
用户消息
  -> IntentAnalysisController#analyzeText
  -> IntentAnalysisService#analyzeText
  -> HybridIntentRouter#analyze
     -> RuleBasedIntentRouter#analyzeWithDiagnostics
        -> normalizeText
        -> matchIntentRules
        -> detectRiskLevel
        -> detectSentiment
        -> 生成 IntentAnalysisResponse + RuleIntentAnalysisSnapshot
     -> shouldAcceptRuleDirectly ?
        -> 是
           -> buildRuleAcceptedResponse
           -> 返回 HYBRID_RULE_ACCEPTED
        -> 否
           -> LlmIntentRouter#analyze
              -> ChatClient.prompt().call().entity(...)
              -> IntentClassification
              -> toResponse()
           -> mergeRuleAndLlm / buildRuleFallbackResponse
           -> 返回 HYBRID_LLM_CONFIRMED / HYBRID_LLM_OVERRIDE / HYBRID_RULE_FALLBACK
  -> Controller 返回 JSON
```

---

## 第六部分：阅读完成自测题（8 题，带答案）

### 题 1：为什么阶段 12.5 不是“删掉规则，直接上 LLM”？

答案：

```text
因为规则层仍然承担高频硬规则、低延迟兜底和模型失败降级的职责。LLM 是补语义盲区，不是替代安全底座。
```

### 题 2：为什么要新增 `RuleIntentAnalysisSnapshot`？

答案：

```text
因为 Hybrid 决策不仅要看第一名结果，还要看命中候选数、第一名和第二名差距大不大。只有最终 IntentAnalysisResponse 不够。
```

### 题 3：`forceLlmIntents` 的作用是什么？

答案：

```text
即使规则命中了某些意图，也强制再走 LLM 一次。典型是 UNKNOWN、POLICY_CONSULT、PROACTIVE_NOTICE 这些容易被泛化词弱命中的场景。
```

### 题 4：为什么 `IntentClassification` 用 enum 而不是 String？

答案：

```text
因为 Spring AI 会根据 enum 生成 schema 枚举值，限制模型只能返回项目允许的标签集合，减少野值。
```

### 题 5：`validateSchema()` 解决了什么问题？

答案：

```text
当模型返回结构不合法时，Spring AI 会把校验错误补进 Prompt 自动重试，避免手写 JSON repair 流程。
```

### 题 6：为什么还要在 `LlmIntentRouter#toResponse()` 里做后端规范化？

答案：

```text
因为模型输出“结构合法”不代表“业务足够保守”。例如 HIGH 风险却给 SELF_SERVICE 路由，后端必须统一收敛。
```

### 题 7：`HYBRID_LLM_CONFIRMED` 和 `HYBRID_LLM_OVERRIDE` 有什么区别？

答案：

```text
CONFIRMED 表示 LLM 看完后同意规则主意图，只是补充语义证据；OVERRIDE 表示 LLM 真正改写了主意图。
```

### 题 8：为什么 “物流三天没更新，再不处理我就投诉到12315” 最终更合理的是 `LOGISTICS + HIGH + ESCALATION_QUEUE`？

答案：

```text
因为业务主诉求是物流异常，但句子里同时含有投诉威胁。主意图和风险是两个维度：主意图应指向业务办理，风险应指向升级处理。
```

如果这 8 题都能用自己的话讲清楚，阶段 12.5 的 Hybrid 意图识别你就真正读懂了。
