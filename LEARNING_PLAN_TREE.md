# Java 后端转 AI Agent 学习规划树

目标：从 4 年 Java 后端，转向 AI 应用后端 / RAG / Agent / MCP 工程方向。

使用方式：

- `[ ]` 表示未开始
- `[~]` 表示学习中
- `[x]` 表示已完成
- 每完成一个节点，都要有代码、接口、笔记或项目结果作为证明

学习与接口验证约定：

- 默认使用 Apifox 调用和验证后端接口
- 后续接口教学优先给 Apifox 的 Method、URL、Headers、Body、预期响应
- PowerShell / curl 命令只作为补充排查方式

教学方式与代码规范（硬性约定，每阶段必须遵守）：

```text
角色定位：
  我是一名 Agent 教学专家。
  教学方式必须严格遵守企业开发标准。

讲解要求：
  - 讲解要详细，尤其是代码部分。
  - 不只给"能跑"的代码，要给"能上线、能交接、能 review"的代码。
  - 关键设计要讲清"为什么这么写"，而不是"这样写就行"。

代码注释规范（最低标准，不达标必须返工）：
  1. 对象级注释（类 / 接口 / 枚举）
     - 标注职责、作用边界、与谁协作
     - 例：/**
            * RAG 检索门面服务。
            * 负责：向量召回 → BM25 召回 → RRF 融合 → Rerank 精排 → topK
            * 协作：EmbeddingService（向量化）、RerankService（精排）
            */

  2. 方法级注释（public 方法 + 复杂 private 方法）
     - 标注作用、参数、返回值、可能抛出的异常
     - 复杂方法补充"步骤说明"
     - 例：/**
            * 对候选 chunk 做精排重打分。
            * @param query   用户问题（非空）
            * @param candidates 召回阶段产出的候选（已去重）
            * @return 按相关性降序排列的结果，过滤低于阈值的
            * @throws RerankUnavailableException 所有 provider 降级失败时抛出
            */

  3. 关键步骤注释（复杂业务流程必须补）
     - 多步骤编排、状态流转、降级、重试、兜底逻辑
     - 逐段标注"这一步在干什么、为什么"
     - 例：
            // 步骤 1：先走 TEI（真 Cross-Encoder，精度最高）
            // 步骤 2：TEI 超时或异常 → 降级到 LLM-as-judge（保可用）
            // 步骤 3：两路都失败 → 抛异常，由上层走短路兜底

注释红线：
  - 禁止"废话注释"（如 i++ // i 加 1）
  - 禁止"过期注释"（代码改了注释没改）
  - 注释解释"为什么"，代码表达"怎么做"
```

教学执行约定（用户已确认，从第六阶段起生效）：

