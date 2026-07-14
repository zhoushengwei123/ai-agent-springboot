# Query 改写代码阅读指南

> 对齐 `stage-04-code-reading-guide.md` 格式。假设读者熟悉 Spring 但第一次接触 Query 改写。

---

## 1. 阅读前整体认知

Query 改写模块一共 **8 个新文件 + 2 个改动**，按职责分三条线：

```
线 A：决策（决定要不要改写、走哪种改写）
  QueryRewriteRouter  ──→  RewriteDecision  ──→  RewriteStrategy

线 B：执行（真正调 LLM 改写）
  QueryRewriteClient  ──→  Flash 小模型

线 C：可靠性（缓存、熔断、fail-open）
  QueryRewriteCache  ──→  Caffeine L1 + Redis L2
  QueryRewriteCircuitBreaker  ──→  Resilience4j

门面（把三条线编排起来）
  QueryRewriteService  ──→  对外唯一入口

接入点（让图用上改写）
  CustomerServiceAgentGraphService.executeQueryRewrite  ──→  图节点
  buildToolUserPrompt  ──→  prompt 注入引导模型
```

### 推荐阅读顺序

1. `RewriteStrategy` + `RewriteDecision` + `RewriteResult`（DTO，先认全数据结构）
2. `QueryRewriteRouter`（决策门，看怎么判定的）
3. `QueryRewriteClient`（看怎么调 LLM 的）
4. `QueryRewriteCache` + `QueryRewriteCircuitBreaker`（可靠性组件）
5. `QueryRewriteService`（门面，看怎么编排的）
6. `CustomerServiceAgentGraphService.executeQueryRewrite` + `buildToolUserPrompt`（看怎么接入图的）

---

## 2. 基础知识

### Query 改写是什么

在用户原句和检索之间加一层，把口语化的 query 转换成知识库更易检索的形式。**关键认知**：
- 改写影响的是**检索质量**（recall），不是生成质量
- **检索用改写 query，生成用原 query**——避免丢失用户原始意图

### 为什么 chat-graph 链路要改 prompt 而不是改 retrieve

chat-graph 的 RAG 不是直接调 retrieve，是 ToolExecution 节点的 ChatClient **自主**调 searchCustomerKnowledge 工具触发的。Java 代码控不了模型传什么 question，只能通过 prompt 引导："调 searchCustomerKnowledge 时优先用 rewrittenQuery"。

---

## 3. 按执行顺序逐文件精读

### 文件 1：`dto/RewriteStrategy.java`

4 个枚举值，每个对应一种改写路径：

```java
SKIP        // 跳过改写，原样透传（规范问句/含编号）
REWRITE     // 口语→书面语（"退货的钱" → "退款到账时效"）
DECOMPRESS  // 指代消解（"它能退吗" + 历史 → "订单 RO-000001 能退吗"）
DECOMPOSE   // 多意图拆分（"退货+开发票" → 两个独立 query）
```

### 文件 2：`dto/RewriteDecision.java`

record，封装"策略 + 触发原因"。原因用于 trace，方便排查"为什么这条 query 被判 SKIP"。

### 文件 3：`dto/RewriteResult.java`

改写最终结果。两个工厂方法体现 fail-open 设计：

```java
// fail-open 工厂：失败时构造"等于原句"的兜底结果
public static RewriteResult failOpen(String originalQuery, RewriteStrategy intendedStrategy,
                                     long latencyMs, String failReason) {
    return new RewriteResult(originalQuery, originalQuery, ...);  // rewrittenQuery = 原句
}

// SKIP 工厂：主动跳过（不是失败）
public static RewriteResult skip(String originalQuery, long latencyMs) { ... }
```

**关键方法 `isEffective()`**：判断"真改写了"还是"原样透传"。trace 用它决定要不要显示"原句 → 改写"对比。

### 文件 4：`QueryRewriteRouter.java`（决策门，核心）

**纯规则，不调 LLM，<0.1ms**。判定顺序（短路优先）：

```java
public RewriteDecision decide(String query, boolean hasHistory) {
    // 规则 1：长度过滤
    if (len < minLength) return skip("长度过短");
    if (len > maxLength) return skip("长度过长");

    // 规则 2：业务编号原样透传
    for (Pattern p : compiledPassThrough) {
        if (p.matcher(trimmed).find()) return skip("命中业务编号");
    }

    // 规则 3：多意图拆分（优先于 DECOMPRESS/REWRITE）
    if (isMultiIntent(trimmed)) return decompose("多意图子句");

    // 规则 4：指代消解（必须有历史）
    if (hasHistory && containsCoreference(trimmed)) return decompress("含指代词");

    // 规则 5：口语化改写（打分制）
    if (scoreColloquial(trimmed) >= 2) return rewrite("口语化");

    // 默认：规范问句
    return skip("规范问句");
}
```

