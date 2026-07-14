# Stage 12.5 Hybrid 意图识别升级阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 2.5  
> 本阶段目标：把阶段 12 的纯规则意图识别升级为“规则优先 + LLM 语义补充”的双路识别模块，并继续复用原有写回链路。

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 回看阶段 12 的 customer.intent 包，确认当前主链路只有 RuleBasedIntentRouter 一层。
2. 回看 docs/customer-service-agent-productization-plan.md，确认阶段 2 的目标本来就写了“规则 + LLM 双路识别”，代码尚未补齐。
3. 查 Spring AI 2.0 官方 Structured Output 文档，确认可用 ChatClient.call().entity(..., spec -> spec.validateSchema()) 做结构化分类。
4. 新增 CustomerIntentProperties，把 Hybrid 路由阈值、LLM 开关、泛化关键词等参数外化到 application.yml。
5. 新增 RuleIntentAnalysisSnapshot，让规则层除了最终结果外，还能把候选规则数和第一/第二名差距暴露给 Hybrid 层。
6. 修改 RuleBasedIntentRouter，新增 analyzeWithDiagnostics()，保留原 analyze() 契约不变。
7. 新增 LlmIntentRouter，基于 Spring AI Structured Output 输出 intentCode / businessType / sentiment / riskLevel / routeTarget / confidence / explanation。
8. 新增 HybridIntentRouter，作为 @Primary IntentRouter 注入主链路，负责“先跑规则、再决定是否调 LLM、最后保守合并风险和路由”。
9. 修改 IntentAnalysisService，把 metadata.analysisVersion 升级为 stage-12.5-hybrid-v1。
10. 新增 HybridIntentRouterTest，覆盖规则直通、UNKNOWN 走 LLM、冲突修正、LLM 失败回退、LLM 仍 UNKNOWN 回退 5 个场景。
11. 运行编译、单测和 18081 端口接口烟测。
12. 补齐阶段总结、代码阅读指南，并同步产品化计划文档。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/intent/analyze-text` | 走新的 HybridIntentRouter，返回规则直通 / LLM 确认 / LLM 改写 / 规则回退结果 |
| POST | `/api/v1/cs/intent/analyze-message` | 仍复用原写回链路，把 Hybrid 分类结果写回消息、会话和关联工单 |

---

## 2. 为什么要做

阶段 12 的纯规则实现已经能跑，但它存在三个明显上限：

```text
1. 关键词强依赖：
   “材料”“流程”“通知”“异常”这类泛化词很容易把政策、理赔、售后、预约混在一起。

2. 多意图冲突时只能硬排序：
   “物流三天没更新，再不处理我就投诉到12315”
   规则层会把 COMPLAINT 排在 LOGISTICS 前面，但业务主诉其实是物流异常。

3. 主意图和风险纠缠在一起：
   用户一边问退款，一边带投诉威胁时，系统更需要“REFUND + HIGH 风险升级”，
   而不是简单把主意图全改成 COMPLAINT。
