# Stage 16 工单自动分流代码阅读指南

> 阅读目标：读懂工单如何从“OPEN 最小工单”变成“ASSIGNED 可处理工单”，并理解为什么生产级客服系统必须同时写主表、分配历史、事件流、SLA 和分流日志。

---

## 1. 阅读前整体认知

本阶段代码有 5 条线：

```text
接口入口线：
TicketRoutingController

业务编排线：
TicketRoutingService

数据模型线：
customer.ticket.entity.*

数据访问线：
customer.ticket.mapper.*

请求响应协议线：
customer.ticket.dto.*
```

推荐阅读顺序：

```text
1. 先看 SQL 表：cs_ticket、cs_support_queue、cs_ticket_routing_rule、cs_ticket_assignment、cs_ticket_event、cs_ticket_sla、cs_ticket_routing_log。
2. 再看 entity，确认每张表在 Java 中如何映射。
3. 再看 dto，明确接口请求和响应字段。
4. 再看 TicketRoutingController，确认 HTTP 层很薄。
5. 最后重点读 TicketRoutingService#routeTicket，按 17 个步骤理解完整分流链路。
```

阶段总调用链：

```text
POST /api/v1/cs/tickets/route
  -> TicketRoutingController#routeTicket
  -> TicketRoutingService#routeTicket
     -> requireTenantExists
     -> requireTicketInTenant
     -> listActiveRules
     -> decideTargetQueueCode
     -> matchRule
     -> resolveTargetQueue
     -> selectLeastLoadedAgent
     -> decidePriority / decideRiskLevel
     -> 计算 firstResponseDueAt / resolutionDueAt
     -> update cs_ticket
     -> insert cs_ticket_assignment
     -> insert cs_ticket_sla
     -> insert cs_ticket_event
     -> insert cs_ticket_routing_log
     -> TicketRouteResponse
```

---

## 2. 基础知识

### 2.1 工单分流是什么

```text
工单分流就是把一个待处理问题，根据意图、风险、情绪、业务类型、渠道、客户等级等信息，
自动分配到合适的客服队列和客服人员。
```

本项目阶段 5 当前使用的优先级：

```text
高风险投诉 -> RISK_ESCALATION
物流 / 退款 / 发票 / 优惠券 / 售后 -> ORDER_AFTERSALE
预约 -> APPOINTMENT
金融 / 保险 / 理赔 -> FINANCE_CLAIM
SaaS / 技术故障 -> TECH_INCIDENT
其它 -> GENERAL
```

### 2.2 为什么不用 LLM 直接决定队列

```text
工单分配是运营责任，不是纯文本生成。
队列分配会影响 SLA、客服工作量、投诉升级和审计追责。
因此阶段 5 使用确定性规则，LLM 后续可以做摘要、分流理由解释，但最终动作必须由明确规则控制。
```

### 2.3 为什么需要五张表协作

```text
cs_ticket：保存当前状态快照，适合列表查询。
cs_ticket_assignment：保存每次分配历史，适合追踪转派。
cs_ticket_event：保存生命周期事件，适合审计回放。
cs_ticket_sla：保存首响和解决时限，适合运营监控。
cs_ticket_routing_log：保存规则输入输出，适合解释“为什么这样分流”。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 启动类：`src/main/java/com/example/aiagent/AiAgentApplication.java`

关键代码：

```java
@MapperScan(basePackages = {
        "com.example.aiagent.mapper",
        "com.example.aiagent.pgmapper",
        "com.example.aiagent.customer.mapper",
        "com.example.aiagent.customer.rag.mapper",
        "com.example.aiagent.customer.retail.mapper",
        "com.example.aiagent.customer.ticket.mapper"
})
```

逐步讲解：

```text
第 1 步：Spring Boot 启动时扫描 customer.ticket.mapper。
第 2 步：MyBatis-Plus 为 CsTicketEventMapper、CsTicketAssignmentMapper 等接口创建代理 Bean。
第 3 步：TicketRoutingService 构造方法才能注入这些 Mapper。
第 4 步：如果漏掉该包，启动会因为找不到 Mapper Bean 失败。
```

### 3.2 Controller：`TicketRoutingController`

核心接口：

```text
POST /api/v1/cs/tickets/route
POST /api/v1/cs/tickets/route-open
GET  /api/v1/cs/tickets/{ticketId}
```

关键设计：

```text
Controller 只接收 HTTP 参数、触发 @Valid、调用 Service、返回响应。
它不直接查 Mapper，不判断队列，不计算 SLA。
这样 HTTP 协议层和业务编排层保持清晰边界。
```

### 3.3 Service 主流程：`TicketRoutingService#routeTicket`

主流程按代码注释分成 17 步：

