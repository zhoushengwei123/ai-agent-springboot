# Stage 14 电商售后 Agent 产品化阶段总结

> 阶段状态：已完成  
> 对应主线：智能客服 Agent 平台产品化改造阶段 4  
> 本阶段目标：打通第一个行业业务闭环：订单查询、物流查询、退货/退款资格判断、售后单创建、退款待处理记录、发票补开、优惠券补偿。

---

## 1. 本阶段做了什么

执行顺序：

```text
1. 读取阶段 4 规划和 cs_retail_* 表结构。
2. 确认正式库中已有电商售后大规模种子数据：订单、明细、物流、售后、退款、发票、优惠券。
3. 新增 customer.retail.entity，映射电商售后 7 张核心表。
4. 新增 customer.retail.mapper，接入 MyBatis-Plus CRUD。
5. 新增 customer.retail.dto，定义订单、物流、资格判断、售后、发票、优惠券请求响应。
6. 修改 AiAgentApplication，增加 customer.retail.mapper 扫描。
7. 新增 RetailAfterSalesService，集中处理电商售后业务规则和数据库读写。
8. 新增 RetailAfterSalesController，暴露 /api/v1/cs/retail 调试接口。
9. 修复 GlobalExceptionHandler 对 ResponseStatusException 的处理，避免业务 404/400 被兜底成 500。
10. 编译验证。
11. 临时使用 18081 启动项目并完成接口验证。
12. 停止 18081 临时测试进程，不影响用户自行启动默认端口。
13. 补齐阶段总结、阅读指南，并同步主文档和数据库设计文档。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| GET | `/api/v1/cs/retail/orders/{orderNo}` | 查询订单详情、商品明细、物流记录 |
| GET | `/api/v1/cs/retail/orders/{orderNo}/logistics` | 单独查询订单物流 |
| GET | `/api/v1/cs/retail/orders/{orderNo}/return-eligibility` | 判断退货/退款资格 |
| POST | `/api/v1/cs/retail/after-sales` | 创建退货/退款/换货售后单 |
| GET | `/api/v1/cs/retail/after-sales/{afterSalesNo}` | 查询售后进度 |
| POST | `/api/v1/cs/retail/invoices` | 创建发票补开申请 |
| POST | `/api/v1/cs/retail/coupons` | 发放优惠券补偿 |

---

## 2. 为什么要做

前面阶段已经具备：

```text
阶段 1：客户、会话、消息、工单基础域。
阶段 2：用户意图、风险、情绪识别。
阶段 3：客服知识库 RAG 和 citation。
```

但是这还不能称为可落地的智能客服，因为它只能“理解”和“回答”，不能办理真实业务。

电商售后是第一个完整行业闭环，原因是：

```text
1. 场景高频：订单查询、物流查询、退货退款、发票补开、优惠券补偿都是真实客服高频问题。
2. 数据链路清晰：订单 -> 商品明细 -> 物流 -> 售后单 -> 退款记录。
3. 风险适中：能体现权限、金额、状态机和审计，但不用先接真实支付网关。
4. 面试价值高：能讲清“Agent 不是只聊天，而是能基于业务规则执行动作”。
```

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 包结构 | `customer.retail` | 混入 `customer.service` | 行业能力独立，后续工单、Copilot、预约等不会挤在一个包 |
| 查询边界 | 所有查询都带 `tenantId` | 只按订单号或自增 ID 查 | 多租户隔离是硬要求，不能依赖全局唯一订单号 |
| 业务编号 | `AS-API-*` / `INV-API-*` / `CP-API-*` | 直接暴露数据库 ID | 客服、用户、日志都应该使用业务编号沟通 |
| 售后资格 | 创建前重新判断 | 只相信前端先调过资格接口 | 两次请求之间订单状态可能变化，创建动作必须二次校验 |
| 退款动作 | 只创建 `PENDING` 退款记录 | 直接模拟支付成功 | 真实系统退款必须经过审批/支付网关，阶段 4 先落审计状态 |
| 发票动作 | 只创建 `REQUESTED` 申请 | 直接模拟开票完成 | 发票依赖外部税控系统，当前阶段不伪造外部完成状态 |
| 优惠券动作 | 直接创建内部 `ISSUED` 记录 | 接真实营销券系统 | 阶段 4 验证补偿业务闭环，外部券系统后续再接 |
| 异常处理 | 支持 `ResponseStatusException` | 所有异常兜底 500 | 业务 404/400 必须保留真实 HTTP 语义 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/AiAgentApplication.java` | 修改 | 增加 `customer.retail.mapper` 扫描 |
| `src/main/java/com/example/aiagent/exception/GlobalExceptionHandler.java` | 修改 | 增加 `ResponseStatusException` 处理，保留 400/404 |
| `src/main/java/com/example/aiagent/customer/retail/entity/*.java` | 新增 | 映射电商订单、明细、物流、售后、退款、发票、优惠券表 |
| `src/main/java/com/example/aiagent/customer/retail/mapper/*.java` | 新增 | MyBatis-Plus 访问电商售后表 |
| `src/main/java/com/example/aiagent/customer/retail/dto/*.java` | 新增/修改 | 定义电商售后接口请求响应 |
| `src/main/java/com/example/aiagent/customer/retail/service/RetailAfterSalesService.java` | 新增 | 电商售后业务规则、状态更新和落库主服务 |
| `src/main/java/com/example/aiagent/customer/retail/controller/RetailAfterSalesController.java` | 新增 | `/api/v1/cs/retail` 接口入口 |
| `docs/study-notes/stage-14-retail-after-sales-agent-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-14-retail-after-sales-agent-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 4 完成状态和下一步 |
| `docs/customer-service-agent-database-design.md` | 修改 | 同步电商售后 Java 接入进度 |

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

真实输出摘要：

```text
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
```

### 5.2 临时启动验证

命令：

```powershell
mvn spring-boot:run -D"spring-boot.run.arguments=--server.port=18081 --internal-api.base-url=http://127.0.0.1:18081 --mcp.client.servers[0].enabled=false"
```

结果：

```text
Tomcat started on port 18081 (http) with context path '/'
Started AiAgentApplication
```

测试结束后已停止临时进程：

```text
PID 37356 已停止。
PID 37920 已停止。
```

### 5.3 查询订单详情

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500?tenantId=1

body：无

结果摘要：

```text
orderNo = RO-000500
orderStatus = COMPLETED
paymentStatus = PAID
fulfillmentStatus = DELIVERED
items = 2
logistics = 1
paidAmount = 580.00
```

### 5.4 查询物流

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/logistics?tenantId=1

body：无

结果摘要：

```text
logisticsNo = LG-RO-000500
carrierName = 圆通速递
logisticsStatus = DELIVERED
latestNode = 用户已签收。
delayMinutes = 0
```

### 5.5 资格判断成功

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000010/return-eligibility?tenantId=1

body：无

结果摘要：

```text
eligible = true
decision = ALLOW_CREATE_AFTER_SALES
maxRefundAmount = 90.00
totalRefundableQty = 3
```

### 5.6 资格判断阻断

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/return-eligibility?tenantId=1

body：无

结果摘要：

```text
eligible = false
decision = BLOCK_CREATE_AFTER_SALES
reasons = ["订单已超过 7 天售后窗口"]
maxRefundAmount = 580.00
```

### 5.7 创建售后单

接口：http://localhost:18081/api/v1/cs/retail/after-sales

body：

```json
{
  "tenantId": 1,
  "orderNo": "RO-000010",
  "caseType": "RETURN_REFUND",
  "reasonCode": "QUALITY_ISSUE",
  "reasonText": "收到商品有明显质量问题，需要退货退款",
  "requestedAmount": 90.00
}
```

结果摘要：

```text
id = 421
afterSalesNo = AS-API-1-20260702001630912
caseType = RETURN_REFUND
caseStatus = REQUESTED
requestedAmount = 90
```

数据库联查结果：

```text
after_sales_no = AS-API-1-20260702001630912
case_status = REQUESTED
refund_no = RF-AS-API-1-20260702001630912
refund_status = PENDING
refund_amount = 90.00
order_no = RO-000010
order_status = AFTER_SALES
```

### 5.8 查询售后进度

接口：http://localhost:18081/api/v1/cs/retail/after-sales/AS-API-1-20260702001630912?tenantId=1

body：无

结果摘要：

```text
afterSalesNo = AS-API-1-20260702001630912
caseStatus = REQUESTED
requestedAmount = 90.00
```

### 5.9 创建发票补开申请

接口：http://localhost:18081/api/v1/cs/retail/invoices

body：

```json
{
  "tenantId": 1,
  "orderNo": "RO-000500",
  "invoiceType": "COMPANY",
  "titleMasked": "上海某某科技有限公司",
  "taxNoMasked": "9131************9X"
}
```

结果摘要：

```text
id = 361
invoiceNo = INV-API-1-20260702001630998
invoiceStatus = REQUESTED
amount = 580.00
```

### 5.10 发放优惠券补偿

接口：http://localhost:18081/api/v1/cs/retail/coupons

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "reasonCode": "LOGISTICS_DELAY",
  "couponAmount": 20.00
}
```

