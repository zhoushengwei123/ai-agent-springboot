# 第七阶段总结：Workflow Orchestrator（LangGraph4j）

当前状态：**第七阶段主链路已打通：StateGraph 编排、`agent_run` 持久化 checkpoint、`pending_action` 审批阻断、确认后恢复全部已接上；退款/通知模板知识也已通过真实上传链路写入 PostgreSQL。**

---

## 1. 本阶段做了什么

按执行顺序：

1. 在 `pom.xml` 引入 `langgraph4j-core`
2. 扩展退款演示数据：订单 DTO、内部订单接口、订单工具输出增加 `customerId`
3. 扩展通知模板编码，补 `ORDER_REFUND_APPROVED`
4. 新增 `springai/workflow/` 包：请求/响应 DTO、状态对象、LLM 节点、工具门面、checkpoint 持久化、Controller、Service
5. 用 LangGraph4j `StateGraph` 实现退款流程：`queryOrder -> queryPolicy -> evaluate -> queryUser -> queryTemplate -> prepareNotification -> summarize`
6. 用 `CompileConfig.interruptBefore("send_notification")` 把高风险通知动作挂到人工审批前
7. 把 LangGraph4j checkpoint 落到现有 `agent_run.messages_snapshot`，把节点状态落到 `agent_run.steps_snapshot`
8. 修改 `PendingActionService.confirm()` 的恢复分发逻辑，新增 Workflow 快照识别与恢复入口
9. 新增两份真实售后知识文档，并通过 `/api/knowledge/upload` 走现有解析、切分、向量化链路入库
10. 去掉第七阶段的退款知识 fallback，改为依赖真实知识库
11. 增加 Rerank “空结果回退到原始 RRF 排序”的保护，避免精排把真实召回全过滤掉
12. 补单测：可退款阻断、确认后恢复、不可退款直接结束、Rerank 空结果保护
13. 做命令验证：编译、单测、启动应用、上传知识文档、检索验证、真实调用 `/api/v2/workflow/order-refund`

涉及文件：

- `pom.xml`
- `src/main/java/com/example/aiagent/dto/InternalOrderResponse.java`
- `src/main/java/com/example/aiagent/controller/InternalOrderController.java`
- `src/main/java/com/example/aiagent/tool/QueryOrderStatusTool.java`
- `src/main/java/com/example/aiagent/tool/KnowledgeQueryTool.java`
- `src/main/java/com/example/aiagent/tool/SendNotificationTool.java`
- `src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java`
- `src/main/java/com/example/aiagent/service/rerank/RerankService.java`
- `src/main/java/com/example/aiagent/service/PendingActionService.java`
- `src/main/resources/application.yml`
- `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowRequest.java`
- `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowResponse.java`
- `src/main/java/com/example/aiagent/springai/workflow/dto/WorkflowStepTrace.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundDecision.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundNotificationPlan.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowState.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowToolFacade.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowLlmService.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointStore.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointSaver.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowService.java`
- `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowController.java`
- `docs/knowledge-base/after-sales-refund-policy.md`
- `docs/knowledge-base/refund-notification-template.md`
- `src/test/java/com/example/aiagent/service/rerank/RerankServiceTest.java`
- `src/test/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowServiceTest.java`

---

## 2. 为什么要做

这一阶段解决的是：**复杂业务流程不能只靠 ReAct + prompt 硬凑，必须显式交给后端状态机控制。**

如果不做：

- `RAG -> 工具 -> 审批 -> 通知 -> 总结` 这种多分支流程只能塞进一段大 prompt，状态不可见
- 一旦中途需要人工确认，纯 Agent 很难优雅暂停并跨请求恢复
- 失败时不知道停在哪一步，也没法只重放后半段
- 面试里只能说“我做了一个会调工具的 Agent”，讲不出 Workflow 和 Agent 的边界

第七阶段的重点不是“再做一个更大的 Agent”，而是把复杂售后流程拆成**节点 / 边 / 状态 / checkpoint**。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么引入 `langgraph4j-core`，而不是继续堆 Advisor

推荐原因：

- Advisor 链擅长“线性前后置增强”，不擅长表达显式分支
- 第七阶段的业务不是单轮工具循环，而是固定业务节点流
- LangGraph4j 的 `StateGraph` 天然就是“节点 + 条件边 + checkpoint”的模型

取舍：

- 节点内部 LLM 仍然直接用 Spring AI `ChatClient`
- 主流程状态机交给 LangGraph4j

也就是：**LangGraph4j 管流程，Spring AI 管局部智能。**

### 3.2 为什么 checkpoint 不新开表，而是先落到 `agent_run`

本轮没有直接引入 LangGraph4j 官方 PostgresSaver，而是做了一个 `CheckpointSaver -> agent_run` 适配层。

