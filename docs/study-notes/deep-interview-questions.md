# 客服 Agent 深度面试题（不是八股文）

> 配套项目：本仓库 `ai-agent-springboot`
> 配套调试文档：`docs/study-notes/agent-graph-debug-walkthrough.md`
> 每道题都按"题目 → 标准答案（分点）→ 本项目如何体现（带代码位置）→ 加分追问"四段式。
>
> **目标**：这些问题不是百度能搜到的"什么是 RAG"，而是面试官顺着项目追问到第二、第三层
> 才会暴露真实水平的题。会背八股的人答到第一层，真正做过的人能答到第三层。

---

## 难度分级说明

| 难度 | 含义 | 谁能答 |
|---|---|---|
| ⭐⭐ | 概念清晰即可 | 看过相关代码 |
| ⭐⭐⭐ | 要懂取舍 | 自己写过类似功能 |
| ⭐⭐⭐⭐ | 要踩过坑 | 调过真实 bug |
| ⭐⭐⭐⭐⭐ | 系统级思维 | 设计过完整链路 |

---

# 一、RAG 与幻觉抑制

## Q1 ⭐⭐⭐⭐ RAG 检索结果"高相似度但语义不相关"，你的系统怎么处理？

> 这是 RAG 幻觉抑制里**最难的一类**，烂大街的八股回答"加阈值过滤"在这里完全失效。

### 标准答案

这类场景专业术语叫**"语义近邻干扰"（semantically near but topically wrong）**——用户问的 X 在知识库里没有，但和某些 chunk Y 高度相似。典型例子：用户问"假一赔三政策"，知识库只有"质量问题退货"，两者在商品诚信语义域很近，向量相似度可达 0.75+，关键词"赔"还会命中"赔付"。

应对思路分三层：

1. **向量召回无能为力**——它只算"语义距离"，分不清"假一赔三"和"质量问题"是不是同一回事，相似度高就放行
2. **关键词召回帮倒忙**——"赔"字命中，反而推高这个不相关候选的 RRF 分
3. **只有 Rerank（Cross-Encoder / LLM-judge）能拦**——它把 query 和 chunk 拼一起过一遍模型，能判别"假一赔三 ≠ 质量问题"，给低分被阈值过滤

### 本项目如何体现

**判定流程**在 `CustomerKnowledgeHybridRetrievalService.determineHitStatus()`（第 415-455 行），分两种路径：

```java
// 第 4 步：Rerank 真生效时，直接信任 min-score 过滤
boolean realRerankSucceeded = rerankApplication.rerankEnabled()
        && !rerankApplication.rerankProvider().contains("empty-fallback")
        && !rerankApplication.rerankProvider().startsWith("none");
if (realRerankSucceeded) {
    return HIT_STATUS_HIT;   // ← 主路径
}

// 第 5 步：Rerank 降级时，回退到向量阈值判定（脆弱！）
boolean vectorReliable = top.getVectorScore() != null && top.getVectorScore() >= minSimilarity;
boolean keywordReliable = top.getKeywordRank() != null;
if (!vectorReliable && !keywordReliable) {
    return HIT_STATUS_LOW_CONFIDENCE;
}
return HIT_STATUS_HIT;       // ← 降级路径，B 类场景会穿透
```

**关键事实**：第 5 步的 `vectorReliable = vectorScore >= minSimilarity`（默认 0.45 客服版 / 0.7 学习版）**只看距离够不够近，不看语义对不对得上**。"假一赔三"vs "质量问题"向量 0.75 远超 0.45 阈值，会判 HIT，模型基于不相关 chunk 编造。

**前端模板【语义陷阱】就是验证这个场景**——rerank 修复后期望 `hitStatus=LOW_CONFIDENCE`，rerank 失效时是 `HIT`（误判）。

### 加分追问

- **追问：Rerank 服务整体挂了怎么办？B 类场景不就裸奔了？**
  - 答：当前 `RerankService` 降级链是 主 provider → llm-judge → 原始分兜底 → empty-fallback 回退 RRF 排序。**降到最后 B 类确实会穿透**——这是 fail-open 的代价。生产级改进：Rerank 完全不可用时应该**提高 min-similarity 阈值 + 强制走 LOW_CONFIDENCE 兜底**，宁可少答也不误答。我项目当前没做这层。
- **追问：除了 Rerank，B 类还能怎么防？**
  - 答：① 输出层 LLM-judge 校验（让另一个 LLM 判断"答案是否真被 chunk 支持"，项目 `ReviewAdvisor` 有这能力但当前主要校验引用/动作）；② Query 改写扩展（把"假一赔三"扩展成多角度检索，都查不到就低置信，项目暂未实现）；③ 答案强制标引用 + 用户可见（让用户看到"答案只来自质量问题章节"，自然怀疑）。

---

## Q2 ⭐⭐⭐⭐ Rerank 的 empty-fallback 是什么？为什么不能让它把检索结果清空？

### 标准答案