**为什么 DECOMPOSE 优先于 DECOMPRESS 优先于 REWRITE**：多意图必须先拆才能改写；指代必须先消解才能判口语化。

**口语化打分**（启发式，无需分词）：
- 含口语词（"咋/搞/弄/那个啥"）→ +2
- 缺标点 + 长度 8~25 → +1
- 代词开头 → +1
- ≥2 触发 REWRITE

### 文件 5：`QueryRewriteClient.java`（LLM 调用）

**关键：注入 RestClient.Builder 修 Jackson 2/3 双轨坑**（之前 LlmJudgeRerankProvider 踩过）：

```java
public QueryRewriteClient(..., RestClient.Builder restClientBuilder) {
    this.restClientBuilder = restClientBuilder;  // 容器注入，带 Jackson 2 转换器链
}

public String rewrite(...) {
    RestClient restClient = restClientBuilder    // ← 不是 RestClient.builder()！
            .baseUrl(properties.getBaseUrl())
            .requestFactory(factory)
            .build();
    ...
}
```

**GLM 思考模式陷阱**：请求体必须加 `thinking.type=disabled`：

```java
requestBody.put("thinking", Map.of("type", "disabled"));  // 关思考模式
requestBody.put("temperature", 0.0);                       // 确定性改写
requestBody.put("max_tokens", 64);                         // 改写结果短
```

### 文件 6：`QueryRewriteCache.java`（两级缓存）

L1 Caffeine（本地）+ L2 Redis（分布式）：

```java
public Optional<String> get(String originalQuery) {
    String key = buildKey(originalQuery);
    // 第 1 步：查 L1
    String l1Hit = l1Cache.getIfPresent(key);
    if (l1Hit != null) return Optional.of(l1Hit);
    // 第 2 步：L1 miss 查 L2，Redis 故障降级
    try {
        String l2Hit = redisTemplate.opsForValue().get(key);
        if (l2Hit != null) {
            l1Cache.put(key, l2Hit);  // 回填 L1
            return Optional.of(l2Hit);
        }
    } catch (Exception e) {
        log.warn("L2 Redis 读取失败，降级 L1 only");  // fail-open
    }
    return Optional.empty();
}
```

**fail-open 设计**：Redis 故障只 warn 不抛，缓存是优化层不是核心层。

### 文件 7：`QueryRewriteCircuitBreaker.java`（熔断器）

封装 Resilience4j。**注意 API 签名**（2.2.0 实际签名）：

```java
public boolean allowRequest() {
    return circuitBreaker.tryAcquirePermission();  // 不是 acquirePermissionIfAllowed
}
public void recordSuccess(long durationNanos) {
    circuitBreaker.onSuccess(durationNanos, TimeUnit.NANOSECONDS);  // 需要耗时
}
public void recordFailure(long durationNanos, Throwable throwable) {
    circuitBreaker.onError(durationNanos, TimeUnit.NANOSECONDS, throwable);  // 需要耗时+异常
}
```

### 文件 8：`QueryRewriteService.java`（门面，最关键）

完整执行顺序（5 步）：

```java
public RewriteResult rewrite(String userMessage, Map memoryContext, boolean hasHistory) {
    // 1. 开关检查
    if (!properties.isEnabled()) return skip(...);

    // 2. 决策门（纯规则）
    RewriteDecision decision = router.decide(userMessage, hasHistory);
    if (decision.strategy() == SKIP) return skip(...);

    // 3. 缓存查询（DECOMPRESS 跳过）
    boolean cacheable = decision.strategy() != DECOMPRESS;
    if (cacheable) {
        Optional<String> cached = cache.get(userMessage);
        if (cached.isPresent()) return cached result;
    }

    // 4. 熔断器检查
    if (!circuitBreaker.allowRequest()) return failOpen("熔断器开启");

    // 5. 超时包装 + LLM 调用（三道防线）
    try {
        Future<String> future = rewriteExecutor.submit(() -> client.rewrite(...));
        String rewritten = future.get(timeoutMs, MILLISECONDS);  // 超时截断
        circuitBreaker.recordSuccess(durationNanos);
        if (cacheable) cache.put(userMessage, rewritten);
        return new RewriteResult(...);
    } catch (TimeoutException e) {
        circuitBreaker.recordFailure(...);
        return failOpen("超时");
    } catch (Exception e) {
        circuitBreaker.recordFailure(...);
        return failOpen(e.getMessage());
    }
}
```

### 文件 9：`CustomerServiceAgentGraphService.executeQueryRewrite`（图节点接入）

**终极兜底**——即使 QueryRewriteService 自己的 fail-open 都挂了：

