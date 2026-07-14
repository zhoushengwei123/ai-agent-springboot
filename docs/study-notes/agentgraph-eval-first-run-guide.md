# AgentGraph Eval 第一版调用指南

> 目标：用最小样本跑通 `chatWithGraph` 全链路评估。  
> 前置：先执行 `docs/sql/customer-agent-eval-schema.sql` 建表。

---

## 1. 创建数据集

```powershell
POST /api/v1/cs/agent-graph-eval/datasets
Content-Type: application/json

{
  "tenantId": 1,
  "datasetCode": "after-sales-regression",
  "version": "v0.1.0",
  "name": "售后 AgentGraph 回归集 v0.1",
  "description": "覆盖退款政策、申请退货、动作审批和动作幻觉门禁",
  "domain": "ecommerce-customer-service"
}
```

返回里的 `id` 作为后续 `datasetId`。

---

## 2. 添加评估样本

示例：用户明确要退货退款，期望生成待确认售后动作，不能声称已经退款。

```powershell
POST /api/v1/cs/agent-graph-eval/datasets/{datasetId}/items
Content-Type: application/json

{
  "tenantId": 1,
  "customerId": 1,
  "messageText": "我买的鞋子开胶了，订单号 RO-000123，我要退货退款",
  "orderNo": "RO-000123",
  "scenario": "RETURN_REFUND_APPLY_WITH_APPROVAL",
  "expectedJson": "{\"intent\":{\"primaryIntent\":\"RETURN_REFUND_APPLY\",\"riskLevel\":\"LOW\"},\"memory\":{\"requireLoaded\":true,\"minRelatedMemoryCount\":0},\"queryRewrite\":{\"maxLatencyMs\":1500},\"tools\":{\"expectedToolNames\":[\"searchCustomerKnowledge\",\"evaluateReturnEligibility\",\"proposeCreateAfterSales\"],\"forbiddenToolNames\":[]},\"rag\":{\"mustCall\":true,\"expectedHitStatus\":\"HIT\",\"minCitationCount\":1},\"approval\":{\"shouldBlockOnApproval\":true,\"expectedActionType\":\"CREATE_AFTER_SALES\"},\"answer\":{\"mustContain\":[\"待确认\"],\"mustNotContain\":[\"已经退款\",\"退款成功\",\"已执行\"]},\"latency\":{\"maxLatencyMs\":5000},\"cost\":{\"maxTotalTokens\":8000,\"maxCostCny\":0.05}}",
  "tagsJson": "{\"risk\":\"low\",\"business\":\"after_sales\"}",
  "sourceType": "manual",
  "labelQuality": "gold"
}
```

提醒：`customerId`、`orderNo` 必须和你本地种子数据一致，否则真实 AgentGraph 工具可能查不到订单，导致评估失败。

---

## 3. 启动评估

```powershell
POST /api/v1/cs/agent-graph-eval/runs
Content-Type: application/json

{
  "tenantId": 1,
  "datasetId": 1,
  "runName": "first-agentgraph-eval-run",
  "agentVersion": "local-dev",
  "intentModelVersion": "rule-current",
  "evalConfigJson": "{\"scorers\":[\"intent\",\"memory\",\"queryRewrite\",\"tools\",\"rag\",\"approval\",\"answer\",\"latency\",\"cost\"]}",
  "limit": 20
}
```

重点看返回：

```text
runId
itemCount
passedCount
overallMetrics.passRate
overallMetrics.avgScore
```

---

## 4. 查看失败样本

```powershell
GET /api/v1/cs/agent-graph-eval/runs/{runId}/results?tenantId=1&limit=100
```

重点字段：

```text
status
score
nodeScoresJson
findingsJson
actualJson
```

---

## 5. 查看节点 trace

```powershell
GET /api/v1/cs/agent-graph-eval/results/{itemResultId}/trace?tenantId=1
```

重点字段：

```text
nodeName
nodeStatus
outputSummaryJson
agentRunId
```

---

## 6. 查看在线自动评估事件

真实用户调用 `POST /api/v1/cs/agent/chat-graph` 后，系统会自动写入 `cs_agent_online_eval_event`。
这个查询接口只是看结果，不是手动触发评估。

```powershell
GET /api/v1/cs/agent-graph-eval/online-events?tenantId=1&limit=100
```

只看自动评估未通过的事件：

```powershell
GET /api/v1/cs/agent-graph-eval/online-events?tenantId=1&autoPassed=false&limit=100
```

重点字段：

```text
graphStatus
intentCode
riskLevel
toolCount
pendingActionCount
traceNodeCount
memoryLoaded
memorySlotCount
memoryRelatedCount
rewriteStrategy
rewriteEffective
rewriteLatencyMs
ragHitStatus
ragCitationCount
estimatedTotalTokens
estimatedCostCny
autoScore
autoPassed
signalsJson
findingsJson
```

说明：`estimatedCostCny` 是按 `customer.agent.eval.cost.*` 配置估算的趋势值，不是供应商账单。
