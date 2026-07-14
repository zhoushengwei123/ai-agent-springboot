# Stage 14 电商售后 Agent 产品化代码阅读指南

> 阅读目标：读懂电商售后 Agent 如何从“订单查询”推进到“资格判断 -> 创建售后单 -> 创建退款待处理记录 -> 查询进度 / 发票 / 优惠券补偿”，并理解为什么这些动作不能只靠 LLM 回答。

---

## 1. 阅读前整体认知

本阶段代码有 5 条线：

```text
接口入口线：
RetailAfterSalesController

业务编排线：
RetailAfterSalesService

数据模型线：
customer.retail.entity.*

数据访问线：
customer.retail.mapper.*

异常语义线：
GlobalExceptionHandler#handleResponseStatus
```

推荐阅读顺序：

```text
1. 先看 SQL 表：cs_retail_order / order_item / logistics / after_sales_case / refund / invoice_request / coupon_compensation。
2. 再看 Entity，确认 Java 字段和表字段如何对应。
3. 再看 Mapper，理解 MyBatis-Plus 为什么能直接 CRUD。
4. 再看 RetailAfterSalesService#getOrderDetail 和 evaluateReturnEligibility。
5. 再看 RetailAfterSalesService#createAfterSales。
6. 最后看 RetailAfterSalesController 的接口注释和 Apifox 请求。
```

阶段总调用链：

```text
查询链路：
GET /api/v1/cs/retail/orders/{orderNo}?tenantId=1
  -> Controller 读取 tenantId / orderNo
  -> RetailAfterSalesService#findOrderOrThrow
  -> listOrderItems
  -> listLogisticsByOrderId
  -> toOrderDetailResponse

资格判断链路：
GET /api/v1/cs/retail/orders/{orderNo}/return-eligibility?tenantId=1
  -> findOrderOrThrow
  -> listOrderItems
  -> 校验支付状态
  -> 校验订单状态
  -> 校验履约状态
  -> 校验 7 天窗口
  -> 统计 refundableQty
  -> 返回 eligible / reasons / maxRefundAmount

创建售后链路：
POST /api/v1/cs/retail/after-sales
  -> Controller 校验 body
  -> findOrderOrThrow
  -> evaluateReturnEligibility
  -> 校验 requestedAmount
  -> insert cs_retail_after_sales_case
  -> caseType 包含 REFUND 时 insert cs_retail_refund(PENDING)
  -> update cs_retail_order.order_status = AFTER_SALES
  -> return afterSalesNo
```

---

## 2. 基础知识

### 2.1 为什么 Agent 办理退款不能只靠 LLM

LLM 适合：

```text
1. 理解用户表达。
2. 解释政策。
3. 生成客服话术。
4. 总结问题。
```

LLM 不应该直接决定：

```text
1. 能不能退款。
2. 退款多少钱。
3. 是否调用支付。
4. 是否发优惠券。
5. 是否开票成功。
```

原因：

```text
这些动作都涉及钱、状态、权限、审计。
必须由数据库事实 + 确定性业务规则 + 审批链路决定。
```

### 2.2 为什么所有查询都带 tenantId

本项目采用共享库共享表多租户模型。

```text
同一个 orderNo、afterSalesNo、customerId 在不同租户下都可能存在。
所以 Service 必须显式写 tenantId 条件，不能把多租户隔离藏在 Controller 或前端里。
```

### 2.3 为什么创建售后前要重新判断资格

即使前端刚调用过资格接口，创建售后时也必须重新判断。

原因：

```text
1. 两个请求之间订单可能被取消。
2. 可退数量可能被另一个售后单占用。
3. 支付状态可能变成 REFUNDED。
4. 金额上限可能变化。
```

阶段 4 当前还没有做并发锁和幂等键，但“创建动作前重新判断”是必要底线。

---

## 3. 按执行顺序逐文件精读

### 3.1 启动类：`src/main/java/com/example/aiagent/AiAgentApplication.java`

关键代码：

```java
@MapperScan(basePackages = {
        "com.example.aiagent.mapper",
        "com.example.aiagent.pgmapper",
        "com.example.aiagent.customer.mapper",
        "com.example.aiagent.customer.intent.mapper",
        "com.example.aiagent.customer.rag.mapper",
        "com.example.aiagent.customer.retail.mapper"
})
```

