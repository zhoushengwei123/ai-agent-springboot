# Java 后端转 AI Agent 学习规划树

目标：从 4 年 Java 后端，转向 AI 应用后端 / RAG / Agent / MCP 工程方向。

使用方式：

- `[ ]` 表示未开始
- `[~]` 表示学习中
- `[x]` 表示已完成
- 每完成一个节点，都要有代码、接口、笔记或项目结果作为证明

## 0. 当前定位

```text
Java 后端开发
-> 大模型应用开发
-> RAG / Agent / MCP 工程师
```

当前不优先走：

```text
算法工程师
大模型训练工程师
论文复现方向
从零训练模型方向
```

## 1. 第一阶段：大模型应用基础

目标：理解 Java 后端如何接入大模型，能独立写出聊天接口、流式接口和最小 Prompt 工程。

### 1.1 Spring Boot 调用大模型

- [x] 创建 Spring Boot 项目
- [x] 配置本地 Qwen / llama.cpp 模型地址
- [x] 实现普通聊天接口 `/api/chat`
- [x] 理解 `model`
- [x] 理解 `messages`
- [x] 理解 `system` / `user`
- [x] 理解 `temperature`
- [x] 理解 API Key 和本地模型占位 key

验收标准：

```text
能用 Apifox 或 curl 调用 /api/chat，并拿到完整回答。
```

### 1.2 流式输出

- [x] 理解为什么普通接口要等完整结果
- [x] 理解 `stream=true`
- [x] 理解 SSE
- [x] 理解 `SseEmitter`
- [x] 实现流式接口 `/api/chat/stream`
- [x] 用 Apifox 测试 SSE 流式效果
- [x] 用一个简单 HTML 页面测试流式输出

验收标准：

```text
模型回答可以像 llama.cpp 一样实时输出，而不是等完整答案生成完。
```

### 1.3 工程基础补强

- [x] 增加文件日志 `logs/app.log`
- [x] 解决 PowerShell 中文乱码问题
- [x] 理解 Controller / Service / DTO 分层
- [x] 理解 `@RestController`
- [x] 理解 `@RequestMapping`
- [x] 理解 `@PostMapping`
- [x] 理解 `@RequestBody`
- [x] 理解 `@Valid`
- [x] 理解 `@ConfigurationProperties`
- [x] 理解 `@Bean`
- [x] 理解全局异常处理

验收标准：

```text
出现问题时，能通过 logs/app.log 定位基本错误。
```

### 1.4 Prompt 工程基础

- [x] 理解 System Prompt 的作用
- [x] 理解 User Prompt 的作用
- [x] 将 System Prompt 从代码外置到 `application.yml`
- [x] 增加 Prompt 名称和版本
- [x] 增加 Prompt 配置校验
- [~] 练习稳定输出 JSON
- [x] 新增稳定 JSON 输出练习接口 `/api/prompt/json/intent`
- [x] 新增不稳定 JSON 输出示范接口 `/api/prompt/json/intent/loose`
- [x] 增加 JSON 语法校验
- [x] 增加 JSON 业务字段校验
- [x] 增加一次失败修复重试
- [~] 练习“只根据资料回答”
- [x] 新增固定 context 问答接口 `/api/prompt/context/qa`
- [~] 练习“不知道就回答资料中未提供”
- [ ] 练习低 temperature 场景
- [ ] 练习代码解释 Prompt
- [ ] 练习日志分析 Prompt
- [ ] 练习 SQL 生成 Prompt

验收标准：

```text
能写出 3 个稳定可复用的 Prompt 模板。
```

## 2. 第二阶段：多轮对话

目标：让 AI 接口具备上下文，不再只是单轮问答。

### 2.1 多轮对话数据结构

- [x] 设计 `conversationId`
- [x] 设计 `chat_session`
- [x] 设计 `chat_message`
- [x] 区分 `system` / `user` / `assistant`
- [x] 理解上下文窗口限制

验收标准：

```text
一次会话内，模型能记住前面的问题和回答。
```

### 2.2 多轮对话接口

- [x] 改造 `/api/chat`
- [x] 请求参数增加 `conversationId`
- [x] 保存用户消息
- [x] 保存模型回答
- [x] 查询历史消息并拼接到 `messages`
- [x] 控制最大历史消息数量
- [x] 从内存存储升级到 MySQL 数据库存储

验收标准：

```text
用户第二次提问“继续解释上面的内容”，模型能理解“上面”指什么。
```

### 2.3 多轮流式接口

- [x] 改造 `/api/chat/stream`
- [x] 流式输出过程中拼接完整回答
- [x] 流式结束后保存 assistant 消息
- [~] 异常时记录失败日志

验收标准：

```text
流式接口也支持上下文，并能保存完整聊天记录。
```

## 3. 第三阶段：Tool Calling / 工具调用

目标：让模型不只是聊天，而是能调用后端能力。

### 3.1 工具调用基础

- [ ] 理解模型不会真正执行工具
- [ ] 理解模型只负责决定调用哪个工具
- [ ] 理解后端负责真正执行工具
- [ ] 理解工具结果要再发回模型

验收标准：

```text
能口头讲清楚 Tool Calling 的完整链路。
```

### 3.2 本地工具 Demo

- [ ] 实现 `getCurrentTime`
- [ ] 实现 `calculate`
- [ ] 实现 `queryUserById`
- [ ] 实现工具注册结构
- [ ] 实现工具分发执行
- [ ] 实现工具调用日志

验收标准：

