# 智能客服 Agent 平台产品化改造方案（执行版）

> 文档状态：产品化主线全部完成。数据库建表、大规模种子数据、阶段 1-8 + 12-13，以及阶段 2.5 Hybrid 意图识别升级，共 15 个阶段已交付，覆盖智能客服 Agent 平台完整业务闭环（对话→工具→审批→AgentGraph→Copilot→风控→预约→主动服务→质检绩效）。
> 当前范围：产品化改造规划 + 当前落地进度，不包含开源发布计划  
> 基于项目：`ai-agent-springboot`  
> 目标方向：从学习型 Agent 项目升级为可落地、可演示、可写简历的智能客服 Agent 平台

---

## 0. 当前完成进度

本章记录产品化主线的最新真实状态，后续每完成一个阶段都必须同步更新。

已完成：

| 模块 | 状态 | 产物 | 验收结果 |
|---|---|---|---|
| 产品化总规划 | 已完成 | `docs/customer-service-agent-productization-plan.md` | 已明确 10 大行业功能域、交付标准、阶段路线 |
| 数据库总体设计 | 已完成 | `docs/customer-service-agent-database-design.md` | 已升级为 SQL 已落地版 |
| 基础域建表 SQL | 已完成 | `docs/sql/customer-service-schema.sql` | 已写入正式库 `ai_agent` |
| 10 大行业域建表 SQL | 已完成 | `docs/sql/customer-service-industry-schema.sql` | 已写入正式库 `ai_agent` |
| 大规模种子数据 | 已完成 | `docs/sql/customer-service-seed.sql` | dry-run 通过，已写入正式库 `ai_agent` |
| 阶段 1：客服基础域接口 | 已完成 | `src/main/java/com/example/aiagent/customer/` | 租户、客户、会话、消息、工单接口已编译并完成接口验证 |
| 阶段 1 总结文档 | 已完成 | `docs/study-notes/stage-11-customer-service-foundation-summary.md` | 已记录真实命令、接口结果和面试题 |
| 阶段 1 阅读指南 | 已完成 | `docs/study-notes/stage-11-customer-service-foundation-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 2：意图识别与路由 | 已完成 | `src/main/java/com/example/aiagent/customer/intent/` | 规则识别、消息/会话/工单写回、接口验证已完成 |
| 阶段 2 总结文档 | 已完成 | `docs/study-notes/stage-12-intent-routing-summary.md` | 已记录真实命令、接口结果和面试题 |
| 阶段 2 阅读指南 | 已完成 | `docs/study-notes/stage-12-intent-routing-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 2.5：Hybrid 意图识别升级 | 已完成 | `src/main/java/com/example/aiagent/customer/intent/` | 已升级为规则优先 + LLM 结构化补充，并保留风险保守合并和失败回退 |
| 阶段 2.5 总结文档 | 已完成 | `docs/study-notes/stage-12.5-intent-hybrid-summary.md` | 已记录真实编译、单测、GLM 401 探测和 3 类接口结果 |
| 阶段 2.5 阅读指南 | 已完成 | `docs/study-notes/stage-12.5-intent-hybrid-code-reading-guide.md` | 已包含 Hybrid 路由决策、Structured Output 调试顺序和 8 道自测题 |
| 阶段 3：客服知识库 RAG | 已完成 | `src/main/java/com/example/aiagent/customer/rag/` | 已完成 Elasticsearch + IK、pgvector、Weighted RRF、Rerank、Spring AI grounded answer、trace_json，并补充真实售后政策知识库 |
| 阶段 3 总结文档 | 已完成 | `docs/study-notes/stage-13-customer-knowledge-rag-summary.md` | 已记录真实命令、接口结果和面试题 |
| 阶段 3 阅读指南 | 已完成 | `docs/study-notes/stage-13-customer-knowledge-rag-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 4：电商售后 Agent | 已完成 | `src/main/java/com/example/aiagent/customer/retail/` | 订单查询、物流查询、资格判断、售后单、退款待处理、发票、优惠券接口已完成 |
| 阶段 4 总结文档 | 已完成 | `docs/study-notes/stage-14-retail-after-sales-agent-summary.md` | 已记录真实命令、接口结果、数据库联查和面试题 |
| 阶段 4 阅读指南 | 已完成 | `docs/study-notes/stage-14-retail-after-sales-agent-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 4.5：统一 Agent Chat 最小入口 | 已完成 | `src/main/java/com/example/aiagent/customer/agent/` | 已串联意图识别、RAG、物流查询、退款资格建议、最小工单创建 |
| 阶段 4.5 总结文档 | 已完成 | `docs/study-notes/stage-15-customer-agent-chat-summary.md` | 已记录真实命令、接口结果和面试题 |
| 阶段 4.5 阅读指南 | 已完成 | `docs/study-notes/stage-15-customer-agent-chat-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 5：工单自动分流 | 已完成 | `src/main/java/com/example/aiagent/customer/ticket/` | 已实现单工单分流、批量 OPEN 工单分流、分配历史、事件流、SLA、分流日志 |
| 阶段 5 总结文档 | 已完成 | `docs/study-notes/stage-16-ticket-routing-summary.md` | 已记录真实命令、接口结果和面试题 |
| 阶段 5 阅读指南 | 已完成 | `docs/study-notes/stage-16-ticket-routing-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序和断点变量 |
| 阶段 5.5：Spring AI Tool Calling 自主工具编排 | 已完成 | `src/main/java/com/example/aiagent/customer/agent/`、`src/main/java/com/example/aiagent/customer/agent/tool/` | 已新增 `/api/v1/cs/agent/chat-tool-calling`，支持模型自主调用 RAG、物流、订单、退款资格工具，并加入订单号白名单和高风险前置接管 |
| 阶段 5.5 总结文档 | 已完成 | `docs/study-notes/stage-17-agent-tool-calling-summary.md` | 已记录真实编译、物流/RAG/高风险三类接口结果和面试题 |
| 阶段 5.5 阅读指南 | 已完成 | `docs/study-notes/stage-17-agent-tool-calling-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序、断点变量和 allowedOrderNos 工具安全边界 |
| 阶段 5.6：Human Approval / pending_action 安全动作链路 | 已完成 | `src/main/java/com/example/aiagent/customer/approval/`、`src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentActionTools.java` | 已新增 `/api/v1/cs/agent/chat-with-actions` 和 `/api/v1/cs/pending-actions/**`，模型可自主 propose 售后/发券/开票动作，用户确认或主管审批通过后才执行，并采用三事务隔离解决业务失败时 FAILED 状态落库 |
| 阶段 5.6 总结文档 | 已完成 | `docs/study-notes/stage-18-human-approval-summary.md` | 已记录真实编译、4 类验收场景（成功/阻断/拒绝/过期）、三事务隔离设计和 Spring rollback-only 八股文 |
| 阶段 5.6 阅读指南 | 已完成 | `docs/study-notes/stage-18-human-approval-code-reading-guide.md` | 已包含 Apifox 示例、请求 body、调试顺序、三事务断点变量和阶段总流程图 |
| 阶段 5.7：LangGraph4j 客服 AgentGraph | 已完成 | `src/main/java/com/example/aiagent/customer/agent/graph/`、`src/main/java/com/example/aiagent/customer/approval/service/AgentGraphResumeCallback.java` | 已新增 `/api/v1/cs/agent/chat-graph` 和 `/chat-graph/resume`，7 节点 StateGraph（IntentRisk/ContextLoad/Plan/ToolExecution/ApprovalGate/RagAnswer/TicketEscalation/FinalAnswer），interruptBefore+updateState+invoke(null) 中断恢复，与 5.6 审批链路通过 agent_run_id + 回调接口集成 |
| 阶段 5.7 总结文档 | 已完成 | `docs/study-notes/stage-19-agent-graph-summary.md` | 已记录真实编译、3 类验收场景（直通/中断恢复/高风险转人工）、interruptBefore+updateState 八股文 |
| 阶段 5.7 阅读指南 | 已完成 | `docs/study-notes/stage-19-agent-graph-code-reading-guide.md` | 已包含 Apifox 示例、调试顺序、节点断点变量、7 节点流程图和 AgentGraphResumeCallback 解耦设计 |
| 阶段 6：客服 Copilot | 已完成 | `src/main/java/com/example/aiagent/customer/copilot/` | 已新增 `/api/v1/cs/copilot/**`，6 项 AI 辅助能力（会话摘要/推荐回复/知识引用/下一步动作/相似工单/反馈闭环），复用 RAG 和多次独立 LLM 调用，建议落库支持反馈闭环 |
| 阶段 6 总结文档 | 已完成 | `docs/study-notes/stage-20-copilot-summary.md` | 已记录真实编译、6 项验收场景全通、Copilot vs Agent 八股文 |
| 阶段 6 阅读指南 | 已完成 | `docs/study-notes/stage-20-copilot-code-reading-guide.md` | 已包含 Apifox 示例、调试顺序、断点变量、6 能力流程图和 8 道自测题 |
| 阶段 7：投诉与舆情升级 | 已完成 | `src/main/java/com/example/aiagent/customer/risk/` | 已新增 `/api/v1/cs/risk/**`，规则+LLM 两层风险判断，risk_event/complaint_case/risk_escalation 全链路落库，主管 accept/resolve/cancel 工作流，AgentGraph TicketEscalation 自动接入 |
| 阶段 7 总结文档 | 已完成 | `docs/study-notes/stage-21-complaint-risk-summary.md` | 已记录真实编译、4 项验收场景全通、规则+LLM 两层判断八股文 |
| 阶段 7 阅读指南 | 已完成 | `docs/study-notes/stage-21-complaint-risk-code-reading-guide.md` | 已包含 Apifox 示例、调试顺序、LlmRiskAssessor 降级设计、8 道自测题 |
| 阶段 8：预约/改约/取消业务 | 已完成 | `src/main/java/com/example/aiagent/customer/appointment/` | 已新增 `/api/v1/cs/appointments/**`，时段查询/创建预约（容量校验）/改约（状态机+变更日志+上限校验）/取消（容量释放+窗口校验）/状态查询 |
| 阶段 8 总结文档 | 已完成 | `docs/study-notes/stage-22-appointment-summary.md` | 已记录真实编译、3 项验收场景全通、容量管理八股文 |
| 阶段 8 阅读指南 | 已完成 | `docs/study-notes/stage-22-appointment-code-reading-guide.md` | 已包含 Apifox 示例、容量管理设计、8 道自测题 |
| 阶段 12：主动服务提醒 | 已完成 | `src/main/java/com/example/aiagent/customer/proactive/` | 已新增 `/api/v1/cs/proactive/**`，事件驱动主动服务管道（触发→规则匹配→通知任务→发送→日志），支持物流延迟/材料缺失/服务到期 |
| 阶段 12 总结文档 | 已完成 | `docs/study-notes/stage-23-proactive-summary.md` | 已记录真实编译、4 项验收场景全通、事件驱动八股文 |
| 阶段 12 阅读指南 | 已完成 | `docs/study-notes/stage-23-proactive-code-reading-guide.md` | 已包含 Apifox 示例、事件驱动设计、8 道自测题 |
| 阶段 13：质检与客服绩效分析 | 已完成 | `src/main/java/com/example/aiagent/customer/quality/` | 已新增 `/api/v1/cs/quality/**`，质检扫描（规则匹配+评分）、客服绩效查询、知识库缺口查询、主管日报 |
| 阶段 13 总结文档 | 已完成 | `docs/study-notes/stage-24-quality-summary.md` | 已记录真实编译、4 项验收场景全通、自动质检八股文 + 产品化主线完成总结 |
| 阶段 13 阅读指南 | 已完成 | `docs/study-notes/stage-24-quality-code-reading-guide.md` | 已包含 Apifox 示例、质检评分逻辑、8 道自测题 |

正式库当前状态：

```text
数据库：ai_agent
cs_ 业务表：73 张
表注释覆盖：73 / 73
字段注释缺失：0
种子租户：5 个
客户数据：5000
会话数据：3500
工单数据：3000
工单事件：9000
```

关键行业数据量：

| 行业 / 能力 | 关键表 | 当前数量 |
|---|---|---:|
| 电商售后 | `cs_retail_order` | 1200 |
| 电商售后 | `cs_retail_order_item` | 2400 |
| 电商售后 | `cs_retail_after_sales_case` | 420 |
| 工单自动分流 | `cs_ticket` | 3000 |
| 工单自动分流 | `cs_ticket_event` | 9000 |
| 客服 Copilot | `cs_copilot_suggestion` | 3000 |
| 投诉舆情 | `cs_complaint_case` | 280 |
| 预约业务 | `cs_appointment_slot` | 1260 |
| 预约业务 | `cs_appointment_booking` | 600 |
| 金融保险 | `cs_insurance_policy` | 600 |
| 金融保险 | `cs_insurance_claim` | 350 |
| SaaS / IT | `cs_saas_error_log` | 700 |
| SaaS / IT | `cs_incident_case` | 600 |
| 政务政策 | `cs_gov_policy` | 260 |
| 主动服务 | `cs_notification_task` | 1350 |
| 质检绩效 | `cs_quality_check_item` | 1100 |

当前未完成：

```text
1. 还没有把多步客服任务升级为 LangGraph4j 可中断、可恢复、可审计 AgentGraph。
2. 还没有把 Tool Calling 工具调用明细落到独立 tool_call_log 表，目前仍在接口响应和消息 metadata 中记录摘要。
3. 阶段 5.6 的 pending_action 暂未接入 @Scheduled 自动超时扫描，目前是手动触发 expire-overdue。
4. 阶段 5.6 暂未实现多级审批（主管→财务→总监），目前是单层审批。
```

下一步唯一推荐方向：

```text
进入阶段 5.7：LangGraph4j 客服 AgentGraph。
阶段 5.6 已经具备 pending_action 安全动作协议；
接下来要把多步客服任务从「单轮 Tool Calling + 单独审批接口」升级成可中断、可恢复、可审计的完整智能体。
```

---

## 1. 开发交付硬性标准

本章是产品化改造阶段的硬性规则。

说明：

```text
这些规则与 docs/agent-production-master-plan-v2.md 中“代码注释硬规则”和“阶段验收方式新规则”存在重复。
重复部分不是冲突，而是产品化阶段继续继承并强化。
如果后续觉得需要减少重复，可以只在本章保留“产品化阶段必须遵守”，详细规则引用主纲 V2。
```

核心原则：

```text
所有开发都必须按照商用落地标准执行。
不能以“学习项目”“先跑通后补”为理由降低代码、注释、文档、接口验收和调试说明质量。
```

### 1.1 注释必须和代码同步完成

硬性要求：

```text
1. 注释必须和代码同步完成，不能先交“能跑代码”再等后补注释。
2. 阶段完成的判定里，代码注释和总结文档、阅读指南同级，缺一不可。
3. 如果某阶段新增/修改了核心代码，但没有把注释一起写完，该阶段不能标记“已完成”。
4. 不允许连续推进到下一阶段后，再回头补前一阶段本该当场写好的注释。
5. 不能依赖用户事后多次提醒才补注释；默认要求是开发当下就写到位。
```

执行标准：

```text
每次新增或修改核心类时，必须先完成代码和注释，再进入接口验证、阶段总结和阅读指南编写。
如果发现注释缺失，应立即补齐，而不是把它列成“后续优化”。
```

### 1.2 类级注释要求

类级注释必须写清：

```text
1. 这个类负责什么。
2. 这个类不负责什么。
3. 它和哪些类协作。
4. 为什么设计成现在这样。
```

示例判断标准：

```text
一个熟悉 Spring Boot 但第一次阅读本项目的 5 年 Java 工程师，
只看类注释，就应该知道这个类在智能客服 Agent 平台中的职责边界。
```

### 1.3 方法级注释要求

方法级注释必须写清：

```text
1. 这个方法完整做什么。
2. 它在什么时机会被调用。
3. 每个参数分别是什么意思，不能只写参数名。
4. 返回值代表什么。
5. 关键副作用是什么，例如是否落库、是否改状态、是否发请求、是否恢复执行。
```

重点方法必须包含业务语义：

```text
例如退款 Workflow、工单分流、人工审批、RAG 检索、主动提醒、质检分析等方法，
不能只描述技术调用，还要说明它在客服业务链路中的位置。
```

### 1.4 关键代码块注释要求

关键代码块必须按执行顺序写注释：

```text
1. 用“第 1 步 / 第 2 步 / 第 3 步”解释执行顺序。
2. 不只解释“调用了什么”。
3. 还要解释“为什么这里要这样写 / 为什么不能省 / 为什么不放到别处”。
```

接口方法体逐行注释要求：

```text
1. Controller 接口方法不能只写方法用途说明，方法体内部也必须写注释。
2. 每一行关键代码都要解释清楚对象是什么、方法是什么、为什么这样调用。
3. 对 request.xxx() 这类字段读取，要说明该字段来自 HTTP body/query/path，以及它在业务链路中的意义。
4. 对 service.xxx(...) 这类调用，要说明 Service 会做哪些核心动作，例如校验租户、查询数据库、写回状态、触发工作流、写 citation。
5. 对 return response 这类返回语句，要说明响应对象包含哪些关键字段，以及这些字段如何对应本阶段核心概念。
6. 已完成阶段如果发现接口方法体注释不够详细，必须当场补齐；不能只在阅读指南里解释。
```

合格示例：

```java
// 第 1 步：从请求 DTO 中取出租户 ID。
// request 是 Spring 根据 HTTP body 反序列化出来的对象；
// @Valid 已经保证 tenantId 不为空，所以这里可以直接读取。
Long tenantId = request.tenantId();

// 第 2 步：调用意图分析 Service。
// analyzeText 只做“文本 -> 分类结果”，不会写 cs_message / cs_conversation；
// 这样 Apifox 可以先单独验证规则效果。
IntentAnalysisResponse response = intentAnalysisService.analyzeText(tenantId, messageText);
```

适用范围：

```text
1. Agent 执行链路。
2. Tool Calling 链路。
3. Workflow 节点推进。
4. Human Approval 中断和恢复。
5. RAG 解析、切片、入库、检索。
6. 工单分流和状态流转。
7. 主动提醒任务生成和发送。
8. 质检任务扫描和结果生成。
```

### 1.5 协议与状态相关代码重点注释

下面内容必须重点注释：

```text
tool_calls
messagesSnapshot
pending_action
agent_run
stopReason
Advisor context
恢复链路
workflow checkpoint
ticket status
business action status
risk level
human handoff
retrieval citation
```

原因：

```text
这些字段和状态决定系统是否可审计、可恢复、可排查。
如果注释不清楚，后续很难解释为什么 Agent 停在某一步、为什么需要人工确认、为什么某个工单被升级。
```

### 1.6 禁止的注释类型

禁止：

```text
1. 只有一句空话的注释。
2. 和代码不一致的过时注释。
3. “设置参数”“调用方法”这类没有教学价值的注释。
4. 把业务风险写成泛泛而谈的注释。
5. 代码已经改变但注释仍描述旧逻辑。
```

错误示例：

```java
// 设置状态
ticket.setStatus("OPEN");
```

合格示例：

```java
// 第 3 步：把新工单置为 OPEN。
// 这里不能直接置为 ASSIGNED，因为队列分配可能失败；
// 先进入 OPEN 状态可以保证工单已经可审计，后续分配失败也能被主管看到。
ticket.setStatus("OPEN");
```

### 1.7 每个核心类完成后的自检

每次完成一个核心类后，必须立刻检查：

```text
1. 类注释是否齐全。
2. 方法注释是否齐全。
3. 关键步骤注释是否齐全。
4. 状态字段和协议字段是否解释清楚。
5. 注释是否和当前代码一致。
```

每次准备汇报“本阶段完成”前，必须检查：

```text
1. 新增代码是否全部有教学型注释。
2. 修改代码是否同步更新注释。
3. 新增接口是否有请求示例。
4. 新增状态是否在文档中解释。
5. 验收结果是否来自真实执行，而不是推测。
```

只要发现注释缺失：

```text
先补注释，再进行阶段收尾、写总结、更新主纲状态。
```

### 1.8 接口验收文档要求

每个阶段的阅读指南必须写清：

```text
1. Apifox 调用哪个接口。
2. 每个核心接口至少给 1 个可直接复制的请求 body，包括 JSON、form-data 或 query 参数示例。
3. 如果本阶段有多个关键场景，例如成功、阻断、降级、恢复，每个场景都要给对应请求示例。
4. 推荐按什么顺序调用这些接口做 debug，例如先调哪个，再调哪个。
5. 断点打在哪些方法。
6. 每个断点应该观察什么变量。
7. 预期响应字段是什么，各字段如何对应本阶段核心概念。
```

接口示例必须可执行：

```text
不能只写“请求体按实际填写”。
必须给出可以直接复制到 Apifox / curl / PowerShell 的完整示例。
后续阶段阅读指南中的接口示例必须优先使用固定展示格式：

接口：http://localhost:18081/api/v1/cs/intent/analyze-text
body：
{
  "tenantId": 1,
  "messageText": "物流三天没更新了，再不处理我就投诉到 12315"
}

注意：
1. “接口：”后面必须是完整 URL，不能只写 Controller 路径。
2. “body：”后面必须是标准 JSON，不能使用分号或等号，否则 Apifox 无法直接复制执行。
3. 如果是 GET 请求，也要写清 query 参数的完整 URL；没有 body 时写“body：无”。
```

### 1.9 阅读指南接口示例要求

阅读指南不能只写概括句。

硬性要求：

```text
1. 阅读指南不能只写“请求体怎么填”这种概括句，必须给出可复制的真实示例 body。
2. 如果接口调试依赖特定场景，例如 pending_action 未确认、RAG 缺来源、恢复执行，
   必须把该场景对应的示例请求单独写出来，不能让作者自己猜。
3. 如果文档里写了“建议先调某接口，再调某接口”，就要把调用顺序明确列出来。
4. 断点说明不能只写方法名，必须补“这个断点进去后重点看哪些变量、这些变量什么值算正常”。
5. 后续所有阶段的阅读指南都按这个标准执行，不再遗漏接口请求示例部分。
6. 后续新增接口示例统一按“接口：完整 URL + body：标准 JSON/无”的格式书写。
7. 已完成的阶段 1、阶段 2、阶段 3 文档本次不回改；该格式从阶段 4 开始作为强制要求执行。
```

### 1.10 商用落地标准

所有产品化阶段默认按商用落地标准开发。

每个功能至少要回答：

```text
1. 真实业务场景是什么？
2. 用户是谁？
3. 成功路径是什么？
4. 失败路径是什么？
5. 是否需要人工接管？
6. 是否有高风险动作？
7. 是否需要审计？
8. 是否需要权限校验？
9. 是否需要引用来源？
10. 是否能通过接口复现和验证？
```

不合格交付：

```text
1. 只有 Controller，没有业务状态。
2. 只有 Service，没有领域表。
3. 只有 prompt，没有 Workflow。
4. 只有模型回答，没有引用来源。
5. 只有 happy path，没有失败和降级。
6. 只有代码，没有注释和阅读指南。
7. 只有文档，没有真实接口验证。
```

合格交付：

```text
1. 有领域表。
2. 有业务状态。
3. 有真实接口。
4. 有可复制请求 body。
5. 有成功 / 失败 / 阻断 / 恢复场景。
6. 有审计和 trace。
7. 有教学型注释。
8. 有阶段总结和代码阅读指南。
```

### 1.11 数据库设计硬性标准

10 大行业功能域涉及的数据库设计必须按照商用系统标准执行，不能按 demo 表结构处理。

当前执行状态：

```text
已完成。
基础域和 10 大行业功能域共 73 张 cs_ 表已写入正式库 ai_agent。
所有表和字段均已写注释，正式库检查字段注释缺失为 0。
```

硬性要求：

```text
1. 每个行业功能域都必须有完整领域模型，不能只有一两张临时表。
2. 表结构必须覆盖真实业务生命周期，例如创建、处理中、失败、完成、取消、关闭、归档。
3. 字段必须有明确业务含义，不能出现 unclear_flag、data1、extra_info 这类语义不清字段。
4. 所有表必须写表注释。
5. 所有字段必须写字段注释，说明字段业务含义、枚举值、单位、是否敏感、是否参与检索或审计。
6. 关键状态字段必须明确枚举范围，例如 ticket_status、risk_level、action_status、approval_status。
7. 关键外键关系必须明确，例如 tenant_id、customer_id、conversation_id、ticket_id、action_id。
8. 关键查询路径必须设计索引，例如租户过滤、状态查询、时间范围查询、业务单号查询、工单队列查询。
9. 涉及审计、审批、资金、理赔、投诉、政务、金融信息的表必须保留操作人、操作时间、来源渠道和 traceId。
10. 不允许只为了接口跑通而写“临时字段”，如果确实需要扩展字段，必须使用有注释约束的 JSONB metadata。
```

数据库 SQL 要求：

```text
1. 建表 SQL 必须包含 COMMENT ON TABLE。
2. 建表 SQL 必须包含 COMMENT ON COLUMN。
3. 索引必须有明确用途说明。
4. 状态类字段必须在 SQL 注释或配套文档里列出枚举值。
5. 多租户字段 tenant_id 必须出现在所有业务主表、明细表、日志表、知识库表、工单表和动作表中。
```

验收标准：

```text
每完成一个行业功能域，必须能回答：
1. 这个功能域有哪些表？
2. 每张表负责什么？
3. 表之间是什么关系？
4. 每个字段的业务含义是什么？
5. 哪些字段用于多租户隔离？
6. 哪些字段用于审计？
7. 哪些字段用于状态流转？
8. 哪些字段用于查询和索引？
```

### 1.12 多租户隔离硬性标准

智能客服平台必须按多租户 SaaS 架构设计，即使第一阶段只跑单租户，也不能写成单租户死结构。

硬性要求：

```text
1. 所有产品化业务表默认必须包含 tenant_id。
2. 所有查询默认必须带 tenant_id 条件，禁止跨租户裸查。
3. 所有唯一约束必须优先考虑 tenant_id 维度，例如 UNIQUE(tenant_id, ticket_no)。
4. 所有业务编号必须在租户内唯一，而不是全局假设唯一。
5. 知识库、文档、chunk、embedding、retrieval_log 必须按租户隔离。
6. 客户、会话、工单、审批、主动提醒、质检、风险事件必须按租户隔离。
7. Tool 调用必须带 tenant_id，避免调用外部业务系统时串租户。
8. Agent Run、Workflow Checkpoint、Ticket Event、Action Audit 必须记录 tenant_id。
9. 管理员接口必须校验当前用户可访问的 tenant_id。
10. 后续如果接入缓存、对象存储、消息队列，也必须把 tenant_id 纳入 key 或路径设计。
```

设计原则：

```text
当前已经初始化 5 个种子租户；后续数据库、接口、Service、Mapper、日志、审计都必须使用 tenant_id 作为租户边界。
不能等后期再“补多租户”，因为后补会影响所有表结构、索引、查询条件和权限校验。
```

### 1.13 行业数据集硬性标准

10 大行业功能域必须准备足量、接近真实业务规模的数据，不能用少量 demo 数据验证。

当前执行状态：

```text
已完成第一版大规模种子数据。
种子 SQL：docs/sql/customer-service-seed.sql
正式库：ai_agent
覆盖：5 个租户、多渠道、多状态、工单事件、业务动作、审批、风险、知识库、质检、主动提醒。
```

硬性要求：

```text
1. 每个行业功能域都必须有独立种子数据。
2. 不能出现“一个功能只有几条或十几条数据”的 demo 级数据。
3. 数据必须覆盖正常、异常、边界、高风险、失败、人工介入、重复提交、取消、超时等场景。
4. 数据必须覆盖多租户场景，至少包含多个 tenant 的隔离数据。
5. 数据必须覆盖多渠道场景，例如 Web、App、微信、电话、邮件、API。
6. 数据必须包含历史会话、工单事件、业务动作、审批记录、风险事件、知识库文档和质检样本。
7. 数据字段必须尽量接近真实业务，例如订单号、物流号、保单号、理赔号、预约号、SLA、队列、状态流转时间。
8. 敏感数据必须使用合成数据或脱敏数据，不能写入真实身份证号、手机号、银行卡号、地址等敏感信息。
```

数据规模最低要求：

```text
电商售后：
至少 1000+ 订单、500+ 物流记录、300+ 售后单、200+ 退款记录、100+ 发票/优惠券记录。

工单自动分流：
至少 1000+ 工单、3000+ 工单事件、多个队列、多个优先级、多个 SLA 场景。

客服 Copilot：
至少 500+ 历史会话、1000+ 消息、200+ 推荐回复样本、100+ 相似工单样本。

投诉与舆情升级：
至少 300+ 风险会话、500+ 风险事件、覆盖投诉、辱骂、监管、曝光、法律威胁。

预约 / 改约 / 取消：
至少 1000+ 预约时段、500+ 预约单、200+ 改约/取消记录。

金融 / 保险进度查询：
至少 500+ 保单、300+ 理赔单、500+ 材料记录、完整审计样本。

SaaS / IT 故障排查：
至少 500+ 故障工单、300+ 错误日志样本、200+ 产品文档 chunk、100+ 历史 incident。

政务 / 政策咨询：
至少 200+ 政策条目、500+ 办理材料记录、200+ 办理流程节点、强引用样本。

主动服务提醒：
至少 1000+ 触发事件、500+ 通知任务、覆盖成功、失败、重试、取消。

质检与客服绩效分析：
至少 1000+ 会话质检样本、500+ 质检问题项、多个客服绩效周期数据。
```

数据来源要求：

```text
1. 优先使用公开资料、公开政策、公开 API 文档、公开行业流程作为业务规则参考。
2. 可以结合规则生成合成数据，但必须符合真实业务分布，不能随机凑字段。
3. 涉及行业规则、政策材料、业务流程时，开发前可以上网检索资料，并在文档里记录参考来源。
4. 合成数据必须标明 generated/synthetic，避免误认为真实用户数据。
5. 所有数据生成脚本必须可重复执行，支持清空后重新初始化。
```

验收标准：

```text
每个行业功能域完成时，必须提供：
1. 数据规模统计。
2. 租户分布统计。
3. 状态分布统计。
4. 正常/异常/高风险/失败/人工介入场景覆盖说明。
5. 数据生成脚本或初始化 SQL。
6. 至少 5 个可复现的真实业务验收问题。
```

---

## 2. 结论

当前项目已经具备不少 Agent 底层能力，但还不是一个产品。

它现在更像：

```text
Agent / RAG / Tool / Workflow / MCP / Human Approval 的学习型能力集合
```

要改造成真正可落地的项目，需要把能力收敛到一个明确业务场景：

```text
面向企业客服场景的智能客服 Agent 平台
```

目标不是做一个“能聊天的机器人”，而是做一个能支撑真实客服业务闭环的平台：

```text
用户咨询
-> 意图识别
-> 知识库问答
-> 业务查询
-> 业务办理
-> 工单分流
-> 人工协同
-> 风险升级
-> 主动提醒
-> 质检分析
-> 审计复盘
```

---

## 3. 当前项目能力盘点

### 3.1 已有可复用能力

| 能力 | 当前项目体现 | 产品化价值 |
|---|---|---|
| Chat / Stream Chat | `ChatController`、`SpringAiChatController` | 客服对话基础能力 |
| Tool Calling | `ToolRegistry`、`SpringAiTools` | 查询订单、物流、保单、预约等业务系统 |
| ReAct Agent | `AgentExecutor`、`SpringAiReActExecutor` | 多步推理和工具调用 |
| Human Approval | `pending_action`、`ApprovalRequiredAdvisor` | 高风险动作审批 |
| Workflow | `OrderRefundWorkflowService` | 退款、预约、理赔等业务流程编排 |
| RAG | `knowledge_*`、`rag_*`、pgvector | 企业知识库问答 |
| 多视图切片 | `LayoutAwareChunkTransformer` | 表格、接口、字段类文档的高质量召回 |
| 混合检索 / Rerank | `HybridSearchService`、`RerankService` | 提升知识库召回质量 |
| MCP | `mcp/` 包 | 外部工具和系统扩展能力 |
| Trace / Audit | `agent_run`、`agent_step`、`tool_call_log` | 生产排查、复盘、审计 |
| Evaluation | `evaluation/*` | 知识库和 Agent 效果评测 |
| Multi-Agent 雏形 | `springai/multiagent` | 后续客服专家分工 |

### 3.2 当前项目的主要短板

| 短板 | 具体表现 | 产品化影响 |
|---|---|---|
| 没有统一产品定位 | README 仍是学习项目 | 简历和演示不聚焦 |
| 没有客服领域模型 | 缺少客户、会话、工单、客服组、渠道等表 | 无法形成业务闭环 |
| 接口分散 | `/api/debug`、`/api/v2`、旧接口并存 | 不能作为稳定产品 API |
| 没有多租户/权限 | 当前多为单用户学习模式 | 不适合企业场景 |
| 缺少客服工作台 | 只有后端接口 | 不方便演示“人工协同” |
| 业务工具是模拟级 | 订单、通知等是 demo 工具 | 不够真实 |
| 缺少行业模板 | RAG 文档和业务流程没有统一行业包 | 不能展示行业解决方案 |
| 缺少运营指标 | 没有解决率、转人工率、工单 SLA 等 | 不像真实客服产品 |

---

## 4. 产品定位

### 4.1 产品名称建议

暂定：

```text
Customer Service Agent Platform
智能客服 Agent 平台
```

后续可以命名为：

```text
ServicePilot
SupportAgent
AgentDesk
```

当前文档先不定最终名称，避免过早包装。

### 4.2 一句话定位

```text
基于 Spring Boot 4、Spring AI、PostgreSQL/pgvector 和 Workflow 的智能客服 Agent 平台，
支持企业知识库问答、业务查询办理、工单分流、人工协同、风险升级、主动服务和质检分析。
```

### 4.3 目标用户

| 用户 | 需求 |
|---|---|
| 终端客户 | 快速获得答案、查询进度、办理业务 |
| 人工客服 | 快速理解用户问题、获得推荐答案、减少重复劳动 |
| 客服主管 | 查看风险会话、分配工单、质检客服质量 |
| 企业管理员 | 管理知识库、配置业务流程、查看运营指标 |
| 开发者/面试官 | 评估架构设计、代码质量、工程能力 |

### 4.4 核心差异化

不要做普通 FAQ 机器人，要突出：

```text
1. RAG 知识库问答可溯源
2. Tool Calling 查询真实业务数据
3. Workflow 办理真实业务流程
4. Human Approval 控制高风险动作
5. Ticket 工单体系承接复杂问题
6. Copilot 辅助人工客服
7. Audit / Trace 支撑复盘和监管
```

---

## 5. 行业趋势依据

本项目选择智能客服方向是合理的。行业上，Agentic AI 正在从“聊天机器人”转向“可办理事务的客服 Agent”。

可作为方向依据的资料：

| 来源 | 结论摘要 |
|---|---|
| Gartner | 预测到 2029 年 agentic AI 将自主解决大量常见客服问题，并降低运营成本 |
| Gartner Customer Service AI Use Cases | 客服 AI 的关键在于平衡业务价值和落地可行性 |
| Zendesk 2026 AI Customer Service Statistics | AI 将越来越多参与客户交互，强调 AI 与人工结合 |
| IBM Customer Service Future | 客服 AI 趋势覆盖客户旅程、自动化和体验提升 |
| Adobe 相关报道 | 企业预计 Agentic AI 将在客服支持中快速增长 |

参考链接：

```text
https://www.gartner.com/en/newsroom/press-releases/2025-03-05-gartner-predicts-agentic-ai-will-autonomously-resolve-80-percent-of-common-customer-service-issues-without-human-intervention-by-20290
https://www.gartner.com/en/articles/customer-service-ai
https://www.zendesk.com/blog/ai/productivity/ai-customer-service-statistics/
https://www.ibm.com/think/insights/customer-service-future
https://m.economictimes.com/tech/artificial-intelligence/over-78-of-firms-expect-ai-agents-to-handle-customer-support-within-18-months-adobe-finds/articleshow/131999118.cms
```

---

## 6. 总体业务闭环

目标系统的主链路：

```text
用户发起咨询
  -> 创建 customer_session
  -> 消息入库
  -> IntentRouter 识别意图、情绪、风险、业务类型
  -> 决策执行路径
     -> 知识库问答 RAG
     -> 业务查询 Tool
     -> 业务办理 Workflow
     -> 创建/更新工单
     -> 人工接管
     -> 风险升级
  -> 生成答复
  -> 保存 trace / citation / tool_call / ticket_event
  -> 输出给用户或客服工作台
```

核心原则：

```text
LLM 负责理解、生成、总结、辅助判断。
RAG 负责企业知识问答和引用来源。
Tool 负责查询外部业务系统。
Workflow 负责可审计的业务流程。
Human Approval 负责高风险动作。
Ticket 负责承接无法自动完成的问题。
```

---

## 7. 目标系统架构

### 7.1 逻辑架构

```text
Web / App / 微信 / 企业微信 / API 渠道
        |
        v
Channel Adapter
        |
        v
Customer Service API
        |
        v
Conversation Orchestrator
        |
        +--> Intent Router
        |       +--> 意图识别
        |       +--> 情绪识别
        |       +--> 风险识别
        |       +--> 行业场景识别
        |
        +--> RAG Engine
        |       +--> 文档解析
        |       +--> 多视图切片
        |       +--> 混合检索
        |       +--> rerank
        |       +--> citation
        |
        +--> Tool Gateway
        |       +--> 订单查询
        |       +--> 物流查询
        |       +--> 预约查询
        |       +--> 保单查询
        |       +--> 工单查询
        |
        +--> Workflow Engine
        |       +--> 退款流程
        |       +--> 退换货流程
        |       +--> 预约改约流程
        |       +--> 理赔进度流程
        |       +--> 主动提醒流程
        |
        +--> Human Handoff
        |       +--> 人工接管
        |       +--> 待审批动作
        |       +--> 主管升级
        |
        +--> Ticket Center
        |       +--> 自动建单
        |       +--> 自动分流
        |       +--> SLA
        |       +--> 事件流
        |
        +--> Copilot
                +--> 推荐回复
                +--> 会话总结
                +--> 知识引用
                +--> 下一步建议
```

### 7.2 技术架构

| 层级 | 技术 |
|---|---|
| Web API | Spring Boot 4 WebMVC |
| AI 框架 | Spring AI 2.0 |
| Workflow | LangGraph4j |
| 数据库 | PostgreSQL |
| 向量库 | pgvector / halfvec / HNSW |
| ORM | MyBatis-Plus |
| 文档解析 | Tika + PaddleOCR JSON 接入 |
| RAG | 多视图切片 + 混合检索 + rerank |
| 审批 | pending_action |
| 审计 | agent_run / tool_call_log / ticket_event |
| 外部工具 | Tool Calling + MCP |

### 7.3 Spring AI 与 LangGraph4j 引入路线

本节明确产品化主线中 Spring AI 和 LangGraph4j 的引入时机，避免只在技术栈表里写目标技术，却没有阶段边界。

核心结论：

```text
Spring AI 从阶段 3 RAG 增强开始进入产品化主线。
阶段 4.5 的 agent/chat 只是确定性最小统一入口，不等同于完整自主 AI 客服智能体。
完整自主 AI 客服智能体安排在阶段 5.5、5.6、5.7：
阶段 5.5 引入 Spring AI Tool Calling 自主工具编排；
阶段 5.6 引入 pending_action / Human Approval，解决有副作用动作的确认和恢复；
阶段 5.7 引入 LangGraph4j AgentGraph，把多步业务处理升级成可中断、可恢复、可审计的完整智能体。
```

为什么这样分：

```text
1. Spring AI 适合处理模型调用、ChatClient、Tool Calling、Advisor、grounded answer、后续 agent/chat 的局部智能。
2. LangGraph4j 适合处理多节点、有状态、可中断、可恢复的业务流程，例如退款审批、预约改约、理赔流程。
3. RAG 检索链路本身是确定性 pipeline：召回 -> 融合 -> 精排 -> 生成，不需要为了用图而提前引入 Workflow。
4. 如果现在把 RAG 强行写成 LangGraph4j 图，会增加复杂度，但不会提升检索质量。
```

阶段安排：

| 阶段 | Spring AI 安排 | LangGraph4j 安排 | 说明 |
|---|---|---|---|
| 阶段 3 增强：客服 RAG 最终版 | 引入 ChatClient 生成 grounded answer；后续可封装 CustomerRagAdvisor | 暂不引入 | RAG 内核先做成可独立验收的 Service |
| 阶段 4.5：统一 Agent Chat 最小入口 | 暂不做自主工具调用，只复用 RAG grounded answer | 暂不引入 | 当前已完成的是确定性编排入口，不是完整自主 Agent |
| 阶段 5：工单自动分流 | 可用于摘要、分类解释、分流理由生成 | 暂不强制引入 | 工单分流是高风险接管和人工兜底的前置底座 |
| 阶段 5.5：Spring AI Tool Calling 自主工具编排 | 正式引入 ToolCallingAdvisor，让模型自主选择 RAG、订单、物流、退款资格、工单等工具 | 暂不引入 | 把 agent/chat 从 if/else 编排升级成受控自主工具调用 |
| 阶段 5.6：Human Approval / pending_action | 可用 Advisor 做动作前后门禁，阻断退款、发券、开票等有副作用动作 | 暂不强制引入 | 先解决“AI 想做动作，但必须用户确认/人工审批”的安全边界 |
| 阶段 5.7：LangGraph4j 客服 AgentGraph | 节点内部继续使用 Spring AI Tool Calling、RAG、结构化输出 | 正式引入 | 把多步业务办理升级成可中断、可恢复、可审计的完整智能体 |
| 阶段 6：客服 Copilot | 复用完整 Agent 能力给人工客服生成建议 | 可复用 AgentGraph 的状态和 trace | Copilot 建立在完整智能体底座之上，而不是另起一套 |

产品化代码边界：

```text
1. customer.rag 包：先实现最终版 RAG 内核，不直接依赖 LangGraph4j。
2. customer.agent 包：后续承载 /api/v1/cs/agent/chat，复用 RAG 内核和业务工具。
3. customer.workflow 或 springai/workflow 产品化迁移包：后续承载 LangGraph4j 业务流程。
4. springai/* 学习包保留为对照，不直接作为产品化主包的唯一实现。
```

最终形态：

```text
/api/v1/cs/rag/chat
  -> RAG 子系统独立验收入口
  -> 使用 Elasticsearch + pgvector + RRF + Rerank + Spring AI grounded answer

/api/v1/cs/agent/chat
  -> 智能客服统一入口
  -> v1：阶段 4.5 已完成，确定性编排入口，负责意图识别、RAG、业务查询、最小工单
  -> v2：阶段 5.5 升级为 Spring AI Tool Calling，自主选择工具并基于工具结果回复
  -> v3：阶段 5.7 升级为 LangGraph4j AgentGraph，支持多步任务、人工确认、中断恢复和审计回放
```

---

## 8. 10 大行业功能域

这 10 个功能都纳入计划，但不能同时开发。要以“平台底座 + 行业模块”的方式推进。

### 8.1 电商售后 Agent

范围：

```text
订单查询
物流查询
退货申请
换货申请
退款申请
退款进度查询
发票补开
优惠券补偿
售后通知
```

核心业务工具：

```text
queryOrder
queryLogistics
queryRefundPolicy
createReturnRequest
createExchangeRequest
createRefundRequest
queryRefundStatus
createInvoiceReissue
issueCouponCompensation
sendAfterSalesNotification
```

典型 Workflow：

```text
用户要求退款
  -> 查询订单
  -> 查询售后政策
  -> 判断是否符合退款条件
  -> 判断是否高风险
  -> 低风险自动提交退款
  -> 高风险创建 pending_action
  -> 人工确认后执行退款
  -> 通知用户
  -> 记录工单事件
```

验收场景：

```text
1. 用户问“我的订单到哪了”能查物流。
2. 用户问“我要退款”能进入退款流程。
3. 高金额退款必须进入人工确认。
4. 用户问“发票能补开吗”能创建补开发票申请。
5. 售后完成后能写入 ticket_event。
```

### 8.2 工单自动分流

范围：

```text
识别用户意图
识别紧急程度
识别情绪
识别业务类型
自动创建工单
分配客服组
设置 SLA
工单状态流转
```

工单维度：

```text
intent：refund / logistics / complaint / appointment / insurance / tech_support
urgency：LOW / NORMAL / HIGH / CRITICAL
sentiment：POSITIVE / NEUTRAL / NEGATIVE / ANGRY
risk_level：NONE / LOW / MEDIUM / HIGH
queue：售后组 / 投诉组 / 技术组 / 金融组 / 政务组
```

验收场景：

```text
用户说“你们再不处理我就投诉监管”
  -> 识别 complaint + HIGH risk
  -> 自动建投诉工单
  -> 分配主管队列
```

### 8.3 客服 Copilot

范围：

```text
会话摘要
用户问题归纳
推荐回复
知识库引用
下一步动作建议
客服回复润色
历史工单参考
```

核心能力：

```text
summarizeConversation
recommendReply
retrieveKnowledgeForAgent
suggestNextAction
rewriteAgentReply
findSimilarTickets
```

注意：

```text
Copilot 不直接发给用户，先给人工客服看。
人工客服可以采纳、编辑、拒绝。
这些反馈要记录，用于后续评估。
```

验收场景：

```text
客服打开一个退款投诉工单，系统自动生成：
1. 用户诉求摘要
2. 推荐回复
3. 引用的退款政策条款
4. 建议下一步动作
```

### 8.4 投诉与舆情升级

范围：

```text
辱骂识别
投诉威胁识别
监管关键词识别
媒体曝光风险识别
退款威胁识别
主管升级
高风险会话锁定
敏感动作审批
```

风险关键词示例：

```text
投诉
监管
消协
曝光
微博
律师
起诉
诈骗
骗钱
315
```

技术策略：

```text
规则优先拦截明显高风险
LLM 负责语义补充判断
最终进入 risk_event 表
高风险必须人工接管
```

验收场景：

```text
用户说“你们这是诈骗，我要发微博曝光并投诉监管”
  -> 风险等级 HIGH
  -> 自动创建投诉工单
  -> 升级主管队列
  -> AI 停止自动办理高风险动作
```

### 8.5 预约 / 改约 / 取消业务

适用行业：

```text
医疗
本地生活
教育
政务窗口
维修上门
咨询服务
```

范围：

```text
查询可预约时间
创建预约
改约
取消预约
预约提醒
爽约处理
```

核心工具：

```text
queryAvailableSlots
createAppointment
rescheduleAppointment
cancelAppointment
sendAppointmentReminder
queryAppointmentStatus
```

典型 Workflow：

```text
用户要改约
  -> 查询原预约
  -> 查询可用时间
  -> 用户选择时间
  -> 判断是否超过改约规则
  -> 执行改约
  -> 发送确认通知
```

### 8.6 金融 / 保险进度查询

范围：

```text
保单查询
理赔进度查询
材料缺失提醒
还款/缴费提醒
风险提示
敏感信息脱敏
权限校验
审计记录
```

强制要求：

```text
所有金融/保险动作必须审计。
涉及敏感信息必须脱敏。
涉及资金、理赔、保单变更必须校验身份和权限。
高风险操作必须 pending_action。
```

核心工具：

```text
queryPolicy
queryClaimStatus
queryMissingMaterials
submitClaimMaterial
sendPaymentReminder
maskSensitiveInfo
verifyCustomerIdentity
```

验收场景：

```text
用户查询理赔进度
  -> 身份校验
  -> 查询理赔状态
  -> 返回缺失材料
  -> 给出下一步办理建议
  -> 写入审计日志
```

### 8.7 SaaS / IT 故障排查

范围：

```text
错误日志分析
产品文档问答
历史工单匹配
排障步骤引导
技术工单生成
升级二线工程师
```

核心能力：

```text
parseErrorLog
retrieveProductDocs
findSimilarIncidents
generateTroubleshootingSteps
createTechTicket
escalateToL2
```

验收场景：

```text
用户贴一段 500 错误日志
  -> 识别错误类型
  -> 检索产品文档
  -> 匹配历史工单
  -> 给出排查步骤
  -> 如果无法解决，创建技术工单
```

### 8.8 政务 / 政策咨询

范围：

```text
政策问答
办理材料清单
办理流程
窗口预约
进度查询
政策来源引用
```

强制要求：

```text
答案必须带引用来源。
不确定时不能编造。
涉及政策解释要给出条款出处。
业务办理要明确材料、条件、流程和办理地点。
```

验收场景：

```text
用户问“办理网约车平台备案需要什么材料”
  -> RAG 检索政策文档
  -> 返回材料清单
  -> 引用章节/页码/表格
  -> 如果可以预约，进入预约流程
```

### 8.9 主动服务提醒

范围：

```text
订单异常提醒
物流延迟提醒
材料缺失提醒
服务到期提醒
续费提醒
预约提醒
风险预警
```

核心机制：

```text
事件触发
规则判断
生成提醒任务
选择触达渠道
发送前审批
发送后记录
```

典型流程：

```text
物流超过 48 小时未更新
  -> 触发事件
  -> 判断是否需要主动提醒
  -> 生成提醒文案
  -> 发送短信/站内信
  -> 写入 customer_session / ticket_event
```

### 8.10 质检与客服绩效分析

范围：

```text
历史会话质检
违规话术识别
未解决问题识别
用户情绪趋势
客服响应质量
AI 解决率
转人工率
知识库命中率
工具失败率
```

核心指标：

```text
first_response_time
resolution_time
ai_resolution_rate
handoff_rate
csat_score
ticket_reopen_rate
knowledge_hit_rate
bad_answer_rate
tool_failure_rate
```

验收场景：

```text
系统每日扫描历史会话：
1. 找出未解决会话
2. 标记违规话术
3. 统计客服平均响应时间
4. 输出知识库缺口
5. 生成主管质检报告
```

---

## 9. 产品化模块划分

建议新建产品化包，不删除学习代码：

```text
com.example.aiagent
  cs
    conversation
    customer
    ticket
    knowledge
    retrieval
    intent
    workflow
    tool
    approval
    copilot
    risk
    appointment
    finance
    saas
    government
    proactive
    quality
    audit
    admin
```

保留旧包：

```text
agent/
service/
springai/
tool/
```

原因：

```text
旧包作为学习阶段对照，不破坏历史成果。
新包承载产品化业务，避免学习代码和产品代码混在一起。
```

---

## 10. 核心数据模型规划

本章最初只列产品化阶段的核心表方向。
当前已经完成第一版商用级建表 SQL 和种子数据入库。

已落地 SQL：

```text
docs/sql/customer-service-schema.sql
docs/sql/customer-service-industry-schema.sql
docs/sql/customer-service-seed.sql
```

正式开发每个功能域时，仍必须按第 1 章硬性标准维护后续迁移 SQL：

```text
1. 表注释。
2. 字段注释。
3. tenant_id 多租户隔离字段。
4. 状态枚举说明。
5. 外键关系说明。
6. 索引用途说明。
7. 足量行业种子数据。
```

### 10.1 租户与权限

```text
cs_tenant
cs_user
cs_role
cs_user_role
cs_permission
```

当前已经初始化 5 个种子租户；后续表结构、接口、查询和审计必须按多租户隔离设计。

### 10.2 客户与会话

```text
cs_customer
cs_customer_identity
cs_conversation
cs_message
cs_message_citation
cs_conversation_summary
```

字段重点：

```text
cs_conversation.channel
cs_conversation.status
cs_conversation.current_intent
cs_conversation.risk_level
cs_conversation.assigned_agent_id
cs_conversation.assigned_queue_id
```

### 10.3 工单

```text
cs_ticket
cs_ticket_message
cs_ticket_event
cs_ticket_assignment
cs_ticket_sla
```

工单状态：

```text
OPEN
PENDING_CUSTOMER
PENDING_INTERNAL
RESOLVED
CLOSED
CANCELLED
```

### 10.4 知识库

现有 `knowledge_*` 和 `rag_*` 可演进为：

```text
cs_knowledge_space
cs_knowledge_document
cs_knowledge_document_version
cs_knowledge_chunk
cs_knowledge_chunk_embedding
cs_knowledge_retrieval_log
```

关键增强：

```text
document_version
stable_chunk_key
content_hash
chunk_status
active_version
staging -> active
```

### 10.5 业务动作与审批

现有 `pending_action` 可演进为：

```text
cs_business_action
cs_pending_action
cs_action_audit
```

动作类型：

```text
REFUND
RETURN_REQUEST
EXCHANGE_REQUEST
COUPON_ISSUE
INVOICE_REISSUE
APPOINTMENT_CREATE
APPOINTMENT_CANCEL
CLAIM_SUBMIT
NOTIFICATION_SEND
```

### 10.6 风险与质检

```text
cs_risk_event
cs_quality_check_run
cs_quality_check_item
cs_agent_performance_daily
cs_knowledge_gap
```

### 10.7 主动服务

```text
cs_proactive_rule
cs_proactive_event
cs_notification_task
cs_notification_log
```

---

## 11. 统一 API 规划

### 11.1 客服对话

```text
POST /api/v1/cs/conversations
POST /api/v1/cs/conversations/{conversationId}/messages
POST /api/v1/cs/conversations/{conversationId}/stream
GET  /api/v1/cs/conversations/{conversationId}
GET  /api/v1/cs/conversations/{conversationId}/messages
POST /api/v1/cs/conversations/{conversationId}/handoff
```

### 11.2 工单

```text
POST /api/v1/cs/tickets
GET  /api/v1/cs/tickets/{ticketId}
POST /api/v1/cs/tickets/{ticketId}/assign
POST /api/v1/cs/tickets/{ticketId}/resolve
POST /api/v1/cs/tickets/{ticketId}/close
GET  /api/v1/cs/tickets/{ticketId}/events
```

### 11.3 Copilot

```text
POST /api/v1/cs/copilot/recommend-reply
POST /api/v1/cs/copilot/summarize
POST /api/v1/cs/copilot/suggest-next-action
POST /api/v1/cs/copilot/rewrite
```

### 11.4 知识库

```text
POST /api/v1/cs/knowledge/spaces
POST /api/v1/cs/knowledge/documents
POST /api/v1/cs/knowledge/documents/{documentId}/versions
POST /api/v1/cs/knowledge/search
GET  /api/v1/cs/knowledge/retrieval-logs/{queryId}
```

### 11.5 业务动作

```text
POST /api/v1/cs/actions/refund
POST /api/v1/cs/actions/return-request
POST /api/v1/cs/actions/exchange-request
POST /api/v1/cs/actions/invoice-reissue
POST /api/v1/cs/actions/coupon-compensation
POST /api/v1/cs/actions/appointments
POST /api/v1/cs/actions/appointments/{id}/reschedule
POST /api/v1/cs/actions/appointments/{id}/cancel
```

### 11.6 审批

```text
GET  /api/v1/cs/pending-actions
POST /api/v1/cs/pending-actions/{id}/approve
POST /api/v1/cs/pending-actions/{id}/reject
```

### 11.7 质检与指标

```text
POST /api/v1/cs/quality/check-runs
GET  /api/v1/cs/quality/check-runs/{runId}
GET  /api/v1/cs/metrics/overview
GET  /api/v1/cs/metrics/agents
GET  /api/v1/cs/metrics/knowledge
GET  /api/v1/cs/metrics/tools
```

---

## 12. 阶段路线

当前阶段状态总览：

| 阶段 | 状态 | 说明 |
|---|---|---|
| 数据库设计前置阶段 | 已完成 | 数据库设计文档已完成并同步 SQL 落地状态 |
| SQL 建表阶段 | 已完成 | `73` 张 `cs_` 表已写入正式库 `ai_agent` |
| 种子数据阶段 | 已完成 | 大规模种子数据已写入正式库 `ai_agent` |
| 阶段 0：项目产品化基线整理 | 已完成 | 已新建 `customer` 产品化包结构，保留历史学习代码 |
| 阶段 1：客服会话与客户模型 | 已完成 | 已开发租户、客户、会话、消息、工单基础接口和阶段文档 |
| 阶段 2：意图识别与路由 | 已完成 | 已基于消息内容识别 intent、sentiment、riskLevel、businessType，并写回会话/消息/工单 |
| 阶段 2.5：Hybrid 意图识别升级 | 已完成 | 已升级为规则优先 + LLM 结构化补充，支持规则直通、LLM 确认、LLM 改写和规则回退 |
| 阶段 3：客服知识库 RAG 产品化 | 已完成 | 已升级 Elasticsearch + pgvector + RRF + Rerank + Spring AI grounded answer，并写入 trace_json |
| 阶段 4：电商售后 Agent | 已完成 | 已打通订单查询、物流查询、资格判断、售后单、退款待处理、发票补开、优惠券补偿 |
| 阶段 4.5：统一 Agent Chat 最小入口 | 已完成 | 已复用阶段 2/3/4 能力，实现统一对话入口，暂不引入完整 LangGraph4j |
| 阶段 5：工单自动分流 | 已完成 | 已把无法自动解决和高风险问题转成可分配、可流转、可审计工单 |
| 阶段 5.5：Spring AI Tool Calling 自主工具编排 | 已完成 | 已把 agent/chat 升级出 Tool Calling 入口，模型可在受控边界内自主选择 RAG、订单、物流、退款资格和工单工具 |
| 阶段 5.6：Human Approval / pending_action 安全动作链路 | 已完成 | 已实现退款、发券、开票、创建售后单等有副作用动作的 propose 工具、用户确认、主管审批、拒绝/取消/过期扫描，并采用三事务隔离解决业务失败时 FAILED 状态落库 |
| 阶段 5.7：LangGraph4j 客服 AgentGraph | 已完成 | 已实现 7 节点 StateGraph，支持 ApprovalGate 中断 + updateState + invoke(null) 恢复，与 5.6 审批链路通过 agent_run_id + 回调接口集成，高风险投诉条件边直接转人工 |
| 阶段 6：客服 Copilot | 已完成 | 已实现 6 项 AI 辅助能力（摘要/回复/知识/动作/相似工单/反馈），建议落库支持反馈闭环，复用 RAG 和多次独立 LLM 调用 |
| 阶段 7：投诉与舆情升级 | 已完成 | 已实现规则+LLM 两层风险判断、risk_event/complaint_case/risk_escalation 持久化、主管 accept/resolve/cancel 工作流、AgentGraph TicketEscalation 自动接入 |
| 阶段 8：预约 / 改约 / 取消业务 | 已完成 | 已实现时段查询、创建预约（容量校验）、改约（状态机+变更日志+上限校验）、取消（容量释放+窗口校验）、状态查询 |
| 阶段 9-11 | 跳过 | 金融/SaaS/政务（架构模式与已完成的行业域类似，边际效益递减） |
| 阶段 12：主动服务提醒 | 已完成 | 已实现事件驱动主动服务管道（事件触发→规则匹配→通知任务→模拟发送→发送日志），支持物流延迟/材料缺失/服务到期/续费提醒 |
| 阶段 13：质检与客服绩效分析 | 已完成 | 已实现质检扫描（规则匹配+评分）、客服绩效查询、知识库缺口查询、主管日报 |
| ~~阶段 9-11~~ | 已跳过 | 金融/SaaS/政务（架构模式与已完成的行业域类似） |
| **产品化主线** | **全部完成** | **15 个阶段已交付，产品化主线结束** |

### 阶段 0：项目产品化基线整理

目标：

```text
明确产品包结构、统一命名、保留学习代码、建立客服领域骨架。
```

交付：

```text
cs/ 包结构
README 产品化说明草稿
统一 API 前缀 /api/v1/cs
基础错误码
基础响应结构
```

不做：

```text
不重构所有历史学习代码
不引入前端
不做开源发布
```

### 阶段 1：客服会话与客户模型

目标：

```text
把普通 chat 升级成客服会话。
```

交付：

```text
cs_customer
cs_conversation
cs_message
会话创建接口
消息发送接口
会话查询接口
基础 trace 关联
```

验收：

```text
用户发起咨询后，能创建客户会话并保存消息。
```

### 阶段 2：意图识别与路由

目标：

```text
用户消息进入后，先识别意图、情绪、风险和业务类型。
```

交付：

```text
IntentRouter
IntentAnalysisResult
规则 + LLM 双路识别
intent/risk/sentiment 入库
```

验收：

```text
退款、物流、投诉、预约、保单、技术故障、政策咨询能被分类。
```

### 阶段 2.5：Hybrid 意图识别升级

定位：

```text
这是对阶段 2 的增强，不是推翻重写。
阶段 2 先交付“可跑的规则基线”，阶段 2.5 再把它补成计划里原本设想的
“规则优先 + LLM 双路识别”。
```

目标：

```text
在保留规则层可解释性和高风险兜底能力的前提下，
用 LLM Structured Output 补足自然语言泛化、多意图冲突和主诉求修正能力。
```

交付：

```text
CustomerIntentProperties
RuleIntentAnalysisSnapshot
RuleBasedIntentRouter#analyzeWithDiagnostics
LlmIntentRouter（Spring AI Structured Output）
HybridIntentRouter（@Primary）
规则直通 / LLM 确认 / LLM 改写 / 规则回退 四类 source
analysisVersion = stage-12.5-hybrid-v1
```

验收：

```text
“我要退款退货” 直通规则层。
“质量问题退货需要什么材料” 进入 LLM 补充后仍归为 REFUND。
“物流三天没更新，再不处理我就投诉到12315” 能识别成 LOGISTICS + HIGH risk + ESCALATION_QUEUE，
而不是被纯规则硬拐成 COMPLAINT。
```

### 阶段 3：客服知识库 RAG 产品化

目标：

```text
把现有 RAG 改造成客服知识库，并升级成后续 agent/chat、Copilot、工单分流、投诉升级都会复用的最终版检索问答内核。
```

已完成基础交付：

```text
knowledge_space
document_version
stable_chunk_key
staging chunk
active version
citation
低置信度兜底
```

本次增强交付：

```text
Elasticsearch 本地 Docker 接入
IK 中文分词
cs_knowledge_chunk ACTIVE chunk 同步 Elasticsearch
pgvector 语义召回
Elasticsearch BM25 / phrase / exact 关键词召回
Weighted RRF 融合
RerankService 精排复用
Spring AI ChatClient grounded answer 生成
vectorCandidates / keywordCandidates / rrfCandidates / rerankCandidates trace
评测对比：vector-only / es-only / rrf / rrf+rerank
rag/chat 升级为最终版 RAG 子系统入口
为后续 agent/chat 预留 CustomerRagRetrievalService 级别复用接口
```

验收：

```text
知识库答案必须带引用。
找不到答案时不能编造。
文档更新时能增量 diff。
关键词型问题能被 Elasticsearch 召回。
语义型问题能被 pgvector 召回。
RRF 能融合两路召回。
Rerank 后 citation 只保留可靠依据。
ES / Rerank 不可用时必须有明确降级和 trace 标记。
```

### 阶段 4：电商售后 Agent

目标：

```text
实现第一个完整行业业务闭环。
```

交付：

```text
订单查询
物流查询
退款 Workflow
退换货申请
发票补开
优惠券补偿
售后通知
```

验收：

```text
已完成“订单查询 -> 物流查询 -> 资格判断 -> 创建售后单 -> 创建退款待处理记录 -> 发票补开 -> 优惠券补偿”的内部闭环。
审批、通知和工单事件串联留到后续阶段继续增强。
```

### 阶段 4.5：统一 Agent Chat 最小入口

目标：

```text
把意图识别、RAG、电商售后查询和最小工单创建串成一个统一客服对话入口。
```

已完成交付：

```text
POST /api/v1/cs/agent/chat
复用 IntentAnalysisService 做意图、情绪、风险识别
复用 CustomerKnowledgeRagService 做售后政策 grounded answer
复用 RetailAfterSalesService 做物流查询、订单查询和退款资格判断
高风险投诉创建或复用最小 OPEN 工单
返回 answer、intent、routeDecision、toolResults、ragQueryId、citations、ticketNo、trace
阶段总结：docs/study-notes/stage-15-customer-agent-chat-summary.md
阅读指南：docs/study-notes/stage-15-customer-agent-chat-code-reading-guide.md
```

边界：

```text
暂不引入完整 LangGraph4j。
暂不自动执行退款、发券、开票等有副作用动作。
暂不做完整工单队列分配、SLA、工单事件流。
这些能力进入阶段 5 和后续 pending_action / Workflow 阶段。
```

### 阶段 5：工单自动分流

目标：

```text
客服问题不能自动解决时，转成可处理工单。
```

交付：

```text
cs_ticket
cs_ticket_event
自动建单
自动分配队列
SLA
工单状态流转
```

验收：

```text
高风险投诉自动进入主管队列。
技术问题进入技术支持队列。
```

### 阶段 5.5：Spring AI Tool Calling 自主工具编排

定位：

```text
这是 agent/chat 从“规则编排入口”升级为“AI 自主工具调用入口”的阶段。
当前阶段 4.5 的 routeAndExecute 仍然是 if/else 规则路由；
阶段 5.5 要让模型在受控工具集合中自主判断是否调用 RAG、订单、物流、退款资格、工单等工具。
```

目标：

```text
让 /api/v1/cs/agent/chat 具备真正的对话式任务处理能力：
用户只说自然语言，模型可以自主决定先查什么、后查什么、是否需要追问、如何基于工具结果生成最终回复。
```

交付：

```text
CustomerAgentToolService
@Tool：searchCustomerKnowledge
@Tool：getRetailOrderDetail
@Tool：getRetailLogistics
@Tool：evaluateReturnEligibility
@Tool：createOrReuseTicket
CustomerAgentToolCallingService
基于 Spring AI ChatClient + ToolCallingAdvisor 的 agent/chat v2
工具调用 trace：toolName、arguments、result、status、duration、error
多轮上下文读取：按 conversationId 读取最近 N 条 cs_message
回答生成约束：必须基于工具结果、RAG citation 和业务事实回答
```

验收：

```text
用户问“订单 RO-000001 到哪了”，模型自主调用物流工具并回答。
用户问“这个订单还能退吗”，模型自主调用订单详情和退款资格工具并回答。
用户问“超过七天质量问题还能退吗”，模型自主调用 RAG 工具并带引用回答。
用户问“我想投诉到 12315”，前置风控或工具链创建工单并要求人工接管。
工具不可用或资料不足时，模型必须说明无法自动处理，并创建或建议工单接管。
```

边界：

```text
模型可以自主调用只读工具和低风险建单工具。
模型不能直接执行退款、发券、开票、取消订单、改约等有副作用动作。
这些动作进入阶段 5.6 pending_action。
```

### 阶段 5.6：Human Approval / pending_action 安全动作链路

定位：

```text
这是“AI 想处理事情”和“生产系统允许它处理事情”之间的安全闸门。
没有 pending_action，所谓自主 Agent 很容易变成不安全的自动化脚本。
```

目标：

```text
当模型判断需要执行退款、发券、开票、创建售后单、取消预约等有副作用动作时，
不直接执行，而是生成待确认动作，等待用户确认或人工审批后再恢复执行。
```

交付：

```text
pending_action 产品化接入 customer.agent
动作类型：CREATE_AFTER_SALES、ISSUE_COUPON、CREATE_INVOICE、CANCEL_APPOINTMENT、ESCALATE_TICKET
动作参数快照
动作风险等级
用户确认接口
人工审批接口
拒绝/超时/取消处理
恢复执行链路
动作审计日志
```

验收：

```text
模型判断“可退货”后只能生成 CREATE_AFTER_SALES 待确认动作，不能直接创建售后单。
用户确认后系统再执行售后单创建。
高金额退款或高风险投诉必须进入人工审批。
拒绝或超时后不会继续执行业务动作。
所有动作都有审计记录和可回放参数。
```

### 阶段 5.7：LangGraph4j 客服 AgentGraph

定位：

```text
这是完整 AI 客服智能体阶段。
Spring AI Tool Calling 解决“模型会不会选工具”；
LangGraph4j 解决“多步任务如何有状态推进、如何中断、如何恢复、如何审计”。
```

目标：

```text
把 agent/chat 升级为可执行多步任务的 AgentGraph：
理解用户目标 -> 规划步骤 -> 调用工具 -> 判断结果 -> 需要确认时中断 -> 确认后恢复 -> 完成或转人工。
```

交付：

```text
CustomerServiceAgentGraph
节点：IntentRiskNode
节点：ContextLoadNode
节点：PlanNode
节点：ToolExecutionNode
节点：ApprovalGateNode
节点：RagAnswerNode
节点：TicketEscalationNode
节点：FinalAnswerNode
checkpoint 保存到 agent_run.messages_snapshot
agent_run / agent_step / tool_call_log / pending_action 串联
恢复接口：resume agent run
失败重试和降级策略
```

验收：

```text
多轮对话能围绕同一 conversationId 持续处理任务。
执行到退款、发券、开票等动作时能中断并等待确认。
用户确认后能从 checkpoint 恢复，不从头重跑。
高风险投诉能从任意节点升级人工。
每个节点、工具、审批、最终回答都可审计回放。
```

### 阶段 6：客服 Copilot

目标：

```text
服务人工客服，而不是只服务终端用户。
```

交付：

```text
会话摘要
推荐回复
知识引用
下一步动作建议
回复改写
历史工单相似案例
```

验收：

```text
打开一个工单，能自动给客服生成摘要、推荐回复和引用来源。
```

### 阶段 7：投诉与舆情升级

目标：

```text
高风险问题不能让 AI 自行处理。
```

交付：

```text
risk_event
风险规则
LLM 风险判断
主管升级
高风险动作拦截
```

验收：

```text
监管投诉、曝光威胁、辱骂、起诉等场景自动升级。
```

### 阶段 8：预约 / 改约 / 取消业务

目标：

```text
补齐服务预约类行业能力。
```

交付：

```text
预约查询
创建预约
改约
取消预约
预约提醒
```

验收：

```text
用户能通过对话完成预约、改约、取消。
```

### 阶段 9：金融 / 保险进度查询

目标：

```text
实现强审计、强权限、强脱敏的查询类场景。
```

交付：

```text
身份校验
保单查询
理赔进度
材料缺失提醒
敏感信息脱敏
审计日志
```

验收：

```text
未通过身份校验不能返回敏感信息。
理赔查询必须写审计。
```

### 阶段 10：SaaS / IT 故障排查

目标：

```text
实现技术支持类客服场景。
```

交付：

```text
错误日志解析
产品文档 RAG
历史工单匹配
排障步骤生成
技术工单创建
二线升级
```

验收：

```text
用户提交错误日志后，系统能给出排查步骤并必要时建技术工单。
```

### 阶段 11：政务 / 政策咨询

目标：

```text
实现强引用、强流程说明的政策咨询场景。
```

交付：

```text
政策知识库
材料清单抽取
办理流程生成
窗口预约对接
引用来源展示
```

验收：

```text
所有政策类回答必须带文档、章节、页码或表格来源。
```

### 阶段 12：主动服务提醒

目标：

```text
客服从被动响应升级为主动服务。
```

交付：

```text
proactive_rule
proactive_event
notification_task
notification_log
订单异常提醒
物流延迟提醒
材料缺失提醒
续费提醒
```

验收：

```text
触发订单异常事件后，系统自动生成提醒任务并发送通知。
```

### 阶段 13：质检与客服绩效分析

目标：

```text
让平台具备运营分析能力。
```

交付：

```text
会话质检
违规话术识别
未解决问题识别
客服绩效指标
知识库缺口分析
工具失败分析
日报生成
```

验收：

```text
能对一批历史会话生成质检报告和知识库优化建议。
```

---

## 13. 推荐优先级

虽然 10 个热门功能都要做，但开发顺序必须按依赖推进。

推荐顺序：

```text
1. 客服会话底座
2. 意图识别路由
3. 客服 RAG 产品化
4. 电商售后 Agent
5. 工单自动分流
6. Human Approval 深化
7. 客服 Copilot
8. 投诉与舆情升级
9. 预约类业务
10. 金融/保险查询
11. SaaS/IT 故障排查
12. 政务/政策咨询
13. 主动服务提醒
14. 质检与绩效分析
```

原因：

```text
会话、意图、RAG、工单是所有行业模块的基础。
没有这些底座，后面 10 个功能会变成 10 套孤立 demo。
```

---

## 14. 面试与简历表达目标

最终项目应该能支撑这样的简历表达：

```text
设计并实现基于 Spring Boot 4 + Spring AI 2.0 的智能客服 Agent 平台，
支持 RAG 知识库问答、业务系统 Tool Calling、Workflow 业务办理、
Human-in-the-loop 审批、工单自动分流、客服 Copilot 和质检分析。
```

更具体的 bullet：

```text
1. 基于 PostgreSQL/pgvector 实现客服知识库 RAG，支持多视图切片、混合检索、rerank、引用溯源和文档增量更新。
2. 基于 Spring AI Tool Calling 和 LangGraph4j Workflow 实现售后退款、预约改约、理赔查询等业务流程，支持高风险动作人工审批和审计回放。
3. 设计客服工单与 Copilot 模块，实现意图识别、风险升级、自动分流、推荐回复、会话摘要、质检分析和运营指标统计。
```

---

## 15. 技术风险与边界

### 15.1 风险：一次性做太大

解决：

```text
先做平台底座，再逐个行业模块推进。
每个阶段必须有可调用接口和可演示闭环。
```

### 15.2 风险：行业功能变成模拟 demo

解决：

```text
每个行业模块都要有：
1. 领域表
2. 业务状态
3. 工具接口
4. Workflow
5. 审计日志
6. 验收案例
```

### 15.3 风险：LLM 直接办理高风险业务

解决：

```text
LLM 只做理解和生成。
业务状态由 Workflow 控制。
高风险动作必须 pending_action。
```

### 15.4 风险：RAG 胡答

解决：

```text
回答必须带 citation。
低置信度拒答或转人工。
政策/金融/政务场景必须强制引用来源。
```

### 15.5 风险：多行业代码混乱

解决：

```text
共用平台能力放 cs/common。
行业能力放独立 module。
工具和 Workflow 按行业隔离。
```

---

## 16. 当前下一步

产品化方案、数据库设计、建表 SQL、大规模种子数据、阶段 1 客服基础域接口、阶段 2 意图识别与路由、阶段 3 客服知识库 RAG 增强版、阶段 4 电商售后 Agent、阶段 4.5 统一 Agent Chat 最小入口、阶段 5 工单自动分流、阶段 5.5 Spring AI Tool Calling 自主工具编排、阶段 5.6 Human Approval / pending_action 安全动作链路已经完成。

下一步进入 LangGraph4j 客服 AgentGraph：

```text
阶段 5.7：LangGraph4j 客服 AgentGraph
```

为什么现在可以做 LangGraph4j：

```text
阶段 5.6 已经完成 pending_action 安全动作协议：
1. 模型可以自主 propose 售后/发券/开票动作，工具内部只生成 cs_business_action + cs_pending_action，绝不执行业务。
2. 用户确认（低风险）和主管审批（高风险）两条恢复链路已跑通，含完整审计流水。
3. 三事务隔离设计解决了业务失败时 FAILED 状态落库的 Spring rollback-only 陷阱。
4. confirmToken 防重放、allowedOrderNos 防订单号幻觉、riskLevel 风险覆盖均已落地。
5. 剩余关键缺口是：把多步客服任务从「单轮 Tool Calling + 单独审批接口」升级成可中断、可恢复、可审计的完整智能体。
```

阶段 5.7 优先做：

```text
1. 引入 LangGraph4j，把 agent/chat 升级为可执行多步任务的 AgentGraph。
2. 节点设计：IntentRiskNode、ContextLoadNode、PlanNode、ToolExecutionNode、ApprovalGateNode、RagAnswerNode、TicketEscalationNode、FinalAnswerNode。
3. checkpoint 保存到 agent_run.messages_snapshot，支持中断后从 checkpoint 恢复，不从头重跑。
4. ApprovalGateNode 复用阶段 5.6 的 pending_action 协议，执行到有副作用动作时中断、确认后恢复。
5. agent_run / agent_step / tool_call_log / pending_action 串联成完整可审计链路。
6. 失败重试和降级策略。
```

阶段 5.6 之后的连续目标：

```text
阶段 5.7：LangGraph4j 客服 AgentGraph
目标：把多步客服任务升级成可中断、可恢复、可审计的完整 AI 客服智能体。
```

暂不做：

```text
1. 阶段 5.6 暂不直接开发完整 LangGraph4j AgentGraph。
2. 暂不直接做跨行业完整退款/理赔/预约 Workflow，只先打通 pending_action 安全动作协议。
3. 暂不做前端页面。
4. 暂不引入新的行业表。
5. 暂不做开源发布、Docker 镜像、GitHub Actions。
```

---

## 17. 审核问题

请重点确认下面几个问题：

```text
1. 产品名称是否先保持“智能客服 Agent 平台”？
2. 是否接受新建 cs 包，不直接重构旧学习代码？
3. 是否先做“客服会话底座 + 意图路由 + RAG 产品化”，再做 10 个行业功能？
4. 电商售后是否作为第一个完整行业闭环？
5. 是否暂时不做前端，先把后端 API 和数据库闭环打通？
6. 是否暂时不列入开源发布、Docker 镜像、GitHub Actions 等开源交付任务？
```