**empty-fallback** 是 Rerank 后候选**全被 min-score 阈值过滤成空**时的兜底动作——回退到原始 RRF 排序，不让最终结果清空。

为什么不能让结果清空：

1. **fail-open 原则**：检索链路的根本目标是"宁可信召回、不要中断"。结果清空会让上层 Agent 误以为知识库完全没资料，触发兜底拒答，**用户体验直接崩塌**
2. **rerankScore 量纲不一致**：rerank 真成功时分数是 0~1 相关性分；但 empty-fallback 时回退的是 RRF 分（约 0.01~0.03），如果直接拿来跟 min-score 比，几乎肯定全过滤——所以必须**显式标记并切换排序策略**

### 本项目如何体现

`RerankService.rerank()` 第 140-145 行：

```java
if (ranked.isEmpty() && !candidates.isEmpty()) {
    log.warn("Rerank 结果为空，回退到原始召回排序：provider={}, query='{}', 候选={}",
            usedProvider, query, candidates.size());
    usedProvider = usedProvider + "(empty-fallback)";   // ← 标记
    ranked = sortByOriginalScore(candidates, topK);     // ← 回退 RRF 排序
}
```

**然后 determineHitStatus 第 438-441 行专门识别这个标记**，避免把 RRF 分伪装成 rerank 分误判 HIT：

```java
boolean realRerankSucceeded = ... 
        && !rerankApplication.rerankProvider().contains("empty-fallback")  // ← 关键
        && !rerankApplication.rerankProvider().startsWith("none");
```

`usedProvider` 字符串的所有可能取值（这是面试加分细节，能完整说出来很硬核）：

| 取值 | 含义 |
|---|---|
| `none` | rerank 未启用 / 候选为空 |
| `tei` / `llm-judge` | 主 provider 成功 |
| `llm-judge(fallback)` | 主 provider 失败、降级 llm-judge 成功 |
| `none(fallback-failed)` | 主 + 降级都失败、用原始分兜底 |
| 上面任意一种 + `(empty-fallback)` | 精排后候选全被 min-score 过滤、回退 RRF 排序 |

### 加分追问

- **追问：为什么 realRerankSucceeded 要排除 empty-fallback？不排除会怎样？**
  - 答：finalScore 在 rerank 真成功时是 0~1 相关性分，在 empty-fallback 时是 RRF 分（0.01~0.03 量级）。如果不排除，empty-fallback 时 finalScore 都是 0.01~0.03，会触发"所有候选都低分"的 LOW_CONFIDENCE 误判，**让本来召回正常的查询被错误拒答**。排除后走第 5 步用 vectorScore 重新判定，量纲正确。

---

## Q3 ⭐⭐⭐⭐ 你说"双路召回 + RRF"很好，但 ES 关键词召回挂了怎么办？链路还能跑吗？

### 标准答案

能跑。设计原则是**两路召回独立 try-catch、互不阻塞**：

- 向量路挂 → 退化纯关键词检索
- 关键词路挂 → 退化纯向量检索
- 两路都挂 → 才报错

实现细节：RRF 融合时**用 rank（排名）而不是原始分**——向量路挂了，候选的 vectorRank 为 null，融合公式对应项 if 跳过；关键词路同理。这就是为什么 RRF 公式对"路数不固定"的场景天然友好。

### 本项目如何体现

`CustomerKnowledgeHybridRetrievalService` 第 88-105 行（关键词路降级）：

```java
List<CustomerKnowledgeRecallCandidate> keywordCandidates = new ArrayList<>();
boolean keywordAvailable = elasticsearchProperties.isEnabled();
try {
    keywordCandidates = keywordSearchService.search(...);
} catch (Exception exception) {
    keywordAvailable = false;
    log.warn("客服 RAG Elasticsearch 关键词召回失败，降级到向量召回：{}", exception.getMessage());
}
// 不 return，继续走 RRF 融合
```

RRF 融合核心代码（第 305-318 行）——**注意用 rank 不用 score**：

```java
// 用 rank（排名）不是 BM25 原始分，这是 RRF 解决量纲不一致的核心取舍
if (candidate.getVectorRank() != null) {
    score += retrievalProperties.getVectorWeight()
            / (retrievalProperties.getRrfK() + candidate.getVectorRank());
}
if (candidate.getKeywordRank() != null) {
    score += retrievalProperties.getKeywordWeight()
            / (retrievalProperties.getRrfK() + candidate.getKeywordRank());
}
```

**权重设计**：`vector-weight=1.0`, `keyword-weight=1.15`——关键词路权重略高，因为客服场景业务编号（RO-000001）、政策词（七天无理由）字面匹配比语义匹配更准。

### 加分追问

- **追问：为什么不直接把两路分数加权平均？为什么非要用 rank？**
  - 答：向量相似度是 0~1 的余弦距离，BM25 是 0~∞ 的无界分数，**两者量纲完全不同**。直接加权会被 BM25 的大数值主导。RRF 用 rank 把"分数"换成"排名"，量纲统一为 `1/(k+rank)`，k=60 是经验值让 top1 和 top10 差距不那么悬殊。这是 RRF 原论文的核心贡献。