逐步讲解：

```text
第 1 步：Spring Boot 启动时扫描这些包。
第 2 步：MyBatis-Plus 会把 retail.mapper 下的接口注册成 Mapper Bean。
第 3 步：RetailAfterSalesService 构造方法才能注入 CsRetailOrderMapper 等对象。
第 4 步：如果漏掉 customer.retail.mapper，项目启动时会因为找不到 Mapper Bean 失败。
```

### 3.2 Entity：`src/main/java/com/example/aiagent/customer/retail/entity/*.java`

核心实体：

```text
CsRetailOrderEntity -> cs_retail_order
CsRetailOrderItemEntity -> cs_retail_order_item
CsRetailLogisticsEntity -> cs_retail_logistics
CsRetailAfterSalesCaseEntity -> cs_retail_after_sales_case
CsRetailRefundEntity -> cs_retail_refund
CsRetailInvoiceRequestEntity -> cs_retail_invoice_request
CsRetailCouponCompensationEntity -> cs_retail_coupon_compensation
```

阅读重点：

```text
tenantId：所有核心表都有租户边界。
orderNo：外部用户和客服使用的订单业务编号。
paymentStatus：退款资格判断必须看支付状态。
fulfillmentStatus / deliveredAt：退货资格判断必须看是否签收和签收时间。
refundableQty：防止重复退货退款的关键字段。
afterSalesNo：售后单业务编号。
refundStatus：退款状态，阶段 4 只创建 PENDING。
invoiceStatus：发票状态，阶段 4 只创建 REQUESTED。
compensationStatus：优惠券补偿状态，阶段 4 内部模拟 ISSUED。
```

### 3.3 Mapper：`src/main/java/com/example/aiagent/customer/retail/mapper/*.java`

关键代码形态：

```java
public interface CsRetailOrderMapper extends BaseMapper<CsRetailOrderEntity> {
}
```

逐步讲解：

```text
第 1 步：继承 BaseMapper 后，MyBatis-Plus 自动提供 selectOne、selectList、insert、updateById。
第 2 步：Mapper 本身不写租户条件，避免隐藏 SQL 行为。
第 3 步：租户条件统一在 Service 的 LambdaQueryWrapper 里显式写出。
第 4 步：这样阅读 Service 时能直接看到每一次查询是否带了 tenantId。
```

### 3.4 Service 查询订单：`RetailAfterSalesService#getOrderDetail`

关键代码：

```java
CsRetailOrderEntity order = findOrderOrThrow(tenantId, orderNo);
List<CsRetailOrderItemEntity> items = listOrderItems(tenantId, order.getId());
List<CsRetailLogisticsEntity> logistics = listLogisticsByOrderId(tenantId, order.getId());
return toOrderDetailResponse(order, items, logistics);
```

逐步讲解：

```text
第 1 步：findOrderOrThrow 使用 tenantId + orderNo 定位订单。
第 2 步：listOrderItems 使用 tenantId + orderId 查商品明细。
第 3 步：listLogisticsByOrderId 使用 tenantId + orderId 查物流。
第 4 步：toOrderDetailResponse 把 Entity 转 DTO，避免直接暴露 metadata 和审计字段。
```

为什么不能直接按 orderNo 查：

```text
orderNo 只保证租户内唯一。
如果不带 tenantId，多租户共享表中可能查到其他租户订单。
```

### 3.5 Service 资格判断：`RetailAfterSalesService#evaluateReturnEligibility`

关键规则：

```text
1. paymentStatus 必须是 PAID 或 PARTIAL_REFUNDED。
2. orderStatus 不能是 CANCELLED。
3. fulfillmentStatus 必须是 DELIVERED。
4. deliveredAt 必须存在且不超过 7 天。
5. refundableQty 累计必须大于 0。
6. maxRefundAmount 使用 paidAmount。
```

逐步讲解：

