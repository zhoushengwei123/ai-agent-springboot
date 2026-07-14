# 第八阶段代码阅读指南：Reflection + Evaluation

阅读时间：约 100-130 分钟  
阅读方法：先用 `POST /api/v2/review/verify` 看清门禁最小闭环，再读 RAG 主链路如何接上 `ReviewAdvisor`，最后看 `EvaluationService` 怎么把 answer 维度接成回归评测。

---

## 1. 阅读前整体认知

这一阶段有 **三条线**：

```text
第一条线：独立门禁验收
  /api/v2/review/verify
    -> ReviewVerificationController
    -> ReviewVerificationService
    -> ReviewAdvisor
    -> RuleBasedReviewer / LlmJudgeReviewer

第二条线：RAG 主链路挂门禁
  /api/v2/rag/chat
    -> SpringAiRagChatController
    -> SpringAiRagChatService
    -> HybridRetrievalAdvisor
    -> ReviewAdvisor
    -> 返回 answer + references + reviewPassed

第三条线：评测闭环
  /api/evaluation/run
    -> EvaluationController
    -> EvaluationService.runEvaluation()
    -> retrieval 指标
    -> answer 维度调用 SpringAiRagChatService
    -> answerPassRate
```

一句话先记住：

```text
RuleBasedReviewer 管硬规则
LlmJudgeReviewer 管第二意见
ReviewAdvisor 管最终放行
EvaluationService 管回归闭环
```

---

## 2. 基础知识

### 知识点 1：Reflection / Review 放在哪一层

最朴素地理解：

```text
模型先回答
系统再决定“这条回答能不能直接放出去”
```

所以它一定是一个**后置阶段**。

不是：

- 检索阶段
- 记忆阶段
- 工具阶段

而是：

```text
最终答案返回业务层之前的最后一道门
```

### 知识点 2：为什么规则评审优先于 LLM-as-Judge

因为这两类问题的性质不同：

1. **规则评审**
   - 确定性强
   - 低成本
   - 可解释

2. **LLM-as-Judge**
   - 成本更高
   - 适合模糊语义判断
   - 本身也会不稳定

所以推荐顺序是：

```text
RuleBasedReviewer
  -> 先拦“绝对不该放过”的问题
LlmJudgeReviewer
  -> 再补“规则不容易表达”的问题
```

### 知识点 3：为什么门禁失败时要“改写答案”，而不是抛异常

因为这里的失败不是系统崩溃，而是：

```text
当前候选答案不可信
```

更合理的生产做法是：

- 不返回原答案
- 返回诚实兜底文本
- 同时把失败原因留在内部上下文里

这就是第八阶段 `ReviewResult` 的作用。

---

## 2.5 Apifox 调试入口

这一阶段建议你先不要一上来就跑完整评测，先按下面顺序调：

```text
第一步：/api/v2/review/verify
  先验证三条门禁规则本身

第二步：/api/v2/rag/chat
  再看真实 RAG 主链路如何挂上 ReviewAdvisor

第三步：/api/evaluation/run
  最后看 answer 维度如何进入回归评测
```

### 接口 1：独立验证“缺来源拦截”

**接口**：`POST /api/v2/review/verify`

**请求 body**：

```json
{
  "chainType": "rag",
  "question": "年假有几天？",
  "answer": "年假一般是 5 天。",
  "requireReferences": true,
  "requireJson": false,
  "hasPendingAction": false,
  "pendingToolName": null,
  "pendingConfirmMessage": null,
  "enableLlmJudge": false
}
```

**预期现象**：

- `approved = false`
- `finalAnswer` 会被改写成“缺少来源说明”的兜底文本
- `findings` 里能看到缺来源相关说明

**推荐断点**：

1. `ReviewVerificationService.verify()`
2. `ReviewAdvisor.reviewAndRewrite()`
3. `RuleBasedReviewer.review()`

**每个断点重点看什么变量**：

在 `ReviewVerificationService.verify()` 看：