结果摘要：

```text
id = 121
compensationNo = CP-API-1-20260702001630958
couponCode = COUPON-CP-API-1-20260702001630958
compensationStatus = ISSUED
expiresAt = 2026-08-01 00:16:30
```

### 5.11 跨租户隔离反向测试

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000010?tenantId=2

body：无

结果：

```text
HTTP 404
```

### 5.12 金额超限阻断测试

接口：http://localhost:18081/api/v1/cs/retail/after-sales

body：

```json
{
  "tenantId": 1,
  "orderNo": "RO-000001",
  "caseType": "RETURN_REFUND",
  "reasonCode": "QUALITY_ISSUE",
  "reasonText": "金额超限测试",
  "requestedAmount": 99999.00
}
```

结果：

```text
HTTP 400
```

---

## 6. 遗留边界

本阶段故意不做：

```text
1. 不接真实支付网关，退款只创建 PENDING 记录。
2. 不接真实税控系统，发票只创建 REQUESTED 申请。
3. 不接真实营销券系统，优惠券只写内部 ISSUED 记录。
4. 不把阶段 2 意图路由自动转发到 retail Service，这留到后续 Agent 编排阶段。
5. 不实现完整审批 Workflow，售后审批和人工确认留到后续阶段。
```

---

## 7. ★ 一道面试常问八股文题目

