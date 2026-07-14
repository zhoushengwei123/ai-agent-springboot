# Stage 25 Token Budget 治理代码阅读指南

> 配套总结：`docs/study-notes/stage-25-token-budget-governance-summary.md`
> 阅读目标：理解一次模型请求如何在**发送前**被预算门禁拦住，如何在**结束后**记录实际 Token，以及 Agent 为什么还要有累计预算。

---

## 1. 阅读前整体认知

本阶段有三条代码线：

```text
配置线：application.yml → TokenBudgetProperties / ChatModelProperties
请求线：业务 Service / ChatClient → TokenBudgetManager → Provider
观测线：Provider usage → TokenUsageRecorder → Micrometer Counter

Spring AI ChatClient：
ChatClientBuilderCustomizer → TokenBudgetAdvisor → TokenBudgetManager → ChatModel

显式 ReAct：
AgentExecutor / SpringAiReActExecutor → TokenBudgetManager → 每轮 usage 累计 → stopReason
```

先记住一个边界：`max_tokens` 是输出阀门；`TokenBudgetManager` 是输入阀门；`max-agent-run-tokens` 是多轮 Agent 的总账本。三者缺一个都不算完整治理。

## 2. 基础知识

### 2.1 Context Window、输入预算和输出预算的区别

- **Context Window**：模型物理上最多能处理的输入+输出总量，例如 GLM-5.2 的大窗口能力。
- **输入预算**：本项目每次最多愿意发送多少 Token；默认 16K，不随模型大窗口自动放大。
- **输出预算**：模型本次最多生成多少 Token；普通主链路默认 2048。
- **Agent Run 预算**：一次 ReAct 的所有轮次总共最多消耗多少；默认 30000。

### 2.2 为什么不是直接截断字符串

OpenAI-compatible 工具调用有协议约束：带 `tool_calls` 的 assistant message 后必须跟对应的 `role=tool` / `ToolResponseMessage`。从中间随意截断会破坏配对，下一轮模型无法理解结果属于哪个调用。因此当前策略是：上游先限制 RAG/历史/工具结果；最后仍超限就返回 413，要求调用方拆分任务。

## 3. 按执行顺序逐文件精读

### 3.1 配置入口：`src/main/resources/application.yml`

```yaml
llm:
  chat:
    max-output-tokens: ${LLM_CHAT_MAX_OUTPUT_TOKENS:2048}
  token-budget:
    max-input-tokens: ${LLM_MAX_INPUT_TOKENS:16000}
    reserved-output-tokens: ${LLM_RESERVED_OUTPUT_TOKENS:2048}
    max-agent-run-tokens: ${LLM_MAX_AGENT_RUN_TOKENS:30000}
```

- `max-output-tokens` 给普通 Chat/RAG/Agent 的单次回答上限；环境变量使预发和生产可独立调参。
- 输入 16K 与输出预留 2K 分开，避免输入塞满后模型没有生成空间。
- 30K 是一次 Agent Run 的总预算，防止每轮虽然不超限、累计却失控。

同文件中，查询改写配置变为：

```yaml
query-rewrite:
  rewrite-max-tokens: 128
  decompress-max-tokens: 192
  decompose-max-tokens: 256
```

这是按任务复杂度分级，不把历史的 64 Token 用在会输出多个子问题的 decomposition 上。

### 3.2 配置对象：`src/main/java/com/example/aiagent/config/TokenBudgetProperties.java`

```java
public int effectiveInputBudget() {
    int windowBudget = modelContextWindowTokens - reservedOutputTokens - safetyMarginTokens;
    return Math.max(0, Math.min(maxInputTokens, windowBudget));
}
```

逐块理解：

1. 先用物理窗口减去输出预留和安全余量，得到理论输入空间。
2. 再取它和业务 `maxInputTokens` 的较小值，保证换成大窗口模型也不会意外放大成本。
3. `@Min`、`@DecimalMin` 让错误配置在 Spring 启动时失败，而非流量进入后才发现。

相关文件：`ChatModelProperties.java` 新增 `maxOutputTokens`，让手写链路与 Spring AI 链路复用同一个主输出上限。

