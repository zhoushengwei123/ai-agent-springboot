# 第七阶段 步骤 5：MCP 阶段收官（闭环 + 知识图谱 + 简历面试）

状态：✅ 第七阶段全部完工
对应约定：LEARNING_PLAN_TREE.md 第 7 阶段全部
本文档定位：第七阶段总结 + 能力栈闭环 + 简历面试准备

---

## 0. 第七阶段完成了什么

### 0.1 全步骤回顾

```text
✅ 步骤 1：MCP 协议基础 + 最小 Streamable HTTP Server
   产出：McpController + McpServerService + 三层注释
   掌握：JSON-RPC / Streamable HTTP / 生命周期 / 协议错误 vs 业务失败

✅ 步骤 2：三大原语 + Inspector 联调
   产出：Resources（文件读取）+ Prompts（提示模板）+ 图形化联调
   掌握：Tools/Resources/Prompts 三者本质区别 + 路径穿越防护

✅ 步骤 4：MCP Client + 适配器模式
   产出：McpClient + McpRemoteTool + McpToolManager + 演示Controller
   掌握：角色互换 + 适配器模式让 Agent 零修改用远程工具

✅ 步骤 5：收官（本文档）
   把三个步骤串起来，形成完整能力栈
```

### 0.2 第七阶段交付物总清单

```text
【新增 11 个类】
  config/
    McpProperties.java              MCP Server 配置
    McpRemoteServerProperties.java  MCP Client 远程 Server 配置

  mcp/
    McpSession.java                 会话实体
    McpToolDefinition.java          工具定义 DTO
    McpResourceDefinition.java      资源定义 DTO
    McpPromptDefinition.java        提示模板定义 DTO
    McpClient.java                  HTTP 客户端（发 JSON-RPC）
    McpRemoteTool.java              ★ 适配器（实现 AiTool）
    McpToolManager.java             远程工具管理
    McpClientBootstrap.java         启动钩子

  service/
    McpServerService.java           协议核心逻辑

  controller/
    McpController.java              MCP Server 单端点
    McpClientDemoController.java    MCP Client 演示接口

【新增 4 份学习文档】
  stage-07-step1-mcp-basics-minimal-server.md
  stage-07-step2-mcp-primitives-inspector.md
  stage-07-step4-mcp-client-adapter.md
  stage-07-step5-stage-summary.md（本文档）

【修改】
  application.yml（加 mcp 配置块 + mcp.client 配置块）

【零修改复用】
  ToolRegistry / AiTool / 所有第三/四/五/六阶段代码
  → 适配器模式让 Agent 零修改用上 MCP

【质量验证】
  mvn compile → BUILD SUCCESS（133 源文件）
  mvn test    → Tests run: 25, Failures: 0, Errors: 0
```

---

## 1. 闭环：第七阶段形成了什么能力

### 1.1 双向能力闭环（重要）

```text
第七阶段前：我们只会"私有工具调用"
  第三阶段 Tool Calling：模型 ↔ 自己后端（私有协议）
  外部客户端用不了我们的工具，我们也用不了外部的工具。

第七阶段后：我们具备"双向标准化能力"

  ┌─────────────────────────────────────────────────────────┐
  │  向外暴露（Server 能力）                                  │
  │  McpController 暴露我们的工具，任何 MCP 客户端能调        │
  │  Claude Desktop / Cursor / 别的团队都能用我们的工具       │
  └─────────────────────────────────────────────────────────┘
                              ↕
                       MCP 标准协议
                              ↕
  ┌─────────────────────────────────────────────────────────┐
  │  向内消费（Client 能力）                                  │
  │  McpClient 连外部 Server，把外部工具拉进来用              │
  │  GitHub Server / 数据库 Server / 自己的 Server 都能消费  │
  └─────────────────────────────────────────────────────────┘

这就是 MCP 的完整价值：双向标准化。
我们的应用既是"工具提供方"又是"工具消费方"。
```

### 1.2 整个学习路线的能力栈（1~7 阶段全景）

