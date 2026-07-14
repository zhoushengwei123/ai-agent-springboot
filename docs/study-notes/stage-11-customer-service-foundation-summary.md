# Stage 11 客服基础域接口阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 1  
> 本阶段目标：打通租户、客户、会话、消息、工单基础接口，为后续意图识别、工单分流、RAG、Workflow 提供统一业务底座

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 在 Spring Boot 启动类增加 customer.mapper 扫描路径。
2. 为 cs_tenant / cs_customer / cs_conversation / cs_message / cs_ticket 编写 Entity。
3. 为 5 张基础表编写 MyBatis-Plus Mapper。
4. 编写请求 DTO 和响应 DTO，统一接口出参结构。
5. 编写 CustomerFoundationService，集中处理多租户校验、分页上限、会话创建、消息追加。
6. 编写 CustomerFoundationController，提供 /api/v1/cs/foundation 基础域接口。
7. 编译验证。
8. 临时使用 18081 端口启动项目并进行接口验证。
9. 停止 18081 临时测试进程，不影响用户本机 8081 进程。
10. 补齐阶段总结、阅读指南，并同步主文档进度。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| GET | `/api/v1/cs/foundation/tenants` | 查询启用租户 |
| GET | `/api/v1/cs/foundation/customers` | 按租户分页查询客户 |
| GET | `/api/v1/cs/foundation/conversations` | 按租户分页查询会话 |
| GET | `/api/v1/cs/foundation/conversations/{conversationId}` | 查询会话详情和最近消息 |
| POST | `/api/v1/cs/foundation/conversations` | 创建会话并写入首条消息 |
| POST | `/api/v1/cs/foundation/messages` | 追加会话消息并更新会话最近消息时间 |
| GET | `/api/v1/cs/foundation/tickets` | 按租户分页查询工单 |

---

## 2. 为什么要做

智能客服不能直接从“一个 chat 接口”跳到退款、预约、理赔、政策咨询这些行业流程。

必须先有稳定的基础域：

```text
tenant -> customer -> conversation -> message -> ticket
```

不先做这层底座的代价：

```text
1. 后续每个行业功能都要重复处理租户、客户、会话和工单。
2. Agent 回复没有可追踪的会话上下文。
3. 工单自动分流没有可落库的目标对象。
4. RAG 引用、Copilot 建议、质检结果缺少统一关联点。
5. 多租户隔离容易散落在 Controller 或 Mapper 中，后期很难排查数据越权。
```