```java
private Map<String, Object> executeQueryRewrite(CustomerServiceAgentState state) {
    RewriteResult rewriteResult;
    try {
        rewriteResult = queryRewriteService.rewrite(state.userMessage(), ...);
    } catch (Exception e) {
        // 终极兜底：写入 rewrittenQuery=原句，让图继续执行
        log.warn("query_rewrite 节点异常兜底（不应该发生）");
        rewriteResult = RewriteResult.failOpen(state.userMessage(), REWRITE, 0, "节点异常");
    }
    return Map.of(
        REWRITTEN_QUERY, rewriteResult.rewrittenQuery(),
        TRACE, appendTrace(state.trace(), NODE_QUERY_REWRITE, "DONE", traceSummary)
    );
}
```

### 文件 10：`buildToolUserPrompt` 改动

注入 rewrittenQuery 到 promptContext + prompt 引导文案：

```java
promptContext.put("rewrittenQuery", state.rewrittenQuery());

// prompt 文案新增：
// 【检索优化】rewrittenQuery 是系统对用户消息的规范化改写。
// 调用 searchCustomerKnowledge 时，如果 rewrittenQuery 非空且与 userMessage 不同，
// 优先用 rewrittenQuery 作为 question 参数——它能显著提升知识库召回率。
```

---

## 4. 阶段总流程图

```
POST /api/v1/cs/agent/chat-graph
   │
   ▼
LangGraph4j 图（10 节点，原 9 + 新增 query_rewrite）
   │
   ├─ intent_risk
   ├─ memory_load
   ├─ query_rewrite   ← 新增节点
   │     │
   │     ▼
   │   QueryRewriteService.rewrite()
   │     │
   │     ├─ ① 开关检查（disabled → SKIP）
   │     ├─ ② 决策门 QueryRewriteRouter.decide()
   │     │     ├─ SKIP        → 返回原句
   │     │     ├─ REWRITE     → 调 Flash 改写
   │     │     ├─ DECOMPRESS  → 调 Flash + 历史消解
   │     │     └─ DECOMPOSE   → 调 Flash 拆分
   │     ├─ ③ 缓存查询 QueryRewriteCache（L1+L2，DECOMPRESS 跳过）
   │     ├─ ④ 熔断器 QueryRewriteCircuitBreaker（OPEN → fail-open）
   │     └─ ⑤ 超时+LLM QueryRewriteClient（thinking.type=disabled）
   │           ├─ 成功 → 落缓存 + 返回
   │           └─ 失败 → fail-open 返回原句
   │
   ├─ context_load
   ├─ plan
   ├─ tool_execution
   │     │
   │     └─ ChatClient 看 buildToolUserPrompt 注入的 rewrittenQuery
   │           │
   │           └─ 自主决定调 searchCustomerKnowledge(rewrittenQuery)
   │                 │
   │                 └─ retrieve()（双路召回 + RRF + Rerank，保持原逻辑）
   │
   ├─ rag_answer
   ├─ ticket_escalation
   └─ final_answer
```

---

## 5. 阅读完成自测题（带答案）

1. **Q：为什么决策门用规则不用 LLM？**
   A：延迟（LLM 200-800ms vs 规则 <0.1ms）+ 确定性（可复现可单测）+ 成本（用 LLM 判"要不要调 LLM"是悖论）。

2. **Q：DECOMPRESS 为什么不缓存？**
   A：依赖对话历史，跨会话相同 query 改写结果不同。缓存会跨会话污染。

3. **Q：fail-open 三防线是哪三道？**
   A：超时 1.5s（Future.get 截断）+ 异常 catch（返回原句）+ 熔断器（持续失败跳过 LLM）。

4. **Q：为什么 chat-graph 改 prompt 不改 retrieve？**
   A：retrieve 是 ChatClient 自主触发的，Java 控不了模型传的 question。只能通过 prompt 引导。

5. **Q：QueryRewriteClient 为什么必须注入 RestClient.Builder？**
   A：Boot 4 默认 Jackson 3，裸 RestClient.builder() 不带 Jackson 2 转换器链，反序列化 com.fasterxml 的 JsonNode 会报 Type definition error。

6. **Q：GLM5.2 改写为什么必须加 thinking.type=disabled？**
   A：GLM5.2 默认开思考模式，先输出 reasoning_content 再输出 content。max_tokens=64 会被思考阶段耗光，content 被截断成空字符串。

7. **Q：熔断器的 recordSuccess/recordFailure 为什么需要传耗时？**
   A：Resilience4j 2.2.0 的 API 签名要求 (long duration, TimeUnit)，用于慢调用统计（slowCallRateThreshold）。

8. **Q：rewrittenQuery() 访问器为什么 fallback 到 userMessage()？**
   A：fail-open 的体现——即使 query_rewrite 节点异常被吞没写 REWRITTEN_QUERY，下游也能拿到原句继续执行。

9. **Q：决策门里 DECOMPOSE 为什么优先于 DECOMPRESS？**
   A：多意图必须先拆才能改写，否则单 query 改写会丢意图。

10. **Q：图变成几个节点？**
    A：10 个。原 9 个 + 新增 query_rewrite（插在 memory_load 和 context_load 之间）。
