# Stage 12 意图识别与路由阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 2  
> 本阶段目标：用户消息入库后识别 intent、businessType、sentiment、riskLevel，并写回消息、会话和关联工单

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 新增 customer.intent 子包，和阶段 1 的 customer.service 基础域隔离。
2. 新增 IntentRouter 接口，定义“文本 -> 意图分析结果”的稳定契约。
3. 新增 RuleBasedIntentRouter，用规则覆盖退款、物流、投诉、预约、保险、SaaS、政务等场景。
4. 新增 IntentAnalysisService，实现纯文本分析和已入库消息分析写回。
5. 新增 IntentAnalysisController，提供 /api/v1/cs/intent 调试接口。
6. 改造 CustomerFoundationService，让创建会话和追加消息后自动触发意图识别写回。
7. 编译验证。
8. 临时使用 18081 端口启动项目并完成接口验证。
9. 停止 18081 临时测试进程，不影响用户本机 8081。
10. 补齐阶段总结、阅读指南，并同步主文档进度。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/intent/analyze-text` | 直接分析一段文本，不写数据库 |
| POST | `/api/v1/cs/intent/analyze-message` | 根据 messageId 分析已入库消息，并写回消息/会话/工单 |
| POST | `/api/v1/cs/foundation/conversations` | 创建会话后自动识别首条消息 |
| POST | `/api/v1/cs/foundation/messages` | 追加消息后自动识别新消息 |

---

## 2. 为什么要做

智能客服平台不能把所有用户输入都直接丢给某个业务 Workflow。

用户消息进入后，必须先判断：

```text
1. 用户到底要办什么事：退款、物流、投诉、预约、理赔、技术故障、政策咨询。
2. 当前情绪是否正常：NEUTRAL、NEGATIVE、ANGRY。
3. 是否有风险：NONE、LOW、MEDIUM、HIGH、CRITICAL。
4. 应该走哪里：自助服务、人工队列、升级队列。
```

不做意图识别的代价：

```text
1. 电商退款、工单分流、投诉升级、预约业务没有统一入口。
2. 高风险投诉可能被普通自助回复处理，造成客诉升级。
3. 会话列表无法按 currentIntent/riskLevel 筛选。
4. Copilot 和质检无法利用消息级 intentCode 做统计和复盘。
5. 后续 Agent Workflow 会被迫在每个流程里重复判断用户意图。
```

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 包结构 | `customer.intent` | 塞进 `CustomerFoundationService` | 分类策略和基础 CRUD 分离 |
| 第一版识别 | 规则优先 | 直接全量调用 LLM | 规则可解释、可测试、低成本，适合高风险硬拦截 |
| LLM 接入 | 先保留 `IntentRouter` 接口 | 现在就强依赖模型 | 避免阶段 2 被外部模型稳定性阻塞 |
| 写回范围 | message + conversation + existing ticket | 只返回接口结果 | 后续会话列表、工单分流、质检都需要数据库状态 |
| 自动触发 | 创建会话/追加消息后同步分析 | 只提供手动分析接口 | 接口返回后立刻能看到 `currentIntent/riskLevel` |
| 工单处理 | 只更新已有未关闭工单 | 自动创建/分配工单 | 建单和分配属于后续工单自动分流阶段 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/intent/IntentRouter.java` | 新增 | 定义意图识别稳定接口 |
| `src/main/java/com/example/aiagent/customer/intent/RuleBasedIntentRouter.java` | 新增 | 基于关键词规则识别 intent、情绪、风险和路由目标 |
| `src/main/java/com/example/aiagent/customer/intent/IntentRule.java` | 新增 | 封装单条意图规则 |
| `src/main/java/com/example/aiagent/customer/intent/IntentAnalysisService.java` | 新增 | 负责分析文本、分析消息并写回数据库 |
| `src/main/java/com/example/aiagent/customer/intent/IntentAnalysisController.java` | 新增 | 暴露 `/api/v1/cs/intent` 调试接口 |
| `src/main/java/com/example/aiagent/customer/intent/*Request.java` | 新增 | 意图分析请求 DTO |
| `src/main/java/com/example/aiagent/customer/intent/*Response.java` | 新增 | 意图分析响应 DTO |
| `src/main/java/com/example/aiagent/customer/service/CustomerFoundationService.java` | 修改 | 创建会话和追加消息后自动触发意图识别写回 |
| `docs/study-notes/stage-12-intent-routing-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-12-intent-routing-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 2 完成状态和下一步 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -q -DskipTests compile
```

结果：

```text
通过。
```

### 5.2 临时启动验证

命令：

```powershell
mvn spring-boot:run -D"spring-boot.run.arguments=--server.port=18081 --internal-api.base-url=http://127.0.0.1:18081 --mcp.client.servers[0].enabled=false"
```

结果：

```text
项目在 18081 启动成功。
测试结束后已停止 18081 进程 13084。
未停止用户本机占用 8081 的进程。
```

### 5.3 纯文本分析接口

请求：