```text
第 1 步：校验租户存在。
第 2 步：校验工单属于当前租户。
第 3 步：判断是否允许重复分流。
第 4 步：创建 traceId 和 trace 容器。
第 5 步：加载启用分流规则。
第 6 步：根据工单上下文选择目标队列编码。
第 7 步：匹配分流规则。
第 8 步：解析目标队列。
第 9 步：选择最小负载客服。
第 10 步：计算路由后的优先级和风险等级。
第 11 步：计算首响和解决 SLA。
第 12 步：更新工单主表。
第 13 步：写分配历史。
第 14 步：写 SLA 记录。
第 15 步：写工单事件。
第 16 步：写分流日志。
第 17 步：返回分流响应。
```

### 3.4 队列选择：`decideTargetQueueCode`

规则顺序：

```text
1. riskLevel = HIGH/CRITICAL 或 escalated=true -> RISK_ESCALATION。
2. ticketType 包含 LOGISTICS/REFUND/INVOICE/COUPON/ORDER/AFTERSALE -> ORDER_AFTERSALE。
3. ticketType 包含 APPOINTMENT/BOOKING -> APPOINTMENT。
4. ticketType 包含 CLAIM/INSURANCE/FINANCE -> FINANCE_CLAIM。
5. ticketType 包含 TECH/SAAS/INCIDENT -> TECH_INCIDENT。
6. 其它 -> GENERAL。
```

为什么高风险优先：

```text
用户投诉、监管、起诉等风险信号比具体业务类型更重要。
即使用户说的是物流，只要 riskLevel=HIGH，也必须进入风险升级队列。
```

### 3.5 客服选择：`selectLeastLoadedAgent`

核心逻辑：

```text
1. 查询当前租户 ACTIVE 的 AGENT/MANAGER/SUPERVISOR。
2. 高风险队列优先选择 MANAGER 或 SUPERVISOR。
3. 统计候选人当前未关闭工单数量。
4. 选择未关闭工单最少的人。
5. 负载相同则按用户 ID 排序，保证结果稳定。
```

为什么不随机：

```text
随机分配不可解释，容易造成某个客服积压。
最小负载虽然不是完整排班系统，但已经比随机更接近生产。
```

### 3.6 SLA 计算

当前策略：

```text
URGENT / HIGH 首响：10 分钟。
普通首响：30 分钟。
解决 SLA：取队列 slaMinutes。
URGENT 解决 SLA 最长 120 分钟。
HIGH 解决 SLA 最长 240 分钟。
```

为什么从分配时开始计时：

```text
分配后工单已经进入某个队列的责任范围。
如果等人工打开页面才计时，会掩盖排队积压问题。
```

### 3.7 批量分流：`routeOpenTickets`

关键逻辑：

```text
1. 默认扫描 OPEN 工单。
2. limit 默认 20，最大 100。
3. 按 ID 升序处理，保证可复现。
4. 每条调用 routeTicket，保证单条和批量规则一致。
5. 单条失败会返回 FAILED 结果，不隐藏。
```

---

## 4. Apifox 调试示例

### 4.1 查询 OPEN 工单

接口：http://localhost:18081/api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=5&status=OPEN

body：无

预期响应字段：

```text
records[0].id 不为空
records[0].ticketStatus = OPEN
records[0].assignedQueueId 可能为空
records[0].assignedAgentId 可能为空
```

### 4.2 单工单自动分流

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

预期响应字段：

```text
routingStatus = ROUTED
fromStatus = OPEN
toStatus = ASSIGNED
queueCode 不为空
agentId 不为空或当前租户无可用客服时为空
firstResponseDueAt 不为空
resolutionDueAt 不为空
trace.traceId 不为空
```

### 4.3 查询工单详情

接口：http://localhost:18081/api/v1/cs/tickets/3007?tenantId=1

body：无

预期响应字段：

```text
ticket.ticketStatus = ASSIGNED
assignments.length >= 1
assignments[0].assignmentType = AUTO_ROUTED
events.length >= 1
events[0].eventType = ASSIGNED
slas.length >= 2
slas 包含 FIRST_RESPONSE 和 RESOLUTION
```

### 4.4 批量分流 OPEN 工单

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

预期响应字段：

```text
scannedCount <= 2
routedCount + skippedCount + failedCount = scannedCount
results[0].routingStatus = ROUTED / SKIPPED / FAILED
```

---

## 5. 推荐 Debug 顺序和断点

推荐调用顺序：

```text
1. 先调 foundation/tickets 查询 OPEN 工单，拿 ticketId。
2. 再调 /api/v1/cs/tickets/route 分流单个工单。
3. 再调 /api/v1/cs/tickets/{ticketId} 看 assignment/event/sla。
4. 最后调 /api/v1/cs/tickets/route-open 验证批量链路。
```

