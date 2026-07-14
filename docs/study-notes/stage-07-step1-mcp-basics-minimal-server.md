# 第七阶段 步骤 1：MCP 协议基础 + 最小 Streamable HTTP Server

状态：✅ 已完工（McpController + McpServerService 全协议实现 + 编译测试双绿）
对应约定：LEARNING_PLAN_TREE.md 第 7 阶段 7.1 / 7.3
规范版本：MCP 2025-06-18（当前最新正式版本）

---

## 0. 当前位置与前置条件

### 0.1 本步骤在整条学习路线里的位置

```text
✅ 第一阶段：大模型应用基础
✅ 第二阶段：多轮对话
✅ 第三阶段：Tool Calling（5 个本地工具 + 审计 + 人工确认）
✅ 第四/五阶段：RAG（pgvector + Tika + 混合检索 + RRF + Rerank + 评测）
✅ 第六阶段：Agent 工作流（ReAct + 状态机 + 恢复 + 多工具编排）
⬇ 你在这里
✅ 第七阶段 步骤 1：MCP 协议基础 + 最小 Streamable HTTP Server ★ 第七阶段起步
⬇ 之后
✅ 第七阶段 步骤 2：三大原语（Tools + Resources + Prompts）+ Inspector 联调
✅ 第七阶段 步骤 4：MCP Client（我们的应用消费外部 Server 的工具）
✅ 第七阶段 步骤 5：第七阶段收官
⬜ 第八阶段：部署、监控与工程化
```

### 0.2 ★ 学完本步骤你能掌握什么（最重要）

```text
能力 1：讲清楚 MCP 是什么（核心面试点）
  能用一句话讲清 MCP 解决的"M×N 集成问题"，
  能讲清 Host / Client / Server 三个角色的分工。

能力 2：讲清楚 MCP 和第三阶段 Tool Calling 的关系
  Tool Calling = "模型 ↔ 自己的后端工具"（私有协议）
  MCP          = "模型/客户端 ↔ 任意工具服务"（标准协议）
  → MCP 把工具调用从"私有"升级成"标准化"。

能力 3：看懂 JSON-RPC 2.0 消息格式
  能区分 request / response / notification 三种消息。
  能看懂 initialize / tools/list / tools/call 的请求和响应结构。

能力 4：手写 MCP Server（Streamable HTTP）
  不依赖任何 MCP SDK，纯用 Spring @RestController 手写。
  跑通 initialize → initialized → tools/list → tools/call 完整链路。

能力 5：理解传输层演进（为什么旧 SSE 被废弃）
  能讲清楚 Streamable HTTP 和旧的 HTTP+SSE 的区别。
```

### 0.3 前置条件

```text
✅ 第六阶段全部完工（项目能正常启动，端口 8081）
✅ 第三阶段的工具还在（本步骤直接复用 ToolRegistry）
✅ mvn test 25 个全绿
```

### 0.4 本步骤要解决的核心问题

```text
问题：第三阶段做的工具只能被"自己的后端"调用，外部客户端用不了
  第三阶段我们做了 getCurrentTime / queryUserById 等 5 个工具，
  但它们是"私有协议"——只有我们自己的 ChatController 能调用。

  如果想让 Claude Desktop / Cursor / 别的团队写的 Agent 用这些工具，
  我们得给每个客户端单独写一套对接代码。N 个客户端 × M 个工具 = M×N 次对接。

MCP 解决的就是这个问题：
  把工具服务标准化成 MCP Server，
  任何支持 MCP 的客户端都能直接调用，不用为每个客户端单独对接。
  → M×N 变成 M+N（每个工具写一次 Server，每个客户端实现一次 Client）。

本步骤目标：手写 MCP Server（暴露 getCurrentTime），
            跑通 MCP 完整生命周期。
```

---

## 1. 概念层

### 1.1 30 秒能讲清的本质

