# AI Agent Spring Boot 入门项目

这是给 Java 后端转 AI Agent 的第一阶段练习项目。

## 当前功能

- `POST /api/chat`
- `POST /api/chat/stream`
- Spring Boot 调用 OpenAI 兼容 Chat API
- 默认连接本地 llama.cpp / Qwen 模型
- 支持通过环境变量切换 DeepSeek、Qwen API 或其他兼容服务
- System Prompt 外置到 `application.yml`
- Prompt 支持名称和版本配置
- 日志写入 `logs/app.log`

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
llm.chat.model: qwen3.5-9b-q8
llm.chat.api-key: local
```

先启动你的本地模型：

```powershell
cd "C:\Users\dev\Documents\New project"
.\start_qwen35_9b_q8_64k.ps1
```

再启动 Spring Boot：

```powershell
cd "C:\Users\dev\Documents\New project\ai-agent-springboot"
mvn spring-boot:run
```

## 切换到在线模型

```powershell
$env:LLM_BASE_URL="https://api.deepseek.com"
$env:LLM_MODEL="deepseek-chat"
$env:LLM_API_KEY="你的 DeepSeek API Key"
mvn spring-boot:run
```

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
  -Uri "http://localhost:8080/api/chat" `
  -Uri "http://localhost:8081/api/chat" `
  -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body '{"message":"请解释一下 Spring Boot 自动配置原理"}'
```

返回示例：

```json
{
  "answer": "Spring Boot 自动配置的核心是..."
}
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
data: {"choices":[{"delta":{"content":"Spring"}}]}

data: {"choices":[{"delta":{"content":" Boot"}}]}

data:[DONE]
```

Apifox 识别到 `Content-Type: text/event-stream` 后，会按 SSE 解析。
由于这里返回的是 OpenAI 兼容格式，Apifox 可以自动合并 `choices[0].delta.content`。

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

- `conversationId`
- 多轮对话历史
- 聊天记录保存
