# 阶段 25 总结：生产级 Token Budget 治理

> 主题：把“模型能调用”升级为“模型调用可控、可观测、可解释”。
> 完成时间：2026-07-10

---

## 1. 本阶段做了什么

```text
1. 新增 llm.token-budget 配置，分离模型物理 Context Window 与应用业务预算。
2. 新增 TokenEstimator、TokenBudgetManager、TokenUsageRecorder：调用模型前预检，调用后记录 usage。
3. 用 ChatClientBuilderCustomizer 全局挂载 TokenBudgetAdvisor，覆盖 Spring AI ChatClient 调用。
4. 为手写 Chat / RAG / Tool Calling / Context QA / Structured Output 追加 max_tokens、预检和 usage 记录。
5. 为手写 ReAct 和 Spring AI ReAct 增加单轮预检与单次 Run 累计预算，超限以 TOKEN_BUDGET_EXCEEDED 收尾。
6. 将查询改写的旧 64 Token 拆成 rewrite=128、decompress=192、decompose=256。
7. 新增 TokenBudgetManagerTest，并适配两个 ReAct Executor 单测。
```

## 2. 为什么要做

`max_tokens` 只能限制**一次输出**，解决不了输入历史、RAG 文档、Tool Schema 和 Tool Result 不断累积的问题。仅靠模型的 1M Context Window，会造成三个生产风险：

- 请求在供应商侧才 context overflow，调用方拿到的只是不可操作的 400；
- Agent 多轮工具调用把成本和延迟放大，`maxIterations` 只能限制轮数，不能限制每轮大小；
- 没有 usage 指标，无法按链路发现成本异常或制定告警阈值。

因此本阶段把“模型物理能力”与“应用愿意花多少”拆开。默认业务预算是 **16K 输入 + 2K 输出预留 + 1K 安全边际**；GLM-5.2 的 1M 只作为硬物理窗口，不代表每个请求都应使用它。

## 3. 这么做的原因（设计取舍）

### 预算公式

```text
effectiveInputBudget = min(
    maxInputTokens,
    modelContextWindowTokens - reservedOutputTokens - safetyMarginTokens
)
```

- 选择“调用前拒绝（HTTP 413）”而非静默截断：不能任意删除 Tool Call/Tool Response 的配对消息，也不能悄悄删掉用户事实。
- 没有接入 GLM 专用 tokenizer 前，使用中文/英文/符号加权的保守估算，并乘 `estimate-safety-ratio=1.15`；真实 Provider `usage` 到达后优先记录真实值。
- 工具 Schema 按每个 160 Token 预留。工具定义每轮都会随 Agent 请求发送，漏算会造成预算假象。
- `max-output-tokens=2048` 适合普通客服 Chat、RAG 和 Agent 最终回答；任务型子链路分别配置，避免所有模型调用共用同一数值。
- 查询改写的 64 Token：对“只改写一句”有时够用，但 reasoning 模型可能先消耗 token，且 query decomposition 要输出多个子问题。因此调整为：`rewrite=128`、`decompress=192`、`decompose=256`。这不是主回答预算，不能用它替代 2048。

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `config/TokenBudgetProperties.java` | 新增 | 声明窗口、输入、输出、Agent Run 等预算配置 |
| `token/TokenEstimator.java` | 新增 | 无官方 tokenizer 时的保守估算器 |
| `token/TokenBudgetSnapshot.java` | 新增 | 记录一次预算计算结果 |
| `token/TokenBudgetManager.java` | 新增 | 手写请求/Spring AI Prompt 的统一预检门禁 |
| `token/TokenUsageRecorder.java` | 新增 | 将真实 usage 或估算值写入 Micrometer Counter |
| `token/TokenBudgetAdvisor.java` | 新增 | Spring AI ChatClient 的全局预检与 usage 记录 |
| `config/TokenBudgetChatClientConfiguration.java` | 新增 | 通过 `ChatClientBuilderCustomizer` 装配 Advisor |
| `config/ChatModelProperties.java` | 修改 | 新增统一 `maxOutputTokens` |
| `application.yml` | 修改 | 新增生产默认预算和不同改写策略的输出上限 |
| `service/ChatService.java` | 修改 | 手写普通 Chat 的预检、输出上限和 usage |
| `service/RagChatService.java` | 修改 | RAG 最终 Prompt 的预检、输出上限和 usage |
| `service/ToolCallingChatService.java` | 修改 | 工具 Schema 预留、预检、输出上限和 usage |
| `service/ContextQaService.java` | 修改 | 防止演示 Context QA 绕过治理 |
| `service/StructuredOutputService.java` | 修改 | JSON 重试每次独立预检，避免成本放大 |
| `agent/AgentExecutor.java` | 修改 | 手写 ReAct 的累计 Run Token 安全阀 |
| `springai/agent/SpringAiReActExecutor.java` | 修改 | 显式 ChatModel 路径的同等安全阀 |
| `customer/rag/.../CustomerRagQueryRewriteProperties.java` | 修改 | 按改写策略设置 128/192/256 输出预算 |
| `customer/rag/.../QueryRewriteClient.java` | 修改 | 根据策略发送对应 `max_tokens` |
| `TokenBudgetManagerTest.java` | 新增 | 验证超预算 413 与工具 Schema 预留 |