原因：

- 前 6 阶段已经把“可恢复执行”的总账统一收口到 `agent_run`
- 第七阶段重点是 Workflow 编排，不是再铺一套新账本
- 用 `messages_snapshot` 存 checkpoint、`steps_snapshot` 存节点状态，能直接复用现有 `pending_action + agent_run` 主线

代价：

- `agent_run.messages_snapshot` 在第七阶段不再是“message 数组”，而是“checkpoint 数组”
- 这要求 `PendingActionService` 用 JSON 形状识别当前恢复引擎

### 3.3 为什么用 `interruptBefore("send_notification")`

这是第七阶段最关键的设计。

目标不是“图里直接发通知”，而是：

```text
图跑到 send_notification 前
-> LangGraph4j 中断
-> 业务层创建 pending_action
-> 用户确认
-> 图从 checkpoint 恢复，并跳过已在图外执行的动作节点
```

这样做的好处：

- 动作型工具仍然走 Human Approval
- Graph 不会误执行有副作用动作
- 恢复时不用从头跑，只要 `updateState(..., asNode="send_notification")` 推进到下一节点

### 3.4 为什么要单独做 `ToolFacade` 和 `LlmService`

因为第七阶段要刻意强调“流程控制”和“局部智能”的边界。

拆分后：

- `OrderRefundWorkflowToolFacade`：订单查询、用户查询、RAG 检索
- `OrderRefundWorkflowLlmService`：退款资格判断、通知方案生成、结果总结
- `OrderRefundWorkflowService`：只关心图怎么走、何时阻断、何时恢复

这样阅读和测试都更清楚。

### 3.5 为什么这次要把真实售后知识写进数据库

第七阶段原本只接了 HR / 制度知识库，Workflow 里的退款规则和通知模板靠代码 fallback 顶着。

这次把它补成真实线上形态，原因有三个：

1. **让 `queryKnowledge` 真正参与退款流程**
   - 订单退款资格判断不再靠代码写死
   - 而是依赖 PostgreSQL 里的 `knowledge_document / knowledge_chunk / embedding`

2. **让检索链路能被独立验证**
   - 可以直接调用 `/api/knowledge/upload`
   - 再调 `/api/knowledge/search`
   - 不必只通过 Workflow 间接观察

3. **让仓库里保留可复现的知识源文件**
   - `docs/knowledge-base/after-sales-refund-policy.md`
   - `docs/knowledge-base/refund-notification-template.md`

这两份 Markdown 不是“说明文档”，而是这次真实入库的数据源。

### 3.6 为什么要加“Rerank 空结果保护”

真实售后知识入库后，召回链路已经能找到相关 chunk，但本地 `llm-judge` 精排对中文制度类内容打分偏保守，
会出现：

```text
向量/BM25 已召回到真实相关 chunk
-> Rerank 全部打到阈值以下
-> 最终 topResults = []
```

这会让上层误以为“知识库里没有内容”。

所以本轮加了一个生产化保护：

```text
如果精排后一个结果都不剩
-> 回退到原始 RRF 排序结果
```

这不是伪造知识，也不是回到硬编码 fallback，而是对**同一批真实候选**做 fail-open 保护。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `pom.xml` | 修改 | 引入 `langgraph4j-core` 依赖 |
| `src/main/java/com/example/aiagent/dto/InternalOrderResponse.java` | 修改 | 订单 DTO 增加 `customerId` |
| `src/main/java/com/example/aiagent/controller/InternalOrderController.java` | 修改 | 补 `O1001` / `O1002` 退款演示订单 |
| `src/main/java/com/example/aiagent/tool/QueryOrderStatusTool.java` | 修改 | 手写版订单工具把 `customerId` 透出给上层 |
| `src/main/java/com/example/aiagent/tool/KnowledgeQueryTool.java` | 修改 | 手写版知识工具描述补充退款/通知模板领域 |
| `src/main/java/com/example/aiagent/tool/SendNotificationTool.java` | 修改 | 增加 `ORDER_REFUND_APPROVED` 模板编码 |
| `src/main/java/com/example/aiagent/springai/tool/SpringAiTools.java` | 修改 | Spring AI 版工具透出 `customerId`，并支持退款通知模板与退款知识描述 |
| `src/main/java/com/example/aiagent/service/rerank/RerankService.java` | 修改 | 增加精排空结果时回退到原始 RRF 排序的保护 |
| `src/main/java/com/example/aiagent/service/PendingActionService.java` | 修改 | 识别 Workflow checkpoint，并把 confirm 后恢复分发到第七阶段 Service |
| `src/main/resources/application.yml` | 修改 | 调整 rerank `min-score`，适配中文售后知识检索 |
| `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowRequest.java` | 新增 | 第七阶段请求体 |
| `src/main/java/com/example/aiagent/springai/workflow/dto/OrderRefundWorkflowResponse.java` | 新增 | 第七阶段响应体 |
| `src/main/java/com/example/aiagent/springai/workflow/dto/WorkflowStepTrace.java` | 新增 | 节点状态快照 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundDecision.java` | 新增 | 退款资格判断结果对象 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundNotificationPlan.java` | 新增 | 通知方案对象 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowState.java` | 新增 | LangGraph4j 状态字段收口 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowToolFacade.java` | 新增 | 工具/RAG 门面 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowLlmService.java` | 新增 | 局部智能节点实现 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointStore.java` | 新增 | `agent_run` 与 checkpoint 的序列化适配 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowCheckpointSaver.java` | 新增 | LangGraph4j `BaseCheckpointSaver` 适配器 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowService.java` | 新增 | 第七阶段主编排：建图、阻断、恢复、收尾 |
| `src/main/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowController.java` | 新增 | 暴露 `/api/v2/workflow/order-refund` 与 confirm 接口 |
| `docs/knowledge-base/after-sales-refund-policy.md` | 新增 | 退款规则真实知识源文件 |
| `docs/knowledge-base/refund-notification-template.md` | 新增 | 通知模板真实知识源文件 |
| `src/test/java/com/example/aiagent/service/rerank/RerankServiceTest.java` | 新增 | 验证精排空结果会回退到原始召回结果 |
| `src/test/java/com/example/aiagent/springai/workflow/OrderRefundWorkflowServiceTest.java` | 新增 | 第七阶段核心单测 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