```text
第一阶段：大模型应用基础
  → 普通聊天 + 流式 + Prompt 工程
  能力：能调通大模型

第二阶段：多轮对话
  → 会话历史 + 上下文管理
  能力：模型有记忆

第三阶段：Tool Calling
  → 模型调本地工具（私有协议）
  能力：模型能"做事"

第四/五阶段：RAG
  → pgvector + Tika + 混合检索 + Rerank + 评测
  能力：模型能"查资料"

第六阶段：Agent 工作流
  → ReAct + 状态机 + 恢复 + 多工具编排
  能力：模型能"自主决策多步任务"

第七阶段：MCP ★
  → 工具标准化暴露 + 标准化消费
  能力：工具能"跨应用复用"

七个阶段串起来 = 一个完整的"AI 应用后端工程师"能力栈：
  能调模型 + 有记忆 + 能做事 + 能查资料 + 能自主决策 + 能标准化集成。
```

### 1.3 第七阶段在整个架构里的位置

```text
┌──────────────────────────────────────────────────────────────┐
│  外部 MCP 生态                                                │
│  Claude Desktop / Cursor / GitHub MCP Server / 其他 Server   │
└────────────┬─────────────────────────────────┬──────────────┘
             │ 标准协议                        │ 标准协议
             ▼                                 ▼
┌──────────────────────────┐    ┌──────────────────────────────┐
│  McpController (Server)  │    │  McpClient (Client)          │
│  暴露本地工具 ←──────────┤    ├──────────────────────────────┤
│                          │    │  McpRemoteTool (适配器)       │
│  ToolRegistry            │    │  ↓ 实现 AiTool                │
│   ├ GetCurrentTimeTool   │    │  → 喂给 AgentExecutor         │
│   ├ QueryUserByIdTool    │    │    （和本地工具一起用）       │
│   ├ KnowledgeQueryTool   │    └──────────────────────────────┘
│   └ ...                  │
│                          │
│  AgentExecutor (第六阶段) │  ← 既能用本地工具，也能用远程工具
│  RagChatService (第五阶段)│
└──────────────────────────┘
```

---

## 2. 知识图谱：第七阶段全部概念

### 2.1 概念关系图

```text
MCP（Model Context Protocol）
│
├── 解决的问题：M×N 集成 → M+N
│
├── 三个角色
│   ├── Host    宿主（装大模型的应用）
│   ├── Client  客户端（对接一个 Server）
│   └── Server  服务端（暴露能力）
│
├── 通信基础
│   ├── JSON-RPC 2.0
│   │   ├── Request     有 id 有 method
│   │   ├── Response    有 id 有 result/error
│   │   └── Notification 有 method 没 id
│   │
│   └── 传输方式
│       ├── stdio              本地（子进程通信）
│       └── Streamable HTTP    远程（当前标准）
│           ├── 单端点 POST /mcp
│           ├── Mcp-Session-Id 头管理会话
│           └── 响应可升级 SSE（可选）
│       （旧的 HTTP+SSE 已废弃）
│
├── 生命周期
│   ├── initialize（握手，拿 sessionId）
│   ├── notifications/initialized（正式交互）
│   ├── 正式交互（list/call 各种原语）
│   └── DELETE（销毁会话，可选）
│
├── 三大原语
│   ├── Tools（工具）
│   │   ├── tools/list  列工具
│   │   ├── tools/call  调工具
│   │   └── 模型主动调用，有参数
│   │
│   ├── Resources（资源）
│   │   ├── resources/list  列资源
│   │   ├── resources/read  读资源
│   │   └── 应用提供，纯读数据
│   │
│   └── Prompts（提示模板）
│       ├── prompts/list  列模板
│       ├── prompts/get   取模板
│       └── 服务端预定义，集中管理
│
├── 能力声明（capabilities）
│   initialize 时双方声明自己支持哪些原语
│
├── 错误模型（两个通道）
│   ├── 协议错误   → JSON-RPC error 字段（-32601/-32602/-32603）
│   └── 业务失败   → tools/call 响应 isError=true
│
└── 工程实现（本项目）
    ├── Server 侧
    │   ├── McpController    单端点 HTTP
    │   ├── McpServerService 协议逻辑
    │   ├── McpSession       会话
    │   └── 复用 ToolRegistry 不重写工具
    │
    └── Client 侧
        ├── McpClient         HTTP 客户端
        ├── McpRemoteTool     ★ 适配器（实现 AiTool）
        ├── McpToolManager    远程工具管理
        └── McpClientBootstrap 启动钩子
```