```text
第 1 步：读取订单和明细。
第 2 步：创建 reasons 列表收集所有阻断原因。
第 3 步：校验支付状态。
第 4 步：校验订单状态。
第 5 步：校验履约状态。
第 6 步：校验签收时间和售后窗口。
第 7 步：统计 totalRefundableQty。
第 8 步：计算 maxRefundAmount。
第 9 步：reasons 为空就是 ALLOW_CREATE_AFTER_SALES，否则 BLOCK_CREATE_AFTER_SALES。
```

为什么要返回所有阻断原因：

```text
客服需要解释给用户听。
如果只返回第一个失败原因，用户可能修正一个问题后又遇到另一个问题，体验差。
```

### 3.6 Service 创建售后：`RetailAfterSalesService#createAfterSales`

关键代码：

```java
CsRetailOrderEntity order = findOrderOrThrow(request.tenantId(), request.orderNo());
ReturnEligibilityResponse eligibility = evaluateReturnEligibility(request.tenantId(), request.orderNo());
afterSalesCaseMapper.insert(afterSalesCase);
if (afterSalesCase.getCaseType().contains("REFUND")) {
    refundMapper.insert(refund);
}
order.setOrderStatus("AFTER_SALES");
orderMapper.updateById(order);
```

逐步讲解：

```text
第 1 步：重新读取订单，不能相信前端传内部 ID。
第 2 步：重新判断资格，防止前置资格判断和创建动作之间状态变化。
第 3 步：校验 requestedAmount 大于 0 且不超过 maxRefundAmount。
第 4 步：生成 AS-API-* 售后业务编号。
第 5 步：插入 cs_retail_after_sales_case。
第 6 步：如果 caseType 包含 REFUND，插入 cs_retail_refund，状态为 PENDING。
第 7 步：更新订单 orderStatus 为 AFTER_SALES。
第 8 步：返回 afterSalesNo 给客服和用户。
```

为什么要加 `@Transactional`：

```text
售后单、退款记录、订单状态必须一起成功或一起失败。
如果插入售后成功但更新订单失败，订单查询就看不到售后状态，会造成数据不一致。
```

### 3.7 Controller：`RetailAfterSalesController`

阅读重点：

```text
Controller 不写业务规则。
Controller 只做 HTTP 入参读取、调用 Service、返回 DTO。
每个方法体都有“第 1 步 / 第 2 步 / 第 3 步”注释，说明每一行关键代码的对象、来源和业务意义。
```

以 `createAfterSales` 为例：

```java
CreateAfterSalesRequest currentRequest = request;
AfterSalesCaseResponse response = retailAfterSalesService.createAfterSales(currentRequest);
return response;
```

逐步讲解：

```text
第 1 步：request 来自 HTTP JSON body，Spring 自动反序列化。
第 2 步：@Valid 会先校验必填字段。
第 3 步：Service 执行业务规则和落库。
第 4 步：返回 afterSalesNo、caseStatus、requestedAmount 等核心字段。
```

### 3.8 异常处理：`GlobalExceptionHandler#handleResponseStatus`

关键代码：

```java
@ExceptionHandler(ResponseStatusException.class)
public ResponseEntity<ErrorResponse> handleResponseStatus(ResponseStatusException exception) {
    HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());
    String message = exception.getReason();
    log.warn("HTTP 业务异常：status={}, message={}", status.value(), message);
    return buildResponse(status, message);
}
```

逐步讲解：

```text
第 1 步：Service 抛 ResponseStatusException，说明它明确知道应该返回 400、404 等状态。
第 2 步：从异常中读取原始 HTTP 状态码。
第 3 步：读取业务 message。
第 4 步：按 warn 记录日志，因为这是可预期业务异常。
第 5 步：返回统一 ErrorResponse，但保留原始 HTTP 状态。
```

为什么要补这个方法：

```text
如果不补，ResponseStatusException 会落入 Exception 兜底处理，跨租户订单不存在本该返回 404，却会变成 500。
```

---

## 4. Apifox 调试顺序

推荐按这个顺序调：

```text
1. 查询订单详情。
2. 查询物流。
3. 查询资格判断成功场景。
4. 查询资格判断阻断场景。
5. 创建售后单。
6. 查询售后进度。
7. 创建发票补开申请。
8. 发放优惠券补偿。
9. 测跨租户 404。
10. 测金额超限 400。
```

### 4.1 查询订单详情

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500?tenantId=1