```

如果不补这一层：

```text
1. 后续 agent/chat、tool calling、graph 的入口意图仍然偏硬规则，复杂自然语言会被早早路由错。
2. 电商售后、投诉升级、政策问答这些真实复合句场景，主诉求和风险难以分开讲清楚。
3. 项目在面试里只能讲“我做了规则路由”，讲不出“我如何把 Structured Output、后端校验、失败降级、保守合并做成工程化模块”。
```

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 总体架构 | `RuleBasedIntentRouter + LlmIntentRouter + HybridIntentRouter` 三层拆分 | 把 LLM 逻辑直接塞进 `RuleBasedIntentRouter` | 规则层、语义层、编排层职责不同，拆开后更易 debug、替换和面试讲解 |
| 主入口 Bean | `HybridIntentRouter` 标记 `@Primary` | 让各 Service 自己决定调哪一层 | 主链路必须只认一个稳定入口，避免不同入口使用不同策略 |
| 规则层增强方式 | 复用原规则，新增 `analyzeWithDiagnostics()` | 重写规则层返回结构 | 保持阶段 12 原接口兼容，避免影响既有调用方 |
| LLM 输出方式 | Spring AI `ChatClient.call().entity(..., validateSchema())` | 手写 RestClient + JSON repair | 2.0 已有官方结构化输出能力，正好适合这个学习点 |
| LLM 输出约束 | record + enum schema + 后端二次规范化 | 全部使用 String | enum 能让 schema 自动约束标签集合，减少模型输出野值 |
| LLM 使用时机 | UNKNOWN / 强制意图 / 泛化词弱命中 / 多规则冲突 时再调 | 所有流量全量调 LLM | 保留规则层的低延迟、可解释性和故障兜底 |
| 风险合并 | 主意图可让 LLM 改写，但风险/route/shouldEscalate 取更保守一侧 | 完全信 LLM 最终结果 | 避免模型把规则识别出的高风险降级 |
| LLM 失败策略 | 回退规则结果，不让接口 500 | 直接抛错 | 意图识别可以“不够聪明”，但不能因为模型抖动阻断主业务 |
| Structured Output 选项 | 默认 `validateSchema()`，`useProviderStructuredOutput()` 可配置但默认关 | 默认强开 provider-native | 本地 OpenAI-compatible 服务未必完整支持 provider schema 参数，先走更稳的响应侧校验 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/intent/CustomerIntentProperties.java` | 新增 | 外化 Hybrid 路由阈值、LLM 开关和 structured output 配置 |
| `src/main/java/com/example/aiagent/customer/intent/RuleIntentAnalysisSnapshot.java` | 新增 | 承载规则层候选数和关键词命中差距等诊断信息 |
| `src/main/java/com/example/aiagent/customer/intent/LlmIntentRouter.java` | 新增 | 用 Spring AI Structured Output 做第二层语义分类 |
| `src/main/java/com/example/aiagent/customer/intent/HybridIntentRouter.java` | 新增 | 规则优先 + LLM 补充的主路由器，保守合并风险和路由 |
| `src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java` | 修改 | 新增 analyzeWithDiagnostics()，保留旧 analyze() 契约 |
| `src/main/java/com/example/aiagent/customer/intent/IntentRouter.java` | 修改 | 更新接口注释，明确当前已支持 Rule / LLM / Hybrid 三层 |
| `src/main/java/com/example/aiagent/customer/intent/IntentAnalysisController.java` | 修改 | 更新注释，说明当前入口走双路识别 |
| `src/main/java/com/example/aiagent/customer/intent/IntentAnalysisService.java` | 修改 | metadata.analysisVersion 升级为 stage-12.5-hybrid-v1 |
| `src/main/resources/application.yml` | 修改 | 新增 `customer.intent.*` 配置块 |
| `src/test/java/com/example/aiagent/customer/intent/HybridIntentRouterTest.java` | 新增 | 覆盖 5 个 Hybrid 决策场景 |
| `docs/study-notes/stage-12.5-intent-hybrid-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-12.5-intent-hybrid-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 2.5 完成状态和当前意图模块能力 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

结果摘要：

```text
[INFO] BUILD SUCCESS
[INFO] Total time:  2.853 s
[INFO] Finished at: 2026-07-05T21:07:06+08:00
```

### 5.2 单测验证

命令：

```powershell
mvn "-Dtest=HybridIntentRouterTest" test
```

结果摘要：

```text
[INFO] Running com.example.aiagent.customer.intent.HybridIntentRouterTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

### 5.3 GLM 4.7 远端凭证探测

目的：

```text
用户当前说明已切到 GLM 4.7，所以先验证当前 shell 下的远端凭证是否可用。
```

命令：

```powershell
$apiKey = $env:OPENAI_API_KEY
$body = @{
  model = 'glm-4.7'
  messages = @(@{ role = 'user'; content = '只回复 ok' })
  temperature = 0.1
} | ConvertTo-Json -Depth 6

Invoke-WebRequest -Method Post `
  -Uri 'https://open.bigmodel.cn/api/paas/v4/chat/completions' `
  -Headers @{ Authorization = "Bearer $apiKey" } `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body