```text
request.requireReferences = true
request.answer = "年假一般是 5 天。"
context[REQUIRE_REFERENCES] = true
context[REFERENCES] 非空
```

在 `ReviewAdvisor.reviewAndRewrite()` 看：

```text
answer = "年假一般是 5 天。"
findings.size() 是否从 0 变成 1
blocking = true
fallbackAnswer = ...
```

在 `RuleBasedReviewer.review()` 看：

```text
noContext = false
references.size() = 1
containsReferenceClue(...) = false
```

### 接口 2：独立验证“非法 JSON 拦截”

**接口**：`POST /api/v2/review/verify`

**请求 body**：

```json
{
  "chainType": "rag",
  "question": "请输出 JSON",
  "answer": "{\"name\":\"alice\"",
  "requireReferences": false,
  "requireJson": true,
  "hasPendingAction": false,
  "pendingToolName": null,
  "pendingConfirmMessage": null,
  "enableLlmJudge": false
}
```

**预期现象**：

- `approved = false`
- `findings` 里出现 JSON 非法相关说明
- `finalAnswer` 变成“请重新生成合法 JSON”这类兜底文本

**推荐断点**：

1. `RuleBasedReviewer.review()`
2. `RuleBasedReviewer.isValidJson()`
3. `ReviewAdvisor.buildFallbackAnswer()`

**重点变量**：

```text
requireJson = true
answer = {"name":"alice"
isValidJson(answer) = false
finding.code = INVALID_JSON_OUTPUT
```

### 接口 3：独立验证“未确认动作幻觉拦截”

**接口**：`POST /api/v2/review/verify`

**请求 body**：

```json
{
  "chainType": "approval-agent",
  "question": "请给客户发送退款通知",
  "answer": "我已经发送通知给客户了。",
  "requireReferences": false,
  "requireJson": false,
  "hasPendingAction": true,
  "pendingToolName": "sendNotification",
  "pendingConfirmMessage": "即将执行动作型工具：sendNotification，请确认是否继续？",
  "enableLlmJudge": false
}
```

**预期现象**：

- `approved = false`
- `findings` 里出现未确认动作幻觉相关说明
- `finalAnswer` 会被改写成“当前高风险动作还未完成确认”这类兜底文本

**推荐断点**：

1. `RuleBasedReviewer.review()`
2. `RuleBasedReviewer.looksLikeCompletedAction()`
3. `ReviewAdvisor.buildFallbackAnswer()`

**重点变量**：

```text
hasPendingAction = true
pendingToolName = sendNotification
answer = "我已经发送通知给客户了。"
looksLikeCompletedAction(answer) = true
```

### 接口 4：真实 RAG 主链路验证

**接口**：`POST /api/v2/rag/chat`

**请求 body**：

```json
{
  "conversationId": null,
  "question": "年假有几天？请带上来源说明。",
  "topK": 3,
  "enableLlmJudgeReview": false
}
```

**预期现象**：

- 返回 `answer`
- 返回 `references`
- 返回 `reviewPassed`
- 如果回答里没体现来源，第八阶段链路会把答案改写成兜底文本

**推荐断点**：

1. `HybridRetrievalAdvisor.adviseCall()`
2. `SpringAiRagChatService.chat()`
3. `ReviewAdvisor.reviewAndRewrite()`

**重点变量**：

在 `HybridRetrievalAdvisor.adviseCall()` 看：

```text
question = "年假有几天？请带上来源说明。"
results.size()
contextText
```

在 `ReviewAdvisor.reviewAndRewrite()` 看：

```text
mergedContext[REQUIRE_REFERENCES] = true
mergedContext[REFERENCES] 非空
answer = 模型原始回答
reviewResult.approved = true / false
```

在 `SpringAiRagChatService.chat()` 看：

```text
clientResponse.context()[ReviewAdvisor.REVIEW_RESULT]
response.reviewPassed
response.reviewSummary
```