### 2.2 关键对比表

| 维度 | 第三阶段 Tool Calling | 第七阶段 MCP |
|------|---------------------|------------|
| 谁调用工具 | 自己后端的代码 | 任何 MCP 客户端 |
| 工具协议 | 私有（OpenAI schema） | 标准（JSON-RPC） |
| 工具位置 | 同进程 | 独立 Server |
| 能跨客户端 | ❌ | ✅ |
| 传输 | 进程内调用 | stdio / Streamable HTTP |
| 握手 | 不需要 | initialize 握手 |
| 工具发现 | 启动扫描 | tools/list 动态查询 |
| 解决的问题 | 模型怎么选工具 | 工具怎么标准化暴露 |

---

## 3. 简历项目描述（可直接用）

### 3.1 MCP 相关项目（第七阶段）

```text
项目：企业级 MCP（Model Context Protocol）工具服务
技术栈：Spring Boot 3 / Java 17 / JSON-RPC 2.0 / Streamable HTTP

描述：
  基于 MCP 2025-06-18 规范，纯手写实现双向 MCP 能力（不依赖 SDK），
  让 AI 工具能在任意 MCP 客户端（Claude Desktop / Cursor）间标准化复用。

核心工作：
  1. MCP Server（向外暴露）：
     单端点 Streamable HTTP 实现，支持完整生命周期
     （initialize → tools/list → tools/call → DELETE）。
     实现 Tools / Resources / Prompts 三大原语。
     Resources 读取做了路径穿越防护。

  2. MCP Client（向内消费）：
     纯手写 HTTP 客户端，连接多个外部 MCP Server，拉取并注册远程工具。
     应用关闭时优雅断开所有会话（@PreDestroy）。
     容错设计：单个 Server 故障不影响其他。

  3. ★ 适配器模式接入 Agent：
     设计 McpRemoteTool 适配器，让远程 MCP 工具实现本地 AiTool 接口，
     第六阶段的 Agent 零修改就能调用远程工具。

  4. 安全设计：
     MCP 不暴露动作型工具（远程客户端无人工确认环节，有安全风险）。
     Resources 读取做路径穿越防护。

亮点：
  - 纯手写实现，深入理解 JSON-RPC 协议和 Streamable HTTP 传输
  - 适配器模式实践：Agent 代码零修改接入 MCP（完美开闭原则）
  - 紧跟规范：采用 2025-06-18 当前标准（旧的 HTTP+SSE 已废弃）
```

### 3.2 整合简历（1~7 阶段一起写）

```text
项目：企业级 AI Agent 平台（Spring Boot）
技术栈：Spring Boot 3 / Java 17 / PostgreSQL + pgvector / MyBatis-Plus /
        Apache Tika / qwen 大模型 / MCP

核心模块：
  1. 大模型接入 + 流式输出（SSE）
  2. 多轮对话（会话历史 + 上下文管理）
  3. Tool Calling（5 个业务工具 + 审计日志 + 人工确认机制）
  4. 企业级 RAG（pgvector + Tika 解析 + 向量/BM25 混合检索 + RRF + Rerank + 评测）
  5. ReAct Agent（循环 + 5 状态机 + 失败恢复 + 上下文压缩 + 多工具编排）
  6. MCP 工具标准化（双向：Server 暴露 + Client 消费，适配器模式接入 Agent）
```

---

## 4. 面试高频题（第七阶段）

### 4.1 概念题

