# AI Agent Spring Boot 入门项目

这是给 Java 后端转 AI Agent 的第一阶段练习项目。

## 当前功能

- `POST /api/chat`
- `POST /api/chat/stream`
- Spring Boot 调用 OpenAI 兼容 Chat API
- 默认连接本地 llama.cpp / Qwen 模型
- 支持通过环境变量切换 DeepSeek、Qwen API 或其他兼容服务
- 使用 MyBatis-Plus 访问 MySQL
- System Prompt 外置到 `application.yml`
- Prompt 支持名称和版本配置
- 日志写入 `logs/app.log`
- 多轮对话保存到 MySQL
- Tool Calling 基础接口 `/api/chat/tools`
- 已实现第一个工具 `getCurrentTime`
- 已实现安全四则运算工具 `calculate`
- 已实现数据库查询工具 `queryUserById`
- 已实现模拟通知工具 `sendNotification`

## 环境要求

```text
Java 17
Maven 3.8+
```

## 默认本地模型

当前默认配置：

```yaml
server.port: 8081
llm.chat.base-url: http://127.0.0.1:8080/v1
llm.chat.model: Qwen3.6-27B-Q3_K_M.gguf
llm.chat.api-key: local
```

先启动你的本地模型：

```powershell
cd "C:\Users\dev\Documents\New project"
.\start_qwen36_27b_q3_rag.ps1
```

再启动 Spring Boot：

```powershell
cd "C:\Users\dev\Documents\New project\ai-agent-springboot"
mvn spring-boot:run
```

## 切换到在线模型

```powershell
$env:LLM_CHAT_BASE_URL="https://api.deepseek.com"
$env:LLM_CHAT_MODEL="deepseek-chat"
$env:LLM_CHAT_API_KEY="你的 DeepSeek API Key"
mvn spring-boot:run
```

## 本地部署 TEI Rerank

结论：RAG 重排默认优先走 TEI，TEI 不可用时自动降级到 `llm-judge`。

CPU 版启动：

```powershell
docker compose -f docker/docker-compose-tei.yml up -d
```

NVIDIA GPU 版启动（4070 Ti Super 推荐用这个）：

```powershell
docker compose -f docker/docker-compose-tei.yml -f docker/docker-compose-tei-gpu.yml up -d
```

验证 `/rerank`：

```powershell
Invoke-RestMethod `
  -Uri "http://127.0.0.1:8082/rerank" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"query":"退款需要什么材料","texts":["退货退款需要订单号和商品照片","今天天气不错"],"raw_scores":false}'
```

启动 GLM-5.2 + TEI：

```powershell
.\scripts\start-zai-glm52.ps1 -ApiKey "你的智谱 API Key"
```

临时退回 LLM-as-judge：

```powershell
$env:LLM_RAG_RERANK_PROVIDER="llm-judge"
mvn spring-boot:run
```

提醒：CPU 版适合功能验证；正式压测建议用 GPU 版，否则 `BAAI/bge-reranker-v2-m3` 延迟会明显偏高。

## 配置 System Prompt

Prompt 不写死在 Java 代码里，统一放在：

```yaml
llm:
  chat:
    prompt-name: java-ai-agent-learning-assistant
    prompt-version: v1.0.0
    system-prompt: |
      你是一个 Java 后端与 AI Agent 学习助手。
      请遵守以下规则：
      1. 回答必须使用中文。
      2. 先给结论，再给关键原因。
      3. 如果不确定，请明确说明不确定，不要编造。
```

企业项目里要记录 `prompt-name` 和 `prompt-version`，方便后续做日志追踪、效果评测、灰度和回滚。

## 测试接口

PowerShell：

```powershell
Invoke-RestMethod `
  -Uri "http://localhost:8081/api/chat" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"message":"请解释一下 Spring Boot 自动配置原理"}'
```

返回示例：

```json
{
  "conversationId": "后端生成的会话 ID",
  "answer": "Spring Boot 自动配置的核心是..."
}
```

继续同一轮对话时，把上一次返回的 `conversationId` 带回来：

```json
{
  "conversationId": "上一次返回的 conversationId",
  "message": "继续解释它的核心注解"
}
```

多轮对话当前保存到 MySQL。

先创建数据库：