### 3.3 估算器与快照：`token/TokenEstimator.java`、`token/TokenBudgetSnapshot.java`

```java
if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
    tokens += 0.8D;
} else if (Character.isLetterOrDigit(codePoint)) {
    tokens += 0.3D;
} else {
    tokens += 0.6D;
}
return Math.max(1, (int) Math.ceil(tokens * properties.getEstimateSafetyRatio()));
```

- 估算器不宣称等同供应商 tokenizer；它的职责只是调用前的保守安全门禁。
- JSON 标点、代码符号和 Emoji 分词通常更碎，因此权重高于普通英文字符。
- `TokenBudgetSnapshot` 保存 message、工具预留、总输入、允许输入、输出预留和是否超限；它既用于错误信息，也用于 usage 缺失时的保守累计。

### 3.4 核心门禁：`token/TokenBudgetManager.java`

```java
TokenBudgetSnapshot snapshot = new TokenBudgetSnapshot(...);
if (snapshot.exceeded() && properties.isEnabled()) {
    usageRecorder.recordBudgetRejected(snapshot);
    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, ...);
}
```

执行顺序：

1. 手写 OpenAI 请求调用 `requireMapMessages`，逐条消息估算，并按工具数补上 Schema 预留。
2. Spring AI 调用 `requirePrompt`，读取 `Prompt.getInstructions()`；若存在 `ToolResponseMessage`，额外读取真实 `responseData`，不能只算空的文本字段。
3. 超限且开关开启，记录 `ai.token.budget.rejected` 后抛 413；此时尚未发生网络调用。
4. 不超限时返回 snapshot，供调用结束后的 usage recorder 使用。

### 3.5 观测出口：`token/TokenUsageRecorder.java`

```java
Usage usage = response.getMetadata().getUsage();
recordActual(operation, usage.getPromptTokens(),
        usage.getCompletionTokens(), usage.getTotalTokens());
```

- Provider / Spring AI 有真实 `usage` 时，分别写入输入、输出、总量 Counter。
- 没有 usage 时，只写 `ai.token.usage.estimated.input`，并向 Agent 返回“输入估算 + 输出预留”作为保守累计；不能把未知输出当作 0。
- 指标 tag 只有低基数的 `operation`，没有用户 ID、会话 ID、Prompt，避免高基数与隐私泄露。

### 3.6 Spring AI 自动接入：`token/TokenBudgetAdvisor.java` 与 `config/TokenBudgetChatClientConfiguration.java`

```java
@Bean
ChatClientBuilderCustomizer tokenBudgetChatClientCustomizer(TokenBudgetAdvisor advisor) {
    return builder -> builder.defaultAdvisors(advisor);
}
```

```java
TokenBudgetSnapshot snapshot = tokenBudgetManager.requirePrompt(operation, request.prompt());
ChatClientResponse response = chain.nextCall(request);
tokenUsageRecorder.recordSpringAiUsage(operation, response, snapshot);
```

- `ChatClientBuilderCustomizer` 是全局装配点：以后新增 `ChatClient` 业务无需复制预算代码。
- Advisor 排在 Retrieval 之后、Review 之前，因此检查到的是已注入 RAG、Memory 后的最终 Prompt。
- 流式响应使用 `AtomicBoolean`：最后一个 chunk 若含 usage，只记录一次；整个流没有 usage 时才在完成后记录估算，避免每个 chunk 重复计数。
- 关系：该路径覆盖 `ChatClient`；直接使用 `ChatModel` 的 ReAct 不会经过它，所以要看下一节。

### 3.7 手写 HTTP 链路：`service/ChatService.java`、`RagChatService.java`、`ToolCallingChatService.java`、`ContextQaService.java`、`StructuredOutputService.java`

典型片段：

```java
TokenBudgetSnapshot snapshot = tokenBudgetManager.requireMapMessages("chat", messages, 0);
request.put("max_tokens", chatModelProperties.maxOutputTokens());
JsonNode response = restClient.post()...body(JsonNode.class);
tokenBudgetManager.recordOpenAiCompatibleUsage("chat", response, snapshot);
```

