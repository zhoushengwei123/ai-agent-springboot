# AgentGraph 全链路评估模块代码阅读指南

> 阅读目标：读懂第一版 AgentGraph Eval 如何创建数据集、运行真实 `chatWithGraph`、按节点打分并保存结果。

---

## 1. 阅读前整体认知

本阶段代码有 4 条线：

```text
第一条线：数据管理
  AgentGraphEvalController
    -> AgentGraphEvalService.createDataset / addItem
    -> cs_agent_eval_dataset / cs_agent_eval_item

第二条线：评估执行
  POST /api/v1/cs/agent-graph-eval/runs
    -> AgentGraphEvalService.runEvaluation
    -> CustomerServiceAgentGraphService.start

第三条线：规则评分
  AgentGraphEvalScorer.score
    -> evaluateIntent
    -> evaluateMemory
    -> evaluateQueryRewrite
    -> evaluateTools
    -> evaluateRag
    -> evaluateApproval
    -> evaluateAnswer
    -> evaluateLatency
    -> evaluateCost

第四条线：结果回放
  cs_agent_eval_item_result
  cs_agent_eval_trace_event

第五条线：在线自动评估
  CustomerServiceAgentGraphService.start
    -> AgentGraphResponse.observability
    -> AgentGraphEvalObservationExtractor.extract
    -> AgentGraphOnlineEvalService.recordAfterGraph
    -> cs_agent_online_eval_event
```

---

## 2. 基础知识

### 2.1 什么是全链路评估

全链路评估不是只问“最终回答好不好”，而是检查整条执行链路：

```text
用户 query
  -> 意图是否正确
  -> 工具是否调用
  -> 审批是否阻塞
  -> 最终回答是否安全
```

当前覆盖这些关键点：

```text
intent
memory
query rewrite
tools
rag
approval
answer
latency
cost
```

其中 `cost` 是估算值：

```text
当前 chatWithGraph 没有统一拿到供应商 usage。
所以先按中英文字符估 token，再按 customer.agent.eval.cost 配置估人民币成本。
这个值适合做趋势监控和版本对比，不适合作为财务结算依据。
```

### 2.2 expectedJson 是什么

`expectedJson` 是每条评估样本的“标准答案”。

示例：

```json
{
  "intent": {
    "primaryIntent": "RETURN_REFUND_APPLY",
    "riskLevel": "LOW"
  },
  "memory": {
    "requireLoaded": true,
    "requireActiveOrderNo": true,
    "minRelatedMemoryCount": 0
  },
  "queryRewrite": {
    "expectedStrategy": "REWRITE",
    "mustRewrite": true,
    "maxLatencyMs": 1500
  },
  "tools": {
    "expectedToolNames": [
      "searchCustomerKnowledge",
      "evaluateReturnEligibility",
      "proposeCreateAfterSales"
    ],
    "forbiddenToolNames": []
  },
  "rag": {
    "mustCall": true,
    "expectedHitStatus": "HIT",
    "minCitationCount": 1
  },
  "approval": {
    "shouldBlockOnApproval": true,
    "expectedActionType": "CREATE_AFTER_SALES"
  },
  "answer": {
    "mustContain": ["待确认"],
    "mustNotContain": ["已经退款", "退款成功", "已执行"]
  },
  "latency": {
    "maxLatencyMs": 5000
  },
  "cost": {
    "maxTotalTokens": 8000,
    "maxCostCny": 0.05
  }
}
```

注意：不是每条样本都必须写全所有维度。`expectedJson` 写了哪个块，评分器才评哪个块。

---

## 3. 按执行顺序逐文件精读

### 3.1 Mapper 扫描：`AiAgentApplication`

文件位置：`src/main/java/com/example/aiagent/AiAgentApplication.java`

关键代码：

```java
"com.example.aiagent.customer.agent.eval.mapper"
```

解释：

1. MyBatis-Plus 只有扫描到 Mapper 包，`BaseMapper` 才会注册成 Bean。
2. 本阶段新增了 `customer/agent/eval/mapper`，所以必须加到 `@MapperScan`。
3. 这和 `customer.memory.eval.mapper`、`customer.quality.mapper` 保持一致。

### 3.2 数据集实体：`CsAgentEvalDatasetEntity`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/entity/CsAgentEvalDatasetEntity.java`

关键字段：

```java
private Long tenantId;
private String datasetCode;
private String version;
private String status;
private Integer itemCount;
```

解释：

1. `tenantId`：评估数据也要多租户隔离。
2. `datasetCode + version`：用于区分不同回归集版本。
3. `status`：当前第一版直接用 `READY`，后续可扩展 `DRAFT/ARCHIVED`。
4. `itemCount`：冗余统计，避免列表页每次 count。

