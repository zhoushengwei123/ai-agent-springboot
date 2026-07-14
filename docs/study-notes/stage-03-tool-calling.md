# 第三阶段笔记：Tool Calling / 工具调用

## 当前阶段结论

Tool Calling 的本质不是“模型执行工具”，而是：

```text
模型负责判断要不要调用工具
后端负责真正执行工具
后端把工具结果再发给模型
模型根据工具结果生成最终回答
```

## 为什么需要工具调用

普通聊天只能根据模型已有知识回答。

但企业后端经常需要实时、准确、可审计的数据，例如：

```text
当前时间
订单状态
用户信息
库存数量
内部系统接口结果
```

这些内容不能让模型猜，必须由后端工具返回。

## 当前已实现的第一个工具

```text
getCurrentTime
```

用途：

```text
当用户询问当前时间、今天日期、现在几点时，模型应触发后端时间工具。
```

当前接口：

```text
POST /api/chat/tools
```

请求示例：

```json
{
  "message": "现在几点？"
}
```

返回示例：

```json
{
  "conversationId": "后端生成或沿用的会话 ID",
  "answer": "现在是 2026-04-29 00:30:00，时区为 Asia/Shanghai。"
}
```

## 当前已实现的第二个工具

```text
calculate
```

用途：

```text
当用户要求做明确四则运算时，模型应触发后端计算工具。
```

请求示例：

```json
{
  "message": "帮我计算 128 * 36 + 520 等于多少"
}
```

模型理想情况下会生成工具参数：

```json
{
  "expression": "128 * 36 + 520"
}
```

后端工具返回：

```json
{
  "expression": "128 * 36 + 520",
  "result": "5128"
}
```

## calculate 的企业级安全标准

```text
不使用 eval
不使用 JavaScript 脚本引擎
不执行用户输入中的任何代码
只支持数字、+、-、*、/、小数点、空格和括号
限制表达式最大长度
后端重新校验模型生成的 expression
除数为 0 时直接拒绝
非法字符直接拒绝
```

原因：

```text
模型生成的参数也是外部输入，不能默认可信。
工具越接近真实业务系统，越要严格限制能力边界。
```

## 当前已实现的第三个工具

```text
queryUserById
```

用途：

```text
当用户明确提供用户 ID，并要求查询用户资料时，模型应触发后端数据库查询工具。
```

请求示例：

```json
{
  "message": "帮我查询用户 1 的资料"
}
```

模型理想情况下会生成工具参数：

```json
{
  "userId": 1
}
```

后端工具返回示例：

```json
{
  "found": true,
  "id": 1,
  "name": "张三",
  "department": "研发部",
  "status": "ACTIVE",
  "maskedPhone": "138****5678",
  "maskedEmail": "z***@example.com"
}
```

## queryUserById 的企业级规范

```text
后端重新校验 userId
userId 必须是正整数
使用 MyBatis-Plus selectById 查询数据库
查不到用户返回 found=false，不直接抛异常
不把数据库 Entity 原样返回给模型
只返回最小必要字段
手机号和邮箱脱敏后再返回给模型
```

原因：

```text
模型输出不可信，工具参数必须后端校验。
数据库实体不等于工具输出 DTO，避免敏感字段泄漏给模型。
```

## 当前核心代码

```text
src/main/java/com/example/aiagent/controller/ChatController.java
src/main/java/com/example/aiagent/service/ToolCallingChatService.java
src/main/java/com/example/aiagent/tool/AiTool.java
src/main/java/com/example/aiagent/tool/GetCurrentTimeTool.java
src/main/java/com/example/aiagent/tool/CalculateTool.java
src/main/java/com/example/aiagent/tool/SafeCalculator.java
src/main/java/com/example/aiagent/tool/QueryUserByIdTool.java
src/main/java/com/example/aiagent/entity/DemoUserEntity.java
src/main/java/com/example/aiagent/mapper/DemoUserMapper.java
src/main/java/com/example/aiagent/tool/ToolRegistry.java
src/test/java/com/example/aiagent/tool/SafeCalculatorTest.java
docs/sql/mysql-schema.sql
```

## 当前调用链路

```text
用户请求 /api/chat/tools
-> 保存 user 消息
-> 查询最近历史消息
-> 拼接 system + history messages
-> 请求模型，并带上 tools schema
-> 模型返回 tool_calls
-> ToolRegistry 根据工具名分发
-> GetCurrentTimeTool 返回当前时间 JSON
   或 CalculateTool 返回计算结果 JSON
   或 QueryUserByIdTool 返回用户查询结果 JSON
-> 后端追加 tool 消息
-> 再次请求模型
-> 模型生成最终 answer
-> 保存 assistant 消息
-> 返回 conversationId + answer
```

## 关键理解

```text
tools schema 是给模型看的工具说明书
tool_calls 是模型给后端的结构化调用指令
tool message 是后端把工具结果返回给模型的消息
ToolRegistry 是后端工具分发中心
```

## 企业项目规范

当前没有把工具写死在 ChatService 里，而是拆成：

```text
AiTool：工具统一接口
GetCurrentTimeTool：具体工具实现
ToolRegistry：工具注册与分发
ToolCallingChatService：工具调用编排流程
```

这样后续新增工具时，只需要新增一个 `AiTool` 实现类。

## 当前边界

```text
当前只实现非流式工具调用
当前已实现 getCurrentTime、calculate、queryUserById
当前工具调用日志先写入 logs/app.log
本地模型必须支持 OpenAI 兼容 tools/tool_calls 才能自动触发工具
```

如果本地模型没有返回 `tool_calls`，后端会把模型普通回答直接返回。

## 测试命令

PowerShell：

```powershell
Invoke-RestMethod `
  -Uri "http://localhost:8081/api/chat/tools" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"message":"现在几点？"}'
```

查看工具调用日志：

```powershell
Get-Content .\logs\app.log -Wait -Encoding UTF8
```

期望看到类似日志：

```text
工具调用成功 toolName=getCurrentTime, costMs=...
工具调用成功 toolName=calculate, costMs=...
工具调用成功 toolName=queryUserById, costMs=...
```

## 下一小步

```text
实现工具调用审计日志表
```

下一步会练习：

```text
1. 保存 toolName
2. 保存 tool arguments
3. 保存 tool result
4. 保存耗时和状态
```