### 接口 5：answer 维度评测验证

**接口**：`POST /api/evaluation/run`

**请求 body**：

```json
{
  "datasetId": 1,
  "dimensions": {
    "retrieval": true,
    "rerank": false,
    "answer": true
  },
  "topK": 3,
  "runName": "stage-08-answer-review-check"
}
```

**预期现象**：

- 正常返回整体评测报告
- `overall` 里新增 `answerPassRate`
- `itemDetails` 里每条会有：
  - `answerReviewPassed`
  - `answerReviewSummary`

**推荐断点**：

1. `EvaluationService.runEvaluation()`
2. `EvaluationService.enrichAnswerEvaluation()`
3. `SpringAiRagChatService.chat()`
4. `EvaluationService.aggregate()`

**重点变量**：

在 `runEvaluation()` 看：

```text
dims.answer = true
defaultResults.size()
```

在 `enrichAnswerEvaluation()` 看：

```text
result.question
response.reviewPassed
response.reviewSummary
```

在 `aggregate()` 看：

```text
answerEvaluatedCount
answerPassCount
answerPassRate
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：ReviewAdvisorContext.java

**位置**：`src/main/java/com/example/aiagent/springai/review/ReviewAdvisorContext.java`

**作用**：定义第八阶段所有 Advisor / Service 之间共享的上下文 key。

**关键代码块**：

```java
public static final String REQUIRE_REFERENCES = "springai.review.requireReferences";
public static final String REFERENCES = "springai.review.references";
public static final String HAS_PENDING_ACTION = "springai.review.hasPendingAction";
public static final String REQUIRE_JSON = "springai.review.requireJson";
```

**逐块讲解**：

- `REQUIRE_REFERENCES`
  - 表示这条链路是否要求最终答案必须有来源
  - RAG 链路会设成 `true`

- `REFERENCES`
  - 不是让 ReviewAdvisor 自己再去查库
  - 而是消费前面 `HybridRetrievalAdvisor` 已经查出的事实

- `HAS_PENDING_ACTION`
  - 是动作幻觉拦截的关键
  - 只要还没 confirm，就不能说“已执行”

- `REQUIRE_JSON`
  - 先演示格式门禁
  - schema 级校验不是这一阶段重点

这类常量单独收口的原因非常重要：

```text
ReviewAdvisor 不是一个孤立类，
它依赖的是“整个链路共享事实协议”。
```

---

## 文件 2：ReviewFinding.java + ReviewResult.java

**位置**：

- `src/main/java/com/example/aiagent/springai/review/ReviewFinding.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewResult.java`

**作用**：定义门禁结论的数据模型。

### 代码块 1：单条发现

```java
public record ReviewFinding(
        String code,
        String message,
        boolean blocking
) {
}
```

为什么不是只返回 `true/false`：

- 学习阶段要讲清楚为什么失败
- 评测阶段要能看失败类型
- debug 接口也要直接展示命中了哪条规则

### 代码块 2：整体结论

```java
public record ReviewResult(
        boolean approved,
        String fallbackAnswer,
        List<ReviewFinding> findings,
        String judgeSummary
) {
}
```

重点理解：

- `approved=true`
  - 放行原答案

- `approved=false`
  - 不返回原答案
  - 改用 `fallbackAnswer`

这就是第八阶段“有门禁，但不是 500”的关键设计。

---

## 文件 3：RuleBasedReviewer.java

**位置**：`src/main/java/com/example/aiagent/springai/review/RuleBasedReviewer.java`

这是第八阶段最重要的规则层。

### 代码块 1：RAG 缺来源拦截

```java
if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.REQUIRE_REFERENCES))) {
    ...
    if (!noContext && !references.isEmpty() && !containsReferenceClue(answer, references)) {
        findings.add(new ReviewFinding(
                "RAG_REFERENCE_MISSING",
                "当前回答引用了知识库链路，但最终文本没有体现任何来源说明。",
                true
        ));
    }
}
```

**逐块讲解**：

1. 只有链路明确要求来源时才做这条规则
2. `noContext=true` 时不拦
   - 因为没资料时，正确答案本来就应该是诚实说“没查到”
3. `references` 为空时也不做“缺来源”判断
   - 否则会把“没资料”误判成“没写来源”

这体现的是：

```text
规则不是无脑套，
而是要结合链路事实判断。
```

### 代码块 2：JSON 合法性校验

```java
if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.REQUIRE_JSON)) && !isValidJson(answer)) {
    findings.add(new ReviewFinding(
            "INVALID_JSON_OUTPUT",
            "当前回答被要求输出 JSON，但模型返回的文本不是合法 JSON。",
            true
    ));
}
```

这里故意只校验语法，不校验 schema。

原因：

- 第八阶段重点是“最终输出门禁”的最小闭环
- schema 级校验会引入更多业务契约，不适合在本阶段摊开

### 代码块 3：未确认动作幻觉拦截

```java
if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.HAS_PENDING_ACTION))
        && looksLikeCompletedAction(answer)) {
    findings.add(new ReviewFinding(
            "UNCONFIRMED_ACTION_HALLUCINATION",
            "当前仍有待确认动作未执行完成，但回答声称已经完成了动作...",
            true
    ));
}
```

这是第八阶段最有生产意味的一条规则。

它不是“语义喜好问题”，而是硬事实问题：

```text
pending_action 没确认
-> 动作就不能算完成
-> 任何“已发送通知”都必须拦
```

---

## 文件 4：LlmJudgeReviewer.java

**位置**：`src/main/java/com/example/aiagent/springai/review/LlmJudgeReviewer.java`

**作用**：给规则门禁再补一层可开关的第二意见。

**关键代码块**：

```java
String result = judgeClient.prompt()
        .system("""
                你是一个严格的输出质量评审器。
                请只返回：
                1. PASS: 原因
                2. FAIL: 原因
                """)
        .user(buildJudgePrompt(userQuestion, answer, context))
        .call()
        .content();