- **追问：keyword-weight 为什么是 1.15 不是 1.0？**
  - 答：客服场景我做过实测——"RO-000001 物流到哪了"这种带订单号的问题，向量召回捞不准（订单号在向量空间没区分度），关键词精确匹配更靠谱。所以稍微提权关键词路。这不是普适配置，是**场景驱动的调参**。

---

# 二、长期记忆模块

## Q4 ⭐⭐⭐⭐⭐ 长期记忆里如果存了模型生成的幻觉内容，会不会被反复召回强化？

> 这是 AI Agent 记忆系统最致命的问题，业内叫**"幻觉自循环"（hallucination loop）**。

### 标准答案

会，如果设计不当。幻觉自循环的机制：

```
模型生成幻觉 → 写入记忆 → 向量化 → 下次召回被命中 → 注入 prompt
→ 模型再次生成更自信的幻觉 → 再写入 → 无限强化
```

防御要分三招，缺一不可：

1. **写入门禁**：模型生成的文本**不能直接写入长期记忆**，只写"确定性业务产物"——工具调用结果、业务系统执行结果、工单建单结果
2. **可信度分级**：记忆事件带 `sourceType` 字段区分来源（业务系统 > 工具结果 > 推断），召回时可按可信度过滤
3. **治理机制**：低 importance + 老 recency 的事件归档，去重，PII 过期物理删除

### 本项目如何体现

**(1) 写入门禁的硬性约束**——`CsCustomerMemoryEventEntity.java:26-28` 类注释明确：

> "只写「业务系统/工具/审批/工单的可验证产物」，**不写模型猜测**。本表所有写入点的数据来源都是确定性业务产物…不是模型生成的。"

代码体现：只有 3 个公开写入方法，全部走确定性产物：

| 写入方法 | 数据来源 | 触发节点 |
|---|---|---|
| `recordBusinessActionExecuted` | BusinessActionExecutor 业务系统执行结果 | 图外 BusinessActionExecutor:397 |
| `recordHighRiskComplaint` | ticket_escalation 真正建单结果 | CustomerServiceAgentGraphService:898 |
| `recordOrderQueried` / `recordReturnEligibilityChecked` | ToolExecution 工具 SUCCESS 结果 | CustomerServiceAgentGraphService:747/756 |

第 738-742 行的过滤代码最关键——**只记 SUCCESS 工具结果**：

```java
for (CustomerAgentChatResponse.ToolResult tr : toolResults) {
    // 只记 SUCCESS 的工具调用。SKIPPED（如白名单为空跳过）和 FAILED 不记事件。
    if (!"SUCCESS".equals(tr.status())) {
        continue;
    }
```

模型生成的 `assistant` 文本没有任何写入入口。

**(2) sourceTrust 加权排序**——`MemoryScoreCalculator.java` 评分公式：

```java
double finalScore = (semanticScore * w1 + importance * w2 + recencyScore * w3 + sourceTrust * w4) / weightSum;
```

`sourceTrust` 取值映射（`MemoryRecallProperties.java:140-145`）：

```java
"BUSINESS_ACTION", 1.0,    // 业务系统确认（最高）
"TOOL_RESULT",     0.95,   // 工具调用产物
"TICKET",          0.9,    // 工单系统产物
"RISK_EVENT",      0.9     // 风控系统产物
// 未命中默认 0.5（推断/未知来源）
```

⚠️ **重要细节**：sourceTrust 是 finalScore 的 w4=0.15 加权项，**不是 WHERE 过滤条件**。它影响排序（业务事实天然排在推断前面），不参与硬过滤。

**(3) 治理机制**——`MemoryGovernanceService.archiveOldMemories` 第 82-87 行：

```java
// 归档条件：importance < 0.3 AND 180天未访问
List<CsCustomerMemoryEventEntity> stale = eventMapper.selectList(new LambdaQueryWrapper<>()
        .eq(...getTenantId, tenantId)
        .lt(...getImportance, ARCHIVE_THRESHOLD)         // 0.3
        .isNull(...getArchivedAt)
        .and(w -> w.lt(...getLastAccessedAt, cutoff)
                .or().isNull(...getLastAccessedAt)));    // 180天前
```

归档后写 `archived_at`，召回 SQL 自动排除（`WHERE archived_at IS NULL`）。

### 加分追问

- **追问：sourceTrust 为什么只排序不过滤？过滤不是更安全吗？**
  - 答：硬过滤会丢信息。比如用户先口头说"我手机号是 138..."（用户陈述，低可信），后面业务系统执行退款时验证了手机号（业务确认，高可信），两条都召回反而能交叉验证。硬过滤会丢掉这种交叉验证机会。加权排序是"软过滤"——低可信的能进 top 但排名靠后，高可信的优先注入 prompt。
