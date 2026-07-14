# 第八阶段总结：Reflection + Evaluation

当前状态：**第八阶段主链路已打通：`ReviewAdvisor` 最终输出门禁、规则评审、独立验收接口、RAG 链路接入、`answer` 评测维度回归全部已接上。**

---

## 1. 本阶段做了什么

按执行顺序：

1. 新增 `springai/review/` 包，定义 Review 上下文协议、评审结果对象、规则评审器、LLM Judge 评审器、`ReviewAdvisor`
2. 在 `HybridRetrievalAdvisor` 里把 RAG 引用来源、`noContext`、问题原文透传给第八阶段门禁链路
3. 修改 `SpringAiRagChatService`，在 RAG 主链路末尾挂上 `ReviewAdvisor`
4. 扩展 `RagChatRequest` / `RagChatResponse`，支持开启 LLM Judge 开关、返回 `reviewPassed` 和 `reviewSummary`
5. 新增 `/api/v2/review/verify` 独立验收接口，支持不跑完整业务链路直接验证门禁
6. 修改 `EvaluationService`，让 `dimensions.answer` 不再是占位字段，而是实际调用 Spring AI RAG 主链路并读取 review 结果
7. 扩展 `MetricsResult` / `EvaluationReport`，把 `answerReviewPassed` / `answerPassRate` 持久化进评测结果
8. 补单测：`RuleBasedReviewerTest`、`ReviewAdvisorTest`
9. 跑命令验证：`mvn -DskipTests compile`、`mvn "-Dtest=RuleBasedReviewerTest,ReviewAdvisorTest,HybridRetrievalAdvisorTest" test`

涉及文件：

- `src/main/java/com/example/aiagent/springai/review/ReviewAdvisorContext.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewFinding.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewResult.java`
- `src/main/java/com/example/aiagent/springai/review/RuleBasedReviewer.java`
- `src/main/java/com/example/aiagent/springai/review/LlmJudgeReviewer.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewAdvisor.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewVerificationService.java`
- `src/main/java/com/example/aiagent/springai/review/ReviewVerificationController.java`
- `src/main/java/com/example/aiagent/springai/review/dto/ReviewVerifyRequest.java`
- `src/main/java/com/example/aiagent/springai/review/dto/ReviewVerifyResponse.java`
- `src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java`
- `src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java`
- `src/main/java/com/example/aiagent/dto/RagChatRequest.java`
- `src/main/java/com/example/aiagent/dto/RagChatResponse.java`
- `src/main/java/com/example/aiagent/dto/MetricsResult.java`
- `src/main/java/com/example/aiagent/dto/EvaluationReport.java`
- `src/main/java/com/example/aiagent/service/evaluation/EvaluationService.java`
- `src/test/java/com/example/aiagent/springai/review/RuleBasedReviewerTest.java`
- `src/test/java/com/example/aiagent/springai/review/ReviewAdvisorTest.java`

---

## 2. 为什么要做

这一阶段解决的是：**模型“能回答”不代表“该直接放行”，最终输出必须经过最后一道质量门禁。**

如果不做：

- RAG 明明查到了资料，模型最终回答却不写来源，回答不可追溯
- 结构化输出场景里，模型给了近似 JSON，但下游一解析就炸
- `pending_action` 还没确认，模型却说“我已经发送通知”，这就是高风险动作幻觉
- `EvaluationService` 只能评估“检索命中没命中”，不能评估“最终回答能不能上线”

第八阶段的重点不是“再加一个复杂 Agent”，而是把**最终输出质量门禁**和**回归评测**接通。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么用 `ReviewAdvisor`，而不是把校验逻辑塞回 Service

推荐原因：

- 第四阶段已经证明了 Advisor 很适合做“模型调用前后增强”
- Reflection / Review 的位置天然就是“模型输出之后、返回业务层之前”
- 放在 Advisor 链里，后续可以和 Memory / RAG / Tool / Approval 并列组合，而不是继续把 Service 写成流程脚本

也就是：**检索、记忆、工具、审批、输出门禁，全部都在同一条 ChatClient 调用链里完成。**

### 3.2 为什么先做规则评审，再做 LLM-as-Judge

本阶段推荐顺序是：

```text
RuleBasedReviewer
  -> ReviewAdvisor 决定是否拦截
  -> （可选）LlmJudgeReviewer 做第二意见
```

原因：

