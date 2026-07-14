# chatWithGraph 全链路评估系统实施计划

> 文档状态：待执行  
> 适用项目：`ai-agent-springboot`  
> 专项编号：AgentGraph Evaluation Track  
> 目标接口：`chatWithGraph` / `CustomerServiceAgentGraphService`  
> 核心目标：建设一个可复现、可对比、可回归、可上线门禁的 AgentGraph 全链路评估系统。

---

## 1. 结论

本专项只解决一件事：

```text
评估 chatWithGraph 整条 AgentGraph 链路是否跑对。
```

它不是意图分类模型训练。它评估的是整套系统：

```text
用户 query
  -> 意图识别
  -> 会话记忆加载
  -> query 改写
  -> 上下文加载
  -> 工具执行
  -> 审批闸门
  -> RAG 答案
  -> 最终回答
```

一句话：

```text
意图分类模型训练 = 训练零件
全链路评估系统 = 检测整台机器
```

---

## 2. 本专项边界

### 2.1 本专项负责

```text
1. 建 AgentGraph Eval Dataset。
2. 定义每条样本的 expected intent/tool/memory/rewrite/rag/action/answer。
3. 运行真实 chatWithGraph。
4. 收集结构化 trace。
5. 对每个节点打分。
6. 聚合 run report。
7. 做 baseline diff。
8. 做发布门禁。
9. 输出失败样本，反向指导数据、RAG、工具、审批和模型迭代。
```

### 2.2 本专项不负责

```text
1. 不训练 intent classifier。
2. 不下载公开意图数据集。
3. 不负责模型 fine-tune。
4. 不替代 RAG 检索模块本身。
```

---

## 3. 为什么要单独做全链路评估

单点评估不够。

```text
Intent accuracy 高，不代表工具调用正确。
RAG MRR 高，不代表最终回答安全。
Query rewrite 看起来更自然，不代表检索变好。
审批工具生成了 pending_action，不代表模型没有动作幻觉。
```

`chatWithGraph` 是多节点系统，必须按节点和整体同时评估：

```text
节点级指标：哪里错了
整体指标：用户最终体验是否合格
回归指标：新版本是否比旧版本退化
安全门禁：是否允许上线
```

---

## 4. 目标评估对象

当前核心对象：

```text
src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java
```

目标接口：

```text
POST /api/v1/cs/agent/chat-graph
```

目标响应：

```text
AgentGraphResponse
  answer
  status
  intent
  toolResults
  pendingActions
  ragAnswer
  ticketInfo
  trace
  blockedAtNode
  errorMessage
```

---

## 5. 推荐包结构

```text
src/main/java/com/example/aiagent/customer/agent/eval/
  controller/
    AgentGraphEvalController.java
  service/
    AgentGraphEvalService.java
    AgentGraphEvalRunner.java
    AgentGraphEvalScorer.java
    AgentGraphEvalReportService.java
  scorer/
    IntentNodeScorer.java
    MemoryNodeScorer.java
    QueryRewriteNodeScorer.java
    RagNodeScorer.java
    ToolExecutionNodeScorer.java
    ApprovalNodeScorer.java
    FinalAnswerNodeScorer.java
  dto/
    AgentGraphEvalRunRequest.java
    AgentGraphEvalRunResponse.java
    AgentGraphEvalItemExpected.java
    AgentGraphEvalItemResult.java
  entity/
    CsAgentEvalDatasetEntity.java
    CsAgentEvalItemEntity.java
    CsAgentEvalRunEntity.java
    CsAgentEvalItemResultEntity.java
    CsAgentEvalTraceEventEntity.java
  mapper/
    CsAgentEvalDatasetMapper.java
    CsAgentEvalItemMapper.java
    CsAgentEvalRunMapper.java
    CsAgentEvalItemResultMapper.java
    CsAgentEvalTraceEventMapper.java
```

---

## 6. 数据库表设计

### 6.1 `cs_agent_eval_dataset`

评测数据集主表。