- **追问：模型生成内容真的完全不写吗？那 ChatMemory 算什么？**
  - 答：要分清两套系统。Spring AI 原生 ChatMemory 存的是消息序列（用户/助手消息），那是**短期对话上下文**，会话结束就归档，不向量化、不跨会话召回，所以幻觉自循环风险低。我们这里讲的是**长期事件记忆**，跨会话累积、向量化召回，必须有严格的写入门禁。两套系统职责完全不同。
- **追问：治理为什么用 archived_at 软删除，不直接物理删除？**
  - 答：软删除支持恢复——`restoreArchivedMemory` 清空 archived_at 就能恢复，应对误归档。物理删除只在两种场景：① PII HIGH 过期合规删除（`purgeExpiredHighPii`）；② 用户行使被遗忘权（`deleteCustomerMemories`）。这是合规要求 + 业务安全的平衡。

---

## Q5 ⭐⭐⭐⭐ 长期事件的 embedding 是异步生成的，为什么？怎么保证一致性？

### 标准答案

异步生成 embedding 的根本原因：**避免写入阻塞主链路**。客服 Agent 主链路对延迟敏感（用户等超过 3 秒体验就差），而 embedding 调用要几百毫秒到秒级，同步生成会让每条记忆写入都拖慢响应。

一致性保证用 **Polling Publisher 模式**（不是 Outbox Schema，是 Outbox + Kafka）：

```
业务事务：INSERT event + INSERT outbox（同一事务，要么都成功要么都回滚）
    ↓
Publisher：定时扫 outbox PENDING → 发 Kafka → 标记 published
    ↓
Kafka Listener：消费 → 生成 embedding → INSERT 向量表 → 标记 DONE
    ↓
失败：Kafka 重试 → DLT 死信 → 运维 replay
```

### 本项目如何体现

**(1) 同事务写 outbox**——`CustomerAgentEventMemoryService.insertEvent` 第 349-386 行：

```java
@Transactional
public Long insertEvent(...) {
    // ... sanitize PII ...
    eventMapper.insert(event);                        // ← event 写入
    memoryEmbeddingOutboxService.enqueue(eventId...); // ← outbox 写入（同一事务）
    return eventId;
}
```

**(2) Publisher 定时扫描**——`MemoryEmbeddingOutboxPublishScheduler` 用 `@Scheduled`：

```java
@Scheduled(fixedDelayString = "${customer.memory.outbox.publish-interval-ms:10000}")
public void publishPending() {
    memoryEmbeddingOutboxPublishService.publishPending();
}
```

`publishOne` 同步等 Kafka ACK（`future.get(30s)`），成功后用 `WHERE kafka_published_at IS NULL` 做乐观锁防重发。

**(3) outbox 状态机**（5 个状态）：

```
PENDING → (Publisher 发送) → PROCESSING → (Listener 消费) → DONE
                ↓ 失败                          ↓ 失败
            PENDING (重试)                   RETRYABLE → FAILED
                                              ↓ 重试耗尽
                                          DLT 死信 topic
```

**(4) Kafka 挂了的容错**：
- Publisher 发送失败 → 不 markPublished，下个周期重投
- KafkaTemplate 自身 `delivery.timeout.ms=120s` 内部重试
- Listener 消费失败 → `DefaultErrorHandler + ExponentialBackOffWithMaxRetries` 重试
- 重试耗尽 → `DeadLetterPublishingRecoverer` 发到 `cs-memory-embedding-dlt`
- DLT 不自动消费，运维走 `POST /embedding-outbox/dlt/replay` 把 outbox 重置回 PENDING 重投

### 加分追问

- **追问：为什么用 Polling Publisher 不用 Transactional Outbox（Debezium CDC）？**
  - 答：Polling Publisher 实现简单（一个 @Scheduled + 一张 outbox 表），不依赖额外组件。CDC 要部署 Debezium + Kafka Connect，运维成本高。我们项目已经用了 Kafka，Polling Publisher 是更轻量的选择。代价是定时扫描有延迟（默认 10 秒），但记忆向量化不要求实时，10 秒延迟可接受。
- **追问：embedding 还没生成完，用户就来查询了，会漏召回吗？**
  - 答：会，向量召回拿不到这条事件。但有 SQL 召回兜底（按 customer_id + created_at DESC 取最近 5 条），新事件能通过结构化字段捞回来。等 embedding 生成完，向量路也会召回。这是双路召回的容错价值。

---

# 三、Agent 工具调用与人工审批

## Q6 ⭐⭐⭐⭐⭐ 模型生成的写动作（退款/发券）怎么保证不会未经授权就执行？

> 这是 Agent 安全的核心问题，金融/医疗/客服退款场景必须答对。

### 标准答案

核心思路：**决策权给模型，执行权给人工**——Human-in-the-Loop（HITL）。

实现机制分四步：

1. **写动作包装成 propose 工具**：退款/发券/开票不是普通工具，是 `proposeCreateAfterSales`/`proposeIssueCoupon`/`proposeCreateInvoice`——只生成"提议"，不真执行
2. **提议落库**：写 `cs_business_action`（CREATED）+ `cs_pending_action`（PENDING）两张表
3. **图在 ApprovalGate 中断**：LangGraph4j 用 `interruptBefore` 暂停，控制权交回调用方，接口返回 `status=BLOCKED_ON_CONFIRM`
4. **审批通过才执行**：主管在审批中心点通过 → `BusinessActionExecutor` 真正调业务系统 API → 成功后自动 resume 图