## 5. 验收结果

```powershell
mvn test
```

真实输出：

```text
Tests run: 112, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

额外定向验证：

```powershell
mvn "-Dtest=TokenBudgetManagerTest,AgentExecutorTest,SpringAiReActExecutorTest" test
```

```text
Tests run: 17, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

说明：上面的 Maven 回归不使用真实 GLM Key，因此只覆盖预算门禁、Agent 收尾和编译回归；供应商侧 usage 联调结果见下一节。

### 真实 GLM 协议验证（2026-07-10）

已使用本地 profile 中的真实凭证，对 `https://api.z.ai/api/coding/paas/v4/chat/completions` 的
`glm-4.5-flash` 发起最小请求；API Key 和模型回答均未写入终端或文档。

| 探针 `max_tokens` | HTTP | `finish_reason` | prompt | completion | total | 结论 |
|---:|---:|---|---:|---:|---:|---|
| 128 | 200 | 未记录 | 8 | 128 | 136 | 顶层 `usage` 存在 |
| 64 | 200 | `length` | 10 | 64 | 74 | 输出达到上限，最终 content 长度为 0 |

真实 `usage` 字段为：`completion_tokens`、`completion_tokens_details`、`prompt_tokens`、
`prompt_tokens_details`、`total_tokens`。现有 `TokenUsageRecorder` 读取前三个基础计数字段，
额外 detail 字段会被安全忽略；新增 `TokenUsageRecorderTest` 已把这个真实协议形态固化为回归测试。

可复跑命令（不会打印 Key 或模型回答）：

```powershell
.\scripts\verify-glm-usage.ps1 -MaxTokens 128
.\scripts\verify-glm-usage.ps1 -MaxTokens 64
```

## 6. ★ 面试八股文

### 题目：生产环境中，你如何控制 LLM Token 用量？

**标准答案**：不能只设置 `max_tokens`，要按“输入、输出、单次任务、观测”四层治理。

1. **输入预算**：在请求模型前计算 system prompt、历史消息、RAG 上下文、Tool Schema、Tool Result 的 Token；超出业务预算时压缩、摘要、裁剪检索结果或直接拒绝。
2. **输出预算**：按业务类型设置 `max_tokens`。普通问答和 RAG 使用较大但有限的上限，分类、改写、重排等短任务使用更小的独立上限。
3. **Agent Run 预算**：除 `maxIterations` 外，累计每轮的实际 `usage.total_tokens`；Provider 未返回 usage 时按“输入估算 + 输出预留”保守累计，超限以明确 stopReason 结束。
4. **观测与告警**：记录 prompt/completion/total tokens、超预算拒绝次数、按 operation 聚合的成本。标签不能放用户 ID 或完整 Prompt，避免高基数和泄露隐私。
5. **优先级**：真实 Provider usage 优先于本地估算；本地 tokenizer 或估算只负责调用前的安全门禁。

**本项目如何体现**：

- `TokenBudgetManager` 在真正 HTTP/ChatModel 调用前执行预检，超限返回 413；
- `TokenBudgetAdvisor` 自动覆盖 Spring AI `ChatClient`；手写 HTTP 与显式 ReAct 另外显式接入；
- 主路径 `max-output-tokens=2048`，查询改写按 128/192/256 分级；
- 两个 ReAct Executor 都会返回 `TOKEN_BUDGET_EXCEEDED`，而不是无限循环；
- Micrometer 指标：`ai.token.budget.rejected`、`ai.token.usage.input`、`ai.token.usage.output`、`ai.token.usage.total`、`ai.token.usage.estimated.input`。

**加分点 / 深挖追问**：

- 不能把模型的 1M Context Window 直接设为应用预算；那只是物理极限，生产还要考虑成本、P99 延迟与失败重试。
- 不能“从中间删一条 Tool Message”来截断上下文；Tool Call 与 Tool Response 必须成对保留。优先按轮摘要、缩短 RAG 资料、限制工具返回大小。
- 灰度期可以设置 `llm.token-budget.enabled=false`：仍记录估算指标但不拒绝请求，先据真实流量校准阈值；稳定后再开启硬拒绝。

## 7. 上线前仍需完成的外部验证

- 在预发用真实 GLM Key 验证 provider 是否回传 `usage`，并确认流式最后一个 chunk 的 usage 形态；
- 将 Micrometer 指标接到 Prometheus/Grafana，配置拒绝率、单 operation token 异常和成本告警；
- 依据真实 P95 输入量校准 16K 输入预算与 1.15 估算系数；
- 网关层仍应配置鉴权、租户限流、并发队列和超时/熔断；Token Budget 解决的是上下文与成本，不替代这些生产治理能力。