顺序不能颠倒：先预检，再发送 `max_tokens`，最后记录 response usage。`ToolCallingChatService` 把实际 Schema 数传给 manager；`StructuredOutputService` 的 JSON 修复重试每一次都重新估算，防止第二次调用绕过预算。

### 3.8 显式 Agent：`agent/AgentExecutor.java`、`springai/agent/SpringAiReActExecutor.java`

```java
accumulatedRunTokens += modelCall.consumedTokens();
if (accumulatedRunTokens > tokenBudgetManager.maxAgentRunTokens()) {
    return new ...ExecutionResult(..., "TOKEN_BUDGET_EXCEEDED");
}
```

- 每一轮在 `callModel` 内先预检，手写版还为每个工具 Schema 留预算；Spring AI 版从 `ToolCallingChatOptions` 读取 callback 数。
- 收到 Provider usage 就累计真实 total；没有 usage 则累计保守值。
- 超限不抛出模糊异常，而是返回可追踪的 `TOKEN_BUDGET_EXCEEDED`，保留已完成 steps，便于前端和审计解释“为什么 Agent 停止”。

### 3.9 回归测试：`src/test/java/com/example/aiagent/token/TokenBudgetManagerTest.java`

```java
assertThatThrownBy(() -> manager.requireMapMessages(... "测".repeat(300) ...))
    .isInstanceOf(ResponseStatusException.class)
    .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
```

测试验证超长输入在调用模型前返回 413，并验证三个工具会保留 `3 × 160 = 480` Token 的 Schema 预算。现有两个 ReAct Executor 单测也适配了新的依赖，确保旧有 FINAL / FINISH / MAX_ITERATIONS 行为不变。

## 4. 阶段总流程图

```text
HTTP 请求 / ChatClient 请求
        │
        ├─ 手写 HTTP Service ────────────────────────────────┐
        └─ ChatClient → TokenBudgetAdvisor ──────────────────┤
                                                           ▼
                                             TokenBudgetManager
                                              │            │
                               超预算 ───────┘            └────── 正常
                                 413 + rejected metric               │
                                                                      ▼
                                                    Provider (GLM / OpenAI-compatible)
                                                                      │
                                                usage / 无 usage      ▼
                                                          TokenUsageRecorder
                                                               │
                                                         Micrometer metrics

ReAct 每轮：预检 → 模型 → usage 累计 → 超 max-agent-run-tokens
                                         └→ TOKEN_BUDGET_EXCEEDED
```

## 5. 阅读完成自测题（带答案）

### 题 1：为什么设置 `max_tokens=2048` 还需要 `max-input-tokens`？

**答**：前者只控制生成长度，历史、RAG、工具定义和工具结果仍可能把输入窗口塞满；两者解决不同方向的成本和稳定性问题。

### 题 2：为什么不要把 1M Context Window 当成单次业务预算？

**答**：它只是模型物理上限。生产还要控制成本、延迟和失败重试；业务预算应按真实请求 P95 独立设置。

### 题 3：`reserved-output-tokens` 的目的是什么？

**答**：为模型生成答案预留空间。没有它，输入刚好占满窗口时模型会溢出或回答被截断。

### 题 4：为什么 Tool Schema 也要估算？

**答**：Function Calling 每轮都会把工具定义发送给模型。工具多时 Schema 是显著输入成本，忽略后预算会失真。

### 题 5：Provider 没返回 usage 时，Agent 如何避免无限乐观？

**答**：按“预估输入 + 预留输出”保守累计到 Run 预算，而不是把本轮消耗当成 0。

### 题 6：为什么超预算返回 413 而不是先静默删历史？

**答**：静默删历史可能损失关键事实；删 Tool 消息还会破坏调用协议。413 让调用方能缩短输入或拆分任务，且不会产生模型费用。

### 题 7：为什么 `StructuredOutputService` 的 JSON 修复重试要再预检？

**答**：修复 Prompt 带上第一次模型输出，大小可能明显不同；复用第一次估算会让第二次请求绕过预算。

### 题 8：64 Token 为什么不适合作为所有 Query Rewrite 的统一上限？

**答**：简单改写可能够用，但 reasoning 模型可能先消耗 token，decompress/decompose 还要输出展开语义或多个子问题。因此应按策略分级，而非一刀切。
