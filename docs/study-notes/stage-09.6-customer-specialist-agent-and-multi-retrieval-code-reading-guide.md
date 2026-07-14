# 第 9.6 阶段代码阅读指南：领域 SpecialistAgent 与多路召回

## 1. 阅读前整体认知

本阶段有两条线：

```text
任务线：TaskDispatcher -> SpecialistAgentRegistry -> ChatClient + ToolCallback
检索线：KnowledgeAgent -> RetrievalRouter -> Dense/Sparse/Exact -> RRF -> Rerank
```

入口仍是 `CustomerServiceAgentGraphService.executeSingleTask()`。先确认子任务的领域角色，再让模型在
后端下发的 ToolCallback 白名单内工作。知识型工具最终进入 `CustomerKnowledgeHybridRetrievalService.retrieve()`。

## 2. 基础知识

### 什么是“领域 Agent”

领域 Agent 不是一个聊天人格。它至少有独立的任务类型、工具集合、数据边界、输出规则和评测指标。
本阶段角色可共享 ChatModel，但不能共享全部工具。

### 什么是 Multi-Query 和 Exact Recall

Multi-Query 是对一个简短、歧义问题补充极少量同义问法，例如“退款多久到账”补“退款到账时效”。
Exact Recall 是对编号、错误码或条款号采用精确字段/短语检索。二者都发生在生成答案之前。

## 3. 按执行顺序逐文件精读

### 3.1 角色协议

文件位置：`src/main/java/com/example/aiagent/customer/agent/specialist/CustomerSpecialistAgentProfile.java`

```java
public record CustomerSpecialistAgentProfile(
        CustomerAgentRole role,
        Set<CustomerTaskType> supportedTaskTypes,
        List<String> requiredToolNames,
        String executionInstruction) { }
```

- `role` 是后端枚举，不能由 LLM 自由构造。
- `supportedTaskTypes` 用于发现路由配置漂移。
- `requiredToolNames` 是角色能力说明；真正执行工具仍由 Dispatcher 的 `ToolCallback` 再次决定。
- `executionInstruction` 进入 Prompt，是行为提示，不是安全边界。

### 3.2 注册表：把角色边界收口

文件位置：`src/main/java/com/example/aiagent/customer/agent/specialist/CustomerSpecialistAgentRegistry.java`

```java
if (!profile.supportedTaskTypes().contains(task.taskType())) {
    throw new IllegalStateException("任务类型与 SpecialistAgent 不匹配...");
}
```

- Dispatcher 先把 `AFTER_SALES_ACTION` 分给 `AFTER_SALES_AGENT`。
- Graph 调模型前调用 `requireProfile`；若未来有人把任务错误分给 `INVOICE_AGENT`，此处立刻阻断。
- 这就是“角色协议”和“工具白名单”的关系：前者验证谁可以处理任务，后者限制实际能调用什么。

### 3.3 Graph 的模型调用前校验

文件位置：`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java`

```java
CustomerSpecialistAgentProfile specialistProfile = customerSpecialistAgentRegistry.requireProfile(task);
List<ToolCallback> callbacks = customerTaskDispatcher.callbacksFor(task);
```

- 顺序不能反：先验证角色，再构造工具调用选项。
- `callbacksFor` 不信任 checkpoint 里的 `toolNames`，会按 `taskType` 重新计算。
- Prompt 带入 `executionInstruction`，让模型知道“开票只能提议，不能宣称已开票”。

### 3.4 多路检索路由

文件位置：`src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRetrievalRouter.java`

```java
if (properties.isMultiQueryEnabled() && exactToken == null
        && normalized.length() <= properties.getMultiQueryMaxQuestionChars()) {
    addDeterministicVariants(normalized, queries);
}
```

- 原问题永远保留。
- 先识别 `AF-2026`、条款号等精确 token；命中后禁止 Multi-Query 改写编号。
- `multiQueryMaxQueries` 最终截断候选查询数，这是成本硬上限。

### 3.5 检索编排与候选合并

文件位置：`src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeHybridRetrievalService.java`

```java
vectorCandidates = vectorRecallAcrossQueries(request, routePlan.retrievalQueries());
keywordCandidates = keywordRecallAcrossQueries(request, routePlan.retrievalQueries());
```

- 每条受控查询都经过原有 tenant/space/ACTIVE 过滤。
- 同一 chunk 在多条查询中命中时，`mergeRecallCandidates` 保留最佳 rank，避免重复 citation。
- 合并后继续使用已有 Weighted RRF 与 Rerank；没有把向量距离和 BM25 原始分直接相加。
- `CustomerKnowledgeRetrievalTrace` 会记录实际执行的查询列表与 Exact 通道标记，便于按一次请求复盘成本和召回路径。

### 3.6 Exact Recall 查询

文件位置：`src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeElasticKeywordSearchService.java`

```java
var stableKeyTerm = should.addObject().putObject("term").putObject("stableChunkKey.keyword");
stableKeyTerm.put("value", question);
stableKeyTerm.put("boost", 8.0);
```

- Exact Recall 保留与普通 Sparse 相同的租户、空间、状态 filter。
- 区别在于只使用稳定 key、标题、章节、正文短语等精确条件，并提高稳定 key 权重。
- Exact 结果仍进入 Sparse 候选池并与 Dense 用 RRF 融合，因此不会出现两套 citation 或两套排序规则。

## 4. 阶段总流程图

```text
CustomerTaskSpec
  -> CustomerTaskDispatcher（taskType -> role + ToolCallback）
  -> CustomerSpecialistAgentRegistry.requireProfile
  -> ChatClient（仅本任务 ToolCallback）
  -> searchCustomerKnowledge
  -> CustomerKnowledgeRetrievalRouter
      -> Original Query
      -> [Multi-Query，最多 3]
      -> [Exact Token，存在时]
  -> pgvector Dense + ES Sparse/Exact
  -> candidate 去重、Weighted RRF、Rerank
  -> citation / CustomerTaskResult
```

## 5. 阅读完成自测题（带答案）

1. 为什么 Prompt 不是权限边界？答：模型可忽略 Prompt，只有后端 ToolCallback 白名单能实际限制工具。
2. `requiredToolNames` 能否直接决定工具执行？答：不能，它是协议说明；Dispatcher 会按 taskType 二次计算。
3. 为什么要在模型调用前校验角色？答：阻止配置漂移把业务任务交给错误领域角色。
4. 为什么编号命中后禁用 Multi-Query？答：避免改写、截断或稀释业务编号。
5. 多查询为何要合并同一 chunk？答：避免重复证据和重复 citation。
6. 为什么不用 BM25 分数加向量相似度？答：二者量纲不同，会产生不可解释排序；使用 RRF rank 融合。
7. Exact Recall 是否可以绕过 tenant filter？答：绝对不可以，所有通道必须先做租户与知识空间隔离。
8. 本阶段是否已支持任务并行？答：没有；仍串行执行，9.7 才引入 deadline、并行、重试与成本预算。
