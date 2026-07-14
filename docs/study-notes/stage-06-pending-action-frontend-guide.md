# 前端联动 - 完整链路阅读指南

更新时间: 2026-06-11

## 1. 启动和访问

```
1. 确保 MySQL 和本地模型 (Qwen) 已启动
2. 启动 Spring Boot 项目
3. 浏览器打开: http://localhost:8081/index.html
```

为什么是 /index.html:
- Spring Boot 默认会把 src/main/resources/static/ 下的文件作为静态资源托管
- 浏览器访问 http://localhost:8081/index.html 时, Spring Boot 会自动返回这个文件
- 不需要额外的 Controller 配置

## 2. 页面布局说明

```
+-----------------------------------------------+
|          AI Agent 学习助手 - 人工确认机制演示      |
+-----------------------------------------------+
|                    |                            |
|   聊天区            |   链路追踪区                  |
|                    |                            |
|   [用户消息]        |   1. 前端发送请求              |
|   [AI 回答]        |      POST /api/chat/tools    |
|   [确认卡片]        |      请求体内容               |
|     [确认] [取消]   |   2. 后端接收并解析参数          |
|                    |      ChatController 处理      |
|                    |   3. 调用大模型                |
|                    |      模型返回结果              |
|                    |   4. 工具执行/拦截              |
|                    |   5. 最终响应                  |
|                    |                            |
+--------------------+----------------------------+
| 输入框                    [发送]                   |
+-----------------------------------------------+
```

- 左侧: 聊天界面, 和 AI 对话, 看到确认卡片
- 右侧: 链路追踪, 实时展示从发送到响应的每一步

## 3. 场景一: 查询型工具 (直接执行)

### 3.1 在输入框输入

```
现在几点了?
```

### 3.2 观察右侧链路追踪

你会看到以下步骤依次出现:

```
步骤 1: 前端发送请求
  → POST /api/chat/tools
  → 请求体: {"conversationId":null, "message":"现在几点了?"}

步骤 2: 后端接收并解析参数
  → ChatController.chatWithTools()
  → ChatRequest 解析
  → conversationId: null (将创建新会话)

步骤 3: ToolCallingChatService 处理
  → 解析/创建会话
  → 保存用户消息到 chat_message 表
  → 构造 messages (system prompt + 历史消息)
  → 第一次请求模型 (带 tools schema)

步骤 4: 调用大模型 (第1次)
  → POST http://127.0.0.1:8080/v1/chat/completions
  → 请求体包含 tools: [getCurrentTime, calculate, ...]
  → tool_choice: "auto"

  (等待模型响应...)

步骤 4 (更新): 大模型响应 (第1次)
  → 模型返回 tool_calls: [{name:"getCurrentTime", arguments:"{}"}]

步骤 5: 工具执行 (查询型, 直接执行)
  → isActionTool() = false
  → 后端直接执行 getCurrentTimeTool.execute()
  → 返回当前时间
  → 第二次请求模型 (不带 tools)

步骤 6: 最终响应
  → ChatResponse: {conversationId:"xxx", answer:"现在是...", requiresConfirmation:null}
```

### 3.3 对照后端代码理解

| 链路步骤 | 对应后端代码 | 文件位置 |
|---------|------------|---------|
| 前端发送 | fetch('/api/chat/tools', ...) | index.html 的 sendMessage() |
| 接收参数 | chatWithTools(@Valid @RequestBody) | ChatController.java:157 |
| Service 处理 | chatWithTools(conversationId, message) | ToolCallingChatService.java:66 |
| 第一次请求模型 | callModel(messages, true) | ToolCallingChatService.java:134 |
| 执行工具 | toolRegistry.execute(toolName, arguments) | ToolCallingChatService.java:260 |
| 第二次请求模型 | callModel(messages, false) | ToolCallingChatService.java:296 |

### 3.4 关键理解

```
查询型工具的完整链路:

  用户 "现在几点?"
    → 后端组装 messages + tools schema
    → 模型判断: "我需要调用 getCurrentTime"
    → 模型返回: tool_calls: [{name:"getCurrentTime", arguments:"{}"}]
    → 后端执行: GetCurrentTimeTool.execute()
    → 后端把时间结果作为 role=tool 消息追加
    → 后端第二次请求模型 (不带 tools)
    → 模型生成: "现在是 2026-06-12 15:30:00"
    → 后端返回给用户
```

## 4. 场景二: 动作型工具 (需要确认)

### 4.1 在输入框输入

```
请用短信通知张三订单已发货
```

### 4.2 观察右侧链路追踪

前 4 步和查询型工具一样. 关键区别在第 5 步:

```
步骤 5: 动作型工具拦截!
  → isActionTool() = true
  → 后端不直接执行!
  → 而是创建 pending_action:
    → PendingActionService.createPending()
    → 保存到 pending_action 表
    → status = PENDING
    → 返回确认提示给用户
  → pendingActionId: 1
  → requiresConfirmation: true

步骤 6: 等待用户确认...
  → 用户需要选择:
    确认 → POST /api/pending-actions/1/confirm
    取消 → POST /api/pending-actions/1/cancel
```

### 4.3 此时左侧聊天区出现确认卡片

```
┌──────────────────────────────────┐
│ ⚠ 需要人工确认                      │
│                                    │
│ 即将执行发送通知操作:                  │
│   接收人: 张三                       │
│   渠道: SMS                         │
│   内容: 您的订单已发货                 │
│ 请确认是否执行?                      │
│                                    │
│  [确认执行]  [取消]                   │
└──────────────────────────────────┘
```