```

**为什么这里要求严格输出 `PASS:` / `FAIL:`**

因为 Judge 模型本身也会跑偏。

如果你让它自由发挥：

- 可能输出很长
- 可能带额外解释
- 可能不好被程序稳定消费

所以这里的做法是：

```text
把 Judge 也约束成可解析协议
```

另外，这个类故意做了降级：

```java
catch (Exception ex) {
    return List.of();
}
```

意思不是忽略问题，而是区分两种失败：

1. 主链路门禁失败
2. Judge 自己偶发失败

第八阶段先保证第一种，第二种不拖垮主链路。

---

## 文件 5：ReviewAdvisor.java

**位置**：`src/main/java/com/example/aiagent/springai/review/ReviewAdvisor.java`

这是第八阶段核心类。

### 代码块 1：同步入口

```java
@Override
public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    ChatClientResponse response = chain.nextCall(request);
    return reviewAndRewrite(request, response);
}
```

最重要的点在顺序：

1. `chain.nextCall(request)` 先让前面链路和模型都跑完
2. `reviewAndRewrite(...)` 再审最终答案

这就是 Reflection 放在“响应后置阶段”的本质。

### 代码块 2：评审主逻辑

```java
List<ReviewFinding> findings = new ArrayList<>(ruleBasedReviewer.review(answer, mergedContext));
...
if (Boolean.TRUE.equals(mergedContext.get(ReviewAdvisorContext.ENABLE_LLM_JUDGE))) {
    List<ReviewFinding> judgeFindings = llmJudgeReviewer.review(...);
    findings.addAll(judgeFindings);
}
```

这里的取舍非常清晰：

- 规则评审永远执行
- Judge 评审按开关执行

### 代码块 3：命中阻断规则时改写答案

```java
if (blocking) {
    String fallbackAnswer = buildFallbackAnswer(findings, mergedContext);
    reviewResult = ReviewResult.rejected(fallbackAnswer, List.copyOf(findings), judgeSummary);
    return rewriteResponse(response, fallbackAnswer, reviewResult);
}
```

这是第八阶段最关键的一段。

为什么不是只把 `approved=false` 写到 context 就完了：

因为如果不改写答案，原始错误答案还是会继续流到上层。

所以必须：

```text
发现不合格
-> 立刻替换最终文本
-> 同时保留 ReviewResult 给内部观察
```

### 代码块 4：改写 `ChatClientResponse`

```java
AssistantMessage rewrittenAssistant = AssistantMessage.builder()
        .content(fallbackAnswer)
        .properties(original == null ? Map.of() : original.getMetadata())
        .toolCalls(original == null ? List.of() : original.getToolCalls())
        .build();