### 本项目如何体现

**LangGraph4j 中断配置**——`CustomerServiceAgentGraphService` 第 502-507 行：

```java
return graph.compile(CompileConfig.builder()
        .checkpointSaver(checkpointSaver)
        .interruptBefore(NODE_APPROVAL_GATE)   // ← 唯一中断点
        .recursionLimit(RECURSION_LIMIT)
        .graphId("customer-service-agent-graph")
        .build());
```

**ApprovalGate 节点本身是空 lambda**——`buildGraph` 第 452 行：

```java
graph.addNode(NODE_APPROVAL_GATE, AsyncNodeAction.node_async(state -> Map.of()));
```

它只是 `interruptBefore` 的锚点，真正动作执行在图外。Resume 时用 `updateState(..., NODE_APPROVAL_GATE)` 假装该节点刚执行完。

**业务动作的 propose 模式**——`proposeCreateAfterSales` 工具内部：

```java
// 不真退款，只生成提议
CsBusinessActionEntity action = new CsBusinessActionEntity();
action.setActionStatus("CREATED");
businessActionMapper.insert(action);

CsPendingActionEntity pending = new CsPendingActionEntity();
pending.setApprovalStatus("PENDING");
pendingActionMapper.insert(pending);
```

**审批通过后的执行链**——`BusinessActionExecutor.execute`：
1. 校验 approvalStatus=PENDING
2. 真正调业务系统 API（如退款接口）
3. 更新 business_action=SUCCESS, pending_action=APPROVED
4. 写 `BUSINESS_ACTION_EXECUTED` 长期事件
5. 回调 `AgentGraphResumeCallback.resumeAfterApproval(pendingActionId)` 让图继续

### 加分追问

- **追问：为什么模型不能直接调真退款接口？技术上没问题啊？**
  - 答：技术上没问题，业务上不行。LLM 不确定性强——同样的"我要退款"可能这轮调退款、下轮调发券。涉及钱的动作一旦执行很难撤回。HITL 是合规和风控的硬要求，不是技术限制。金融、医疗、客服退款这类场景几乎都必须有。
- **追问：审批通过后图怎么知道从哪里继续？**
  - 答：靠 checkpoint。LangGraph4j 的 `checkpointSaver` 把图的 state（含已执行节点）持久化到 `agent_run` 表。Resume 时用 `updateState(config, results, NODE_APPROVAL_GATE)` 把审批结果注入 state，再 `invoke(null, config)` 从 checkpoint 继续，不从头重跑。
- **追问：如果主管一直不审批，pending_action 会一直挂着吗？**
  - 答：会，需要配套超时机制。生产级做法：定时任务扫 PENDING 状态超过 N 小时的，自动置 TIMEOUT 并通知用户重新发起。我项目当前没实现这个，是已知的 roadmap。

---

## Q7 ⭐⭐⭐⭐ Spring AI 2.0 的 ToolCallingAdvisor 和手写 if/else 路由有什么本质区别？

### 标准答案

本质区别：**路由决策权从代码移到了模型**。

| 维度 | 手写 if/else | ToolCallingAdvisor |
|---|---|---|
| 路由决策 | Java 代码硬编码（if intent==REFUND then call refundTool） | 模型基于 prompt 自主选择 |
| 处理新组合 | 要改代码加新分支 | 模型能处理开发者没预料的工具组合 |
| 可解释性 | 强（代码路径明确） | 弱（模型为什么选这个工具？） |
| 安全边界 | 代码层兜底 | 要靠工具白名单 + HITL |
| 测试 | 单测覆盖分支 | 要靠评测集 + 真实跑 |

Spring AI 2.0 的具体机制：

1. `@Tool` 注解的方法被注册成 `ToolCallback`
2. 工具描述（name + description + 参数 schema）随 prompt 发给模型
3. 模型返回要调的工具名 + 参数（JSON）
4. `ToolCallingAdvisor` 拦截这个响应，反射执行对应 Java 方法
5. 工具结果回填给模型，让模型基于结果生成最终回答

### 本项目如何体现

**双轨并存策略**——手写版（`agent` 包）和 Spring AI 版（`springai` 包）都保留：

- 手写版：`AgentExecutor.java` 用 if/else 路由，作为对照基准
- Spring AI 版：`springai/rag/` + `ToolCallingAdvisor` 让模型自主选工具

客服 Agent 的工具集合（`CustomerAgentTools` + `CustomerAgentActionTools`）：

| 工具类型 | 工具名 | 风险 |
|---|---|---|
| 只读 | `getRetailOrderDetail` | 低 |
| 只读 | `evaluateReturnEligibility` | 低 |
| 只读 | `searchCustomerKnowledge`（RAG） | 低 |
| **写动作** | `proposeCreateAfterSales` | **高 → 走 HITL** |
| **写动作** | `proposeIssueCoupon` | **高 → 走 HITL** |
| **写动作** | `proposeCreateInvoice` | **高 → 走 HITL** |