```text
MCP（Model Context Protocol）= 工具调用领域的"USB 接口标准"

  没有 MCP 之前：
    每个客户端（Cursor / Claude Desktop / 自研 Agent）要调每个工具服务，
    都得单独写对接代码。客户端 N 个 × 工具服务 M 个 = N×M 套对接代码。

  有了 MCP 之后：
    工具服务统一做成 MCP Server，客户端统一实现 MCP Client。
    任何客户端能调任何 Server。N×M 变成 N+M。

  类比：USB 标准出来前，鼠标键盘打印机每种设备一种接口；
        USB 出来后，所有设备一个口。MCP 就是 AI 工具的 USB。

技术本质（三个关键词）：
  1. JSON-RPC 2.0  消息格式标准（请求/响应/通知）
  2. Streamable HTTP  传输方式标准（单端点 + 可选 SSE 流）
  3. 三大原语  Tools（工具）/ Resources（资源）/ Prompts（提示模板）
```

### 1.2 MCP 的三个角色（必须分清）

```text
Host（宿主）
  = 运行大模型的应用本身。例：Claude Desktop、Cursor、你的 AI 应用。
  = 决定"用哪些工具""把工具结果交给哪个模型"。
  = 一个 Host 里通常装着大模型 + 多个 MCP Client。

Client（客户端）
  = Host 里的"对接组件"，一个 Client 对接一个 MCP Server。
  = 负责 JSON-RPC 消息收发、会话管理。
  = Host 要接 N 个 Server，就有 N 个 Client 实例。

Server（服务端）★ 我们本步骤写的
  = 暴露能力的独立进程（本步骤是 Spring Boot 里的一个 Controller）。
  = 对外声明：我有这些 Tools / Resources / Prompts。
  = 收到 tools/call 请求时，真正执行业务逻辑。

一句话记忆：Host 里装模型，Client 负责连 Server，Server 暴露能力。
```

### 1.3 为什么需要 MCP（动机驱动）

```text
场景对比（没有 MCP 时）：
  你的团队做了一个"公司知识库查询"服务。
  想让 3 个客户端用上：
    - 自己的 ChatController（第三阶段 Tool Calling）→ 写一套
    - Claude Desktop                     → 按它的格式再写一套
    - Cursor                             → 按它的格式再写一套
  工具服务还是同一个，但对接代码写了 3 套。

场景（有了 MCP 之后）：
  把"公司知识库查询"做成一个 MCP Server。
    - Claude Desktop 支持 MCP → 直接连，零对接代码
    - Cursor 支持 MCP        → 直接连，零对接代码
    - 自己的 Agent 支持 MCP   → 直接连，零对接代码
  M+N：1 个 Server + 3 个 Client，没有重复对接。

这就是 MCP 的核心价值：标准化让"工具复用"成为可能。
```

### 1.4 MCP 和第三阶段 Tool Calling 的关系（★ 面试高频）

```text
                第三阶段 Tool Calling          第七阶段 MCP
谁调用工具       自己后端的代码                 任何 MCP 客户端
工具协议        私有（OpenAI tools schema）   标准（MCP JSON-RPC）
工具在哪        同一个进程内（ToolRegistry）   独立的 MCP Server 进程
能跨客户端吗    ❌ 不能                       ✅ 能
传输方式        进程内方法调用                 stdio 或 Streamable HTTP

关系（不是替代，是分层）：
  MCP 是"工具的标准化暴露协议"。
  Tool Calling 是"模型决定调哪个工具的机制"。
  一个完整的 AI 应用可以是：
    Host（含模型 + MCP Client）
      → MCP Client 连多个 MCP Server 拿工具列表
      → 模型用 Tool Calling 机制决定调哪个
      → MCP Client 把调用请求发给对应的 MCP Server
      → Server 执行后返回结果，再喂回模型

  所以：Tool Calling 解决"模型怎么选工具"，MCP 解决"工具怎么标准化暴露"。
       两者配合，不是二选一。
```

### 1.5 JSON-RPC 2.0 消息格式（看懂消息的前提）

```text
JSON-RPC 2.0 只有三种消息：

① Request（请求，要回应）
{
  "jsonrpc": "2.0",
  "id": 1,                    ← 必须有 id（数字或字符串）
  "method": "tools/list",     ← 要调什么方法
  "params": { ... }           ← 参数（可选）
}

② Response（响应，对应某个 Request）
成功：
{
  "jsonrpc": "2.0",
  "id": 1,                    ← 和请求的 id 一致
  "result": { ... }
}
失败：
{
  "jsonrpc": "2.0",
  "id": 1,
  "error": { "code": -32601, "message": "Method not found" }
}

③ Notification（通知，不需要回应）
{
  "jsonrpc": "2.0",
  "method": "notifications/initialized"   ← 注意：没有 id！
}

判断技巧：
  有 id 有 method        → Request
  有 id 有 result/error  → Response
  有 method 没 id        → Notification
```