```sql
CREATE DATABASE ai_agent DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

也可以直接执行项目里的建表脚本：

```text
docs/sql/mysql-schema.sql
```

启动前设置数据库密码：

```powershell
$env:MYSQL_HOST="localhost"
$env:MYSQL_PORT="3306"
$env:MYSQL_DATABASE="ai_agent"
$env:MYSQL_USERNAME="root"
$env:MYSQL_PASSWORD="你的 MySQL 密码"
```

如果使用当前远程 MySQL：

```powershell
$env:MYSQL_HOST="139.199.89.176"
$env:MYSQL_PORT="3306"
$env:MYSQL_DATABASE="ai_agent"
$env:MYSQL_USERNAME="root"
$env:MYSQL_PASSWORD="你的 MySQL 密码"
```

本地学习也可以使用未提交到 Git 的本地配置：

```text
config/application-local.yml
```

启动时指定：

```powershell
mvn spring-boot:run "-Dspring-boot.run.profiles=local"
```

项目使用的连接配置：

```text
jdbc:mysql://localhost:3306/ai_agent
```

当前会自动创建两张表：

```text
chat_session
chat_message
```

提醒：

```text
spring.jpa.hibernate.ddl-auto=update 只适合学习和开发阶段。
生产环境要用 Flyway 或 Liquibase 管理表结构。
```

## 测试流式接口

PowerShell 里要用 `curl.exe`，不要用 `curl` 别名：

```powershell
curl.exe -N `
  -X POST "http://localhost:8081/api/chat/stream" `
  -H "Content-Type: application/json; charset=utf-8" `
  -d "{\"message\":\"请解释一下 Spring Boot 自动配置原理\"}"
```

返回格式是 OpenAI 兼容 SSE，模型会边生成边返回：

```text
event: conversation
data: {"conversationId":"..."}

data: {"choices":[{"delta":{"content":"Spring"}}]}

data: {"choices":[{"delta":{"content":" Boot"}}]}

data:[DONE]
```

Apifox 识别到 `Content-Type: text/event-stream` 后，会按 SSE 解析。
由于这里返回的是 OpenAI 兼容格式，Apifox 可以自动合并 `choices[0].delta.content`。

继续同一轮流式对话时，在请求体里带上 `conversationId`：

```json
{
  "conversationId": "上一次返回的 conversationId",
  "message": "继续解释它的核心注解"
}
```

## 测试工具调用接口

接口：

```text
POST http://localhost:8081/api/chat/tools
```

请求体：

```json
{
  "message": "现在几点？"
}
```

PowerShell：

```powershell
Invoke-RestMethod `
  -Uri "http://localhost:8081/api/chat/tools" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"message":"现在几点？"}'
```

当前已注册工具：

```text
getCurrentTime
calculate
queryUserById
```

提醒：

```text
本地模型需要支持 OpenAI 兼容 tools/tool_calls，才能真正自动触发工具。
如果模型没有返回 tool_calls，接口会退化为普通聊天回答。
```

计算工具测试 Body：

```json
{
  "message": "帮我计算 128 * 36 + 520 等于多少"
}
```

`calculate` 只支持安全四则运算：

```text
数字
+ - * /
小数点
空格
括号
```

用户查询工具测试 Body：

```json
{
  "message": "帮我查询用户 1 的资料"
}
```

使用 `queryUserById` 前，先确认 MySQL 已执行：

```text
docs/sql/mysql-schema.sql
```

该脚本会创建演示表：

```text
demo_user
```

## 测试稳定 JSON 输出

接口：

```text
POST http://localhost:8081/api/prompt/json/intent
```

请求体：

```json
{
  "message": "帮我写一个 Spring Boot Controller 示例"
}
```

期望返回：

```json
{
  "intent": "CODE_HELP",
  "summary": "用户想要一个 Spring Boot Controller 代码示例",
  "needTool": false,
  "keywords": ["Spring Boot", "Controller", "示例"],
  "confidence": 0.95
}
```

这个接口用于练习结构化输出。后端会用 Jackson 解析模型返回内容，如果模型没有返回合法 JSON，接口会报错。

## 测试不稳定 JSON 输出

接口：

```text
POST http://localhost:8081/api/prompt/json/intent/loose
```

请求体：

```json
{
  "message": "你随便分析一下：帮我查订单 1001 的物流状态，顺便解释为什么要用 JSON"
}
```

这个接口故意放宽 Prompt、提高 temperature、关闭 `response_format`，用于观察不稳定情况。
真实业务不要使用这个接口作为决策依据。

## 测试只根据资料回答

接口：

```text
POST http://localhost:8081/api/prompt/context/qa
```

资料中有答案：

```json
{
  "question": "员工每年有几天年假？"
}
```

期望返回：

```json
{
  "answer": "员工入职满一年后，每年享有 5 天年假。",
  "references": ["资料1"]
}
```

资料中没有答案：

```json
{
  "question": "员工每天几点上班？"
}
```

期望返回：

```json
{
  "answer": "资料中未提供。",
  "references": []
}
```

这个接口用于练习 RAG 的前置能力：把资料作为 context 注入 Prompt，并约束模型不能使用资料外信息。

## 查看日志

日志文件：

```text
logs/app.log
```

PowerShell 实时查看：

```powershell
Get-Content .\logs\app.log -Wait -Encoding UTF8
```

## 下一步

下一课会继续加：

- `calculate` 工具
- 工具调用审计日志
- 工具调用失败处理
- 人工确认机制