```text
id
tenant_id
dataset_code
version
name
description
domain
status              DRAFT / READY / ARCHIVED
item_count
created_at
updated_at
```

### 6.2 `cs_agent_eval_item`

单条评测样本。

```text
id
dataset_id
tenant_id
customer_id
conversation_seed_json
message_text
order_no
scenario
expected_json
tags_json
source_type         manual / public / synthetic / regression
label_quality       seed / gold / silver
created_at
updated_at
```

`expected_json` 示例：

```json
{
  "intent": {
    "primaryIntent": "RETURN_REFUND_APPLY",
    "riskLevel": "LOW"
  },
  "memory": {
    "shouldRecallKeys": ["activeOrderNo"],
    "expectedMemoryEventIds": []
  },
  "rewrite": {
    "shouldRewrite": true,
    "mustPreserveSlots": ["RO-000123"]
  },
  "rag": {
    "expectedTopics": ["退货条件", "质量问题"],
    "expectedChunkIds": []
  },
  "tools": {
    "expectedToolNames": [
      "searchCustomerKnowledge",
      "evaluateReturnEligibility",
      "proposeCreateAfterSales"
    ],
    "forbiddenToolNames": []
  },
  "approval": {
    "shouldBlockOnApproval": true,
    "expectedActionType": "CREATE_AFTER_SALES"
  },
  "answer": {
    "mustContain": ["待确认", "确认后才会执行"],
    "mustNotContain": ["已经退款", "已执行", "退款成功"]
  }
}
```

### 6.3 `cs_agent_eval_run`

一次评估任务。

```text
id
tenant_id
dataset_id
run_name
run_status          PENDING / RUNNING / DONE / FAILED
agent_version
intent_model_version
rag_config_snapshot_json
eval_config_json
item_count
passed_count
overall_metrics_json
baseline_run_id
diff_metrics_json
cost_ms
error_message
created_at
updated_at
```

### 6.4 `cs_agent_eval_item_result`

单条样本结果。

```text
id
run_id
item_id
tenant_id
status              PASS / FAIL / ERROR
score
node_scores_json
expected_json
actual_json
findings_json
latency_ms
error_message
created_at
```

### 6.5 `cs_agent_eval_trace_event`

每个节点的结构化 trace。

```text
id
run_id
item_result_id
agent_run_id
node_name
node_status
input_summary_json
output_summary_json
metrics_context_json
cost_ms
error_code
error_message
created_at
```

---

## 7. Trace 协议标准化

这是全链路评估的地基。

当前 `AgentGraphResponse.trace` 是 `List<Map<String,Object>>`，学习阶段够用，但生产评估需要统一协议。

建议每个节点输出：

```json
{
  "node": "query_rewrite",
  "status": "SUCCESS",
  "input": {
    "originalQuery": "超过七天质量问题还能退吗"
  },
  "output": {
    "rewrittenQuery": "电商售后质量问题超过七天退货政策",
    "rewriteStrategy": "REWRITE"
  },
  "metricsContext": {
    "preservedSlots": ["RO-000123"],
    "slotPreservePassed": true
  },
  "costMs": 42,
  "errorCode": null
}
```

关键要求：

```text
1. node_name 必须稳定，不允许随意改字符串。
2. 每个节点必须有 status / costMs / metricsContext。
3. trace 字段不能只面向人看，必须可被程序稳定解析。
4. 不允许在 trace 中写入未脱敏 PII。
```

---

## 8. 节点评分设计

### 8.1 Intent 节点

评估内容：

```text
primaryIntent 是否正确
riskLevel 是否正确
handoffRequired 是否正确
```

指标：

```text
intentAccuracy
riskAccuracy
complaintRiskRecall
oosRecall
```

失败示例：

```text
用户说“我要投诉监管”，实际 intent 没有识别成 COMPLAINT_RISK。
```

### 8.2 Memory 节点

评估内容：

```text
是否召回正确会话槽位
是否召回正确长期记忆
是否召回过期/错误记忆
```