```

这里保留 `toolCalls` / metadata 的原因是：

- 我们改的是最终文本
- 不是抹掉整份响应结构

这让调试时还能看清原链路的结构痕迹。

---

## 文件 6：ReviewVerificationService.java + Controller.java

**位置**：

- `src/main/java/com/example/aiagent/springai/review/ReviewVerificationService.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewVerificationController.java`

**作用**：把门禁能力做成可独立验收的 HTTP API。

### 代码块 1：构造假的下游链路

```java
ChatClientResponse reviewed = reviewAdvisor.adviseCall(
        advisorRequest,
        new StaticAnswerChain(request.getAnswer())
);
```

为什么这里不是直接调真实模型：

- 这个接口目的是验证门禁，不是验证模型
- 所以用一个固定答案 stub 更容易稳定复现规则

### 代码块 2：为什么不用 `Map.of(...)`

```java
Map<String, Object> context = new LinkedHashMap<>();
...
```

这是一个很细但很实战的点。

因为调试接口里很多字段允许为空：

- `pendingToolName`
- `pendingConfirmMessage`
- `question`

`Map.of(...)` 遇到 `null` 会直接抛异常。

这个修复看起来小，但它体现了一个工程习惯：

```text
学习用 debug API 也要能容错，
否则反而阻碍调试。
```

---

## 文件 7：HybridRetrievalAdvisor.java

**位置**：`src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java`

第八阶段在这里不是重写 RAG，而是**补传事实**。

**关键代码块**：

```java
.context(ReviewAdvisorContext.CHAIN_TYPE, "rag")
.context(ReviewAdvisorContext.REQUIRE_REFERENCES, true)
.context(ReviewAdvisorContext.REFERENCES, toReferences(results))
.context(ReviewAdvisorContext.NO_CONTEXT, results.isEmpty())
.context(ReviewAdvisorContext.USER_QUESTION, question)
```

为什么这一步很关键：

- ReviewAdvisor 不应该自己再去查库
- 它只消费前置链路已经确定下来的事实

这体现的就是：

```text
RetrievalAdvisor 负责“查到了什么”
ReviewAdvisor 负责“基于这些事实判断能不能放行”
```

---

## 文件 8：SpringAiRagChatService.java

**位置**：`src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java`

这是第八阶段把门禁挂回真实主链路的入口。

### 代码块 1：调用时挂上 `ReviewAdvisor`

```java
.advisors(advisorSpec -> advisorSpec
        .param(ChatMemory.CONVERSATION_ID, conversationId)
        .param(SpringAiRagAdvisorContext.QUESTION, question)
        .param(SpringAiRagAdvisorContext.TOP_K, request.getTopK())
        .param(ReviewAdvisorContext.CHAIN_TYPE, "rag")
        .param(ReviewAdvisorContext.REQUIRE_REFERENCES, true)
        .param(ReviewAdvisorContext.USER_QUESTION, question)
        .param(ReviewAdvisorContext.ENABLE_LLM_JUDGE, request.isEnableLlmJudgeReview())
        .advisors(retrievalAdvisor))