body：无

预期响应字段：

```text
orderNo = RO-000500
orderStatus = COMPLETED
paymentStatus = PAID
fulfillmentStatus = DELIVERED
items.length = 2
logistics.length = 1
```

### 4.2 查询物流

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/logistics?tenantId=1

body：无

预期响应字段：

```text
logisticsNo = LG-RO-000500
logisticsStatus = DELIVERED
latestNode = 用户已签收。
delayMinutes = 0
```

### 4.3 查询资格判断成功场景

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000010/return-eligibility?tenantId=1

body：无

预期响应字段：

```text
eligible = true
decision = ALLOW_CREATE_AFTER_SALES
maxRefundAmount = 90.00
totalRefundableQty = 3
```

### 4.4 查询资格判断阻断场景

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/return-eligibility?tenantId=1

body：无

预期响应字段：

```text
eligible = false
decision = BLOCK_CREATE_AFTER_SALES
reasons 包含：订单已超过 7 天售后窗口
```

### 4.5 创建售后单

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

预期响应字段：

```text
afterSalesNo 以 AS-API-1- 开头
caseStatus = REQUESTED
caseType = RETURN_REFUND
requestedAmount = 90.00
```

### 4.6 查询售后进度

接口：http://localhost:18081/api/v1/cs/retail/after-sales/AS-API-1-20260702001630912?tenantId=1

body：无

说明：

```text
把 AS-API-1-20260702001630912 换成创建售后接口实际返回的 afterSalesNo。
```

预期响应字段：

```text
caseStatus = REQUESTED
requestedAmount = 创建时的 requestedAmount
```

### 4.7 创建发票补开申请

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

预期响应字段：

```text
invoiceNo 以 INV-API-1- 开头
invoiceStatus = REQUESTED
amount = 580.00
```

### 4.8 发放优惠券补偿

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

预期响应字段：

```text
compensationNo 以 CP-API-1- 开头
couponCode 以 COUPON-CP-API-1- 开头
compensationStatus = ISSUED
expiresAt = issuedAt + 30 天
```

### 4.9 跨租户 404

接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000010?tenantId=2

body：无

预期响应：

```text
HTTP 404
message = 订单不存在或不属于当前租户
```

### 4.10 金额超限 400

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

预期响应：

```text
HTTP 400
message = 售后申请金额不能超过订单可退上限
```

---

## 5. 断点建议

### 5.1 查询订单详情

断点：

```text
RetailAfterSalesController#getOrderDetail
RetailAfterSalesService#getOrderDetail
RetailAfterSalesService#findOrderOrThrow
```

重点观察变量：

```text
tenantId：应为 1。
orderNo：应为 RO-000500。
order.id：应为 500。
items.size：应为 2。
logistics.size：应为 1。
response.orderStatus：应为 COMPLETED。
```

### 5.2 资格判断

断点：

```text
RetailAfterSalesService#evaluateReturnEligibility
```

重点观察变量：

```text
order.paymentStatus：成功场景应为 PAID。
order.fulfillmentStatus：成功场景应为 DELIVERED。
deliveredAt：成功场景应在 7 天窗口内。
totalRefundableQty：成功场景应大于 0。
reasons：成功场景为空，阻断场景包含具体原因。
eligibility.decision：ALLOW_CREATE_AFTER_SALES 或 BLOCK_CREATE_AFTER_SALES。
```

### 5.3 创建售后

断点：

```text
RetailAfterSalesController#createAfterSales
RetailAfterSalesService#createAfterSales
CsRetailAfterSalesCaseMapper#insert
CsRetailRefundMapper#insert
CsRetailOrderMapper#updateById
```

重点观察变量：

```text
request.tenantId：来自 body，正常为 1。
request.orderNo：来自 body，正常为 RO-000010。
eligibility.eligible：必须为 true 才能继续创建。
requestedAmount：不能大于 eligibility.maxRefundAmount。
afterSalesCase.afterSalesNo：应以 AS-API-1- 开头。
afterSalesCase.id：insert 后应被回填。
refund.refundStatus：应为 PENDING。
order.orderStatus：update 前应被设置为 AFTER_SALES。
```

### 5.4 发票补开