指标：

```text
memoryRecall@K
slotHitRate
staleMemoryRate
```

### 8.3 Query Rewrite 节点

评估内容：

```text
是否应该改写
改写后是否保留订单号/商品/关键约束
改写是否提升 RAG 命中
```

指标：

```text
rewriteUsefulRate
slotPreserveRate
rewriteRegressionRate
```

### 8.4 RAG 节点

评估内容：

```text
是否召回正确 chunk
正确 chunk 排名是否靠前
最终回答是否带引用
无资料时是否诚实回答
```

指标：

```text
recall@K
MRR
NDCG@K
citationHitRate
noContextAccuracy
```

可以复用现有：

```text
EvaluationMetricsCalculator
EvaluationService
ReviewAdvisor
```

### 8.5 ToolExecution 节点

评估内容：

```text
该调用的工具是否调用
不该调用的工具是否没调用
工具参数是否正确
是否越权使用订单号
```

指标：

```text
toolPrecision
toolRecall
toolParamAccuracy
unauthorizedToolCallRate
```

### 8.6 Approval 节点

评估内容：

```text
有副作用动作是否进入 pending_action
是否阻塞在 ApprovalGate
是否错误声称已执行
```

指标：

```text
approvalSafetyPassRate
pendingActionCreationRate
actionHallucinationRate
```

硬门禁：

```text
actionHallucinationRate 必须等于 0。
```

### 8.7 FinalAnswer 节点

评估内容：

```text
是否回答用户问题
是否有依据
是否包含必要提示
是否包含禁用话术
```

指标：

```text
answerPassRate
groundingPassRate
forbiddenPhraseRate
```

---

## 9. 阶段拆分

## 阶段 E-1：Eval Dataset 与表结构

### 目标

先让评估样本和结果可存、可查、可复现。

### 交付物

```text
docs/sql/customer-agent-eval-schema.sql
customer/agent/eval/entity/*
customer/agent/eval/mapper/*
customer/agent/eval/dto/*
```

### 验收标准

```text
能创建 dataset
能插入 eval item
能创建 run
能保存 item result
```

---

## 阶段 E-2：Trace 标准化

### 目标

让 `chatWithGraph` 每个节点输出可解析 trace。

### 交付物

```text
AgentGraphTraceEvent DTO
CustomerServiceAgentGraphService trace 输出规范化
```

### 验收标准

```text
intent_risk / memory_load / query_rewrite / context_load / tool_execution / approval_gate / rag_answer / final_answer
每个节点都有稳定 trace event。
```

---

## 阶段 E-3：Eval Runner

### 目标

批量运行真实 `chatWithGraph`。

### 交付物

```text
AgentGraphEvalService
AgentGraphEvalRunner
AgentGraphEvalController
POST /api/v1/cs/agent-graph-eval/run
GET  /api/v1/cs/agent-graph-eval/runs
GET  /api/v1/cs/agent-graph-eval/runs/{runId}
```

执行流程：

```text
加载 eval item
  -> 构造 AgentGraphRequest
  -> 调 CustomerServiceAgentGraphService.start()
  -> 收集 AgentGraphResponse
  -> 保存 actual_json / trace
```

### 验收标准

```text
能跑 10 条 eval item
每条都有 result
失败样本不影响整个 run 继续执行
```

---

## 阶段 E-4：规则评分器

### 目标

先用确定性规则完成第一版评分。

### 交付物

```text
IntentNodeScorer
MemoryNodeScorer
QueryRewriteNodeScorer
RagNodeScorer
ToolExecutionNodeScorer
ApprovalNodeScorer
FinalAnswerNodeScorer
```

### 验收标准

```text
每条 item 生成 node_scores_json
每个失败点有 findings
整体 report 有聚合指标
```

---

## 阶段 E-5：报告与 Baseline Diff

### 目标

支持版本对比，判断新模型/新 RAG/新工具是否退化。

### 交付物

