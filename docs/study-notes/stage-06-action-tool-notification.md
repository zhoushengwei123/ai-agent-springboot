# 第六节：动作型工具 sendNotification

## 1. 本节目标

本节学习 Tool Calling 中的“动作型工具”。

前面已经完成的工具：

```text
getCurrentTime      -> 查询当前时间
calculate           -> 执行安全计算
queryUserById       -> 查询数据库用户
queryOrderStatus    -> 调用内部 REST API 查询订单
```

这些工具主要是“读取信息”。

本节新增：

```text
sendNotification    -> 模拟发送业务通知
```

它代表“执行动作”。

真实企业项目里，动作型工具可能对应：

```text
发送短信
发送邮件
发送站内信
创建工单
修改订单状态
提交审批
```

## 2. 为什么先做模拟发送

当前工具只模拟发送，不调用真实短信、邮件或站内信平台。

原因：

```text
1. 学习阶段先理解工具参数、校验、执行、审计的完整链路。
2. 避免模型误触发真实外部副作用。
3. 为下一步“人工确认机制”做铺垫。
```

重要边界：

```text
查询类工具可以直接执行。
动作类工具如果接入真实外部系统，必须先经过人工确认。
```

## 3. 新增代码

工具类：

```text
src/main/java/com/example/aiagent/tool/SendNotificationTool.java
```

测试类：

```text
src/test/java/com/example/aiagent/tool/SendNotificationToolTest.java
```

工具调用规则更新位置：

```text
src/main/java/com/example/aiagent/service/ToolCallingChatService.java
```

## 4. sendNotification 参数设计

工具参数：

```json
{
  "recipient": "user:1",
  "channel": "IN_APP",
  "templateCode": "ORDER_SHIPPED",
  "message": "订单 SO202604300002 已发货，当前状态为运输中。"
}
```

字段含义：

```text
recipient      接收人，可以是 user:1、用户名、脱敏手机号或邮箱
channel        通知渠道，只允许 IN_APP、EMAIL、SMS
templateCode   通知模板，只允许 ORDER_SHIPPED、ORDER_DELIVERED、GENERAL_NOTICE
message        通知正文，必须基于明确事实，不允许编造
```

为什么要结构化参数：

```text
1. 后端可以逐字段校验。
2. 审计日志能清楚记录发给谁、发什么、通过什么渠道发。
3. 后续接真实通知服务时，字段可以直接映射到真实接口。
```

## 5. 后端校验规则

`SendNotificationTool` 不相信模型生成的参数。

它会重新校验：

```text
recipient      必填，最长 100
channel        必填，只能是 IN_APP、EMAIL、SMS
templateCode   必填，只能是 ORDER_SHIPPED、ORDER_DELIVERED、GENERAL_NOTICE
message        必填，最长 300
```

核心原则：

```text
tools schema 是给模型看的。
Java 校验才是后端真正的安全边界。
```

## 6. Tool Calling 链路

用户请求：

```text
通知用户 1，订单 SO202604300002 已发货
```

理想链路：

```text
1. 模型看到用户 ID，调用 queryUserById。
2. 模型看到订单号，调用 queryOrderStatus。
3. 模型基于工具结果组织通知正文。
4. 模型调用 sendNotification。
5. 后端模拟发送通知。
6. 后端写入 tool_call_log。
7. 模型根据工具结果回答用户。
```

当前学习项目里，模型是否能一次自动连续调用多个工具，取决于本地模型的 tools 支持能力。

如果模型没有自动连续调用，也可以分步骤测试：

```text
1. 先问：查询用户 1 的资料
2. 再问：查询订单 SO202604300002 的状态
3. 再问：请用站内信通知 user:1，订单 SO202604300002 已发货，当前运输中
```

## 7. Apifox 测试

Method：

```text
POST
```

URL：

```text
http://localhost:8081/api/chat/tools
```

Headers：

```text
Content-Type: application/json
```

Body：

```json
{
  "message": "请用站内信通知 user:1，订单 SO202604300002 已发货，当前运输中。"
}
```

预期结果：

```text
1. 模型触发 sendNotification 工具。
2. 返回内容说明通知已模拟发送。
3. tool_call_log 中出现 toolName = sendNotification。
```

查询审计日志：

```text
GET http://localhost:8081/api/tool-call-logs?pageNo=1&pageSize=10&toolName=sendNotification
```

## 8. 本节你要掌握的判断

记住这句话：

```text
Agent 不是让模型直接操作系统，而是让模型提出结构化动作请求，再由后端按规则执行。
```

查询型工具重点是：

```text
查得准、字段少、能脱敏、可审计
```

动作型工具重点是：

```text
参数严校验、动作可追踪、真实副作用前必须人工确认
```

下一节建议继续做：

```text
人工确认机制
```

也就是把动作型工具拆成两步：

```text
1. 模型先生成待确认动作。
2. 用户确认后，后端再真正执行。
```