### 4.4 点击 [确认执行]

右侧链路追踪继续:

```
步骤 6 (更新): 用户已确认!
  → POST /api/pending-actions/1/confirm
  → 后端处理:
    1. PendingActionService.confirm(1)
    2. 查出 pending_action 记录
    3. 校验 status = PENDING
    4. 更新 status = CONFIRMED, 记录 confirmedAt
    5. 解析 argumentsJson → JsonNode
    6. ToolRegistry.execute("sendNotification", arguments)
    7. SendNotificationTool.execute(arguments)
    8. 更新 status = EXECUTED
    9. 写审计日志到 tool_call_log 表

步骤 7: 真正执行工具...
  → 工具执行中...

步骤 7 (更新): 工具执行成功!
  → status: EXECUTED
  → confirmedAt: 2026-06-12T15:35:00
  → executedAt: 2026-06-12T15:35:01
  → 工具返回结果: {sent:true, simulation:true, ...}
```

### 4.5 点击 [取消]

```
步骤 6 (更新): 用户已取消
  → POST /api/pending-actions/1/cancel
  → 后端处理:
    1. PendingActionService.cancel(1)
    2. 校验 status = PENDING
    3. 更新 status = CANCELLED
    4. 记录 cancelledAt
  → 不执行工具!
```

### 4.6 对照后端代码理解

| 链路步骤 | 对应后端代码 | 文件位置 |
|---------|------------|---------|
| 前端发送 | fetch('/api/chat/tools', ...) | index.html 的 sendMessage() |
| 识别动作型工具 | tool.isActionTool() | ToolCallingChatService.java:235 |
| 创建 pending_action | pendingActionService.createPending() | ToolCallingChatService.java:244 |
| 返回确认提示 | new ChatResponse(..., true, id) | ToolCallingChatService.java:282 |
| 前端展示确认卡片 | appendConfirmCard() | index.html 的 handleActionToolResponse() |
| 用户点击确认 | handleConfirm() | index.html |
| 真正执行工具 | confirm() → toolRegistry.execute() | PendingActionService.java:114 |
| 写审计日志 | toolCallLogService.recordSuccess() | PendingActionService.java:123 |

### 4.7 关键理解

```
动作型工具的完整链路:

  用户 "请用短信通知张三"
    → 后端组装 messages + tools schema
    → 模型返回: tool_calls: [{name:"sendNotification", arguments:"{...}"}]
    → 后端检查: isActionTool() = true
    → 后端不执行工具! 而是创建 pending_action
    → 返回确认提示: "即将发送通知给张三..."
    → 用户看到确认卡片, 点击 [确认执行]
    → 后端收到确认请求
    → 后端真正执行 SendNotificationTool.execute()
    → 返回执行结果
```

## 5. 查询型 vs 动作型对比

| 环节 | 查询型工具 | 动作型工具 |
|------|-----------|-----------|
| 代表 | getCurrentTime, queryOrderStatus | sendNotification |
| isActionTool() | false | true |
| 模型返回 tool_calls 后 | 直接执行 | 拦截, 创建 pending_action |
| 第二次请求模型 | 有 (让模型生成自然语言回答) | 没有 (直接返回确认提示) |
| 需要用户确认 | 不需要 | 需要 |
| ChatResponse.requiresConfirmation | null | true |
| ChatResponse.pendingActionId | null | 有值 (如 1) |
| 前端展示 | 普通聊天气泡 | 确认卡片 + 按钮 |

## 6. 前端代码关键逻辑

### 6.1 sendMessage() — 发送消息

位置: index.html 的 sendMessage() 函数

做了什么:
1. 读取输入框内容
2. 清空右侧链路追踪
3. 在左侧显示用户消息气泡
4. 逐步添加链路追踪步骤 (前端发送 → 后端接收 → 调用模型)
5. 发送 fetch 请求到 /api/chat/tools
6. 根据 response.requiresConfirmation 判断走哪个分支

### 6.2 handleActionToolResponse() — 处理动作型响应

位置: index.html 的 handleActionToolResponse() 函数

做了什么:
1. 在右侧链路追踪添加"拦截"和"等待确认"步骤
2. 在左侧聊天区显示确认卡片 (黄色边框 + 确认/取消按钮)

### 6.3 handleConfirm() — 用户确认

位置: index.html 的 handleConfirm() 函数

做了什么:
1. 禁用确认和取消按钮 (防止重复点击)
2. 更新右侧链路追踪
3. 发送 fetch 请求到 /api/pending-actions/{id}/confirm
4. 根据返回的 status 展示成功或失败结果

### 6.4 handleCancel() — 用户取消

和 handleConfirm() 类似, 调用的是 /api/pending-actions/{id}/cancel

## 7. 数据库验证

操作完前端后, 可以去 MySQL 验证:

```sql
-- 查看所有待确认动作
SELECT id, conversation_id, tool_name, status, created_at, confirmed_at, executed_at
FROM pending_action
ORDER BY id DESC;

-- 查看工具调用审计日志
SELECT id, conversation_id, tool_name, status, cost_ms, created_at
FROM tool_call_log
ORDER BY id DESC;

-- 查看聊天消息
SELECT id, session_id, role, LEFT(content, 50) AS content_preview, created_at
FROM chat_message
ORDER BY id DESC
LIMIT 20;
```

你可以对照这些数据, 深入理解:
- pending_action 的状态流转 (PENDING → CONFIRMED → EXECUTED)
- tool_call_log 的审计记录 (成功/失败, 耗时)
- chat_message 的对话历史 (用户消息 + AI 回答 + 确认提示)
