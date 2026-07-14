# Stage 16 工单自动分流阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 5  
> 本阶段目标：把阶段 4.5 创建的最小 OPEN 工单升级为可分配、可流转、可审计、带 SLA 的生产级工单处理对象。

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 读取产品化主计划中阶段 5 的目标：工单自动分流。
2. 核对 SQL：确认 cs_ticket、cs_ticket_event、cs_ticket_assignment、cs_ticket_sla、cs_support_queue、cs_ticket_routing_rule、cs_ticket_routing_log 已存在。
3. 补齐 CsTicketEntity 中 SLA、升级、关闭等字段映射。
4. 新增 customer.ticket.entity，映射队列、客服用户、分流规则、分流日志、分配历史、事件流、SLA。
5. 新增 customer.ticket.mapper，接入 MyBatis-Plus。
6. 新增 customer.ticket.dto，定义分流请求、批量分流请求、分流响应、工单详情响应。
7. 新增 TicketRoutingService，实现确定性分流规则、目标队列选择、最小负载客服选择、主表更新、assignment/event/sla/routing_log 落库。
8. 新增 TicketRoutingController，暴露 /api/v1/cs/tickets 接口。
9. 修改 AiAgentApplication，增加 customer.ticket.mapper 扫描。
10. 编译验证。
11. 启动 18081 临时进程完成接口验证。
12. 停止 18081 测试进程。
13. 补齐阶段总结、阅读指南，并同步主计划。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/tickets/route` | 自动分流单个工单 |
| POST | `/api/v1/cs/tickets/route-open` | 批量分流 OPEN 工单 |
| GET | `/api/v1/cs/tickets/{ticketId}` | 查询工单主表、分配历史、事件流、SLA |

---

## 2. 为什么要做

阶段 4.5 的 `agent/chat` 已能在高风险或不支持场景下创建最小 OPEN 工单，但这个工单还不能算生产可用。

缺少阶段 5 时的问题：

```text
1. 工单没有队列，人工客服不知道由谁处理。
2. 工单没有客服负责人，无法进入工作台待办。
3. 工单没有事件流，无法审计“什么时候被分配给谁”。
4. 工单没有 SLA，无法监控首响和解决超时。
5. 后续 Spring AI Tool Calling 或 LangGraph4j 遇到高风险时，只能口头说“转人工”，没有真实承接对象。
```

因此阶段 5 是完整 AI 客服智能体前的必要底座。

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 分流策略 | 确定性规则 | LLM 直接决定队列 | 工单分配涉及 SLA 和责任归属，必须可解释、可复现 |
| 工单状态 | 主表保存当前快照 | 只写事件表 | 工作台列表需要高效查询当前状态 |
| 审计记录 | assignment + event + routing_log | 只更新 cs_ticket | 主表覆盖更新无法回放历史 |
| SLA | 分流时创建 FIRST_RESPONSE 和 RESOLUTION | 后续人工补 | SLA 必须从分配时开始计时 |
| 客服选择 | 最小未关闭工单负载 | 随机分配 | 更接近生产排队策略 |
| 高风险队列 | riskLevel HIGH/CRITICAL 优先进入 RISK_ESCALATION | 按 ticketType 普通分配 | 风险接管优先级高于业务类型 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/AiAgentApplication.java` | 修改 | 增加 `customer.ticket.mapper` 扫描 |
| `src/main/java/com/example/aiagent/customer/entity/CsTicketEntity.java` | 修改 | 补齐 SLA、升级、关闭时间字段 |
| `src/main/java/com/example/aiagent/customer/ticket/entity/*.java` | 新增 | 映射工单分流相关表 |
| `src/main/java/com/example/aiagent/customer/ticket/mapper/*.java` | 新增 | 工单分流相关 Mapper |
| `src/main/java/com/example/aiagent/customer/ticket/dto/*.java` | 新增 | 工单分流接口请求响应 |
| `src/main/java/com/example/aiagent/customer/ticket/service/TicketRoutingService.java` | 新增 | 工单自动分流核心服务 |
| `src/main/java/com/example/aiagent/customer/ticket/controller/TicketRoutingController.java` | 新增 | `/api/v1/cs/tickets` 接口入口 |
| `docs/study-notes/stage-16-ticket-routing-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-16-ticket-routing-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 5 完成状态和下一步 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -DskipTests compile
```

结果摘要：