本阶段先做基础接口，是为了让后续 10 大行业功能都能复用同一套客户、会话、消息、工单模型。

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 包结构 | `com.example.aiagent.customer` | 混入旧 `controller/service/entity` | 产品化代码和学习代码隔离，便于后续演进 |
| 数据访问 | MyBatis-Plus `BaseMapper` | 直接写 JDBC / JPA | 项目已有 MyBatis-Plus 基线，PostgreSQL 同样支持 |
| 多租户校验 | Service 显式校验 `tenantId` | Mapper 隐式拼接租户条件 | 显式更适合学习、调试和面试讲解，避免隐藏 SQL 行为 |
| 会话创建 | 一个事务内插入 `cs_conversation` + 首条 `cs_message` | 先建会话再由调用方补消息 | 会话没有首条消息没有业务意义，事务能保证基础链路一致 |
| 消息追加 | 插入消息后更新 `lastMessageAt` | 只写消息表 | 客服工作台通常按最近消息排序，不更新会导致列表顺序错误 |
| 分页上限 | Service 限制最大 100 | 完全相信客户端 | 防止一次请求拉取过多客户、会话、工单数据 |
| 时间格式 | DTO 使用 `yyyy-MM-dd HH:mm:ss` | 默认 LocalDateTime 数组格式 | Apifox 和前端阅读更直接 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/AiAgentApplication.java` | 修改 | 增加 `com.example.aiagent.customer.mapper` 扫描路径 |
| `src/main/java/com/example/aiagent/customer/entity/CsTenantEntity.java` | 新增 | 映射租户主档表 `cs_tenant` |
| `src/main/java/com/example/aiagent/customer/entity/CsCustomerEntity.java` | 新增 | 映射客户表 `cs_customer` |
| `src/main/java/com/example/aiagent/customer/entity/CsConversationEntity.java` | 新增 | 映射会话表 `cs_conversation` |
| `src/main/java/com/example/aiagent/customer/entity/CsMessageEntity.java` | 新增 | 映射消息表 `cs_message` |
| `src/main/java/com/example/aiagent/customer/entity/CsTicketEntity.java` | 新增 | 映射工单表 `cs_ticket` |
| `src/main/java/com/example/aiagent/customer/mapper/*.java` | 新增 | 5 张基础表的 MyBatis-Plus Mapper |
| `src/main/java/com/example/aiagent/customer/dto/*.java` | 新增 | 基础域请求和响应 DTO |
| `src/main/java/com/example/aiagent/customer/service/CustomerFoundationService.java` | 新增 | 基础域业务规则、多租户校验、事务写入 |
| `src/main/java/com/example/aiagent/customer/controller/CustomerFoundationController.java` | 新增 | 暴露 `/api/v1/cs/foundation` HTTP 接口 |
| `docs/study-notes/stage-11-customer-service-foundation-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-11-customer-service-foundation-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 1 完成状态和下一步 |
| `docs/customer-service-agent-database-design.md` | 修改 | 同步数据库文档中的 Java 接入进度 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -q -DskipTests compile
```

结果：

```text
通过。
```

### 5.2 临时启动验证

因为用户本机 `8081` 已被占用，本阶段接口测试临时使用 `18081`：

```powershell
mvn spring-boot:run -D"spring-boot.run.arguments=--server.port=18081 --internal-api.base-url=http://127.0.0.1:18081 --mcp.client.servers[0].enabled=false"
```

结果：

```text
项目在 18081 启动成功。
测试结束后已停止 18081 进程 44756。
未停止用户本机占用 8081 的进程。
```

### 5.3 接口验证

查询租户：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/tenants'
```

结果摘要：

```text
返回 5 个启用租户。
```

分页查询客户：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/customers?tenantId=1&pageNo=1&pageSize=3&keyword=CUST'
```

结果摘要：

```text
total = 1000
```

创建会话：

```powershell
Invoke-RestMethod -Method Post `
  -Uri 'http://localhost:18081/api/v1/cs/foundation/conversations' `
  -ContentType 'application/json; charset=utf-8' `
  -Body '{"tenantId":1,"customerId":1,"channelType":"WEB","firstMessage":"我想查询订单物流进度"}'
```

结果摘要：

```text
id = 3501
conversationNo = CV-API-1-20260701053642924
conversationStatus = OPEN
lastMessageAt = 2026-07-01 05:36:42
```

追加消息：

```powershell
Invoke-RestMethod -Method Post `
  -Uri 'http://localhost:18081/api/v1/cs/foundation/messages' `
  -ContentType 'application/json; charset=utf-8' `
  -Body '{"tenantId":1,"conversationId":3501,"senderType":"CUSTOMER","senderId":1,"contentText":"物流已经三天没有更新了，请帮我看一下"}'
```

结果摘要：

```text
id = 7002
conversationId = 3501
senderType = CUSTOMER
createdAt = 2026-07-01 05:36:59
```

查询会话详情：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/conversations/3501?tenantId=1&recentMessageLimit=5'
```

结果摘要：

```text
返回 conversation.id = 3501
recentMessages 包含首条消息 7001 和追加消息 7002
conversation.lastMessageAt 已更新到 2026-07-01 05:36:59
```

租户隔离反向测试：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/conversations/3501?tenantId=2&recentMessageLimit=5'
```

结果：

```text
HTTP 400
message = 会话不存在或不属于当前租户 conversationId=3501
```

工单筛选：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:18081/api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=2&ticketType=ORDER_AFTERSALE'
```

结果摘要：

```text
total = 120
records[0].ticketType = ORDER_AFTERSALE
```

---

## 6. ★ 面试常问八股文题目

题目：

```text
在一个多租户智能客服 SaaS 系统里，你如何设计客户、会话、消息、工单的基础模型，并避免跨租户数据泄漏？
```

标准答案：

```text
1. 所有业务表必须有 tenant_id，核心查询必须带 tenant_id 条件。
2. 客户、会话、消息、工单要分层建模，不能把所有内容塞到一张聊天表。
3. 会话是用户咨询的上下文容器，消息是事实流水，工单是可处理、可分派、可跟踪的业务对象。
4. Service 层要统一封装租户校验，不能让 Controller 或前端直接决定数据边界。
5. 创建会话和写入首条消息应放在同一个事务里，避免半成品会话。
6. 追加消息后要更新会话最近消息时间，保证客服工作台排序正确。
7. 高风险动作要保留 trace_id、事件表、审计字段，便于追踪和恢复。
```

本项目如何体现：

```text
1. cs_tenant / cs_customer / cs_conversation / cs_message / cs_ticket 都有 tenant_id。
2. CustomerFoundationService 每个入口都会先 requireTenantExists。
3. 创建会话前调用 requireCustomerInTenant，追加消息和查详情前调用 requireConversationInTenant。
4. createConversation 使用事务同时写 cs_conversation 和首条 cs_message。
5. addMessage 插入 cs_message 后更新 cs_conversation.lastMessageAt。
6. 接口反向测试证明 tenantId=2 不能读取 tenantId=1 的 conversationId=3501。
```

加分点 / 深挖追问：

```text
1. 如果担心开发者漏写 tenant_id，可以引入 MyBatis 拦截器或 PostgreSQL Row Level Security，但学习阶段先显式写出更容易讲清楚。
2. 如果业务编号在多租户下会重复，唯一索引必须设计成 (tenant_id, business_no)。
3. 如果会话消息量很大，会话详情不能一次返回全部消息，必须限制 recentMessageLimit 或做游标分页。
4. 如果后续接入 Agent，消息表还要记录 llmGenerated、intentCode、riskLevel、citation、tool_call 等信息。
```