真实输出：

```text
[INFO] --- compiler:3.14.1:compile (default-compile) @ ai-agent-springboot ---
[INFO] Nothing to compile - all classes are up to date.
[INFO] BUILD SUCCESS
```

结论：

- 第七阶段新增依赖与源码可正常编译

### 5.2 单元测试验证

命令：

```powershell
mvn "-Dtest=RerankServiceTest,OrderRefundWorkflowServiceTest" test
```

真实输出：

```text
[INFO] Running com.example.aiagent.service.rerank.RerankServiceTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.example.aiagent.springai.workflow.OrderRefundWorkflowServiceTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

覆盖点：

- 可退款时在 `send_notification` 前阻断
- confirm 后从 checkpoint 恢复并完成总结
- 不满足退款条件时直接结束，后续节点标记为 `SKIPPED`
- 精排把结果全过滤空时，会回退到原始 RRF 结果

### 5.3 启动验证

先直接用默认端口启动：

```powershell
mvn -DskipTests spring-boot:run
```

真实输出（失败）：

```text
APPLICATION FAILED TO START
Description:
Web server failed to start. Port 8081 was already in use.
```

结论：

- 应用本身没有代码启动异常
- 失败原因是 **8081 端口被占用**

改用 8083 重新启动：

```powershell
mvn -DskipTests spring-boot:run "-Dspring-boot.run.arguments=--server.port=8083"
```

真实输出（成功）：

```text
Tomcat started on port 8083 (http) with context path '/'
Started AiAgentApplication in 4.381 seconds
```

### 5.4 真实知识库入库验证

上传命令：

```powershell
curl.exe -X POST http://127.0.0.1:8083/api/knowledge/upload `
  -F "file=@docs/knowledge-base/after-sales-refund-policy.md;type=text/markdown"

curl.exe -X POST http://127.0.0.1:8083/api/knowledge/upload `
  -F "file=@docs/knowledge-base/refund-notification-template.md;type=text/markdown"