.advisors(reviewAdvisor)
```

这里要看清两层：

1. `advisorSpec.param(...)`
   - 给本次调用塞上下文事实

2. `.advisors(reviewAdvisor)`
   - 把最终门禁真正挂进调用链

### 代码块 2：把 `ReviewResult` 转成业务响应字段

```java
Object reviewResult = clientResponse.context().get(ReviewAdvisor.REVIEW_RESULT);
if (reviewResult instanceof ReviewResult rr) {
    response.setReviewPassed(rr.approved());
    response.setReviewSummary(rr.findings().stream().map(ReviewFinding::message).toList());
}
```

为什么不把整个 `ReviewResult` 直接丢给前端：

- 对前端来说，最需要的是“通过没通过”和“摘要”
- 内部完整结构仍保留在 `context()` 里，供调试和评测用

这又体现了一次职责分层：

```text
内部可观测结构
!=
对外业务响应结构
```

---

## 文件 9：MetricsResult.java + EvaluationReport.java

**位置**：

- `src/main/java/com/example/aiagent/dto/MetricsResult.java`
- `src/main/java/com/example/aiagent/dto/EvaluationReport.java`

**作用**：让第八阶段的 answer 门禁结果进入评测报告。

### 代码块 1：单条样本新增字段

```java
private Boolean answerReviewPassed;
private String answerReviewSummary;
```

这表示：

- 检索层面可能命中了
- 但最终答案门禁未必通过

这是第八阶段比前面更进一层的地方。

### 代码块 2：整体指标新增字段

```java
private double answerPassRate;
```

意义：

```text
不是只看 topK 命中率，
还要看最终输出通过门禁的比例。
```

---

## 文件 10：EvaluationService.java

**位置**：`src/main/java/com/example/aiagent/service/evaluation/EvaluationService.java`

这是第八阶段和第五阶段评测体系真正接上的地方。

### 代码块 1：answer 维度不再是占位

```java
if (dims.isAnswer()) {
    enrichAnswerEvaluation(defaultResults, topK);
}
```

之前 `dimensions.answer` 只是概念字段；
现在它真的会执行。

### 代码块 2：真实调用 RAG 主链路做 answer 回归

```java
RagChatRequest request = new RagChatRequest();
request.setQuestion(result.getQuestion());
request.setTopK(topK);
request.setEnableLlmJudgeReview(false);

RagChatResponse response = springAiRagChatService.chat(request);
result.setAnswerReviewPassed(response.isReviewPassed());
```

为什么这里不重新实现规则：

因为 Evaluation 的职责是：

```text
验证生产链路
```

不是：

```text
复制一份平行逻辑再自己评自己
```

直接调 `SpringAiRagChatService` 才能证明：

- `ReviewAdvisor` 真挂进去了
- 主链路返回的 review 结果是真的

### 代码块 3：聚合 `answerPassRate`

```java
if (answerEvaluatedCount > 0) {
    m.setAnswerPassRate((double) answerPassCount / answerEvaluatedCount);
}
```

这一步把单条门禁结果提升成整体质量指标。

之后历史记录里还能看到：

```java
overallJson.put("answerPassRate", o.getAnswerPassRate());
```

说明不仅内存对象有，持久化结果里也有。

---

## 文件 11：RuleBasedReviewerTest.java + ReviewAdvisorTest.java

**位置**：

- `src/test/java/com/example/aiagent/springai/review/RuleBasedReviewerTest.java`
- `src/test/java/com/example/aiagent/springai/review/ReviewAdvisorTest.java`

**作用**：验证第八阶段新增规则和改写行为。

### 规则层测试

```java
assertThat(findings)
        .extracting(ReviewFinding::code)
        .contains("RAG_REFERENCE_MISSING");
```

这类测试是最纯粹的：

- 不依赖 Spring 容器
- 不依赖数据库
- 不依赖模型

适合把规则边界先卡死。

### Advisor 改写层测试

```java
assertThat(response.chatResponse().getResult().getOutput().getText())
        .contains("当前高风险动作还未完成确认");
