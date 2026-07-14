# Stage 07: 人工确认机制 PendingAction

更新时间: 2026-06-11

## 1. 为什么需要人工确认

之前的工具调用链路:

```text
用户说"通知张三订单已发货"
-> 模型返回 tool_call: sendNotification
-> 后端直接执行
-> 直接返回结果
```

问题: 如果工具不是模拟的, 而是真的发短信、真的改数据库、真的付款呢?

**模型只是"提议", 后端不能无条件"执行".**

## 2. 核心概念

| 概念 | 含义 |
|------|------|
| 查询型工具 | 只读操作, 如查询时间、查询订单, 不需要确认 |
| 动作型工具 | 有副作用的操作, 如发通知、改状态、删数据, 需要确认 |
| PendingAction | 一个"待办动作"记录, 等待用户确认后才执行 |

## 3. 新增链路

```text
用户说"通知张三订单已发货"
-> 模型返回 tool_call: sendNotification
-> 后端识别这是动作型工具
-> 不直接执行
-> 创建 pending_action, 状态 PENDING
-> 返回给用户: "即将给张三发送短信通知, 内容是 xxx, 请确认"
-> 用户调用确认接口 POST /api/pending-actions/{id}/confirm
-> 后端真正执行工具
-> 记录确认时间、执行结果
```

取消路径:

```text
用户调用取消接口 POST /api/pending-actions/{id}/cancel
-> 后端标记为 CANCELLED
-> 不执行工具
```

## 4. 状态流转

```text
PENDING -> CONFIRMED -> EXECUTED (执行成功)
                    -> FAILED   (执行失败)
PENDING -> CANCELLED (用户取消)
```

## 5. 新增代码

### 5.1 数据库表

```text
docs/sql/mysql-schema.sql
-> pending_action 表
```

字段说明:

| 字段 | 含义 |
|------|------|
| id | 自增主键 |
| conversation_id | 关联会话 |
| tool_call_id | 模型返回的 tool_call ID |
| tool_name | 要调用的工具名 |
| arguments_json | 工具参数 JSON |
| status | PENDING/CONFIRMED/CANCELLED/EXECUTED/FAILED |
| confirm_message | 返回给用户的确认提示 |
| result_json | 执行后的工具结果 |
| error_message | 执行失败的错误信息 |
| confirmed_at | 确认时间 |
| cancelled_at | 取消时间 |
| executed_at | 执行时间 |

### 5.2 Entity + Mapper

```text
src/main/java/com/example/aiagent/entity/PendingActionEntity.java
src/main/java/com/example/aiagent/mapper/PendingActionMapper.java
```

### 5.3 Service

```text
src/main/java/com/example/aiagent/service/PendingActionService.java
```

三个核心方法:

1. `createPending` - 动作型工具被触发时, 创建 PENDING 记录, 不执行
2. `confirm` - 用户确认后, 真正执行工具
3. `cancel` - 用户取消, 标记 CANCELLED

### 5.4 Controller + DTO

```text
src/main/java/com/example/aiagent/controller/PendingActionController.java
src/main/java/com/example/aiagent/dto/PendingActionResponse.java
```

接口:

```text
GET  /api/pending-actions/{id}         查询详情
POST /api/pending-actions/{id}/confirm  确认执行
POST /api/pending-actions/{id}/cancel   取消执行
```

## 6. 改动已有代码

### 6.1 AiTool 接口新增方法

```java
// 是否是动作型工具 (默认 false, 查询型)
default boolean isActionTool() {
    return false;
}

// 生成人工确认提示内容
default String buildConfirmMessage(JsonNode arguments) {
    return "即将执行操作: " + name() + ", 请确认.";
}
```

理解:

```text
查询型工具 (getCurrentTime, queryOrderStatus 等):
  isActionTool() 返回 false -> 不需要覆盖

动作型工具 (sendNotification 等):
  isActionTool() 返回 true -> 必须覆盖
  buildConfirmMessage() 也必须覆盖, 生成人类可读的确认提示
```

### 6.2 SendNotificationTool 标记为动作型

```java
@Override
public boolean isActionTool() {
    return true;
}

@Override
public String buildConfirmMessage(JsonNode arguments) {
    String recipient = arguments.path("recipient").asText("(未指定)");
    String channel = arguments.path("channel").asText("(未指定)");
    String message = arguments.path("message").asText("(未指定)");
    return String.format("即将执行发送通知操作: ...", recipient, channel, message);
}
```

### 6.3 ToolCallingChatService 增加拦截

在原来的"第 10 步: 逐个执行工具"循环里, 新增判断:

```text
if (tool.isActionTool()) {
    // 动作型: 不执行, 创建 pending_action, 跳出循环
    break;
}
// 查询型: 直接执行 (和原来一样)
```

拦截后直接返回确认提示, 不走"第二次请求模型"的流程.

### 6.4 ChatResponse 扩展

新增两个字段:

```java
Boolean requiresConfirmation;  // 是否需要人工确认
Long pendingActionId;          // 待确认动作 ID
```

普通回答时这两个字段为 null.
动作型工具拦截时 requiresConfirmation=true, pendingActionId=具体ID.

### 6.5 ToolRegistry 新增 getTool 方法

```java
public AiTool getTool(String toolName) {
    return toolMap.get(toolName);
}
```

让 Service 能通过工具名拿到工具对象, 判断 isActionTool().

## 7. 验证方式

### 7.1 先建表

在 MySQL 中执行 pending_action 的 CREATE TABLE 语句.

### 7.2 触发动作型工具

```text
POST http://localhost:8081/api/chat/tools
Content-Type: application/json

{
  "message": "请给张三发送一条订单已发货的通知",
  "conversationId": null
}
```

预期响应:

```json
{
  "conversationId": "xxx",
  "answer": "即将执行发送通知操作: ...",
  "requiresConfirmation": true,
  "pendingActionId": 1
}
```

### 7.3 确认执行

```text
POST http://localhost:8081/api/pending-actions/1/confirm
```

预期响应:

```json
{
  "id": 1,
  "status": "EXECUTED",
  "resultJson": "{...}",
  "confirmedAt": "...",
  "executedAt": "..."
}
```

### 7.4 查询型工具不受影响

```text
POST http://localhost:8081/api/chat/tools

{
  "message": "现在几点了?"
}
```

预期: 和之前一样直接返回结果, requiresConfirmation 为 null.

## 8. 你应该记住的一句话

```text
工具调用不是模型说了算, 而是模型提议、后端校验、用户确认、系统执行.
```

再进一步:

```text
查询型工具 -> 模型提议 -> 后端直接执行
动作型工具 -> 模型提议 -> 后端创建待确认 -> 用户确认 -> 后端执行
```

## 9. 后续方向

- 工具权限控制: 当前用户能不能调用这个工具
- 工具失败恢复: 工具调用失败后允许模型重新选择
- 确认超时: pending_action 超过一定时间自动过期
- 批量确认: 一次确认多个动作