### 1.6 JSON-RPC 标准错误码（规范定义）

```text
我们在 McpController 里用到这些标准码：

  -32600  Invalid Request     不是合法的 JSON-RPC 请求
  -32601  Method not found    方法不存在（我们没实现这个 method）
  -32602  Invalid params      参数无效（如会话过期、缺少必填参数）
  -32603  Internal error      服务端内部错误（未预期的异常）

注意区分"协议错误"和"业务失败"（重要）：
  协议错误（unknown tool / 会话无效）→ JSON-RPC error 字段
  业务失败（工具执行抛异常）        → tools/call 响应里 isError=true
  这两个是不同的错误通道，不能混。
```

### 1.7 传输层演进：为什么旧 SSE 被废弃（★ 易踩坑）

```text
MCP 传输方式历史：

2024-11-05（最早公开版本）：
  - stdio（本地）
  - HTTP+SSE（远程）：双端点
      GET /sse        → 建立常驻 SSE 连接，服务器通过它推消息
      POST /messages  → 客户端发请求
    问题：
      ① 必须维护一条常驻 SSE 连接，连接断了整个会话废掉
      ② 两个端点 + 状态绑定连接 → 实现复杂、难扩展、难负载均衡
      ③ 安全模型复杂（两个端点的鉴权要同步）

2025-03-26（重大变更）：
  引入 Streamable HTTP，HTTP+SSE 标记为 deprecated。

2025-06-18（当前正式版，本步骤采用）：
  - stdio（本地）
  - Streamable HTTP（远程）：单端点
      POST /mcp        → 客户端发 JSON-RPC 消息
                          服务器可以直接返回 application/json
                          也可以升级成 text/event-stream（SSE）流式回传
      GET  /mcp        → 可选，服务器主动推消息时用
      DELETE /mcp      → 可选，客户端结束会话

Streamable HTTP 的关键改进：
  ① 单端点：所有交互走 /mcp，不用维护两条连接
  ② 无状态优先：简单请求直接返回 JSON，不强制 SSE
  ③ 会话用 Mcp-Session-Id 头管理，不再绑定物理连接
  ④ 可扩展：需要流式时才升级 SSE

学习建议：
  本步骤只学 Streamable HTTP，不学旧 SSE（已废弃）。
  面试被问"SSE 版本"时：说明是历史版本，强调当前用 Streamable HTTP。
```

### 1.8 MCP 生命周期（一次会话的完整流程）

```text
一次完整的 MCP 会话：

  客户端                                    服务端
    │                                         │
    │  ① initialize request                   │
    │  (我要用 2025-06-18 版，我有这些能力)    │
    │ ───────────────────────────────────────► │
    │                                         │
    │  ② initialize response                  │
    │  (我支持这个版本，我提供 tools 能力)     │
    │  + Mcp-Session-Id 头（分配会话 ID）      │
    │ ◄────────────────────────────────────── │
    │                                         │
    │  ③ notifications/initialized            │
    │  (我准备好了，开始正式交互)              │
    │ ───────────────────────────────────────► │
    │                                         │
    │ ============ 正式交互阶段 ============    │
    │                                         │
    │  ④ tools/list request                   │
    │ ───────────────────────────────────────► │
    │  ⑤ tools/list response                  │
    │ ◄────────────────────────────────────── │
    │                                         │
    │  ⑥ tools/call request                   │
    │ ───────────────────────────────────────► │
    │  ⑦ tools/call response                  │
    │ ◄────────────────────────────────────── │
    │                                         │
    │ ============ 结束阶段 ============        │
    │  ⑧ DELETE /mcp                          │
    │ ───────────────────────────────────────► │

三个阶段：
  初始化（①②③）：版本协商 + 能力声明 + 拿会话 ID
  交互（④⑤⑥⑦）：实际用 tools/list 和 tools/call
  关闭（⑧）：删除会话（可选，连接断了会话也会过期）
```

---

## 2. 设计层

### 2.1 整体架构图