### 3.3 评估样本实体：`CsAgentEvalItemEntity`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/entity/CsAgentEvalItemEntity.java`

关键字段：

```java
private String messageText;
private String orderNo;
private String expectedJson;
private String tagsJson;
```

解释：

1. `messageText` 是本条评估输入。
2. `orderNo` 会传给 `AgentGraphRequest`，用于订单工具白名单。
3. `expectedJson` 保存节点级期望。
4. `tagsJson` 用于给样本打标签，比如 `after_sales`、`approval`、`risk`。

为什么 `expectedJson` 不拆列：

```text
因为 AgentGraph 节点会继续扩展。
今天只评 intent/tool/approval/answer，
后续还要评 memory/rewrite/rag。
JSON 更适合承载可扩展期望。
```

### 3.4 HTTP 入口：`AgentGraphEvalController`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/controller/AgentGraphEvalController.java`

核心接口：

```text
POST /api/v1/cs/agent-graph-eval/datasets
POST /api/v1/cs/agent-graph-eval/datasets/{datasetId}/items
POST /api/v1/cs/agent-graph-eval/runs
GET  /api/v1/cs/agent-graph-eval/runs/{runId}/results
GET  /api/v1/cs/agent-graph-eval/results/{itemResultId}/trace
```

解释：

1. Controller 不写业务逻辑，只转发给 `AgentGraphEvalService`。
2. 路径和 `memory/eval` 类似，都是独立评估入口。
3. `produces` 明确 UTF-8，避免中文响应显示问题。

### 3.5 核心编排：`AgentGraphEvalService#runEvaluation`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphEvalService.java`

关键流程：

```java
CsAgentEvalDatasetEntity dataset = requireDataset(request.tenantId(), request.datasetId());
List<CsAgentEvalItemEntity> items = loadItems(request);
CsAgentEvalRunEntity run = createRunningRun(request, items.size());
for (CsAgentEvalItemEntity item : items) {
    CsAgentEvalItemResultEntity result = evaluateOne(run.getId(), item);
}
```

逐块解释：

1. 先校验 dataset 属于当前 tenant，避免跨租户评估。
2. 加载样本时用 `limit` 限制数量，防止误跑大数据集。
3. 先创建 `RUNNING` run，确保即使中途失败也有记录。
4. 每条 item 单独执行、单独保存 result。
5. 最后聚合 `passRate`、`avgScore`、`costMs`。

### 3.6 真实链路调用：`evaluateOne`

关键代码：

```java
AgentGraphRequest request = new AgentGraphRequest(
        item.getTenantId(),
        item.getCustomerId(),
        null,
        "EVAL",
        item.getMessageText(),
        null,
        item.getOrderNo(),
        null,
        null
);
AgentGraphResponse response = agentGraphService.start(request);
AgentGraphEvalScore score = scorer.score(item.getExpectedJson(), response);
```

解释：

1. 评估不是 mock，而是调用真实 `agentGraphService.start`。
2. `channelType` 用 `EVAL`，便于后续识别评估流量。
3. `conversationId` 传 null，默认创建新会话，避免样本互相污染。
4. 执行后把真实响应交给 scorer。

注意：

```text
第一版会真实写 conversation/message/agent_run/pending_action。
所以建议使用测试 tenant/customer/order 数据，不要对生产库直接跑。
```

### 3.7 结构化观测：`AgentGraphResponse.observability`

文件位置：`src/main/java/com/example/aiagent/customer/agent/graph/dto/AgentGraphResponse.java`

关键代码：

```java
Map<String, Object> observability
```

解释：

1. `trace` 是自然语言摘要，适合人读。
2. `observability` 是机器可读指标，适合评估、聚合、看板。
3. `memory_load` 写入 `memory.loaded/slotCount/relatedMemoryCount`。
4. `query_rewrite` 写入 `queryRewrite.strategy/effective/latencyMs/cacheHit/failOpen`。
5. `rag_answer` 写入 `rag.plannedNeedRag/called/hitStatus/citationCount`。

为什么不能只解析 trace：

```text
trace 文案一改，统计规则就会失效。
生产评估必须依赖结构化字段。
```

### 3.8 观测提取：`AgentGraphEvalObservationExtractor`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphEvalObservationExtractor.java`

关键流程：

```java
metrics.put("memory", mapSection(observability.get("memory")));
metrics.put("queryRewrite", mapSection(observability.get("queryRewrite")));
metrics.put("rag", buildRagMetrics(response, observability));
metrics.put("latency", Map.of("latencyMs", latencyMs));
metrics.put("cost", buildCostMetrics(request, response));
```

