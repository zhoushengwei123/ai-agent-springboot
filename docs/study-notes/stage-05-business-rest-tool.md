# 第五阶段笔记：业务工具调用 - 内部 REST API

## 当前阶段结论

本阶段新增了一个“调用内部 REST API 的工具”：

```text
queryOrderStatus
```

它用于根据订单号查询订单状态。

这一步的重点不是订单业务本身，而是理解：

```text
Agent 工具不一定直接查数据库
更常见的是调用企业内部已有系统的 API
```

## 为什么要学内部 REST API 工具

真实企业里，业务能力往往已经拆在多个系统里：

```text
订单系统
库存系统
CRM 系统
ERP 系统
工单系统
通知系统
```

AI Agent 后端通常不应该绕过这些系统直接查库。

更合理的方式是：

```text
模型判断要查订单
-> 后端执行 queryOrderStatus 工具
-> 工具调用订单系统 REST API
-> 工具筛选和脱敏结果
-> 结果返回给模型
-> 模型生成自然语言回答
```

## 本阶段新增代码

```text
src/main/java/com/example/aiagent/controller/InternalOrderController.java
src/main/java/com/example/aiagent/tool/QueryOrderStatusTool.java
src/main/java/com/example/aiagent/dto/InternalOrderResponse.java
src/main/java/com/example/aiagent/config/InternalApiProperties.java
```

已改造：

```text
src/main/java/com/example/aiagent/service/ToolCallingChatService.java
src/main/resources/application.yml
```

## 当前模拟内部接口

```text
GET /internal/orders/{orderNo}
```

这个接口模拟企业内部订单系统。

当前内置了 3 个测试订单：

```text
SO202604300001：已支付，等待发货
SO202604300002：已发货，运输中
SO202604300003：已签收
```

Apifox 可直接测试内部接口：

```text
Method: GET
URL: http://localhost:8081/internal/orders/SO202604300002
```

预期响应：

```json
{
  "found": true,
  "orderNo": "SO202604300002",
  "status": "SHIPPED",
  "statusText": "已发货，运输中",
  "receiverMaskedName": "李*",
  "receiverMaskedPhone": "139****4321",
  "paidAt": "2026-04-29T15:20:00",
  "shippedAt": "2026-04-30T10:05:00",
  "deliveredAt": null
}
```

## 当前工具

```text
queryOrderStatus
```

用途：

```text
当用户明确提供订单号，并询问订单进度、发货状态、签收状态时，模型应触发这个工具。
```

工具参数：

```json
{
  "orderNo": "SO202604300002"
}
```

工具内部调用：

```text
GET {internal-api.base-url}/internal/orders/{orderNo}
```

当前配置：

```yaml
internal-api:
  base-url: http://127.0.0.1:${server.port}
```

## Apifox 测试工具调用

先启动 Spring Boot 和本地模型服务。

然后在 Apifox 调用：

```text
Method: POST
URL: http://localhost:8081/api/chat/tools
Headers:
  Content-Type: application/json; charset=utf-8
Body:
  raw / JSON
```

请求体：

```json
{
  "message": "帮我查询订单 SO202604300002 的发货状态"
}
```

预期：

```text
模型触发 queryOrderStatus 工具
工具调用内部订单接口
tool_call_log 记录工具调用
最终 answer 基于订单工具结果回答
```

然后在 Apifox 查询审计日志：

```text
Method: GET
URL: http://localhost:8081/api/tool-call-logs
Query Params:
  pageNo: 1
  pageSize: 10
  toolName: queryOrderStatus
```

预期看到：

```text
toolName = queryOrderStatus
argumentsJson 包含 SO202604300002
status = SUCCESS
resultJson 包含 SHIPPED
```

## 企业级规范

### 1. 工具参数必须后端校验

`QueryOrderStatusTool` 不直接相信模型生成的 `orderNo`。

当前只允许：

```text
字母
数字
下划线
中划线
长度 3 到 40
```

原因：

```text
orderNo 会进入 URL 路径
必须避免斜杠、问号、空格等危险或无意义字符
```

### 2. 内部 API 地址必须配置化

不要把订单系统地址写死在工具类里。

当前用：

```text
InternalApiProperties
internal-api.base-url
```

以后从模拟接口换成真实订单系统，只需要改配置。

### 3. 内部 API 响应不直接给模型

当前流程是：

```text
InternalOrderResponse
-> QueryOrderStatusTool.toToolResult
-> JSON 字符串
-> role=tool 消息
-> 模型
```

原因：

```text
内部 API 字段可能包含敏感信息
工具结果要做字段筛选、脱敏和稳定命名
```

## 当前调用链路

```text
用户问订单状态
-> /api/chat/tools
-> 模型返回 tool_calls: queryOrderStatus
-> ToolCallingChatService.executeToolWithAudit
-> ToolRegistry.execute
-> QueryOrderStatusTool.execute
-> RestClient 调用 /internal/orders/{orderNo}
-> 工具结果写入 tool_call_log
-> 工具结果作为 tool message 发回模型
-> 模型生成最终回答
```

## 当前边界

```text
当前内部订单接口只是模拟数据
当前没有做内部接口鉴权
当前没有做 RestClient 超时配置
当前没有做失败重试
当前没有做熔断降级
```

下一步建议：

```text
学习“模拟发送通知”或“人工确认步骤”
```

原因：

```text
查询类工具风险较低
通知、下单、改状态这类写操作工具必须引入人工确认
这是 Agent 工程里非常重要的安全边界
```