```text
┌──────────────────────────────────────────────────────────────┐
│  MCP 客户端（任意支持 MCP 的应用）                              │
│  - MCP Inspector（官方调试工具，浏览器里用）                    │
│  - Claude Desktop                                            │
│  - Cursor                                                    │
│  - 我们自己 step4 的 McpClient                                │
└──────────────────────────┬───────────────────────────────────┘
                           │
                           │  Streamable HTTP（POST /mcp）
                           │  JSON-RPC 2.0 消息
                           │  Mcp-Session-Id 头
                           ▼
┌──────────────────────────────────────────────────────────────┐
│  我们的 Spring Boot 应用（localhost:8081）                     │
│                                                              │
│  ┌────────────────────────────────────────────────────────┐  │
│  │  McpController（新增）★                                │  │
│  │  POST /mcp  ← 单端点，处理所有 JSON-RPC 消息            │  │
│  │  - 解析 method 分发                                    │  │
│  │  - 管理会话头                                          │  │
│  └────────────────────┬───────────────────────────────────┘  │
│                       │                                      │
│                       ▼                                      │
│  ┌────────────────────────────────────────────────────────┐  │
│  │  McpServerService（新增）★                              │  │
│  │  - handleInitialize()  协商版本 + 声明能力              │  │
│  │  - handleListTools()   返回工具列表                     │  │
│  │  - handleCallTool()    分发到具体工具执行               │  │
│  └────────────────────┬───────────────────────────────────┘  │
│                       │                                      │
│                       ▼ 复用                                 │
│  ┌────────────────────────────────────────────────────────┐  │
│  │  已有工具（第三阶段，零修改复用）                        │  │
│  │  ToolRegistry → GetCurrentTimeTool 等                   │  │
│  └────────────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────┘
```

### 2.2 设计原则

```text
原则 1：纯手写，不依赖 MCP SDK
  目的：彻底理解协议，不被 SDK 的抽象绕晕。
  代价：要自己处理 JSON-RPC 解析、会话管理。
  收益：面试时能讲清每一行，不被 SDK 黑盒卡住。

原则 2：单端点（/mcp）处理所有方法
  完全遵循 Streamable HTTP 规范：一个 URL，POST 所有消息。
  根据 body 里的 method 字段分发到不同的 handler。

原则 3：会话用内存 Map 管理（学习阶段）
  initialize 时生成 Mcp-Session-Id，存内存 Map。
  后续请求校验这个 ID 是否存在。
  企业级可以改成 Redis 存储。

原则 4：复用第三阶段的工具，不重写
  MCP 工具的"业务逻辑"和第三阶段的 AiTool.execute 完全一样。
  MCP 这一层只是"协议适配层"，把 JSON-RPC 翻译成工具调用。

原则 5：本步骤只做同步响应（application/json）
  不上 SSE 流式（tools/call 是同步操作，不需要流）。
```

### 2.3 类清单（step1）

```text
【新增】
  config/McpProperties.java        MCP 配置（端点/协议版本/服务端元信息）
  mcp/McpSession.java              会话实体（id + 元信息）
  mcp/McpToolDefinition.java       工具定义 DTO
  service/McpServerService.java    协议核心逻辑（initialize/list/call）
  controller/McpController.java    单端点 HTTP 入口

【修改】
  application.yml                  加 mcp 配置块

【不动】
  tool/GetCurrentTimeTool.java     业务逻辑零修改
  tool/ToolRegistry.java           零修改
  其他所有第三/四/五/六阶段代码
```

### 2.4 关键设计决策

```text
决策 1：McpController 用 @RestController，不新建独立应用
  MCP Server 和现有 Chat 应用共用一个 Spring Boot 进程（端口 8081）。
  理由：学习阶段简单，不用起两个服务，复用所有现有 Bean。

决策 2：会话 ID 用 UUID
  规范要求：会话 ID 要"全局唯一且密码学安全"，UUID 满足。
  存内存 ConcurrentHashMap<sessionId, McpSession>。

决策 3：不做 SSE 流式，所有响应直接 application/json
  本步骤的工具调用都是同步的，结果立即可得。
  SSE 流式是规范的可选特性，学习阶段先不上，避免复杂度。

决策 4：协议版本固定 2025-06-18
  客户端发的版本不一致也能握手，服务端返回自己支持的版本。
```

