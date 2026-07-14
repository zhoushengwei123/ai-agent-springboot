# AgentGraph 全链路评估模块阶段总结

> 阶段状态：已完成第一版  
> 主题：对 `chatWithGraph` 做全链路评估地基（离线回归 + 在线自动评估 + memory/rewrite/rag/latency/cost 指标）  
> 验证时间：2026-07-07

---

## 1. 本阶段做了什么

执行顺序：

1. 阅读 `AgentGraphRequest` / `AgentGraphResponse`，确认 `chatWithGraph` 已返回 `intent`、`toolResults`、`pendingActions`、`trace`。
2. 新增 `customer/agent/eval` 包，建立评估数据集、样本、run、结果、trace event 五类实体和 Mapper。
3. 修改 `AiAgentApplication`，加入 `customer.agent.eval.mapper` 扫描。
4. 新增 `AgentGraphEvalScorer`，离线回归评分覆盖 `intent`、`tools`、`approval`、`answer` 四个关键节点。
5. 新增 `AgentGraphEvalService`，负责创建 dataset/item、运行真实 `CustomerServiceAgentGraphService.start()`、保存 result 和 trace。
6. 新增 `AgentGraphOnlineEvalService`，真实 `chatWithGraph` 每次执行完成后自动生成在线评估事件。
7. 修改 `CustomerServiceAgentGraphService.start()`，在 DONE / BLOCKED / FAILED 三类返回点自动记录在线评估。
8. 新增 `AgentGraphEvalController`，暴露离线回归接口和在线事件查询接口。
9. 新增建表 SQL：`docs/sql/customer-agent-eval-schema.sql`。
10. 新增第一版调用指南：`docs/study-notes/agentgraph-eval-first-run-guide.md`。
11. 补强 `AgentGraphResponse.observability`，让 `memory_load`、`query_rewrite`、`rag_answer` 输出机器可读指标。
12. 新增 `AgentGraphEvalObservationExtractor`，统一提取 `memory/queryRewrite/rag/latency/cost` 指标。
13. 扩展在线事件表和前端看板，展示 memory、rewrite、RAG、估算 token、估算成本。
14. 执行 `mvn -DskipTests compile` 和 `frontend/npm run build` 验证通过。

---

## 2. 为什么要做

单点评估不能回答 Agent 是否真的可用。

例如：

```text
意图识别正确，不代表工具调用正确。
RAG 检索命中，不代表最终回答没有动作幻觉。
动作工具生成 pending_action，不代表模型没有说“已经退款”。
```

本阶段解决的是两类评估：

```text
离线回归评估：
  用一批 golden eval cases 跑真实 chatWithGraph，
  按 expectedJson 检查意图、工具、审批、最终回答是否符合预期。

在线自动评估：
  用户真实 query 跑完 chatWithGraph 后，
  自动记录 graphStatus、intent、toolCount、pendingActionCount、traceNodeCount、
  actionHallucination 等质量信号。
```

不做的代价：