```text
BUILD SUCCESS
Total time:  11.464 s
Finished at: 2026-07-02T16:20:45+08:00
```

### 5.2 临时启动验证

命令：

```powershell
mvn spring-boot:run -D"spring-boot.run.arguments=--server.port=18081"
```

结果摘要：

```text
Tomcat started on port 18081 (http)
Started AiAgentApplication in 5.795 seconds
PID = 7284
```

测试完成后已停止：

```text
Stop-Process -Id 7284 -Force
```

### 5.3 查询 OPEN 工单

接口：http://localhost:18081/api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=5&status=OPEN

body：无

结果摘要：

```text
total = 387
firstTicketId = 3007
firstTicketNo = TK-AGENT-1-20260702155301827
firstStatus = OPEN
firstType = COMPLAINT
firstRisk = HIGH
firstQueue = null
firstAgent = null
```

### 5.4 单工单自动分流

接口：http://localhost:18081/api/v1/cs/tickets/route

body：

```json
{
  "tenantId": 1,
  "ticketId": 3007,
  "forceReroute": false,
  "operatorId": null
}
```

结果摘要：

```text
ticketId = 3007
routingStatus = ROUTED
fromStatus = OPEN
toStatus = ASSIGNED
matchedRuleCode = ROUTE-RISK_ESCALATION
queueCode = RISK_ESCALATION
queueName = 高风险升级队列
agentId = 1
agentName = 华东精品电商平台客服1号
priority = URGENT
riskLevel = HIGH
firstResponseDueAt = 2026-07-02 16:33:00
resolutionDueAt = 2026-07-02 18:23:00
```

### 5.5 查询工单详情

接口：http://localhost:18081/api/v1/cs/tickets/3007?tenantId=1

body：无

结果摘要：

```text
ticketStatus = ASSIGNED
assignedQueueId = 11
assignedAgentId = 1
assignmentCount = 1
latestAssignmentType = AUTO_ROUTED
eventCount = 1
latestEventType = ASSIGNED
latestEventSummary = 工单已自动分流到 高风险升级队列
slaCount = 2
slaTypes = ["RESOLUTION:RUNNING", "FIRST_RESPONSE:RUNNING"]
```

### 5.6 批量分流 OPEN 工单

接口：http://localhost:18081/api/v1/cs/tickets/route-open

body：

```json
{
  "tenantId": 1,
  "status": "OPEN",
  "limit": 2,
  "operatorId": null
}
```

结果摘要：

```text
scannedCount = 2
routedCount = 2
skippedCount = 0
failedCount = 0
results[0] = ticketId 5 -> ORDER_AFTERSALE
results[1] = ticketId 10 -> GENERAL
```

---

## 6. ★ 一道面试常问八股文题目

题目：

```text
智能客服系统里，工单为什么不能只更新一张 ticket 主表？为什么还要设计事件流、分配历史和 SLA 表？
```

标准答案：

```text
1. ticket 主表适合保存当前状态快照，例如当前队列、当前客服、当前状态、当前优先级。
2. 事件流表记录生命周期过程，例如创建、分配、升级、解决、关闭，满足审计和问题追责。
3. 分配历史表记录每次从哪个队列/客服转到哪个队列/客服，用于排查分流和转派过程。
4. SLA 表记录首响、解决、升级的截止时间和达成/超时状态，用于运营监控。
5. 如果只更新主表，历史会被覆盖，无法回答“这个工单为什么分到这个人、什么时候超时、谁操作的”。
```

本项目如何体现：

```text
1. cs_ticket 保存 assigned_queue_id、assigned_agent_id、ticket_status、priority、sla_due_at。
2. cs_ticket_assignment 保存 AUTO_ROUTED 分配记录。
3. cs_ticket_event 保存 ASSIGNED 事件。
4. cs_ticket_sla 保存 FIRST_RESPONSE 和 RESOLUTION 两条 RUNNING SLA。
5. cs_ticket_routing_log 保存分流输入、命中规则和输出结果。
```

加分点 / 深挖追问：

```text
1. 高风险投诉应优先进入风险升级队列，而不是普通售后队列。
2. 工单分流策略应确定性可解释，LLM 可以辅助摘要，但不应直接决定责任归属。
3. SLA 应从工单分配或创建时开始计时，不能等人工打开页面才计时。
4. 后续 Agent 自主工具调用遇到无法处理场景时，必须依赖这个工单底座做人工接管。
```