```text
约定 1：教学节奏 = 先讲完整，照着做
  每个知识点的推进顺序固定为：
    1. 概念层：先给结论 + 链路图 + 为什么这么设计
    2. 设计层：列出要新增/修改的类、接口、表，标注各自职责
    3. 代码层：给完整可运行的代码（含对象级 + 方法级 + 关键步骤注释）
    4. 验证层：给 Apifox 的 Method/URL/Headers/Body/预期响应
    5. 踩坑层：列出常见错误 + 错误日志 + 定位方式
  我先把这 5 层讲透，你照着实现，遇到问题我再补答疑。
  不采用"先抛问题让你自己试"的节奏。

约定 2：验收强度 = 每个工具上线前必须自带边界场景测试用例
  任何工具（Tool / Agent 动作 / 外部调用封装）在通过验收前，
  必须覆盖以下边界场景（至少各 1 条，写成可复跑的测试用例）：
    - 空输入        （null / 空串 / 空集合）
    - 非法参数      （类型错 / 越界 / 格式错）
    - 超长输入      （超过设计上限）
    - 依赖不可用    （下游服务超时 / 拒绝 / 返回脏数据）
    - 并发 / 重复调用（幂等性、竞态）
    - 权限 / 越权    （无权调用 / 越权访问数据）
  没有边界测试用例的工具，不进入 ToolRegistry / 不算上线。

约定 3：教学必须以文档驱动，按步骤推进
  每个阶段（或每个步骤）开工前，必须先产出一份学习文档，
  存放在 docs/study-notes/ 目录下，命名规则：stage-XX-step-Y-主题.md
  （已完成阶段直接用 stage-XX-主题.md）。

  文档必须包含以下章节（顺序固定，对应约定 1 的 5 层结构 + 验收）：
    0. 当前位置与前置条件
       - 本步骤在整条学习路线里的位置
       - 依赖的前面哪个阶段的成果
       - 开始前必须准备好的环境 / 数据 / 接口
    1. 概念层：本质 + 为什么 + 链路图
       - 30 秒能讲清的本质
       - 动机驱动（没有它会怎样）
       - 文本版链路图 / 对比图
    2. 设计层：要新增/修改/复用的类与职责
       - 架构图（协作关系）
       - 设计原则与关键决策
       - 类清单（新增 / 修改 / 不动）
    3. 代码层：完整可运行代码 + 三层注释
       - 配置类 / DTO / 引擎 / Service / Controller 顺序
       - 每段都带对象级 + 方法级 + 关键步骤注释
       - 编译验证结果（mvn compile 必须通过）
    4. 验证层：Apifox 用例 + 预期响应
       - 至少 3 个用例，覆盖不同执行路径
       - 每个用例给 Method/URL/Headers/Body/预期响应
       - 明确"通过 / 不通过"的判断条件
    5. 踩坑层：常见问题 + 症状 + 原因 + 定位方式
       - 按发生概率排序
       - 给出 logs/app.log 关键字
    6. 边界测试层：约定 2 要求的 6 类边界场景
       - 每个场景 1 条可复跑的测试用例
       - 这是工具上线闸门，没过不算完成本步骤
    7. 验收清单 + 下一步预告
       - 本步骤交付物清单
       - 复用检查（零修改的部分要明示）
       - 下一步骤要解决的问题预告

  文档驱动的好处：
    - 知识持久化：能回头查、能写进简历附件、能面试前快速复习
    - 进度可视化：docs/study-notes/ 目录就是你的成长档案
    - 标准统一：每份笔记结构一致，团队/导师/未来雇主都能快速看懂
    - 强制结构化思考：写不出来 = 没想清楚

  教学推进节奏（严格遵守）：
    第 1 步：我先产出本步骤的完整文档（落到 .md 文件，不是只在对话里讲）
    第 2 步：你按文档实现 + Apifox 跑验证用例
    第 3 步：你把实际响应/日志贴回来
    第 4 步：我根据反馈答疑 + 带你做边界测试
    第 5 步：边界测试通过 → 文档标记 ✅ → 进入下一份文档
  不允许"文档还没产出，就在对话里散讲一通然后跳下一步"。
```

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
- [x] 练习稳定输出 JSON
- [x] 新增稳定 JSON 输出练习接口 `/api/prompt/json/intent`
- [x] 新增不稳定 JSON 输出示范接口 `/api/prompt/json/intent/loose`
- [x] 增加 JSON 语法校验
- [x] 增加 JSON 业务字段校验
- [x] 增加一次失败修复重试
- [x] 练习“只根据资料回答”
- [x] 新增固定 context 问答接口 `/api/prompt/context/qa`
- [x] 练习“不知道就回答资料中未提供”
- [x] 练习低 temperature 场景
- [x] 练习代码解释 Prompt
- [x] 练习日志分析 Prompt
- [x] 练习 SQL 生成 Prompt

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

- [x] 理解模型不会真正执行工具
- [x] 理解模型只负责决定调用哪个工具
- [x] 理解后端负责真正执行工具
- [x] 理解工具结果要再发回模型

验收标准：

```text
能口头讲清楚 Tool Calling 的完整链路。
```

### 3.2 本地工具 Demo

- [x] 实现 `getCurrentTime`
- [x] 实现 `calculate`
- [x] 实现 `queryUserById`
- [x] 实现工具注册结构
- [x] 实现工具分发执行
- [x] 实现工具调用审计日志表
- [x] 实现工具调用审计日志查询接口