---

## 3. 代码层

> 代码已经全部实现并编译通过（mvn compile BUILD SUCCESS）。
> 这里逐个文件讲解"为什么这么写"。建议对照源码读。

### 3.1 application.yml：MCP 配置

```yaml
mcp:
  endpoint: /mcp                          # 单端点路径
  protocol-version: "2025-06-18"          # 协议版本（字符串，要加引号）
  server-name: "ai-agent-learning-mcp-server"
  server-version: "1.0.0"
  resource-dir: ./data/mcp-resources      # 步骤 2 Resources 用
```

对应配置类 `McpProperties.java`（用 @ConfigurationProperties，和项目其他配置类同风格）。

### 3.2 McpSession.java：会话实体

```text
职责：记录一个会话的状态（id + 创建时间 + 协议版本 + 客户端名）。
设计：纯数据容器，不含业务逻辑。创建/销毁由 McpServerService 管理。
ID：UUID.randomUUID()，满足规范"全局唯一且密码学安全"。
```

### 3.3 McpToolDefinition.java：工具定义 DTO

```text
record，对应 tools/list 响应里的单个 tool 对象。
字段：name / description / inputSchema。

注意：MCP 用 "inputSchema"，OpenAI Tool Calling 用 "parameters"。
这是协议适配层要做字段名转换的地方（在 McpServerService.buildToolDefinitions 里转换）。
```

### 3.4 McpServerService.java：协议核心（重点）

这个类是整个 MCP Server 的大脑。它有 5 个核心方法：

```text
handleInitialize(params)       → 协商版本 + 创建会话 + 声明能力
handleInitialized(sessionId)   → 记录会话进入正式交互
validateSession(sessionId)     → 校验会话存在（tools/list/call 前必调）
handleListTools()              → 返回所有查询型工具
handleCallTool(params)         → 执行具体工具
```

**handleInitialize 关键点**（对照源码注释读）：
- 读客户端协议版本，不一致也握手（返回我们自己的）
- 创建会话，存内存 Map
- 声明能力（capabilities）：tools + resources + prompts（步骤 2 全开）

**handleCallTool 关键点**：
- 区分"协议错误"和"业务失败"：
  - 工具不存在 / 动作型工具 → 抛异常 → Controller 返回 JSON-RPC error
  - 工具执行抛异常 → 返回 `isError=true`（不是 error 字段）
- 结果包成 MCP content 格式：`{content: [{type:text, text:...}], isError:false}`

**buildToolDefinitions 关键点**（安全设计）：
- 遍历 ToolRegistry 所有工具
- **过滤掉动作型工具**（isActionTool=true）
- 原因：MCP 客户端通常是远程 AI 应用，没有人工确认环节，
  暴露动作型工具（如 sendNotification）会有未授权执行风险

### 3.5 McpController.java：单端点入口（重点）

这是 Streamable HTTP 的"传输层"实现。

**核心方法 `handleMcp`**：
```text
@PostMapping("${mcp.endpoint:/mcp}")
public ResponseEntity<JsonNode> handleMcp(@RequestBody JsonNode body, @RequestHeader Mcp-Session-Id)
```

分发逻辑（switch on method）：
```text
initialize               → handleInitialize + 设 Mcp-Session-Id 响应头
notifications/initialized → handleInitialized + 返回 202 Accepted（无 body）
tools/list               → 校验会话 + handleListTools
tools/call               → 校验会话 + handleCallTool
resources/*              → 步骤 2（见 step2 文档）
prompts/*                → 步骤 2（见 step2 文档）
ping                     → 返回空 result（心跳）
default                  → JSON-RPC error -32601 Method not found
```