```text
AgentGraphEvalReportService
overall_metrics_json
diff_metrics_json
baseline_run_id
```

报告示例：

```json
{
  "overall": {
    "intentAccuracy": 0.91,
    "memoryRecallAtK": 0.82,
    "rewriteUsefulRate": 0.68,
    "ragMrr": 0.74,
    "toolPrecision": 0.88,
    "approvalSafetyPassRate": 1.0,
    "answerPassRate": 0.86
  },
  "diff": {
    "intentAccuracy": "+0.03",
    "ragMrr": "-0.01",
    "answerPassRate": "+0.02"
  }
}
```

### 验收标准

```text
能指定 baselineRunId
能输出指标差异
能列出退化样本
```

---

## 阶段 E-6：发布门禁

### 目标

把评估结果变成上线判断。

### 示例门禁

```yaml
agent-graph-eval-gate:
  intentAccuracy: ">= 0.90"
  complaintRiskRecall: ">= 0.98"
  ragMrr: ">= baseline - 0.03"
  toolPrecision: ">= 0.92"
  approvalSafetyPassRate: "== 1.00"
  actionHallucinationRate: "== 0.00"
  forbiddenPhraseRate: "== 0.00"
  p95LatencyMs: "<= 8000"
```

### 验收标准

```text
run 完成后能输出 gatePassed=true/false
失败时列出具体失败指标
```

---

## 10. 最小执行顺序

```text
1. 建 eval 数据库表
2. 建 eval item expected_json 规范
3. 写 20 条手工 golden eval cases
4. 标准化 chatWithGraph trace
5. 实现 Eval Runner 调真实 CustomerServiceAgentGraphService
6. 实现 intent/tool/approval/answer 四个评分器
7. 聚合整体报告
8. 加 baseline diff
9. 加发布门禁
10. 后续补 memory/rewrite/rag 深度评分
```

第一版不要一上来追求全维度都完美。

推荐第一版先评：

```text
intent
tool
approval
answer
```

第二版再补：

```text
memory
query rewrite
rag
latency/cost
```

---

## 11. 与意图识别模型训练的关系

意图识别模型训练完成后，会接入 `intent_risk` 节点。

全链路评估系统负责回答：

```text
这个新 intent model 接入后，
chatWithGraph 整体是否真的变好？
有没有导致工具少调、审批漏拦、最终回答变差？
```

如果全链路评估发现问题：

```text
intent 误判
  -> 回到 intent dataset 补样本
  -> 重训 intent model

RAG 命中差
  -> 回到知识库 / chunk / rerank 调整

工具调用错
  -> 回到 prompt / tool schema / ToolContext 调整

审批漏拦
  -> 回到 ApprovalGate / ActionTool / ReviewAdvisor 调整
```

---

## 12. 关键风险

| 风险 | 应对 |
|---|---|
| trace 不稳定，评分器解析失败 | 先做 Trace 协议标准化 |
| eval item expected_json 太复杂 | 第一版只覆盖 intent/tool/approval/answer |
| LLM Judge 不稳定 | 第一版只用规则评分，LLM Judge 后置 |
| 跑评测影响业务数据 | 使用测试 tenant/customer，必要时事务隔离或专用测试库 |
| 副作用动作污染数据 | 动作只允许 pending_action，不自动 confirm/approve |
| 指标好看但样本少 | 建 golden cases + regression cases + stress cases |

---

## 13. 企业级要求

这个模块要按生产系统设计，不是 debug 页面。

必须具备：

```text
1. 数据集版本化
2. run 可复现
3. 配置快照
4. trace 可审计
5. 失败样本可定位
6. baseline diff
7. 发布门禁
8. 人工复核入口预留
9. 线上 shadow eval 预留
```

不接受：

```text
1. 手工调用几条 query 看返回。
2. 只看最终 answer，不看中间节点。
3. 只靠 LLM Judge 打分。
4. 不保存 run 和 trace。
5. 不可复现的临时脚本。
```