**关键安全机制**——订单号白名单：

```java
// 订单号只从 messageText 正则 + 会话槽位抽取，模型不能伪造
List<String> allowedOrderNos = resolveAllowedOrderNos(state);
// 工具内部校验 orderNo ∈ allowedOrderNos，否则 SKIPPED
```

模型生成"查 RO-999999"也查不到（不在白名单），防越权。

### 加分追问

- **追问：模型瞎调工具怎么办？比如不该退款它调了退款？**
  - 答：双层防护。① 写动作是 propose 工具，只生成提议不执行，真执行要过 ApprovalGate；② 主管审批是最后一道人工防线。即"模型提议 → 系统记录 → 人工授权 → 才执行"。
- **追问：ToolCallingAdvisor 是怎么知道模型要调工具的？**
  - 答：OpenAI 协议层面，模型返回的 `choices[0].message.tool_calls` 字段非空就是要调工具，里面有工具名和参数 JSON。Spring AI 2.0 把工具执行从 ChatModel 移到 Advisor 层，让 ChatModel 只负责生成，Advisor 负责"拦截 → 执行 → 回填"循环。

---

# 四、降级与可观测

## Q8 ⭐⭐⭐⭐⭐ 客服 Agent 整条链路里你做了哪些降级？如果 LLM 服务整体挂了会怎样？

> 这是系统级思维题，考察对整条链路健壮性的理解。

### 标准答案

降级要按链路分层设计，每层 fail-open 不让整体崩溃：

| 链路层 | 失败场景 | 降级策略 |
|---|---|---|
| 意图识别 | LLM 意图识别挂 | 退化为纯规则识别（RuleBasedIntentRouter） |
| RAG 检索 - 向量路 | pgvector 挂 | 退化纯 ES 关键词召回 |
| RAG 检索 - 关键词路 | ES 挂 | 退化纯向量召回 |
| RAG 检索 - 两路都挂 | 全挂 | hitStatus=NO_HIT，兜底拒答（不让模型自由发挥） |
| Rerank | 主 provider 挂 | 切 llm-judge → 切原始分兜底 → empty-fallback 回退 RRF |
| 长期记忆写入 | Kafka 挂 | Polling Publisher 重投 → DLT 死信 → 运维 replay |
| 长期记忆召回 | 向量路挂 | 退化 SQL 召回（按时间取最近 N 条） |
| 动作执行 | 业务系统 API 挂 | business_action=FAILED，pending_action=REJECTED，图走 ticket_escalation 建单转人工 |

### 本项目如何体现

**核心设计哲学**——每层 catch 后都**不抛 500**，而是降级到确定性兜底：

1. **意图识别层**：`RuleBasedIntentRouter` 完全基于关键词，不依赖 LLM，所以即使 LLM 全挂，意图识别仍能工作（虽然覆盖面窄）

2. **RAG 检索层**：两路独立 try-catch（见 Q3），任一路挂都不阻塞另一路

3. **Rerank 降级链**（`RerankService` 第 103-145 行）：
   ```
   主 provider（tei/llm-judge）失败
       ↓ catch
   降级 llm-judge 重试
       ↓ 还失败
   用 originalScore 兜底（rerankScore = originalScore）
       ↓ min-score 过滤全空
   empty-fallback 回退 RRF 排序
   ```

4. **记忆异步链路**（见 Q5）：Kafka 挂了 outbox 重投，DLT 兜底，业务事务不受影响

5. **动作执行失败**：`BusinessActionExecutor` catch 后置 business_action=FAILED，回调图走 `ticket_escalation` 建单转人工，**不让用户卡死**

### LLM 整体挂了的极端场景

这是最坏情况，但链路仍要保证**不崩溃 + 不误答**：

| 链路环节 | LLM 挂了的表现 | 降级行为 |
|---|---|---|
| 意图识别 | LLM 识别不可用 | 退规则识别（仍在工作） |
| RAG 检索 | embedding 调不通 | 向量路挂，退化 ES 关键词路 |
| RAG 生成 | ChatClient 调不通 | **整条 RAG 失败**，hitStatus 退化 LOW_CONFIDENCE，兜底拒答 |
| Rerank | llm-judge 全失败 | 降级原始分兜底 |
| 长期事件 embedding | 调不通 | outbox 堆积 PENDING，Kafka 重试，业务不阻塞 |
| 长期事件召回 | 向量路挂 | 退化 SQL 召回 |

**关键事实**：LLM 整体挂了，客服 Agent 不会崩溃，但会**降级为"只会兜底话术 + 转人工"的笨模式**。这是 fail-open 的代价——保证可用性，牺牲智能。

### 加分追问