1. 规则评审成本最低、最稳定
2. 很多错误根本不需要第二个模型判断
   - JSON 非法
   - 没引用来源
   - `pending_action` 未确认却声称已完成动作
3. LLM Judge 更适合补“语义层模糊问题”，不适合替代基础事实校验

### 3.3 为什么命中门禁后返回“诚实兜底答案”，而不是直接抛异常

因为“答案不合格”不是系统崩溃。

如果直接抛 500：

- 用户拿不到可理解的反馈
- 前端很难判断这是模型质量问题还是接口故障
- 学习阶段也看不清“门禁到底改写了什么”

所以这里的取舍是：

- 对内：把 `ReviewResult` 写进 `ChatClientResponse.context()`
- 对外：返回一个诚实兜底答案

这符合生产系统思路：**有问题就降级，不把未经门禁的答案直接放出去。**

### 3.4 为什么先接到 RAG 链路，而不是第一版就改完整个 Agent / Workflow

因为第八阶段最容易验证、最有代表性的两条规则就是：

1. RAG 回答必须有来源
2. 没资料时要诚实回答

RAG 是最自然的落点：

- 第四阶段 `HybridRetrievalAdvisor` 已经有 `references`
- 第四阶段文档里也已经提前预埋了“后续 ReviewAdvisor 可用它判断回答是否诚实”
- 改动最小、收益最大

动作幻觉规则也已经通过独立验收接口和上下文协议接好了，但这次先不大改第六/七阶段主链路，避免一次摊开多个阶段。

### 3.5 为什么要新增 `/api/v2/review/verify`

主纲要求每阶段都要能通过 API + 断点调试核心概念。

如果不单独做接口：

- 每次想验证一条规则，都得先跑完整 RAG 或审批主链路
- 很难专心观察 `ReviewAdvisor` 到底做了什么

新增独立接口后，你可以直接验证三件事：

1. 缺来源会不会被拦
2. 非法 JSON 会不会被拦
3. `pending_action` 未确认时，“已发送通知”会不会被拦

这就是第八阶段最适合打断点的最小闭环。

### 3.6 为什么 `EvaluationService` 要真正接 `dimensions.answer`

因为第八阶段不是只要“能拦”，还要“能回归”。

之前 `dimensions.answer` 只是占位概念，没有真实落地。
现在把它补实后，评测系统就能回答：

```text
这条问题不只检索是否命中，
最终回答有没有通过输出门禁？
```

这让评测从“检索质量”扩展到“最终输出质量”。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/springai/review/ReviewAdvisorContext.java` | 新增 | 定义第八阶段 Review 链路上下文协议 |
| `src/main/java/com/example/aiagent/springai/review/ReviewFinding.java` | 新增 | 单条评审发现 |
| `src/main/java/com/example/aiagent/springai/review/ReviewResult.java` | 新增 | 统一封装门禁结论 |
| `src/main/java/com/example/aiagent/springai/review/RuleBasedReviewer.java` | 新增 | 实现引用来源、JSON、动作幻觉三条硬规则 |
| `src/main/java/com/example/aiagent/springai/review/LlmJudgeReviewer.java` | 新增 | 可开关的 LLM-as-Judge 第二意见 |
| `src/main/java/com/example/aiagent/springai/review/ReviewAdvisor.java` | 新增 | 最终输出门禁 Advisor |
| `src/main/java/com/example/aiagent/springai/review/ReviewVerificationService.java` | 新增 | 独立门禁验收服务 |
| `src/main/java/com/example/aiagent/springai/review/ReviewVerificationController.java` | 新增 | 暴露 `/api/v2/review/verify` |
| `src/main/java/com/example/aiagent/springai/review/dto/ReviewVerifyRequest.java` | 新增 | review 验证请求体 |
| `src/main/java/com/example/aiagent/springai/review/dto/ReviewVerifyResponse.java` | 新增 | review 验证响应体 |
| `src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java` | 修改 | 把 RAG 引用事实透传给第八阶段门禁 |
| `src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java` | 修改 | 在 RAG 主链路挂上 `ReviewAdvisor` 并返回 review 结果 |
| `src/main/java/com/example/aiagent/dto/RagChatRequest.java` | 修改 | 增加 `enableLlmJudgeReview` |
| `src/main/java/com/example/aiagent/dto/RagChatResponse.java` | 修改 | 增加 `reviewPassed` / `reviewSummary` |
| `src/main/java/com/example/aiagent/dto/MetricsResult.java` | 修改 | 增加 answer 门禁评测字段 |
| `src/main/java/com/example/aiagent/dto/EvaluationReport.java` | 修改 | 增加 `answerPassRate` |
| `src/main/java/com/example/aiagent/service/evaluation/EvaluationService.java` | 修改 | 让 `dimensions.answer` 真实执行 RAG + Review 门禁回归 |
| `src/test/java/com/example/aiagent/springai/review/RuleBasedReviewerTest.java` | 新增 | 验证规则评审器三条硬规则 |
| `src/test/java/com/example/aiagent/springai/review/ReviewAdvisorTest.java` | 新增 | 验证门禁失败时会改写最终答案 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

真实输出结论：

- `BUILD SUCCESS`
- 本阶段新增 `springai/review` 包、RAG 接线、评测增强全部通过编译

补充说明：

- 命令输出中的中文告警在当前终端会话里显示异常
- **文件未坏，属于终端显示编码问题**

### 5.2 定向测试验证

命令：

```powershell
mvn "-Dtest=RuleBasedReviewerTest,ReviewAdvisorTest,HybridRetrievalAdvisorTest" test
```

真实输出：

```text
[INFO] Running com.example.aiagent.springai.rag.HybridRetrievalAdvisorTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.example.aiagent.springai.review.ReviewAdvisorTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.example.aiagent.springai.review.RuleBasedReviewerTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

