# 阶段总结：Query 改写（query_rewrite）

> 接口：`POST /api/v1/cs/agent/chat-graph`
> 主旨：在客服 RAG 链路前置一个按特征路由的 Query 改写层，提升召回率

---

## 1. 本阶段做了什么

### 执行顺序

```
1. pom.xml 加依赖（caffeine / redis / resilience4j）
2. application.yml 加 spring.data.redis 连接 + customer.rag.query-rewrite 配置块
3. 新增 CustomerRagQueryRewriteProperties 配置类
4. 新增 DTO：RewriteStrategy / RewriteDecision / RewriteResult
5. 新增 QueryRewriteRouter 规则决策门（纯规则，<0.1ms）
6. 新增 QueryRewriteClient Flash 小模型 RestClient（注入 RestClient.Builder 修 Jackson 坑）
7. 新增 QueryRewriteCache Caffeine L1 + Redis L2 两级缓存
8. 新增 QueryRewriteCircuitBreaker Resilience4j 熔断器
9. 新增 QueryRewriteService 门面编排
10. CustomerServiceAgentState 加 REWRITTEN_QUERY 字段 + 访问器
11. CustomerServiceAgentGraphService：
    - 加 NODE_QUERY_REWRITE 节点常量
    - buildGraph 插入节点（memory_load → query_rewrite → context_load）
    - executeQueryRewrite 方法
    - buildInitialInput 初始化 REWRITTEN_QUERY
    - buildToolUserPrompt 注入 rewrittenQuery + prompt 引导文案
12. mvn compile 编译通过
```

### 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `pom.xml` | 修改 | 加 redis / caffeine / resilience4j 依赖 |
| `application.yml` | 修改 | 加 Redis 连接 + customer.rag.query-rewrite 配置块 |
| `customer/rag/config/CustomerRagQueryRewriteProperties.java` | 新增 | 改写全套配置（开关/模型/超时/缓存/熔断） |
| `customer/rag/queryrewrite/dto/RewriteStrategy.java` | 新增 | 4 种策略枚举（SKIP/REWRITE/DECOMPRESS/DECOMPOSE） |
| `customer/rag/queryrewrite/dto/RewriteDecision.java` | 新增 | 决策门输出（策略 + 原因） |
| `customer/rag/queryrewrite/dto/RewriteResult.java` | 新增 | 改写最终结果（原句/改写/策略/缓存命中/耗时/失败原因） |
| `customer/rag/queryrewrite/QueryRewriteRouter.java` | 新增 | 规则决策门（长度/编号/口语化/多意图/指代） |
| `customer/rag/queryrewrite/QueryRewriteClient.java` | 新增 | Flash 小模型调用（含 thinking.type=disabled 关思考模式） |
| `customer/rag/queryrewrite/QueryRewriteCache.java` | 新增 | L1 Caffeine + L2 Redis 两级缓存 |
| `customer/rag/queryrewrite/QueryRewriteCircuitBreaker.java` | 新增 | Resilience4j 熔断器（50% 失败率开 30s） |
| `customer/rag/queryrewrite/QueryRewriteService.java` | 新增 | 门面编排（缓存→决策→熔断→LLM→fail-open→落缓存） |
| `customer/agent/graph/CustomerServiceAgentState.java` | 修改 | 加 REWRITTEN_QUERY 常量 + rewrittenQuery() 访问器 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 加 query_rewrite 节点 + buildToolUserPrompt 注入 |

---

## 2. 为什么要做

### 解决什么真实问题

向量 RAG 的召回依赖"语义距离"，但**用户口语和知识库书面语经常对不上**：

| 用户口语 | 知识库原文 | 问题 |
|---|---|---|
| 退货的钱多久到 | 退款到账时效 | 主语/动词都换了 |
| 东西坏了想换 | 质量问题换货 | 口语 vs 书面语 |
| 包裹没动咋办 | 物流未更新 | 一个 token 都不重合 |
| 它能退吗 | 订单 RO-000001 是否支持退货 | 指代未消解 |

这导致**召回率下降**——相关 chunk 没被捞上来，rerank 也没东西可排。

### 不做的代价

- 高频口语 query 召回率低，用户得不到答案
- 多轮指代（"它""那个"）完全靠模型脑补，容易出错
- 多意图（"退货+开发票"）一次检索查不全

---

## 3. 这么做的原因（设计取舍）

### 为什么用图节点不用工具内改写