- **追问：fail-open 总是好的吗？什么时候应该 fail-close（直接报错）？**
  - 答：要看场景。检索、召回、rerank 这些"信息获取"环节 fail-open 是对的——少召回一个 chunk 不会闯祸。但**动作执行、扣款、退款**必须 fail-close——业务系统挂了绝对不能"看起来成功"，必须显式报错让用户重试或转人工。我项目里 BusinessActionExecutor 就是 fail-close 的，执行失败置 FAILED + 建单转人工，不会假装成功。
- **追问：怎么知道降级正在发生？运维怎么发现？**
  - 答：每层降级都打 warn 日志，且把降级标记写进 trace。比如 RerankService 第 113 行 `usedProvider = "llm-judge(fallback)"`，第 143 行追加 `(empty-fallback)`。运维可以监控这些标记字符串的出现频率——如果 `"empty-fallback"` 频繁出现，说明 rerank 阈值配得太严或候选质量太差，需要调参。
- **追问：你的 trace 设计怎么支持降级可观测？**
  - 答：trace 是 `List<Map<String,Object>>`，每个节点追加一条 `{node, action, summary, timestamp}`，action 取值如 DONE/SKIPPED/RESUMED。降级时节点仍执行但 action 标 SKIPPED，summary 写降级原因。前端把 trace 渲染成时间线，运维一眼能看出"这轮请求哪些节点降级了"。

---

# 五、踩坑实战（最高价值的题）

## Q9 ⭐⭐⭐⭐⭐ 你做这个项目踩过最深的坑是什么？怎么排查的？

> 这是开放题，考的是**真实调试经验**。能讲清楚排查链路的，绝对做过；只会背答案的，一问就露馅。

### 标准答案框架

讲踩坑要讲三件事：**现象 → 排查过程 → 根因 → 修复**。下面用我项目里真实踩过的两个坑演示。

### 坑 1：Boot 4 升级后 Jackson 2/3 双轨冲突

**现象**：rerank 阶段日志反复报 `Type definition error: [simple type, class com.fasterxml.jackson.databind.JsonNode]`，但 rerank 表面看仍在工作（每个候选都"用原始分数兜底"）。

**排查过程**：

1. 第一直觉"是 JsonNode 反序列化问题"——但项目里 9 处 `.body(JsonNode.class)`，为什么只有 LlmJudgeRerankProvider 报错？
2. 对比 EmbeddingService（同样调 LLM、同样读 JsonNode）不报错——差别在哪？
3. 发现 EmbeddingService 用注入的 `RestClient.Builder`，LlmJudgeRerankProvider 用裸 `RestClient.builder()`
4. 读 `RestClientConfig` 注释找到答案：Boot 4 默认 Jackson 是 **v3**（tools.jackson.*），项目代码用的是 **v2**（com.fasterxml.*）。容器注入的 Builder 带 Jackson 2 转换器链，裸 Builder 不带，走 Boot 默认 Jackson 3
5. Jackson 3 不认识 Jackson 2 的 JsonNode 抽象类 → 抛 Type definition error

**根因**：Boot 4 升级把默认 Jackson 从 2 切到 3，项目做了全局适配（`RestClientConfig` + `Jackson2WebConfig`），但 rerank Provider 是阶段 5 加的，没接上这套适配。

**修复**：rerank Provider 改成注入 `RestClient.Builder`，覆盖 baseUrl/requestFactory 不影响转换器链。

**关键教训**：catch 兜底让 bug 静默化——rerank 表面正常工作，**实际整层失效半年没人发现**。这种"silent failure"是最危险的，必须靠日志监控兜底。

### 坑 2：切到 GLM5.2 后 rerank 又开始报"LLM 未输出数字"

**现象**：Jackson bug 修好后，rerank 又开始打 warn `LLM 未输出数字，原文：` 后面是**空的**（content=""）。

**排查过程**：

1. "原文是空"说明 LLM 返回了响应，但 content 字段是空字符串
2. 想到切到 GLM5.2 后才出现——怀疑是模型特性问题
3. 查 GLM5.2 文档：**它是混合推理模型，默认开启"思考模式"**——先输出 reasoning_content（思考过程），再输出 content（最终答案），max_tokens 限制的是"思考 + 答案"总长度
4. 看代码 `max_tokens=5`——思考阶段就把 5 个 token 用完了，content 被截断成空字符串
5. 同时 `temperature=0.0` 也是坑——GLM 思考模式要求 temperature≠0

**根因**：rerank 早期为 Qwen（非思考模型）写的参数（max_tokens=5 省钱、temperature=0 求稳定），切到 GLM5.2（思考模型）后完全不兼容。

**修复**（三重保险）：
1. `thinking.type=disabled` 关闭思考模式（GLM 官方参数）
2. `max_tokens: 5 → 32` 留余量
3. `temperature: 0.0 → 0.1` 兼容思考模式 + 仍能稳定打分

**关键教训**：**修一个 bug 会暴露下一个 bug**。Jackson bug 修好前，反序列化阶段就抛了，根本走不到 content 解析。修好后第二个 bug 才浮出。这是经典的"bug 链"现象，排查时要有耐心一层一层剥。