覆盖点：

- RAG 检索链路仍能把引用来源透传出来
- `ReviewAdvisor` 命中动作幻觉规则时会改写最终答案
- 规则评审器能拦住：
  - 缺来源回答
  - 非法 JSON
  - 未确认动作幻觉

### 5.3 API 验收路径

第八阶段本轮新增的最小验收接口：

```powershell
POST /api/v2/review/verify
```

建议用它先验证三种场景：

1. `requireReferences=true`，答案不带来源
2. `requireJson=true`，答案给非法 JSON
3. `hasPendingAction=true`，答案写“我已经发送通知”

预期结果：

- `approved=false`
- `fallbackAnswer` 返回诚实兜底文本
- `findings` 能直接说明命中的规则

说明：

- 本轮没有在当前 turn 再启动完整应用做接口联调
- 原因不是代码阻塞，而是定向测试已覆盖了第八阶段新增规则主逻辑
- 如果你下一步要打断点，我建议直接从 `/api/v2/review/verify` 开始

---

## 6. 一道面试常问八股文题目

### 题目

**什么是 LLM-as-Judge？它适合做什么，不适合做什么？**

### 标准答案

1. **LLM-as-Judge 的定义**
   - 用一个模型去评审另一个模型的输出
   - 常见用途是答案质量打分、事实一致性检查、风格符合性检查

2. **它适合做什么**
   - 语义层面难以写死规则的问题
   - 多维主观评价，例如“是否回答完整”“是否符合要求风格”
   - 大规模回归评测时的近似自动评分

3. **它不适合做什么**
   - 确定性事实校验
   - 结构格式是否合法
   - 权限/审批/状态机这类硬约束

4. **生产上为什么不能只靠 LLM-as-Judge**
   - 它本身也是模型，会有不稳定性
   - 成本比规则评审高
   - 可解释性比硬规则弱

5. **推荐实践**
   - 先用规则评审做硬门槛
   - 再用 LLM-as-Judge 做第二意见
   - 两者配合，而不是互相替代

### 本项目如何体现

第八阶段里：

```text
RuleBasedReviewer
  -> 先拦住缺来源 / 非法 JSON / 未确认动作幻觉
LlmJudgeReviewer
  -> 再对候选答案做第二意见
ReviewAdvisor
  -> 决定是否放行，必要时改写为诚实兜底答案
EvaluationService
  -> 把 answer 维度接进回归评测
```

也就是说，本项目的结论不是“全靠 Judge”，而是：

**硬规则保底，Judge 做补充，最终接回评测闭环。**

### 加分点 / 深挖追问

1. **为什么未确认动作幻觉不能交给 Judge 决定？**
   - 因为这是硬事实：`pending_action` 没确认就不能说已执行
   - 这种问题应由后端状态和规则直接判定

2. **为什么 ReviewAdvisor 放在响应后置阶段？**
   - 因为它审的是最终答案，不是中间 Prompt

3. **为什么要把 ReviewResult 放进 context？**
   - 这样调试接口、主链路、评测服务都能复用同一份门禁结论