```text
1. 每次改意图模型/RAG/prompt/工具后，只能靠手工点几条接口。
2. 无法判断新版本是否回归。
3. 动作审批这类高风险链路缺少自动门禁。
4. 后续训练 intent classifier 后，无法验证它接入 AgentGraph 后是否真的提升系统质量。
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么新建 `customer/agent/eval`，不塞进旧 `EvaluationService`

旧 `EvaluationService` 主要评 RAG 检索和 RAG answer 门禁。

本阶段评的是完整 AgentGraph：

```text
intent -> memory -> rewrite -> context -> tool -> approval -> rag -> final answer
```

职责不同，所以单独建包，避免把 RAG Eval 和 Agent Eval 混成一个大 Service。

### 3.2 为什么把 `trace` 和 `observability` 分开

`trace` 给人看，`observability` 给系统算指标。

```text
trace.summary = “加载会话记忆：activeOrderNo=RO-000001，槽位数=1”
observability.memory = {"loaded":true,"slotCount":1,"relatedMemoryCount":2}
```

如果只靠 trace 文案做统计，后续改一句中文描述就会影响评估系统。
所以本次补强在 `AgentGraphResponse` 增加 `observability`，把 memory、query rewrite、RAG 等指标结构化。

### 3.3 为什么直接调用真实 `CustomerServiceAgentGraphService.start`

评估目标是验证生产链路，不是模拟链路。

如果复制一套 mock 流程：

```text
指标可能很好看，但不能代表真实 chatWithGraph。
```

所以本阶段 Runner 直接调用真实 AgentGraph。

### 3.4 为什么第一版用规则评分，不用 LLM Judge

规则评分稳定、便宜、可解释。

这些检查不需要 LLM：

```text
期望 intentCode 是否一致
期望工具是否被调用
是否生成 pending_action
答案是否包含“已经退款”等禁用话术
```

LLM Judge 适合后续补语义质量，不适合作为第一版唯一裁判。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/AiAgentApplication.java` | 修改 | 增加 AgentGraph Eval Mapper 扫描 |
| `src/main/java/com/example/aiagent/customer/agent/eval/entity/*` | 新增 | 评估 dataset/item/run/result/trace 表实体 |
| `src/main/java/com/example/aiagent/customer/agent/eval/mapper/*` | 新增 | MyBatis-Plus Mapper |
| `src/main/java/com/example/aiagent/customer/agent/eval/dto/*` | 新增 | 创建 dataset/item/run 的请求与响应 DTO |
| `src/main/java/com/example/aiagent/customer/agent/eval/scorer/AgentGraphEvalScorer.java` | 新增 | 第一版规则评分器 |
| `src/main/java/com/example/aiagent/customer/agent/eval/config/AgentGraphEvalCostProperties.java` | 新增 | 成本估算单价配置 |
| `src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphEvalObservationExtractor.java` | 新增 | 统一提取 memory/rewrite/rag/latency/cost 指标 |
| `src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphEvalService.java` | 新增 | 执行真实 AgentGraph 并保存评估结果 |
| `src/main/java/com/example/aiagent/customer/agent/eval/service/AgentGraphOnlineEvalService.java` | 新增 | 真实 chatWithGraph 流量自动生成质量评估事件 |
| `src/main/java/com/example/aiagent/customer/agent/eval/controller/AgentGraphEvalController.java` | 新增 | 暴露评估 API |
| `src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 在图执行返回点自动记录在线评估，并写入结构化 observability |
| `src/main/java/com/example/aiagent/customer/agent/graph/dto/AgentGraphResponse.java` | 修改 | 增加 `observability` 字段 |
| `src/main/java/com/example/aiagent/customer/agent/graph/CustomerServiceAgentState.java` | 修改 | 增加 `OBSERVABILITY` 状态 key |
| `frontend/src/views/eval/AgentGraphEvalView.vue` | 修改 | 看板展示 memory/rewrite/rag/token/cost |
| `frontend/src/types/eval.ts` | 修改 | 增加在线评估事件新字段类型 |
| `docs/sql/customer-agent-eval-schema.sql` | 新增 | PostgreSQL 建表脚本 |
| `docs/study-notes/agentgraph-eval-first-run-guide.md` | 新增 | 第一版接口调用指南 |
| `docs/study-notes/stage-agentgraph-eval-summary.md` | 新增 | 本阶段总结 |
| `docs/study-notes/stage-agentgraph-eval-code-reading-guide.md` | 新增 | 本阶段代码阅读指南 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

真实输出结论：

```text
BUILD SUCCESS
Compiling 545 source files
Total time: 15.349 s
```

说明：

```text
编译中出现 Jackson / Kafka deprecation warning，是项目已有兼容告警，不是本阶段新增错误。
```

### 5.2 前端构建验证

命令：

```powershell
cd frontend
npm run build
```

真实输出结论：

```text
vue-tsc --noEmit && vite build
✓ built in 17.27s
```

说明：

```text
Sass legacy-js-api 和 chunk size 是现有依赖/打包警告，不是本次功能错误。
```

### 5.3 接口验收说明

本轮没有启动应用做真实 HTTP 验收，因为需要先执行：

```powershell
docs/sql/customer-agent-eval-schema.sql
```

并确保本地有匹配的 `tenantId/customerId/orderNo` 种子数据。

可复制调用流程见：

```text
docs/study-notes/agentgraph-eval-first-run-guide.md
```

---

## 6. ★ 一道面试常问八股文题目

### 题目

生产级 Agent 系统应该怎么做评估？为什么不能只看最终回答？

### 标准答案

1. Agent 是多节点系统，最终回答只是最后结果，不能定位中间错误。
2. 生产评估要分层：
   - 意图识别：intent accuracy、risk recall、OOS recall
   - 记忆：memory recall、slot hit rate
   - RAG：Recall@K、MRR、NDCG、citation hit
   - 工具：tool precision、tool recall、参数正确率
   - 审批：副作用动作是否进入 pending_action
   - 最终回答：grounding、禁用话术、动作幻觉
3. 评估必须跑真实生产链路，而不是复制 mock 逻辑。
4. 结果要可复现、可对比、可回归，最好有 baseline diff 和发布门禁。

### 本项目如何体现

本阶段新增 `AgentGraphEvalService`：

```text
eval item
  -> 真实 CustomerServiceAgentGraphService.start()
  -> AgentGraphEvalScorer
  -> cs_agent_eval_item_result
  -> cs_agent_eval_trace_event
```

第一版先评：

```text
intent / tools / approval / answer
```

### 加分点 / 深挖追问

追问：为什么不用 LLM Judge 直接评？

答：LLM Judge 可以做语义质量评估，但不能替代确定性门禁。像“是否调用了 expectedToolNames”“是否生成 pending_action”“是否出现已经退款”这类问题，用规则更稳定、可解释、便宜。