```powershell
$body = @{ tenantId = 1; messageText = '物流三天没更新了，再不处理我就投诉到 12315' } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/intent/analyze-text' -ContentType 'application/json; charset=utf-8' -Body $body
```

结果摘要：

```text
intentCode = COMPLAINT
businessType = COMPLAINT
sentiment = ANGRY
riskLevel = HIGH
routeTarget = ESCALATION_QUEUE
shouldEscalate = true
matchedKeywords = 投诉, 12315
```

政务政策文本：

```text
messageText = 我想预约明天下午的政务窗口办理材料提交
intentCode = POLICY_CONSULT
businessType = GOVERNMENT
routeTarget = SELF_SERVICE
matchedKeywords = 材料, 办理, 政务, 窗口
```

SaaS 故障文本：

```text
messageText = 系统登录不了，接口一直 500，日志里都是超时
intentCode = TECH_SUPPORT
businessType = SAAS_IT
routeTarget = HUMAN_QUEUE
matchedKeywords = 登录不了, 超时, 500, 日志
```

### 5.4 自动写回链路

创建会话请求：

```powershell
$createBody = @{
  tenantId = 1
  customerId = 1
  channelType = 'WEB'
  firstMessage = '我要退货退款，这个商品质量太差了'
} | ConvertTo-Json -Compress

Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/foundation/conversations' -ContentType 'application/json; charset=utf-8' -Body $createBody
```

结果摘要：

```text
conversationId = 3502
currentIntent = REFUND
sentiment = NEGATIVE
riskLevel = MEDIUM
```

追加消息请求：

```powershell
$addBody = @{
  tenantId = 1
  conversationId = 3502
  senderType = 'CUSTOMER'
  senderId = 1
  contentText = '再不处理我就去 12315 投诉并曝光'
} | ConvertTo-Json -Compress

Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/foundation/messages' -ContentType 'application/json; charset=utf-8' -Body $addBody
```

结果摘要：

```text
messageId = 7004
intentCode = COMPLAINT
riskLevel = HIGH
```

查询会话详情：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/conversations/3502?tenantId=1&recentMessageLimit=5'
```

结果摘要：

```text
conversation.currentIntent = COMPLAINT
conversation.sentiment = ANGRY
conversation.riskLevel = HIGH
recentMessages[0].intentCode = COMPLAINT
recentMessages[0].riskLevel = HIGH
recentMessages[1].intentCode = REFUND
recentMessages[1].riskLevel = MEDIUM
```

### 5.5 手动分析已入库消息

请求：

```powershell
$manualBody = @{ tenantId = 1; messageId = 7004 } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/intent/analyze-message' -ContentType 'application/json; charset=utf-8' -Body $manualBody
```

结果摘要：

```text
messageId = 7004
conversationId = 3502
result.intentCode = COMPLAINT
result.riskLevel = HIGH
result.shouldEscalate = true
```

### 5.6 租户隔离反向测试

请求：

```powershell
$body = @{ tenantId = 2; messageId = 7004 } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/intent/analyze-message' -ContentType 'application/json; charset=utf-8' -Body $body
```

结果：

```text
HTTP 400
message = 消息不存在或不属于当前租户 messageId=7004
```

---

## 6. ★ 面试常问八股文题目

题目：

```text
智能客服系统里，为什么意图识别通常要采用“规则 + LLM”的双路方案，而不是直接全部交给大模型？
```

标准答案：

```text
1. 规则适合高风险、强确定性场景，例如投诉、监管、退款、理赔、辱骂、投诉威胁。
2. 规则可解释、可审计、可回放，命中关键词和路由原因可以直接展示。
3. LLM 适合语义泛化和复杂表达，但成本、延迟、稳定性和可控性不如规则。
4. 生产系统通常规则先行：命中硬规则直接处理；未命中或低置信度再交给 LLM 补充。
5. 识别结果不能只存在内存里，必须写回消息、会话、工单，供后续分流、质检、统计和审计使用。
```

本项目如何体现：

```text
1. IntentRouter 定义稳定接口，后续可以替换或组合 LLM 实现。
2. RuleBasedIntentRouter 先覆盖退款、物流、投诉、预约、保险、SaaS、政务等高频场景。
3. 投诉、12315、监管、曝光、起诉等关键词会直接提升 riskLevel 并路由到 ESCALATION_QUEUE。
4. IntentAnalysisService 会把结果写回 cs_message 和 cs_conversation。
5. CustomerFoundationService 在创建会话和追加消息后自动触发分析，保证业务状态实时更新。
```

加分点 / 深挖追问：

```text
1. 规则应支持租户级配置，不同行业、不同客户的风险词和路由策略不同。
2. 规则命中结果要保存 matchedKeywords、confidence、analysisVersion，便于回放和迭代。
3. LLM 结果要做 schema 校验和置信度兜底，不能直接相信模型自由文本。
4. 高风险意图应同步进入人工升级或主管队列，不能只在界面上标红。
5. 线上应统计规则命中率、未知意图率、人工改判率，用于持续优化分类体系。
```