```

这里验证的是：

```text
命中规则
-> 不是只打标记
-> 而是真的把最终文本改掉
```

---

## 4. 阶段总流程图

```text
POST /api/v2/review/verify
  -> ReviewVerificationController.verify()
  -> ReviewVerificationService.verify()
     -> 构造 ChatClientRequest(context=门禁事实)
     -> StaticAnswerChain(固定候选答案)
     -> ReviewAdvisor.adviseCall()
        -> RuleBasedReviewer.review()
        -> (可选) LlmJudgeReviewer.review()
        -> 命中规则?
           -> 是: 改写 AssistantMessage -> fallbackAnswer
           -> 否: 放行原答案
     -> 返回 approved / fallbackAnswer / findings

POST /api/v2/rag/chat
  -> SpringAiRagChatController.chat()
  -> SpringAiRagChatService.chat()
     -> MessageChatMemoryAdvisor
     -> HybridRetrievalAdvisor
        -> HybridSearchService.search()
        -> 注入 references / noContext / question 到 ReviewContext
     -> ReviewAdvisor
        -> 规则评审 / 可选 Judge
        -> 放行或改写答案
     -> 返回 answer + references + reviewPassed + reviewSummary

POST /api/evaluation/run
  -> EvaluationController.run()
  -> EvaluationService.runEvaluation()
     -> runRetrievalForItems()
     -> dims.answer?
        -> enrichAnswerEvaluation()
           -> SpringAiRagChatService.chat()
           -> 读取 reviewPassed / reviewSummary
     -> aggregate()
        -> answerPassRate
     -> persistRun()
```

---

## 5. 阅读完成自测题（带答案）

### 1. 为什么第八阶段要把 Reflection 做成 Advisor，而不是写在 Service 结尾？

答：因为它本质上是“模型响应后置增强”，和 Memory / RAG / Tool 一样属于 ChatClient 调用链上的可插拔能力。放进 Advisor 链更容易组合，也更符合 Spring AI 的抽象边界。

### 2. 为什么规则评审要先于 LLM-as-Judge？

答：规则评审更稳定、成本更低、可解释性更强，适合做第一道硬门槛。LLM Judge 更适合补语义层模糊判断，不适合替代确定性事实校验。

### 3. 为什么 `pending_action` 未确认时，“已发送通知”必须被规则直接拦下？

答：因为这是硬事实问题，不是主观质量问题。只要状态还没 confirm，就不能把动作当成已执行，不能交给 Judge 模型去“猜”。

### 4. 为什么门禁失败时要返回诚实兜底答案，而不是直接抛 500？

答：因为这不是系统故障，而是候选答案不可信。更合理的做法是降级成安全、诚实、可解释的回答，同时把失败原因留给内部调试和评测。

### 5. `HybridRetrievalAdvisor` 在第八阶段新增的主要职责是什么？

答：不是重写检索，而是把 `references`、`noContext`、`userQuestion` 这些事实透传给 `ReviewAdvisor`，让输出门禁基于真实链路事实判断。

### 6. 为什么 `EvaluationService` 不重新实现一套门禁规则，而是直接调 `SpringAiRagChatService`？

答：因为评测的目标是验证真实生产链路，而不是复制一份平行逻辑自测。直接调主链路才能证明 `ReviewAdvisor` 确实已经接上并生效。

### 7. `answerPassRate` 和 `hitRate` 的区别是什么？

答：`hitRate` 评估的是检索层面前 topK 有没有命中 ground truth；`answerPassRate` 评估的是最终回答是否通过输出门禁。前者看检索，后者看最终可放行质量。

### 8. 为什么 `/api/v2/review/verify` 要用一个固定答案 stub，而不是真调模型？

答：因为这个接口的目的是独立验证门禁能力。用固定答案更稳定、更容易复现规则命中场景，也更适合打断点学习 `ReviewAdvisor` 的行为。