```text
用户问“现在几点”，模型能触发后端时间工具，而不是自己编答案。
```

### 3.3 业务工具调用

- [ ] 查询数据库
- [ ] 调用内部 REST API
- [ ] 生成日报
- [ ] 模拟发送通知
- [ ] 增加人工确认步骤

验收标准：

```text
做出一个“业务助手 Agent”雏形。
```

## 4. 第四阶段：Embedding 与最小 RAG

目标：让模型基于你的资料回答，而不是只靠自身知识。

### 4.1 Embedding 基础

- [ ] 理解文本向量
- [ ] 理解相似度检索
- [ ] 理解 chunk
- [ ] 理解 topK
- [ ] 理解召回
- [ ] 理解余弦相似度

验收标准：

```text
能解释“为什么 RAG 要先检索资料，再让模型回答”。
```

### 4.2 最小 RAG Demo

- [ ] 准备 10 段知识库文本
- [ ] 调用 Embedding 模型生成向量
- [ ] 保存文本和向量
- [ ] 用户问题生成向量
- [ ] 检索 top 3 相似文本
- [ ] 把检索结果注入 Prompt
- [ ] 基于资料生成回答
- [ ] 没有资料时回答“资料中未提供”

验收标准：

```text
用户问公司制度问题，模型只能根据知识库资料回答。
```

## 5. 第五阶段：企业级 RAG 项目

目标：做出可以写进简历的企业知识库问答系统。

### 5.1 文档处理

- [ ] 支持 Markdown
- [ ] 支持 TXT
- [ ] 支持 PDF
- [ ] 支持 Word
- [ ] 文档解析
- [ ] 文本清洗
- [ ] 文本切片
- [ ] 元数据保存

### 5.2 向量库

- [ ] 选择 pgvector 或 Milvus
- [ ] 保存文档 chunk
- [ ] 保存 embedding
- [ ] 按知识库隔离数据
- [ ] 按用户权限过滤数据

### 5.3 RAG 效果优化

- [ ] topK 调参
- [ ] chunk size 调参
- [ ] overlap 调参
- [ ] 引用来源
- [ ] 答案置信度
- [ ] 召回失败兜底
- [ ] RAG 评测样例

验收标准：

```text
完成“企业级 RAG 知识库问答系统”，可写入简历。
```

## 6. 第六阶段：Agent 工作流

目标：掌握 AI Agent 的规划、工具调用、状态管理和失败处理。

### 6.1 Agent 基础

- [ ] 理解 Agent 和普通 Chat 的区别
- [ ] 理解任务拆解
- [ ] 理解工具选择
- [ ] 理解执行反馈
- [ ] 理解状态管理
- [ ] 理解失败重试

### 6.2 业务流程 Agent

- [ ] 自然语言识别任务
- [ ] 自动选择工具
- [ ] 多步骤执行
- [ ] 中间状态记录
- [ ] 失败重试
- [ ] 人工确认
- [ ] 执行结果总结

验收标准：

```text
完成“企业业务流程自动化 Agent 平台”雏形。
```

## 7. 第七阶段：MCP

目标：理解并实现 MCP Server，让 Agent 能标准化调用工具。

### 7.1 MCP 基础

- [ ] 理解 MCP 是什么
- [ ] 理解 MCP Client
- [ ] 理解 MCP Server
- [ ] 理解 Tools
- [ ] 理解 Resources
- [ ] 理解 Prompts

### 7.2 MCP Server 实战

- [ ] 实现一个查询时间 MCP Tool
- [ ] 实现一个查询数据库 MCP Tool
- [ ] 实现一个文件读取 MCP Tool
- [ ] 和 AI 客户端联调
- [ ] 记录工具调用日志

验收标准：

```text
能自己写一个 MCP Server，并让 Agent 调用它。
```

## 8. 第八阶段：部署、监控与工程化

目标：从 Demo 变成可上线项目。

- [ ] Docker 部署 Spring Boot
- [ ] Docker 部署向量库
- [ ] 配置环境变量
- [ ] 日志文件滚动
- [ ] 接口限流
- [ ] 请求超时控制
- [ ] 模型调用异常处理
- [ ] Prompt 版本管理
- [ ] 对话日志追踪
- [ ] token 使用统计
- [ ] 简单管理后台

验收标准：

```text
项目可以在新机器上按文档启动，并能定位常见问题。
```

## 9. 第九阶段：简历与面试

目标：把技术能力转化成求职表达。

### 9.1 简历项目

- [ ] 企业级 RAG 知识库问答系统
- [ ] 企业业务流程自动化 Agent 平台
- [ ] MCP 工具服务 Demo

### 9.2 面试表达

- [ ] 讲清楚普通 Chat 接口链路
- [ ] 讲清楚流式输出链路
- [ ] 讲清楚 RAG 链路
- [ ] 讲清楚 Tool Calling 链路
- [ ] 讲清楚 Agent 和工作流
- [ ] 讲清楚 MCP
- [ ] 讲清楚项目难点和优化点

验收标准：

```text
能用 3-5 分钟讲清楚一个 AI Agent 项目，且能回答追问。
```

## 10. 当前下一步

你现在已经完成了第一阶段的核心工程入口：

```text
Spring Boot 项目
普通聊天接口
流式聊天接口
本地 Qwen 模型接入
日志收集
学习型代码注释
```

下一步最推荐做：

```text
2. 多轮对话：conversationId + 聊天历史保存
```

原因：

```text
Agent、RAG、智能客服都离不开上下文管理。
先做多轮对话，比直接跳 RAG 更稳。
```
