# 第二阶段总结：多轮对话与会话持久化

## 当前阶段结论

第二阶段已经完成核心目标：

```text
普通多轮对话
流式多轮对话
conversationId 会话管理
MySQL 持久化聊天记录
MyBatis-Plus 数据访问
```

## 当前技术栈

```text
Java 17
Spring Boot 3.3.6
MyBatis-Plus 3.5.7
MySQL 5.7
本地 llama.cpp / Qwen OpenAI 兼容接口
SseEmitter
```

## 当前接口

普通聊天：

```text
POST /api/chat
```

请求示例：

```json
{
  "conversationId": "可选，第一次不传",
  "message": "Spring Boot 自动配置是什么？"
}
```

响应示例：

```json
{
  "conversationId": "后端生成或沿用的会话 ID",
  "answer": "..."
}
```

流式聊天：

```text
POST /api/chat/stream
```

流式接口第一条 SSE 会返回会话 ID：

```text
event: conversation
data: {"conversationId":"..."}
```

后续返回 OpenAI 兼容 SSE：

```text
data: {"choices":[{"delta":{"content":"..."}}]}

data: [DONE]
```

## 核心流程

普通多轮对话：

```text
用户请求
-> resolveConversationId
-> 保存 user 消息
-> 查询最近历史消息
-> 拼接 system + history messages
-> 调用模型
-> 提取 assistant answer
-> 保存 assistant 消息
-> 返回 conversationId + answer
```

流式多轮对话：

```text
用户请求
-> resolveConversationId
-> 保存 user 消息
-> 返回 SSE conversation 事件
-> 查询最近历史消息
-> stream=true 调用模型
-> 每个 delta 原样转发给客户端
-> 同时 appendDeltaContent 拼接完整回答
-> 收到 [DONE]
-> 保存完整 assistant 消息
-> complete SSE
```

## 数据库表

`chat_session`：

```text
id
title
model
prompt_version
created_at
updated_at
deleted
```

`chat_message`：

```text
id
session_id
role
content
sequence_no
status
created_at
```

## 关键代码文件

```text
src/main/java/com/example/aiagent/controller/ChatController.java
src/main/java/com/example/aiagent/service/ChatService.java
src/main/java/com/example/aiagent/service/ConversationService.java
src/main/java/com/example/aiagent/entity/ChatSessionEntity.java
src/main/java/com/example/aiagent/entity/ChatMessageEntity.java
src/main/java/com/example/aiagent/mapper/ChatSessionMapper.java
src/main/java/com/example/aiagent/mapper/ChatMessageMapper.java
src/main/java/com/example/aiagent/model/ChatMessage.java
```

## 已理解的关键概念

```text
conversationId 是会话标识
system 是系统规则
user 是用户消息
assistant 是模型历史回答
多轮对话本质是把历史 messages 再次传给模型
流式接口需要一边转发，一边拼接完整 assistant 回答
生产系统不能只用内存保存对话，需要落库
```

## 当前注意事项

```text
config/application-local.yml 是本地配置，已被 Git 忽略
数据库密码不要提交到 Git
当前异常流式消息还没有落库为 FAILED
当前只取最近 20 条历史消息
当前还没有用户体系和会话权限控制
```

## 下一阶段建议

进入第三阶段：

```text
Tool Calling / 工具调用
```

建议学习顺序：

```text
1. 理解模型不会真正执行工具
2. 后端定义工具 schema
3. 模型决定调用哪个工具
4. 后端执行工具
5. 工具结果再发回模型
6. 模型生成最终回答
```

第一个工具 Demo：

```text
getCurrentTime
calculate
queryUserById
```