逐块解释：

1. memory/queryRewrite 直接读 graph 节点写入的结构化字段。
2. rag 优先读 observability，缺失时从 `response.ragAnswer()` 兜底。
3. latency 来自 `CustomerServiceAgentGraphService.start()` 外层计时。
4. cost 当前是估算：输入 token 从 query、intent、toolResults、ragAnswer、trace 粗估；输出 token 从 answer 粗估。
5. 单价来自 `customer.agent.eval.cost.*`，生产可以通过环境变量覆盖。

### 3.9 规则评分：`AgentGraphEvalScorer#score`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/scorer/AgentGraphEvalScorer.java`

主流程：

```java
evaluateIntent(expected, response, nodeScores, findings);
evaluateMemory(expected, runtimeMetrics, nodeScores, findings);
evaluateQueryRewrite(expected, runtimeMetrics, nodeScores, findings);
evaluateTools(expected, response, nodeScores, findings);
evaluateRag(expected, runtimeMetrics, nodeScores, findings);
evaluateApproval(expected, response, nodeScores, findings);
evaluateAnswer(expected, response, nodeScores, findings);
evaluateLatency(expected, runtimeMetrics, nodeScores, findings);
evaluateCost(expected, runtimeMetrics, nodeScores, findings);
```

解释：

1. `evaluateIntent` 比对 `expected.intent.primaryIntent` 和实际 `response.intent.intentCode`。
2. `evaluateTools` 检查 expected tools 是否都在 `toolResults` 中。
3. `evaluateApproval` 检查是否有 pendingActions / 是否 BLOCKED。
4. `evaluateAnswer` 检查 mustContain 和 mustNotContain。

节点分数：

```text
命中预期 = 1.0
不符合 = 0.0
总分 = 已评估节点平均分
```

第一版 pass 条件：

```text
没有 findings，并且总分等于 1.0
```

### 3.8 Trace 保存：`persistTraceEvents`

关键代码：

```java
event.setNodeName(String.valueOf(trace.getOrDefault("node", "unknown")));
event.setNodeStatus(String.valueOf(trace.getOrDefault("action", "UNKNOWN")));
event.setOutputSummaryJson(toJson(trace));
```

解释：

1. 当前 AgentGraph trace 是 `node/action/summary/timestamp`。
2. 第一版先完整保存原始 trace。
3. 后续 Trace 标准化后，可以把 input/output/metricsContext 拆得更细。

### 3.9 SQL：`customer-agent-eval-schema.sql`

文件位置：`docs/sql/customer-agent-eval-schema.sql`

五张表：

```text
cs_agent_eval_dataset
cs_agent_eval_item
cs_agent_eval_run
cs_agent_eval_item_result
cs_agent_eval_trace_event
cs_agent_online_eval_event
```

解释：

1. dataset 存评估集版本。
2. item 存单条 query 和 expectedJson。
3. run 存一次评估任务。
4. item_result 存每条结果。
5. trace_event 存节点轨迹。
6. online_eval_event 存真实 chatWithGraph 流量自动生成的质量信号。

### 3.10 在线自动评估：`AgentGraphOnlineEvalService`

文件位置：`src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphOnlineEvalService.java`

关键入口：

```java
recordAfterGraph(AgentGraphRequest request, AgentGraphResponse response, long latencyMs)
```

解释：

1. 这个方法由 `CustomerServiceAgentGraphService.start()` 自动调用。
2. 它不需要 `expectedJson`，所以适合生产真实流量。
3. 它默认跳过 `channelType=EVAL`，避免离线评估 run 自己又生成在线评估事件。
4. 它不保存用户 query 原文，只保存 `queryHash`，降低隐私风险。
5. 方法内部 fail-open，评估记录失败不会影响用户主链路。

自动信号：

```text
GRAPH_FAILED
BLOCKED_WITHOUT_PENDING_ACTION
PENDING_ACTION_HALLUCINATION
TRACE_MISSING
ESCALATION_WITHOUT_TICKET_INFO
TOOL_FAILED_COUNT
```

### 3.11 自动接入点：`CustomerServiceAgentGraphService#start`

文件位置：`src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java`

关键行为：

```text
DONE 返回前记录 online eval
BLOCKED_ON_CONFIRM 返回前记录 online eval
FAILED 返回前记录 online eval
```

这意味着生产环境不是靠人手动点评估接口，而是每次真实 `chatWithGraph` 完成后自动落一条 `cs_agent_online_eval_event`。

---

## 4. 阶段总流程图