```text
Q1：MCP 是什么？解决什么问题？
A：MCP 是 Model Context Protocol，工具调用的标准协议。
   解决"M×N 集成问题"——每个客户端要调每个工具服务都得单独对接，
   MCP 把它降成 M+N（工具做一次 Server，客户端做一次 Client）。
   类比 USB 标准。

Q2：MCP 三个角色是什么？
A：Host（装大模型的应用）/ Client（对接一个 Server 的组件）/ Server（暴露能力的服务）。
   一个 Host 里有多个 Client，每个 Client 对接一个 Server。

Q3：MCP 和 Tool Calling 是什么关系？
A：不是替代，是分层。
   Tool Calling 解决"模型怎么选工具"（模型输出 tool_calls）。
   MCP 解决"工具怎么标准化暴露"（JSON-RPC + Streamable HTTP）。
   两者配合：MCP Client 拿工具列表 → 模型用 Tool Calling 选 → MCP Client 转发调用。

Q4：MCP 三大原语是什么？区别？
A：Tools（模型主动调用的动作，有参数）/ Resources（应用提供的只读资料）/ Prompts（服务端预定义模板）。
   判断标准：有计算逻辑用 Tools，纯读数据用 Resources，复用 prompt 用 Prompts。

Q5：MCP 的传输方式有哪些？
A：stdio（本地，子进程通信）和 Streamable HTTP（远程，当前标准）。
   旧的 HTTP+SSE 在 2025-03 被废弃，因为要维护常驻 SSE 连接，难扩展、难负载均衡。
   Streamable HTTP 用单端点 + Mcp-Session-Id 头管理会话，更简单可靠。
```

### 4.2 实现题

```text
Q6：你怎么实现的 MCP Server？
A：纯手写，不依赖 SDK。用 Spring @RestController 做单端点 /mcp，
   根据 JSON-RPC 的 method 字段 switch 分发到不同 handler。
   会话用 ConcurrentHashMap<sessionId, McpSession> 存内存。
   工具列表从已有的 ToolRegistry 读，零修改复用第三阶段的工具。

Q7：怎么处理协议错误和业务失败？
A：两个不同的错误通道：
   协议错误（unknown tool / 会话无效）→ JSON-RPC error 字段，标准错误码 -32601/-32602/-32603。
   业务失败（工具执行抛异常）→ tools/call 响应里 isError=true。
   不混用，客户端能区分"协议问题"和"工具本身失败"。

Q8：怎么让你的 Agent 用上外部 MCP 工具？
A：用适配器模式。写 McpRemoteTool 实现 AiTool 接口，
   但 execute() 内部委托给 McpClient.callTool 转发到远程。
   因为 Agent 只认 AiTool 接口，远程工具和本地工具对它来说一样，
   所以 Agent 代码零修改就能用远程工具。
   这是适配器模式的教科书级应用。

Q9：为什么不把远程工具自动注入 ToolRegistry？
A：ToolRegistry 是 Agent 的默认工具池。自动注入会让 Agent 隐式依赖外部服务，
   外部 Server 挂了 Agent 就崩。所以远程工具单独放 McpToolManager，
   要用的地方显式取。依赖关系显式可控。

Q10：MCP Server 怎么做安全？
A：① 不暴露动作型工具（远程客户端没人工确认环节，避免未授权执行）
   ② Resources 读取做路径穿越防护（只取文件名，丢弃路径前缀）
   ③ Streamable HTTP 要求校验 Origin 头防 DNS rebinding
   ④ 生产环境加鉴权（OAuth / API Key）
```

### 4.3 深度题（加分项）

```text
Q11：为什么 MCP 在 2025 年才火？
A：因为大模型能力上来了（能稳定做多步推理），工具调用场景爆发。
   但每个 AI 应用各自搞工具集成成本太高，MCP 把它标准化了。
   Anthropic 2024-11 推出 MCP，2025 年生态爆发（Cursor / Claude Desktop / 各大厂商跟进）。

Q12：MCP 和 Function Calling 的未来？
A：Function Calling 是模型能力（输出结构化调用指令），
   MCP 是工程标准（工具怎么暴露和发现）。
   两者会长期共存：模型用 Function Calling 决定调什么，
   MCP 负责把调用路由到正确的工具服务。
```

---

## 5. 第七阶段 vs 第三阶段终极对比（面试压轴）