断点 1：`TicketRoutingController#routeTicket`

观察变量：

```text
request.tenantId = 1
request.ticketId 不为空
request.forceReroute = false 或 true
```

断点 2：`TicketRoutingService#routeTicket`

观察变量：

```text
ticket.ticketStatus 分流前应为 OPEN。
ticket.ticketType 决定普通业务队列。
ticket.riskLevel = HIGH/CRITICAL 时应优先进入 RISK_ESCALATION。
traceId 应以 ticket-route- 开头。
```

断点 3：`decideTargetQueueCode`

观察变量：

```text
高风险工单返回 RISK_ESCALATION。
退款、物流、售后返回 ORDER_AFTERSALE。
技术故障返回 TECH_INCIDENT。
未知类型返回 GENERAL。
```

断点 4：`resolveTargetQueue`

观察变量：

```text
matchedRule.targetQueueId 不为空时优先使用规则队列。
queue.queueStatus 应为 ACTIVE。
找不到目标队列时应兜底 GENERAL。
```

断点 5：`selectLeastLoadedAgent`

观察变量：

```text
users.size() 应大于 0。
高风险时候选人应优先 MANAGER/SUPERVISOR。
countOpenTickets 值越小越优先。
返回 agent 可为空，但有种子数据时通常不为空。
```

断点 6：`insertAssignment / insertSlaRecords / insertEvent / insertRoutingLog`

观察变量：

```text
assignment.assignmentType = AUTO_ROUTED。
SLA 应插入 FIRST_RESPONSE 和 RESOLUTION 两条。
event.eventType = ASSIGNED。
routingLog.routingStatus = ROUTED。
四类记录 traceId 应一致。
```

---

## 6. 阶段总流程图

```text
OPEN 工单
  |
  v
TicketRoutingService#routeTicket
  |
  +--> 校验 tenantId / ticketId
  |
  +--> 读取 cs_ticket_routing_rule
  |
  +--> decideTargetQueueCode
  |
  +--> resolveTargetQueue
  |
  +--> selectLeastLoadedAgent
  |
  +--> 计算 priority / riskLevel / SLA
  |
  +--> update cs_ticket
  |
  +--> insert cs_ticket_assignment
  |
  +--> insert cs_ticket_sla
  |
  +--> insert cs_ticket_event
  |
  +--> insert cs_ticket_routing_log
  |
  v
ASSIGNED 工单
```

---

## 7. 阅读完成自测题

### 题 1：为什么阶段 5 不用 LLM 直接决定工单队列？

答案：

```text
工单队列决定责任归属、SLA 和人工工作量，必须稳定、可解释、可复盘。
LLM 可以辅助摘要和解释，但最终分配动作应由确定性规则控制。
```

### 题 2：为什么要同时写 `cs_ticket_assignment` 和 `cs_ticket_event`？

答案：

```text
assignment 关注“从谁分配到谁”，适合分析队列和客服流转。
event 关注“工单生命周期发生了什么”，适合审计回放。
两者视角不同，不能互相替代。
```

### 题 3：高风险投诉为什么优先进入 `RISK_ESCALATION`？

答案：

```text
高风险代表投诉、监管、起诉、威胁等场景，处理优先级高于普通业务类型。
即使 ticketType 是 LOGISTICS，只要 riskLevel=HIGH，也应该由风险升级队列接管。
```

### 题 4：为什么 SLA 要分 FIRST_RESPONSE 和 RESOLUTION？

答案：

```text
首响 SLA 约束客服多久内必须回应用户。
解决 SLA 约束问题多久内必须处理完成。
两者衡量的运营指标不同。
```

### 题 5：为什么批量分流要限制 limit？

答案：

```text
生产系统不能一次扫描并更新大量工单，否则容易造成数据库压力和长事务。
当前默认 20，最大 100，是为了控制批处理风险。
```

### 题 6：`forceReroute` 是做什么的？

答案：

```text
默认不重复分配已 ASSIGNED 工单，防止重复写 assignment/event/sla。
如果主管确实要重新分配，可以传 forceReroute=true。
```

### 题 7：为什么 `cs_ticket_routing_log` 不能省？

答案：

```text
它记录规则引擎输入和输出，能解释为什么命中某条规则、为什么进入某个队列。
event 只能说明发生了分配，routing_log 能解释分配原因。
```

### 题 8：阶段 5 和后续阶段 5.5 的关系是什么？

答案：

```text
阶段 5 做人工接管底座。
阶段 5.5 做 Spring AI Tool Calling 自主工具编排。
后续 Agent 遇到无法处理或高风险问题时，会依赖阶段 5 的工单分流能力完成真实人工接管。
```