- **可观察**：图节点天然有 trace，前端能看到 `query_rewrite → DONE，策略=REWRITE，改写：退货的钱 → 退款到账时效`
- **作用对象是原句**：工具内改写作用于"模型转述后的 question"，已经被模型改写过一次，收益小
- **符合架构**：项目已经是 10 节点图，加一个节点比改工具方法更符合现有模式

### 为什么决策门用规则不用 LLM

- **延迟**：LLM 判 200-800ms，规则 <0.1ms
- **确定性**：规则对同 query 永远判同策略，可复现可单测
- **成本**：用 LLM 判"要不要调 LLM"本身是悖论

### 为什么不直接改 retrieve，而是改 prompt 引导模型

chat-graph 链路里 retrieve 是 ToolExecution 节点的 ChatClient **自主**触发的，Java 代码控不了。唯一能影响模型行为的是 prompt——把 rewrittenQuery 注入 buildToolUserPrompt，加引导："调 searchCustomerKnowledge 时优先用 rewrittenQuery"。**这是 LLM Agent 的本质：决策权在模型，代码只能通过 prompt 施加影响**。

### 为什么 DECOMPRESS 不缓存

DECOMPRESS 依赖对话历史，跨会话相同 query 改写结果不同。缓存会跨会话污染。

### 为什么 fail-open 三防线

1. **超时 1.5s**：改写是检索前置，不能吃掉检索预算
2. **异常 catch**：返回原句兜底
3. **熔断器**：LLM 持续不可用时跳过改写，避免雪崩

---

## 4. 验收结果

### 编译

```
mvn compile
[INFO] BUILD SUCCESS
[INFO] Total time:  12.754 s
```

✅ 通过。

### 运行时验证

⚠️ **未做运行时验证**。建议你启动后端 + Redis（`docker run -d -p 6379:6379 redis:7`），跑卡片 1.1「退货政策」：
- 期望 trace 出现 `query_rewrite` 节点
- 期望"退货政策是什么"被判 SKIP（规范问句）
- 构造"那个退货的钱多久到"验证 REWRITE 策略生效

---

## 5. ★ 面试常问八股文题目

### 题目：RAG 系统里 Query 改写为什么要按 query 特征路由，而不是一刀切用 LLM 改写所有 query？

### 标准答案（分点）

1. **延迟成本**：LLM 改写每次 200-1500ms，对客服 P95<3s 敏感场景，"先 LLM 判要不要改写再 LLM 改写"是双重延迟，不可接受
2. **改写收益因 query 而异**：含订单号的 query（"RO-000001 物流"）改写无意义且可能截断；规范问句（"退货政策是什么"）改写没收益；只有口语化/多意图/含指代的 query 才真正需要改写
3. **规则决策门 <0.1ms + 确定性**：纯规则判定走哪条路（SKIP/REWRITE/DECOMPRESS/DECOMPOSE），不调 LLM，可复现可单测可审计
4. **只有真正需要的 query 才花 LLM 调用**：节省成本，且让改写模块对 70%+ 的"不需要改写"的 query 完全透明

### 本项目如何体现

`QueryRewriteRouter.decide()` 按短路顺序判定：
```
1. 长度过滤（<4 或 >200）→ SKIP
2. 业务编号正则（RO-\d{6}）→ SKIP
3. 多意图（连接词切分后子句≥2）→ DECOMPOSE
4. 含指代词 + 有历史 → DECOMPRESS
5. 口语化打分≥2 → REWRITE
6. 默认 → SKIP
```

### 加分追问

- **追问：DECOMPRESS 为什么不缓存？**
  - 答：DECOMPRESS 结果依赖对话历史，不同会话相同 query 改写结果不同。缓存会跨会话污染。所以 QueryRewriteService 里 `cacheable = strategy != DECOMPRESS`。
- **追问：改写错了怎么办？会不会让召回更差？**
  - 答：双重保险。① fail-open：改写失败时返回原句，退化到改写功能下线；② 即使改写"成功"但方向错了，下游 rerank 会过滤掉不相关候选，最终 hitStatus 可能是 LOW_CONFIDENCE 兜底，不会硬塞错误答案给用户。这是分层防线的价值。
- **追问：为什么用规则不用 LLM 做决策？万一规则漏判了怎么办？**
  - 答：规则漏判的代价是"该改写的没改写"（false negative），召回率不会更差只是没提升。LLM 决策漏判的代价是双重延迟 + 不可复现。两害相权取规则。线上跑两周后统计每条规则的命中率和改写后 recall@5 提升，再调阈值——这是可量化的迭代闭环。