```text
                  第三阶段 Tool Calling          第七阶段 MCP
─────────────────────────────────────────────────────────────────
本质              模型选工具的机制                工具标准化暴露的协议
谁主导            模型（输出 tool_calls）         协议（JSON-RPC 规范）
工具发现          启动时扫描 @Component          运行时 tools/list 动态查询
工具位置          同进程                         独立 Server（可能跨机器）
跨客户端          ❌                            ✅
握手              不需要                         initialize 协商版本+能力
结果格式          role=tool content 字符串       {content:[{type,text}], isError}
错误处理          抛异常                         JSON-RPC error / isError 双通道
生命周期          单次请求                       会话（initialize→交互→close）
─────────────────────────────────────────────────────────────────

一句话总结：
  第三阶段让模型"会调工具"，
  第七阶段让工具"能被所有人调"。
  两者叠加 = 真正的企业级 AI Agent 平台。
```

---

## 6. 下一步：第八阶段预告

```text
第八阶段：部署、监控与工程化
  把 Demo 变成可上线项目：
  - Docker 部署 Spring Boot + 向量库
  - 配置环境变量（敏感信息不进代码）
  - 日志文件滚动
  - 接口限流 + 请求超时
  - 模型调用异常处理
  - Prompt 版本管理
  - token 使用统计
  - 简单管理后台

这是把前 7 个阶段的能力"工程化"的阶段。
做完后项目可以在新机器上按文档启动，能定位常见问题。
```

---

## 7. 验收清单

### 7.1 第七阶段验收标准

```text
✅ 能讲清 MCP 是什么、解决什么问题（M×N → M+N）
✅ 能讲清三个角色（Host / Client / Server）
✅ 能讲清 JSON-RPC 三种消息（request / response / notification）
✅ 能讲清 Streamable HTTP vs 旧 SSE 的演进
✅ 能讲清三大原语（Tools / Resources / Prompts）区别
✅ 能讲清 MCP 和 Tool Calling 的关系（分层，不是替代）
✅ 能讲清适配器模式怎么让 Agent 零修改用远程工具
✅ 能讲清协议错误和业务失败的双通道错误模型
✅ 代码编译通过 + 测试通过
✅ 能用 MCP Inspector 联调验证
✅ 能写进简历（见第 3 节）
```

### 7.2 能力栈总结（1~7 阶段）

```text
学完 1~7 阶段，你具备了完整的"AI 应用后端工程师"能力栈：

  大模型接入（第一阶段）
  → 多轮对话（第二阶段）
  → Tool Calling（第三阶段）
  → RAG 基础（第四阶段）
  → 企业级 RAG（第五阶段）
  → Agent 工作流（第六阶段）
  → MCP 工具标准化（第七阶段）★

可以写进简历的核心项目：
  1. 企业级 RAG 知识库问答系统（第五阶段）
  2. ReAct Agent 工作流平台（第六阶段）
  3. MCP 工具服务（第七阶段）
  4. 业务流程自动化 Agent（第六阶段步骤 3：DB + RAG + Action 多工具编排）

下一步：第八阶段（工程化）→ 第九阶段（简历与面试）。
```

---

## 附：学习路径复盘建议

```text
第七阶段学完后，建议做这几件事巩固：

1. 跑一遍完整链路（最能巩固理解）：
   - 启动应用 → 看日志确认 MCP Client 连上自己的 Server
   - 用 MCP Inspector 连上 → 验证三大原语
   - 用 Apifox 调 /api/mcp/client/tools/.../call → 看"自连自"闭环

2. 对着源码过一遍核心类（面试前必做）：
   - McpController.handleMcp（method 分发）
   - McpServerService.handleCallTool（协议错误 vs 业务失败）
   - McpRemoteTool.execute（适配器委托）
   - McpToolManager.connectOne（连接 + 注册）

3. 试着自己改一个东西（检验理解）：
   - 加一个新的 MCP 工具（如 readFile），看 tools/list 是否自动出现
   - 加一个新的 Prompt 模板（如 sql-review）
   - 配置连第二个 Server（虚拟一个 url 看容错）

4. 用简历项目描述讲一遍（模拟面试）：
   - 对着第 3 节的简历文字，自己口头讲 3 分钟
   - 录下来听，看哪里讲不清楚
   - 不清楚的回看对应 step 文档
```

---

第七阶段学习完成。🎓
接下来：第八阶段（部署、监控与工程化）或第九阶段（简历与面试）。