验收标准：

```text
用户问“现在几点”，模型能触发后端时间工具，而不是自己编答案。
```

### 3.3 业务工具调用

- [x] 查询数据库
- [x] 调用内部 REST API
- [ ] 生成日报
- [x] 模拟发送通知
- [x] 增加人工确认步骤

验收标准：

```text
做出一个“业务助手 Agent”雏形。
```

## 4. 第四阶段：Embedding 与最小 RAG

目标：让模型基于你的资料回答，而不是只靠自身知识。

> 注：实际学习中跳过了独立的”最小 RAG Demo”，直接在第五阶段做完了企业级 RAG。
> 第四阶段的概念（向量 / chunk / topK / 召回 / 余弦相似度）在第五阶段已全部覆盖。
> 下面的勾选状态反映的是”实际掌握情况”，标记为 [x] 的项已被第五阶段的企业级实现覆盖。

### 4.1 Embedding 基础

- [x] 理解文本向量
- [x] 理解相似度检索
- [x] 理解 chunk
- [x] 理解 topK
- [x] 理解召回
- [x] 理解余弦相似度

验收标准：

```text
能解释”为什么 RAG 要先检索资料，再让模型回答”。
```

### 4.2 最小 RAG Demo

- [x] 准备 10 段知识库文本
- [x] 调用 Embedding 模型生成向量
- [x] 保存文本和向量
- [x] 用户问题生成向量
- [x] 检索 top 3 相似文本
- [x] 把检索结果注入 Prompt
- [x] 基于资料生成回答
- [x] 没有资料时回答”资料中未提供”

验收标准：

```text
用户问公司制度问题，模型只能根据知识库资料回答。
（实际已由第五阶段企业级 RAG 实现，能力远超本阶段要求。）
```

## 5. 第五阶段：企业级 RAG 项目

目标：做出可以写进简历的企业知识库问答系统。

### 5.1 文档处理

- [x] 支持 Markdown
- [x] 支持 TXT
- [x] 支持 PDF
- [x] 支持 Word
- [x] 文档解析（Tika）
- [x] 文本清洗
- [x] 文本切片
- [x] 元数据保存

### 5.2 向量库

- [x] 选择 pgvector 或 Milvus（采用 pgvector）
- [x] 保存文档 chunk
- [x] 保存 embedding
- [x] 按知识库隔离数据
- [ ] 按用户权限过滤数据（留到后续阶段）

### 5.3 RAG 效果优化

- [x] topK 调参
- [x] chunk size 调参
- [x] overlap 调参
- [x] 引用来源
- [x] 答案置信度（similarity）
- [x] 召回失败兜底（found=false 诚实回答）
- [x] RAG 评测样例

验收标准：

```text
完成”企业级 RAG 知识库问答系统”，可写入简历。
（已实现：pgvector + Tika 解析 + 向量/BM25 混合检索 + RRF 融合 + Rerank 精排 + 评测）
```

## 6. 第六阶段：Agent 工作流

目标：掌握 AI Agent 的规划、工具调用、状态管理和失败处理。

### 6.1 Agent 基础

- [x] 理解 Agent 和普通 Chat 的区别
- [x] 理解任务拆解
- [x] 理解工具选择（大模型选，框架循环执行——见 stage-06-step3 笔记 1.1 节）
- [x] 理解执行反馈
- [x] 理解状态管理
- [x] 理解失败重试

### 6.2 业务流程 Agent

- [x] 自然语言识别任务
- [x] 自动选择工具
- [x] 多步骤执行
- [x] 中间状态记录
- [x] 失败重试
- [x] 人工确认（PendingAction 机制）
- [x] 执行结果总结

验收标准：

```text
完成”企业业务流程自动化 Agent 平台”雏形。
（已实现：ReAct 循环 + 5 状态机 + 失败恢复 + 上下文压缩 + 多工具编排：DB+RAG+Action）
```

## 7. 第七阶段：MCP

目标：理解并实现 MCP Server，让 Agent 能标准化调用工具。