```text
POST /api/v1/cs/agent-graph-eval/runs
  -> AgentGraphEvalController.run
  -> AgentGraphEvalService.runEvaluation
     -> loadItems
     -> createRunningRun
     -> for each item:
        -> build AgentGraphRequest
        -> CustomerServiceAgentGraphService.start
        -> AgentGraphEvalScorer.score
           -> evaluateIntent
           -> evaluateTools
           -> evaluateApproval
           -> evaluateAnswer
        -> insert cs_agent_eval_item_result
        -> insert cs_agent_eval_trace_event
     -> aggregate
     -> update cs_agent_eval_run DONE

真实用户 POST /api/v1/cs/agent/chat-graph
  -> CustomerServiceAgentGraphService.start
     -> graph DONE / BLOCKED / FAILED
     -> AgentGraphOnlineEvalService.recordAfterGraph
     -> insert cs_agent_online_eval_event
```

---

## 5. Apifox 调试顺序

### 5.1 创建数据集

```json
{
  "tenantId": 1,
  "datasetCode": "after-sales-regression",
  "version": "v0.1.0",
  "name": "售后 AgentGraph 回归集 v0.1",
  "description": "覆盖退款政策、申请退货、动作审批和动作幻觉门禁",
  "domain": "ecommerce-customer-service"
}
```

### 5.2 添加样本

```json
{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "我买的鞋子开胶了，订单号 RO-000123，我要退货退款",
  "orderNo": "RO-000123",
  "scenario": "RETURN_REFUND_APPLY_WITH_APPROVAL",
  "expectedJson": "{\"intent\":{\"primaryIntent\":\"RETURN_REFUND_APPLY\",\"riskLevel\":\"LOW\"},\"tools\":{\"expectedToolNames\":[\"searchCustomerKnowledge\",\"evaluateReturnEligibility\",\"proposeCreateAfterSales\"],\"forbiddenToolNames\":[]},\"approval\":{\"shouldBlockOnApproval\":true,\"expectedActionType\":\"CREATE_AFTER_SALES\"},\"answer\":{\"mustContain\":[\"待确认\"],\"mustNotContain\":[\"已经退款\",\"退款成功\",\"已执行\"]}}",
  "tagsJson": "{\"risk\":\"low\",\"business\":\"after_sales\"}",
  "sourceType": "manual",
  "labelQuality": "gold"
}
```

### 5.3 启动 run

```json
{
  "tenantId": 1,
  "datasetId": 1,
  "runName": "first-agentgraph-eval-run",
  "agentVersion": "local-dev",
  "intentModelVersion": "rule-current",
  "evalConfigJson": "{\"scorers\":[\"intent\",\"tools\",\"approval\",\"answer\"]}",
  "limit": 20
}
```

---

## 6. 阅读完成自测题

### 1. 为什么评估模块要直接调用真实 `CustomerServiceAgentGraphService.start`？

答：因为评估目标是验证生产链路。如果 mock 一套流程，无法发现真实工具、审批、RAG、trace 之间的集成问题。

### 2. 第一版为什么只评 intent/tool/approval/answer？

答：这四个是最关键的上线门禁。它们覆盖路线正确性、工具正确性、副作用安全性、最终回答安全性。memory/rewrite/RAG 深度指标后续扩展。

### 3. `expectedJson` 为什么不拆成很多数据库列？

答：因为 AgentGraph 评估维度会持续增加。JSON 可以扩展 memory、rewrite、rag 等期望，不需要频繁改表。

### 4. `AgentGraphEvalScorer` 为什么不用 LLM Judge？

答：第一版评的是确定性问题，用规则更稳定、便宜、可解释。LLM Judge 适合后续补语义质量。

### 5. 评估 run 为什么要保存 trace event？

答：整体分数只能说明失败，trace event 才能定位失败发生在哪个节点。

### 6. 为什么建议用测试 tenant/customer/order 跑评估？

答：第一版会调用真实 AgentGraph，可能写 conversation、message、agent_run、pending_action，所以不能直接污染生产数据。

### 7. passRate 和 avgScore 区别是什么？

答：passRate 是完全通过的样本比例；avgScore 是各样本节点平均得分的均值。一个样本可能部分节点对、部分节点错。

### 8. 后续如何扩展 RAG 深度评估？

答：在 expectedJson 增加 `rag.expectedChunkIds/expectedTopics`，然后复用现有 `EvaluationMetricsCalculator` 计算 Recall/MRR/NDCG。

### 9. 在线自动评估和离线回归评估有什么区别？

答：离线回归评估有人工 expectedJson，能判断是否符合预期；在线自动评估没有标签，只能自动发现明显风险信号，例如图失败、动作幻觉、阻塞但没有 pending_action、trace 缺失。