```

结果：

```text
FAILED
{"error":{"code":"401","message":"令牌已过期或验证不正确"}}
```

结论：

```text
当前 shell 下没有可直接用于 GLM 4.7 的有效凭证。
因此本阶段真实接口烟测继续使用项目默认的 OpenAI-compatible 本地端点完成。
代码本身不绑定 Qwen / GLM，只依赖 spring.ai.openai.* 指向的兼容接口。
```

### 5.4 临时启动烟测

命令：

```powershell
$env:SERVER_PORT='18081'
$env:INTERNAL_API_BASE_URL='http://127.0.0.1:18081'
$env:MCP_CLIENT_SERVERS_0_ENABLED='false'
Start-Process -FilePath 'mvn.cmd' -ArgumentList 'spring-boot:run' -WorkingDirectory '.' -RedirectStandardOutput 'logs/stage-12.5-intent-app.out.log' -RedirectStandardError 'logs/stage-12.5-intent-app.err.log' -WindowStyle Hidden -PassThru
```

结果摘要：

```text
项目在 18081 成功启动。
测试结束后已停止 Java 进程 PID 11220。
```

### 5.5 规则直通场景

接口：http://localhost:18081/api/v1/cs/intent/analyze-text

body：

```json
{
  "tenantId": 1,
  "messageText": "我要退款退货"
}
```

真实结果：

```json
{
  "intentCode": "REFUND",
  "businessType": "RETAIL",
  "sentiment": "NEUTRAL",
  "riskLevel": "NONE",
  "routeTarget": "HUMAN_QUEUE",
  "shouldEscalate": false,
  "confidence": 0.91,
  "matchedKeywords": ["退款", "退货"],
  "analysisSource": "HYBRID_RULE_ACCEPTED",
  "explanation": "Hybrid 直接接受规则结果：命中意图 REFUND，关键词=[退款, 退货]，风险=NONE，升级=false"
}
```

### 5.6 LLM 确认场景（泛化词“材料”）

接口：http://localhost:18081/api/v1/cs/intent/analyze-text

body：

```json
{
  "tenantId": 1,
  "messageText": "质量问题退货需要什么材料"
}
```

真实结果：

```json
{
  "intentCode": "REFUND",
  "businessType": "RETAIL",
  "sentiment": "NEUTRAL",
  "riskLevel": "NONE",
  "routeTarget": "HUMAN_QUEUE",
  "shouldEscalate": false,
  "confidence": 0.95,
  "matchedKeywords": ["退货", "质量问题", "材料"],
  "analysisSource": "HYBRID_LLM_CONFIRMED",
  "explanation": "规则候选=[REFUND, INSURANCE_CLAIM, POLICY_CONSULT]，规则主结果=REFUND，LLM 主结果=REFUND，最终风险=NONE，升级=false；规则解释：命中意图 REFUND，关键词=[退货, 质量问题]，风险=NONE，升级=false；LLM 解释：用户询问退货所需材料，属于典型的售后退款/退货咨询场景。"
}
```

### 5.7 LLM 改写主意图，但保留高风险升级

接口：http://localhost:18081/api/v1/cs/intent/analyze-text

body：

```json
{
  "tenantId": 1,
  "messageText": "物流三天没更新，再不处理我就投诉到12315"
}
```

真实结果：

```json
{
  "intentCode": "LOGISTICS",
  "businessType": "RETAIL",
  "sentiment": "ANGRY",
  "riskLevel": "HIGH",
  "routeTarget": "ESCALATION_QUEUE",
  "shouldEscalate": true,
  "confidence": 0.95,
  "matchedKeywords": ["投诉", "12315", "物流", "三天没更新"],
  "analysisSource": "HYBRID_LLM_OVERRIDE",
  "explanation": "规则候选=[COMPLAINT, LOGISTICS]，规则主结果=COMPLAINT，LLM 主结果=LOGISTICS，最终风险=HIGH，升级=true；规则解释：命中意图 COMPLAINT，关键词=[投诉, 12315]，风险=HIGH，升级=true；LLM 解释：用户主诉为物流更新问题，属于业务咨询/处理范畴。虽然包含投诉威胁，但根据原则2，intentCode优先识别业务主诉求LOGISTICS。由于存在12315投诉威胁，风险等级升高，路由至升级队列。"
}
```

---

## 6. ★ 一道面试常问八股文题目

题目：

```text
为什么生产客服系统里的意图识别通常要做“规则优先 + LLM 补充”，而不是直接全量交给大模型？
```

标准答案：

```text
1. 规则层适合高风险和强确定性场景，优点是快、稳、可解释、可回放。
2. LLM 适合处理自然语言变体、主诉求识别、多意图冲突和泛化表达。
3. 全量交给 LLM 会带来成本、时延、可控性和故障降级问题。
4. 生产做法通常是规则先行：高置信命中直接返回；UNKNOWN、弱命中、冲突命中再交给 LLM。
5. 最终结果不能直接信模型，后端还要做 schema 校验、字段规范化、风险保守合并和失败回退。
```

本项目如何体现：

```text
1. RuleBasedIntentRouter 保留阶段 12 的规则层，实现高频硬规则和写回兼容。
2. LlmIntentRouter 基于 Spring AI Structured Output 输出固定 record，不走自由文本 JSON。
3. HybridIntentRouter 负责“规则够稳就直通，不稳再调 LLM”。
4. HybridIntentRouter 不会让 LLM 把规则识别出的 HIGH/CRITICAL 风险降掉。
5. LLM 调用失败时，系统直接回退规则结果，不让 analyze-text / analyze-message 接口 500。
```

加分点 / 深挖追问：

```text
1. Spring AI 2.0 的 .entity(..., spec -> spec.validateSchema()) 解决了“模型输出结构化对象”问题，但不等于后端就不用再做业务规范化。
2. 如果本地 OpenAI-compatible 服务不支持 provider-native schema，仍然可以只开 validateSchema()，先做响应侧自纠错。
3. 主意图和风险要分开看：退款 + 投诉威胁，最终更合理的是 REFUND + HIGH risk，而不是一刀切成 COMPLAINT。
4. 规则层要继续保留，因为它既是安全兜底，也是模型故障时的降级通道。
```