**为什么 notifications/* 单独处理**：
- 通知没有 id，规范要求返回 202 Accepted + 空 body（不是 JSON-RPC response）
- 错误地给它构造 response 会让客户端困惑

**异常 → JSON-RPC error 的映射**：
```text
IllegalArgumentException → code -32602 Invalid params
其他 Exception           → code -32603 Internal error
```

### 3.6 编译验证（已通过）

```text
命令：mvn compile
结果：BUILD SUCCESS（133 个源文件）
全量测试：mvn test
  Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
  → 新代码未破坏任何既有功能
```

---

## 4. 验证层

> 用 Apifox 手动调（最直观，能看完整 JSON-RPC 消息）。
> step2 文档会教你用 MCP Inspector 图形化联调。

### 4.1 验证用例（3 个核心场景）

| # | 用例 | 验证点 |
|---|------|--------|
| A | initialize 握手 | 拿到 Mcp-Session-Id + serverInfo |
| B | tools/list 列工具 | 返回 getCurrentTime 等工具定义 |
| C | tools/call 调用工具 | 返回当前时间 |

### 4.2 用例 A：initialize 握手

```text
POST http://localhost:8081/mcp
Headers:
  Content-Type: application/json
  Accept: application/json, text/event-stream
Body:
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "initialize",
  "params": {
    "protocolVersion": "2025-06-18",
    "capabilities": {},
    "clientInfo": { "name": "manual-test", "version": "1.0.0" }
  }
}

预期响应：
状态码：200
响应头：Mcp-Session-Id: <一段 UUID>   ★ 记住它，后面用例要带上
响应体：
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "protocolVersion": "2025-06-18",
    "capabilities": { "tools": {...}, "resources": {...}, "prompts": {...} },
    "serverInfo": { "name": "ai-agent-learning-mcp-server", "version": "1.0.0" }
  }
}

判断通过：
  ✅ 响应头有 Mcp-Session-Id
  ✅ result.protocolVersion = "2025-06-18"
```

### 4.3 用例 B：tools/list

```text
POST http://localhost:8081/mcp
Headers:
  Content-Type: application/json
  Accept: application/json, text/event-stream
  Mcp-Session-Id: <用例 A 拿到的 sessionId>
Body:
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/list",
  "params": {}
}

预期响应：
{
  "jsonrpc": "2.0",
  "id": 2,
  "result": {
    "tools": [
      { "name": "getCurrentTime", "description": "...", "inputSchema": {...} },
      { "name": "queryUserById", "description": "...", "inputSchema": {...} },
      ...
    ]
  }
}

判断通过：
  ✅ tools 数组里有 getCurrentTime（无 sendNotification，动作型被过滤）
  ✅ 不带 Mcp-Session-Id 会返回 error（会话校验生效）
```

### 4.4 用例 C：tools/call

```text
POST http://localhost:8081/mcp
Headers: 同上（带 Mcp-Session-Id）
Body:
{
  "jsonrpc": "2.0",
  "id": 3,
  "method": "tools/call",
  "params": { "name": "getCurrentTime", "arguments": {} }
}

预期响应：
{
  "jsonrpc": "2.0",
  "id": 3,
  "result": {
    "content": [ { "type": "text", "text": "{\"timezone\":...,\"currentTime\":...}" } ],
    "isError": false
  }
}

判断通过：
  ✅ content[0].type = "text"
  ✅ isError = false
```

---

## 5. 踩坑层

### 5.1 坑 1：会话 ID 没透传，第二次请求就失败

```text
症状：initialize 成功，但 tools/list 报"无效或已过期的 Mcp-Session-Id"
原因：initialize 响应的 Mcp-Session-Id 头被忽略了，第二次请求没带上。
修复：Apifox 里要把响应头的 Mcp-Session-Id 复制到后续请求的请求头。
日志关键字：McpServerService "无效或已过期的 Mcp-Session-Id"
```

### 5.2 坑 2：JSON-RPC 响应缺 jsonrpc 字段

```text
症状：客户端报"invalid JSON-RPC response"
原因：规范要求每个响应必须带 "jsonrpc": "2.0"。
修复：buildSuccessResponse / buildErrorResponse 里都加 "jsonrpc": "2.0"。
（本项目代码已加）
```

### 5.3 坑 3：notification 当 request 处理

```text
症状：客户端发了 notifications/initialized，服务端返回带 id 的响应
原因：通知没 id，规范要求返回 202 Accepted + 空 body。
修复：Controller 里 notifications/* 分支返回 ResponseEntity.accepted().build()。
```

### 5.4 坑 4：用了旧的 HTTP+SSE 双端点设计

```text
症状：按网上老教程写了 GET /sse + POST /messages，客户端连不上
原因：那是 2024-11-05 旧规范，2025-03 起已废弃。
修复：按本步骤用单端点 /mcp + POST。
```

### 5.5 坑 5：tools/call 的 content 格式不对

```text
症状：客户端拿到结果但模型读不到
原因：MCP 工具结果有固定结构 { content: [{type,text}], isError }，
      直接返回纯字符串客户端不认。
修复：handleCallTool 里严格按 { content: [...], isError: false } 包。
```

### 5.6 坑 6：把动作型工具暴露给 MCP 客户端

```text
症状：sendNotification 通过 MCP 被远程调用，直接发通知（绕过人工确认）
原因：tools/list 没过滤动作型工具。
修复：buildToolDefinitions 里过滤 isActionTool=true 的工具。
（本项目代码已过滤）
```

---

## 6. 边界测试层（约定 2 的工具上线闸门）

### 6.1 测试矩阵（建议补的测试）

| # | 场景类别 | 测试方法名 | 验证点 |
|---|---------|-----------|--------|
| 1 | 非法参数 | `shouldRejectCallToolWithUnknownName` | 不存在工具 → JSON-RPC error |
| 2 | 非法参数 | `shouldRejectRequestWithoutSessionId` | 没 Mcp-Session-Id → error |
| 3 | 依赖不可用 | `shouldReturnIsErrorWhenToolThrows` | 工具抛异常 → isError=true |
| 4 | 权限/越权 | `shouldNotExposeActionTools` | sendNotification 不在列表里 |
| 5 | 正常路径 | `shouldCompleteFullHandshakeAndCall` | initialize→list→call 全链路 |
| 6 | 重复调用 | `shouldHandleMultipleListInSameSession` | 同会话连续 list |

### 6.2 测试要点

```text
用 MockMvc 打 McpController，不用起真客户端。
最关键的是用例 5（完整链路）：
  1. POST initialize → 拿 sessionId
  2. POST tools/list（带 sessionId）→ 断言含 getCurrentTime
  3. POST tools/call（带 sessionId）→ 断言 content[0].text 非空
  4. DELETE /mcp → 会话销毁
```

---

## 7. 验收清单 + 下一步预告

### 7.1 本步骤交付物清单

```text
【新增】
  - config/McpProperties.java
  - mcp/McpSession.java
  - mcp/McpToolDefinition.java
  - service/McpServerService.java
  - controller/McpController.java

【修改】
  - application.yml（加 mcp 配置块）

【不动】
  - ToolRegistry / AiTool / GetCurrentTimeTool（零修改复用）
  - 所有第三/四/五/六阶段代码
```

### 7.2 复用检查

```text
- 第三阶段的 ToolRegistry 业务逻辑零修改
- MCP 这一层是"纯协议适配"，不引入任何新业务逻辑
  → 这就是"协议标准化"的威力：业务代码不动，换个壳就能跨客户端复用
```

### 7.3 下一步预告（步骤 2）

```text
第七阶段 步骤 2：三大原语 + Inspector 联调
  - Resources 原语：暴露文件资源（resources/list + resources/read）
  - Prompts 原语：预置提示模板（prompts/list + prompts/get）
  - 用 MCP Inspector 图形化联调验证全部原语
  注：代码已在 step1 一次性实现（McpServerService 里都有），
       step2 重点是"理解三大原语 + 学会用 Inspector 联调"
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. MCP 是什么（一句话：AI 工具的 USB 标准接口，解决 M×N 集成问题）
2. MCP 三个角色（Host 装模型 / Client 连 Server / Server 暴露能力）
3. MCP 和 Tool Calling 的关系（前者是暴露协议，后者是选工具机制，配合使用）
4. JSON-RPC 2.0 的三种消息（request / response / notification）
5. JSON-RPC 错误码（-32601/-32602/-32603）+ 协议错误 vs 业务失败
6. Streamable HTTP vs 旧 HTTP+SSE（单端点 / 无状态优先 / 会话用头管理）
7. MCP 生命周期（initialize → initialized → 交互 → DELETE）
8. tools/call 结果结构（content 数组 + isError）
9. 为什么纯手写不依赖 SDK（彻底理解协议）
10. 为什么 MCP 不暴露动作型工具（远程客户端没人工确认环节，有安全风险）
```

---

学习完成。下一步：读 step2 文档，理解三大原语并用 MCP Inspector 联调验证。