### 加分追问

- **追问：你怎么确认 Jackson bug 修复真的生效了？**
  - 答：① 那条 `Type definition error` 日志完全消失；② 把日志级别调成 DEBUG，看到 `LLM-as-judge 完成：query='...', 候选=N 个`（之前 failCount 总是 = N）；③ 看 rerankScore 不再等于 originalScore（之前兜底时 rerankScore = originalScore = RRF 分）。
- **追问：这种 silent failure 怎么防止再次发生？**
  - 答：① 监控 rerank 的 `usedProvider` 字符串分布，如果 `"empty-fallback"` 或 `"none"` 占比异常升高，立即告警；② 写评测集定期跑，对比 rerank 前后 top1 的 chunkId 是否变化——如果完全不变说明 rerank 没起作用；③ 单元测试 mock LLM 响应，至少保证"模型正常返回时 rerankScore 真的变了"。
- **追问：为什么 GLM5.2 要默认开思考模式？这设计有什么意义？**
  - 答：思考模式（o1/Claude thinking 类）的目的是让模型在生成答案前显式推理，提高复杂问题的准确率。代价是 token 消耗大、延迟高。GLM5.2 默认开是面向"复杂任务"场景的取舍。但对 rerank 这种"只要一个数字"的场景完全是浪费——所以 GLM 提供 `thinking.type=disabled` 让调用方按需关闭。这反映了 LLM API 设计的一个趋势：**模型能力越来越强（会思考），但调用方要更懂怎么配置**，不然性能/成本会失控。

---

# 附：题目 → 项目代码位置速查表

| 题号 | 主题 | 核心代码位置 |
|---|---|---|
| Q1 | 语义近邻干扰 | `CustomerKnowledgeHybridRetrievalService.determineHitStatus:415-455` |
| Q2 | empty-fallback | `RerankService.rerank:140-145` |
| Q3 | 双路召回降级 | `CustomerKnowledgeHybridRetrievalService:88-105, 305-318` |
| Q4 | 幻觉自循环 | `CsCustomerMemoryEventEntity.java:26-28`, `CustomerServiceAgentGraphService:738-742` |
| Q5 | embedding 异步 | `CustomerAgentEventMemoryService.insertEvent:349-386`, `MemoryEmbeddingOutboxPublishScheduler` |
| Q6 | HITL 安全动作 | `CustomerServiceAgentGraphService:502-507`, `BusinessActionExecutor` |
| Q7 | Tool Calling | `CustomerAgentTools`, `CustomerAgentActionTools` |
| Q8 | 全链路降级 | 各层 catch + trace 设计 |
| Q9 | 踩坑实战 | `LlmJudgeRerankProvider`（Jackson + GLM 思考模式双坑） |

---

# 怎么用这份题库

## 面试前一晚的复习路径

1. **先扫一遍题目**，能脱稿答出来的画 ✅，答不全的画 ⚠️
2. **⚠️ 的题**对照标准答案 + 项目代码位置，把"本项目如何体现"那段背下来
3. **重点准备加分追问**——面试官追问到加分追问层级，能答出来就是 senior 水平的信号

## 面试现场的答题策略

1. **不要一上来就讲实现细节**——先用一句话给结论，等面试官追问再深入
2. **主动提"我们项目怎么做的"**——把回答锚定在自己的代码上，避免空谈理论
3. **遇到不会的诚实说"还没做"**——比如"生产级应该做评测闭环，我当前还没做"，比硬编强 10 倍
4. **准备 1-2 个踩坑故事**——Q9 这种实战题是区分"做过"和"看过"的最强信号

## 这套题为什么"不烂大街"

| 烂大街题 | 这套题 |
|---|---|
| 什么是 RAG？ | Q1: 高相似度但语义不相关怎么处理？ |
| RAG 怎么做？ | Q2: empty-fallback 是什么？为什么不能让结果清空？ |
| 什么是 Cross-Encoder？ | Q3: ES 关键词路挂了怎么办？为什么 RRF 用 rank 不用 score？ |
| 什么是长期记忆？ | Q4: 幻觉自循环怎么防？sourceTrust 为什么排序不过滤？ |
| 什么是 Kafka？ | Q5: embedding 为什么异步？Kafka 挂了怎么保证一致性？ |
| 什么是 Agent？ | Q6: 模型生成的写动作怎么保证不未授权执行？ |
| 什么是 Function Calling？ | Q7: ToolCallingAdvisor 和 if/else 的本质区别？ |
| 什么是降级？ | Q8: LLM 整体挂了链路会怎样？fail-open 什么时候不对？ |
| 你做过什么项目？ | Q9: 踩过最深的坑？怎么排查的？ |

每道题都假设面试官**已经懂基础概念**，追问的是"真做过的人才知道的细节"。

---

最后一句：**这些问题不是用来背的，是用来对照代码核实的**。每道题的"本项目如何体现"都标了精确文件位置和行号——面试前一晚把那些代码段过一遍，比背十遍答案管用。
