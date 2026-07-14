# 第四阶段笔记：Tool Calling 审计日志

## 当前阶段结论

工具调用不能只做到“能执行”，企业项目里还必须做到：

```text
可追踪
可排查
可审计
可统计耗时
可定位失败原因
```

本阶段新增 `tool_call_log` 表，用来保存每一次工具调用的结构化执行过程。

## 为什么需要工具调用审计日志

Tool Calling 链路里至少有三方参与：

```text
用户
模型
后端工具
```

线上排查时，必须能回答：

```text
哪一个 conversationId 触发了工具？
模型选择了哪个 toolName？
模型生成了什么 arguments？
后端工具执行成功还是失败？
工具返回给模型的 result 是什么？
工具执行耗时多少毫秒？
失败时 errorMessage 是什么？
```

如果只看 `logs/app.log`，这些信息不方便按会话、工具名、状态做查询。

所以企业项目里通常会单独建审计表。

## 本阶段新增数据库表

```text
tool_call_log
```

核心字段：

```text
id：主键
conversation_id：会话 ID
tool_call_id：模型返回的工具调用 ID
tool_name：工具名称
arguments_json：模型生成的工具参数
result_json：工具执行结果
status：SUCCESS / FAILED
error_message：失败原因
cost_ms：执行耗时
created_at：创建时间
```

## 当前新增代码

```text
src/main/java/com/example/aiagent/entity/ToolCallLogEntity.java
src/main/java/com/example/aiagent/mapper/ToolCallLogMapper.java
src/main/java/com/example/aiagent/service/ToolCallLogService.java
src/main/java/com/example/aiagent/controller/ToolCallLogController.java
src/main/java/com/example/aiagent/dto/PageResponse.java
src/main/java/com/example/aiagent/dto/ToolCallLogResponse.java
src/main/java/com/example/aiagent/config/MybatisPlusConfig.java
```

已改造：

```text
src/main/java/com/example/aiagent/service/ToolCallingChatService.java
docs/sql/mysql-schema.sql
```

## 当前调用链路

```text
用户请求 /api/chat/tools
-> 模型返回 tool_calls
-> ToolCallingChatService 读取 toolName / arguments
-> executeToolWithAudit 开始计时
-> ToolRegistry 执行真实 Java 工具
-> 成功：ToolCallLogService.recordSuccess 落库
-> 失败：ToolCallLogService.recordFailed 落库
-> 工具结果继续作为 tool message 发回模型
-> 模型生成最终回答
```

## 为什么审计逻辑放在 ToolCallingChatService

当前没有把审计日志写在具体工具类里。

原因：

```text
GetCurrentTimeTool 只负责查询时间
CalculateTool 只负责安全计算
QueryUserByIdTool 只负责查询用户并脱敏
ToolCallingChatService 负责编排工具调用过程
```

这样职责更清楚。

后续新增工具时，不需要每个工具都重复写审计逻辑。

## 为什么日志写入失败不能影响主流程

审计日志是辅助能力。

如果工具本身执行成功，但审计日志表临时写入失败，不能让用户本次问答失败。

所以 `ToolCallLogService` 内部会捕获日志写入异常，并写入 `app.log`：

```text
工具调用审计日志写入失败，不影响主流程
```

## 当前验收方式

默认使用 Apifox 调用接口。

Apifox 配置：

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
  "message": "帮我查询用户 1 的资料"
}
```

预期响应：

```json
{
  "conversationId": "后端生成或沿用的会话 ID",
  "answer": "模型根据 queryUserById 工具结果生成的自然语言回答"
}
```

然后查询数据库：

```sql
SELECT
  id,
  conversation_id,
  tool_call_id,
  tool_name,
  arguments_json,
  result_json,
  status,
  error_message,
  cost_ms,
  created_at
FROM tool_call_log
ORDER BY id DESC
LIMIT 10;
```

预期结果：

```text
tool_name = queryUserById
arguments_json 包含 userId
status = SUCCESS
cost_ms 有值
```

PowerShell 只作为补充排查方式：

先执行数据库脚本，确保 `tool_call_log` 表存在。

然后调用：

```powershell
Invoke-RestMethod `
  -Uri "http://localhost:8081/api/chat/tools" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"message":"帮我查询用户 1 的资料"}'
```

## 审计记录边界

```text
当前只记录工具调用审计日志
当前还没有做敏感字段二次脱敏存储策略
当前还没有统计工具调用成功率和平均耗时
```

## 审计日志查询接口

当前已新增：

```text
GET /api/tool-call-logs
```

用途：

```text
分页查询工具调用审计日志
按 conversationId 过滤
按 toolName 过滤
按 status 过滤
```

Apifox 配置：

```text
Method: GET
URL: http://localhost:8081/api/tool-call-logs
Query Params:
  pageNo: 1
  pageSize: 10
  conversationId: 可选
  toolName: 可选，例如 queryUserById
  status: 可选，SUCCESS 或 FAILED
```

请求示例：

```text
http://localhost:8081/api/tool-call-logs?pageNo=1&pageSize=10&toolName=queryUserById&status=SUCCESS
```

响应示例：

```json
{
  "pageNo": 1,
  "pageSize": 10,
  "total": 1,
  "records": [
    {
      "id": 1,
      "conversationId": "xxx",
      "toolCallId": "call_xxx",
      "toolName": "queryUserById",
      "argumentsJson": "{\"userId\":1}",
      "resultJson": "{\"found\":true}",
      "status": "SUCCESS",
      "errorMessage": null,
      "costMs": 18,
      "createdAt": "2026-04-30T16:00:00"
    }
  ]
}
```

## 为什么不直接返回 Entity

当前接口返回：

```text
ToolCallLogResponse
```

而不是直接返回：

```text
ToolCallLogEntity
```

原因：

```text
Entity 是数据库结构
DTO 是接口契约
数据库字段变化不应该直接影响前端接口
敏感字段也可以在 DTO 转换阶段控制是否返回
```

## 审计查询边界

```text
当前只做审计日志列表查询
当前没有做按时间范围查询
当前没有做工具调用统计接口
当前没有做敏感字段二次脱敏存储策略
```

下一步建议：

```text
进入业务工具调用：模拟内部 REST API 工具
```