> 技术选型（已确认）：
> - 纯手写 MCP（HTTP + JSON-RPC），不依赖 Spring AI MCP SDK
> - 传输方式：**Streamable HTTP**（MCP 2025-06-18 当前标准，旧的 HTTP+SSE 已废弃）
>   - 单端点 POST，响应可立即返回 JSON，也可升级为 SSE 流
>   - 用 Mcp-Session-Id 头做会话管理
>   - 能联调最新的 Claude Desktop / Cursor / Cline 等客户端
> - 笔记命名：stage-07-stepN-主题.md

### 7.1 MCP 协议基础

- [x] 理解 MCP 是什么（解决"每个客户端重复对接每个工具"的 M×N 问题）
- [x] 理解 MCP 的角色：Host / Client / Server
- [x] 理解 JSON-RPC 2.0 消息格式（request / response / notification）
- [x] 理解传输层：stdio（本地） vs Streamable HTTP（远程，当前标准）
- [x] 理解为什么旧的 HTTP+SSE 被废弃
- [x] 理解生命周期：initialize → initialized → 交互 → shutdown

### 7.2 MCP 三大原语（Primitives）

- [x] Tools（工具）：模型主动调用的能力（最常用）
- [x] Resources（资源）：应用提供的可读数据（文件、配置等）
- [x] Prompts（提示词模板）：服务端预定义的 prompt
- [x] 理解三者的区别和适用场景

### 7.3 手写最小 MCP Server（Streamable HTTP）

- [x] 搭建单端点 MCP HTTP 服务（POST /mcp）
- [x] 实现 initialize / initialized 握手
- [x] 实现 tools/list 暴露工具列表
- [x] 实现 tools/call 执行工具
- [x] 用 Mcp-Session-Id 管理会话
- [x] 实现第一个 MCP 工具：查询时间

### 7.4 扩展 MCP 工具 + 联调

- [x] 实现查询数据库 MCP 工具（复用现有 queryUserById）
- [x] 实现文件读取 MCP 工具（Resources 原语）
- [x] 和 AI 客户端联调（MCP Inspector）
- [x] 记录 MCP 工具调用日志（复用现有 tool_call_log）

### 7.5 Agent 接入 MCP（可选进阶）

- [x] 让自己的 Agent 作为 MCP Client 调用外部 MCP Server（McpClient + 适配器模式）
- [x] 把现有 ToolRegistry 的工具反向暴露为 MCP Server（McpController 复用 ToolRegistry）

验收标准：

```text
能自己纯手写一个 MCP Server（Streamable HTTP），让外部 AI 客户端调用，
并能讲清楚 MCP 和第三阶段 Tool Calling 的关系与区别。
（已实现：Streamable HTTP Server + 三大原语 + MCP Client + 适配器模式接入 Agent）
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

你现在已经完成了第 1 ~ 7 阶段：

```text
第一阶段：大模型应用基础（普通聊天 + 流式 + Prompt 工程）✅
第二阶段：多轮对话（会话历史 + 上下文管理）✅
第三阶段：Tool Calling（5 个本地工具 + 审计日志 + 人工确认）✅
第四/五阶段：RAG（pgvector + Tika + 混合检索 + RRF + Rerank + 评测）✅
第六阶段：Agent 工作流（ReAct + 状态机 + 失败恢复 + 多工具编排）✅
第七阶段：MCP 工具标准化（Server 暴露 + Client 消费 + 适配器接入 Agent）✅
```

下一步：第八阶段（部署、监控与工程化）

```text
8. 工程化：把 Demo 变成可上线项目
   - Docker 部署 Spring Boot + 向量库
   - 环境变量管理（敏感信息不进代码）
   - 日志滚动 + 接口限流 + 请求超时
   - Prompt 版本管理 + token 使用统计
   - 简单管理后台
```

原因：

```text
前 7 个阶段把"AI 应用能力"建起来了（能调模型、有记忆、能做事、查资料、
自主决策、标准化集成）。第八阶段把这些能力"工程化"——
让项目能部署、能监控、能定位问题，真正可上线。
```