题目：

```text
智能客服 Agent 如果要“办理退款”，不能只让大模型回答，后端系统应该怎么设计？
```

标准答案：

```text
1. 先识别意图：判断用户是查物流、退款、退货、投诉还是发票问题。
2. 再查业务事实：根据 tenantId + orderNo 查询订单、支付、履约、商品明细、物流。
3. 再做规则判断：是否已支付、是否已签收、是否在售后窗口、是否还有可退数量、金额是否超限。
4. 再创建业务单据：售后单、退款单、审批动作、工单事件必须落库。
5. 高风险动作不能直接执行：退款支付、发票开具、优惠券补偿都应有权限、审批、审计。
6. 状态机要清晰：售后 REQUESTED -> REVIEWING -> APPROVED/REJECTED -> PROCESSING -> COMPLETED。
7. 必须多租户隔离：所有查询和写入都必须带 tenantId。
8. 必须可追溯：业务编号、traceId、工单事件、citation、操作人都要能回放。
```

本项目如何体现：

```text
1. 阶段 2 已能识别 REFUND / LOGISTICS / INVOICE / COUPON 等意图。
2. 阶段 4 使用 tenantId + orderNo 查询 cs_retail_order。
3. RetailAfterSalesService#evaluateReturnEligibility 校验支付状态、订单状态、履约状态、签收时间、可退数量。
4. RetailAfterSalesService#createAfterSales 写入 cs_retail_after_sales_case，并为退款类售后写入 cs_retail_refund。
5. 退款记录初始状态是 PENDING，没有伪造支付成功。
6. 创建售后后订单状态更新为 AFTER_SALES。
7. 跨租户订单查询测试返回 HTTP 404。
8. 发票和优惠券都有独立业务编号，方便后续审计和追踪。
```

加分点 / 深挖追问：

```text
1. 如果用户重复申请退款，如何防重？
   可以基于 tenantId + orderId + active caseStatus 做幂等限制，或用业务动作表记录幂等 key。

2. 如果文档政策说“特殊商品不支持七天无理由”，怎么处理？
   RAG 只能提供政策依据，最终是否允许退款仍必须落到规则引擎或业务配置。

3. 如果退款金额超过客服权限怎么办？
   创建 PENDING 业务动作，进入 Human-in-the-loop 审批，不直接调用支付网关。

4. 为什么不让 LLM 直接决定能不能退款？
   LLM 可以解释和辅助，但金额、状态、权限、审批必须由确定性业务规则和数据库状态决定。
```