```

真实结果：

```text
after-sales-refund-policy.md      -> documentId=7
refund-notification-template.md   -> documentId=6
```

统计接口：

```powershell
Invoke-RestMethod http://127.0.0.1:8083/api/knowledge/stats
```

真实结果结论：

- `totalDocuments = 3`
- `totalChunks = 23`
- `vectorizedChunks = 23`
- `READY = 3`
- `pendingChunks = 0`

也就是说：

- 原有员工手册 14 个 chunk
- 新增退款规则 5 个 chunk
- 新增通知模板 4 个 chunk

### 5.5 检索验证

检索退款规则：

```powershell
$body = @{ query = '退款规则'; topK = 3 } | ConvertTo-Json
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8083/api/knowledge/search' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body
```

真实结果结论：

- `resultCount = 3`
- Top source 命中 `after-sales-refund-policy`

检索通知模板：

```powershell
$body = @{ query = '退款通过通知模板 ORDER_REFUND_APPROVED'; topK = 3 } | ConvertTo-Json
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8083/api/knowledge/search' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body
```

真实结果结论：

- `resultCount = 1`
- 命中 `refund-notification-template`

### 5.6 真实接口联调

命令：

```powershell
$body = @{
  conversationId = $null
  orderNo = 'O1002'
  userMessage = '帮我看一下订单 O1002 是否能退款，如果能就通知客户。'
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8083/api/v2/workflow/order-refund' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body
```

真实结果结论（最新回归）：

- `conversationId = 7a913b4f-6624-44c3-acc8-d6946c90cfef`
- `runId = 54`
- `status = DONE`
- `pendingActionId = null`
- 节点状态：
  - `query_order = COMPLETED`
  - `query_refund_policy = COMPLETED`
  - `evaluate_eligibility = COMPLETED`
  - `query_customer / query_notification_template / prepare_notification / send_notification = SKIPPED`
  - `summarize_result = COMPLETED`

最终回答（服务端日志中的真实中文内容）：

```text
结论：订单 O1002 无法申请无理由退款，因此无需通知客户。
关键原因：该订单已超过签收后 7 天的退款窗口。
```

### 5.7 可退款分支 + confirm 恢复验证

启动可退款流程：

```powershell
$body = @{
  conversationId = $null
  orderNo = 'O1001'
  userMessage = '帮我看一下订单 O1001 是否能退款，如果能就通知客户。'
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8083/api/v2/workflow/order-refund' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body
```

真实结果结论：

- `runId = 55`
- `status = BLOCKED_ON_CONFIRM`
- `pendingActionId = 25`
- `query_notification_template = COMPLETED`
- `send_notification = BLOCKED`

确认执行：

```powershell
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8083/api/v2/workflow/order-refund/25/confirm'
```

真实结果结论：

- `status = DONE`
- `send_notification = COMPLETED`
- `summarize_result = COMPLETED`

最终回答（服务端日志中的真实中文内容）：

```text
结论：订单 O1001 已确认符合退款条件，系统已为客户生成并发送退款通知。
关键原因：订单仍在 7 天无理由退款窗口内，且通知步骤已经执行。
```

这说明第七阶段现在走的是：

```text
真实知识库检索
-> Workflow 判断
-> pending_action 审批
-> confirm 后恢复
```

而不是代码 fallback。

### 5.8 关于终端乱码的结论

`Invoke-RestMethod` 在当前 PowerShell 会话里把中文显示成了类似 `ç»è®º` 的乱码。

判断结果：

- **接口返回体本身没有坏**
- **`target/workflow-order-refund-raw.json` 的原始字节是正常 UTF-8**
- 例如 `answer` 字段开头的字节是 `E7 BB 93 E8 AE BA`，对应中文“结论”

结论一句话：

**文件未坏，属于终端显示编码问题。**

---

## 6. 一道面试常问八股文题目

### 题目

**为什么复杂业务不用纯 ReAct，要用 Workflow？**

### 标准答案

1. **ReAct 擅长开放式探索，不擅长显式业务状态机**
   - ReAct 的优势是“边想边做”
   - 但复杂企业流程往往有固定步骤、固定分支、固定审批点

2. **Workflow 更适合表达可审计、可恢复、可重试的主流程**
   - 每一步都有明确节点名和状态
   - 中断后可以从 checkpoint 恢复
   - 失败时能定位是哪一步失败

3. **高风险动作需要和主流程控制分离**
   - 例如退款、赔付、发通知
   - 不应该让模型一句话直接执行
   - 应该在 Workflow 里显式插入审批/阻断节点

4. **Agent 仍然有价值，但应该收缩到局部智能判断**
   - 比如资格判断、通知文案润色、最终总结
   - 不要让 Agent 接管整个企业流程

### 本项目如何体现

第七阶段的订单退款流就是典型例子：

```text
queryOrder
-> queryRefundPolicy
-> evaluateEligibility (ChatClient)
-> queryUser
-> queryNotificationTemplate
-> interruptBefore(send_notification)
-> pending_action confirm
-> summarizeResult (ChatClient)
```

体现点：

- 主流程由 `StateGraph` 固定下来
- 只有 `evaluateEligibility` 和 `summarizeResult` 让模型做判断/生成
- `send_notification` 不直接执行，而是进入 `pending_action`
- checkpoint 落到 `agent_run`，可以跨请求恢复

### 加分点 / 深挖追问

1. **Workflow 和 Agent 的边界怎么划？**
   - 固定业务步骤、审批、状态迁移用 Workflow
   - 语义判断、文案生成、局部决策用 Agent / ChatClient

2. **为什么不直接把审批也做成一个普通工具节点？**
   - 因为审批本质是“跨请求暂停 + 外部人类输入”
   - 它不是一次同步函数调用

3. **恢复时为什么用 `updateState(..., asNode="send_notification")`？**
   - 因为真实通知已经在图外执行过
   - 恢复时应该把结果写回状态，并把指针推进到下一节点，而不是重复执行动作