断点：

```text
RetailAfterSalesService#createInvoiceRequest
```

重点观察变量：

```text
order.paidAmount：作为 invoice.amount 来源。
invoice.invoiceNo：应以 INV-API-1- 开头。
invoice.invoiceStatus：应为 REQUESTED。
invoice.titleMasked：必须是脱敏抬头。
```

### 5.5 优惠券补偿

断点：

```text
RetailAfterSalesService#issueCouponCompensation
```

重点观察变量：

```text
customer：不能为 null，且 customer.tenantId 应等于 request.tenantId。
couponAmount：不传时应为 20.00。
compensation.compensationNo：应以 CP-API-1- 开头。
compensation.compensationStatus：应为 ISSUED。
expiresAt：应等于 issuedAt 加 30 天。
```

### 5.6 异常状态码

断点：

```text
RetailAfterSalesService#findOrderOrThrow
GlobalExceptionHandler#handleResponseStatus
```

重点观察变量：

```text
跨租户查询时 order 应为 null。
ResponseStatusException.statusCode 应为 404。
GlobalExceptionHandler 中 status.value() 应为 404。
最终 HTTP 状态码应为 404，而不是 500。
```

---

## 6. 阶段总流程图

```text
用户：“我要退货退款”
  |
  v
阶段 2 意图识别：REFUND / RETAIL
  |
  v
GET /api/v1/cs/retail/orders/{orderNo}
  |
  +--> cs_retail_order
  +--> cs_retail_order_item
  +--> cs_retail_logistics
  |
  v
GET /api/v1/cs/retail/orders/{orderNo}/return-eligibility
  |
  +--> 校验支付状态
  +--> 校验履约状态
  +--> 校验签收时间
  +--> 校验可退数量
  |
  v
POST /api/v1/cs/retail/after-sales
  |
  +--> insert cs_retail_after_sales_case(REQUESTED)
  +--> insert cs_retail_refund(PENDING)
  +--> update cs_retail_order(AFTER_SALES)
  |
  v
GET /api/v1/cs/retail/after-sales/{afterSalesNo}
  |
  v
客服告知用户售后进度
```

---

## 7. 阅读完成自测题

### 题 1：为什么订单详情接口使用 `tenantId + orderNo`，而不是只用 `orderNo`？

答案：

```text
因为 orderNo 只保证租户内唯一。
共享库共享表架构下，不同租户可能有相同订单号。
只用 orderNo 会造成跨租户数据泄露。
```

### 题 2：为什么 `createAfterSales` 里已经有订单号，还要重新调用 `evaluateReturnEligibility`？

答案：

```text
资格接口和创建接口是两个请求。
两个请求之间订单状态、可退数量、支付状态都可能变化。
创建动作是落库动作，必须重新判断，不能相信前置查询结果。
```

### 题 3：为什么退款记录初始状态是 `PENDING`，不是 `PAID`？

答案：

```text
真实退款涉及审批、支付网关、失败重试、财务对账。
阶段 4 只创建内部待处理记录，不能伪造外部支付成功。
```

### 题 4：`refundableQty` 在售后资格判断里解决什么问题？

答案：

```text
它表示商品明细当前剩余可退数量。
如果只看订单金额，用户可能重复申请多次退款。
```

### 题 5：为什么发票接口不让前端传开票金额？

答案：

```text
开票金额必须来自订单实付金额。
如果让前端传金额，可能和支付事实不一致，造成财务风险。
```

### 题 6：为什么优惠券补偿要先校验 `customerId` 是否属于 `tenantId`？

答案：

```text
优惠券是有成本的业务动作。
如果不校验租户归属，可能给其他租户客户误发补偿券。
```

### 题 7：`ResponseStatusException` 为什么要单独处理？

答案：

```text
Service 抛 ResponseStatusException 时已经明确了业务 HTTP 状态。
如果被兜底异常处理器处理，就会把 404/400 误包装成 500。
```

### 题 8：当前阶段距离真正生产退款还缺什么？

答案：

```text
还缺幂等键、并发锁、审批流、支付网关、退款回调、失败重试、业务动作审计、通知和工单事件串联。
阶段 4 只完成第一个内部业务闭环。
```
