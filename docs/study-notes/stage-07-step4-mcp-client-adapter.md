# 第七阶段 步骤 4：MCP Client + 适配器模式

状态：✅ 已完工（McpClient + McpRemoteTool + McpToolManager + 演示Controller + 编译测试双绿）
对应约定：LEARNING_PLAN_TREE.md 第 7 阶段 7.5
前置：step1/2 已完工（我们自己的 MCP Server 能在 localhost:8081/mcp 跑起来）

---

## 0. 当前位置与前置条件

### 0.1 本步骤在整条学习路线里的位置

```text
✅ 第七阶段 步骤 1：MCP 协议基础 + 最小 Streamable HTTP Server
✅ 第七阶段 步骤 2：三大原语 + Inspector 联调
⬇ 你在这里
✅ 第七阶段 步骤 4：MCP Client + 适配器模式 ★ 本步骤（最精髓）
⬇ 之后
✅ 第七阶段 步骤 5：第七阶段收官
```

### 0.2 ★ 学完本步骤你能掌握什么

```text
能力 1：理解 Host / Client 角色互换
  step1/2 我们是 Server（暴露工具）。
  step4 我们是 Client（消费别人的工具）。
  能讲清"同一套代码既能当 Server 又能当 Client"。

能力 2：实现 MCP Client（McpClient）
  纯手写 HTTP 客户端，走完整 MCP 生命周期：
  initialize → initialized → tools/list → tools/call → close。

能力 3：★ 适配器模式（McpRemoteTool）——本步骤灵魂
  把"远程 MCP 工具"包装成"本地 AiTool"。
  让 Agent 不改一行代码就能用远程工具。
  能讲清为什么这是"适配器模式"的教科书级应用。

能力 4：远程工具管理（McpToolManager）
  启动时自动连所有配置的 Server，拉工具注册。
  应用关闭时优雅断开。
  容错：单个 Server 挂了不影响其他。

能力 5："自连自"验证
  配置连接自己 step1 写的 Server，验证闭环。
  这是最省事的联调方式（不用起外部服务）。
```

### 0.3 前置条件

```text
✅ step1/2 已完工（Server 能跑）
✅ 项目能启动（端口 8081）
✅ application.yml 的 mcp.client.servers 配了 local-server 指向 localhost:8081/mcp
✅ mvn test 25 个全绿
```

### 0.4 本步骤要解决的核心问题

```text
问题：我们的 Agent 想用"别人的 MCP Server"提供的工具，怎么办？

场景举例：
  - 想用 GitHub 的 MCP Server（官方提供），让 Agent 能查 issue / 创建 PR
  - 想用数据库 MCP Server（别人写的），让 Agent 能查任意数据库
  - 想用自己的 Server（step1 写的），让 Agent 用上自己暴露的工具

挑战：
  Agent（第六阶段的 AgentExecutor）只认 AiTool 接口，
  它不知道"远程 MCP 工具"这种东西。
  如果为远程工具单独写一套调用逻辑，Agent 代码要大改。

解决（适配器模式）：
  写一个 McpRemoteTool，实现 AiTool 接口，
  但 execute() 内部把调用转发给远程 MCP Server。
  对 Agent 来说，远程工具和本地工具长得一模一样。
  → Agent 零修改就能用远程工具。
```

---

## 1. 概念层

### 1.1 角色互换：从 Server 到 Client

```text
step1/2：我们是 MCP Server
  我们的 Spring Boot 应用 ← 暴露工具 ← 别人来调
  McpController 接收 JSON-RPC 请求

step4：我们是 MCP Client（新增能力）
  我们的 Spring Boot 应用 → 调用工具 → 去连别人的 Server
  McpClient 发送 JSON-RPC 请求

一个应用可以同时是 Server 和 Client（本项目就是这样）：
  - McpController：作为 Server 暴露工具（step1/2）
  - McpClient：作为 Client 消费工具（step4）
  两者互不干扰，共用一个 Spring Boot 进程。

这就是 MCP 的对称性：协议对两端是平等的。
```

### 1.2 ★ 适配器模式（本步骤灵魂，必须理解）

```text
问题：Agent 只认 AiTool 接口，远程工具不是 AiTool。

解决方案：写一个适配器（Adapter），让远程工具"看起来像" AiTool。

  ┌─────────────────────────────────────────────────────┐
  │  Agent / ToolRegistry                              │
  │  只认 AiTool 接口                                  │
  │  ↓                                                  │
  │  ┌──────────────────┐    ┌──────────────────────┐ │
  │  │ GetCurrentTimeTool│    │ McpRemoteTool (新)   │ │
  │  │ （本地工具）      │    │ （适配器）           │ │
  │  │ 实现 AiTool       │    │ 实现 AiTool          │ │
  │  │ execute() {       │    │ execute() {          │ │
  │  │   本地 Java 代码  │    │   ← 委托给远程 →     │ │
  │  │ }                 │    │   mcpClient.callTool │ │
  │  └──────────────────┘    └──────────┬───────────┘ │
  └─────────────────────────────────────┼─────────────┘
                                         │ HTTP
                                         ▼
                              ┌─────────────────────┐
                              │ 远程 MCP Server     │
                              │ （别人的工具）      │
                              └─────────────────────┘

适配器做了什么：
  McpRemoteTool 实现 AiTool 接口的 4 个方法：
    name()            → 返回从远程 tools/list 拿来的工具名
    description()     → 返回从远程拿来的描述
    parametersSchema()→ 返回从远程拿来的 inputSchema
    execute()         → ★ 不执行本地代码，而是调 mcpClient.callTool 转发

适配器模式的价值（教科书级）：
  Agent 完全感知不到"这个工具在远程"。
  对 Agent 来说，本地工具和远程工具调用方式一模一样。
  → 工具的"位置"对调用方透明。
  → 这就是 MCP"标准化"的终极价值。

类比（USB 转接头）：
  你的笔记本只有 USB-C 口（AiTool 接口）。
  但你想用 USB-A 设备（远程工具）。
  USB-C 转 USB-A 的转接头 = McpRemoteTool。
  插上转接头后，USB-A 设备就能用了，笔记本不用改。
```

### 1.3 远程工具为什么不自动注册到 ToolRegistry

```text
重要设计决策：

  McpToolManager 拉来的远程工具，放在它自己的 Map 里，
  不自动注入到 ToolRegistry。

为什么？
  ToolRegistry 是 Agent 的"默认工具池"。
  如果自动注入远程工具：
    ① Agent 在不知情的情况下依赖外部服务
    ② 外部 Server 挂了 → Agent 调用就崩
    ③ 启动慢（要等所有 Server 连上）

正确做法（本项目采用）：
  远程工具单独放 McpToolManager。
  想用的地方（演示 Controller / 自定义 Agent）显式取。
  → Agent 的依赖关系显式可控。

如果要 Agent 正式接入远程工具怎么办？
  把 McpToolManager.getRemoteTools() 的结果，
  手动加进 AgentExecutor 的工具列表（见 step4 后半段）。
```

---

## 2. 设计层

### 2.1 整体架构图

```text
┌──────────────────────────────────────────────────────────────┐
│  我们的 Spring Boot 应用                                       │
│                                                              │
│  ┌────────────────────────────────────────────────────────┐  │
│  │  作为 MCP Server（step1/2）                              │  │
│  │  McpController ← 暴露本地工具                            │  │
│  └────────────────────────────────────────────────────────┘  │
│                                                              │
│  ┌────────────────────────────────────────────────────────┐  │
│  │  作为 MCP Client（step4）★                              │  │
│  │                                                        │  │
│  │  McpClientBootstrap（启动钩子）                          │  │
│  │       │ 调 connectAll()                                 │  │
│  │       ▼                                                │  │
│  │  McpToolManager（远程工具管理）                          │  │
│  │       │ 对每个配置的 Server                              │  │
│  │       ▼                                                │  │
│  │  McpClient × N（一个 Server 一个）                       │  │
│  │       │ initialize + tools/list                         │  │
│  │       ▼                                                │  │
│  │  McpRemoteTool × N（每个远程工具一个适配器）             │  │
│  │       │ 实现 AiTool 接口                                │  │
│  │       ▼                                                │  │
│  │  演示 Controller / 可选：注入 AgentExecutor             │  │
│  └────────────────────────────────────────────────────────┘  │
│                                                              │
│  McpClientDemoController（演示接口）                          │
│    GET  /api/mcp/client/tools           列远程工具            │
│    POST /api/mcp/client/tools/{s}/{t}/call  调远程工具        │
└──────────────────────────────────────────────────────────────┘
         │ HTTP
         ▼
   外部 MCP Server（自己的或别人的）
```

### 2.2 类清单（step4 新增）

```text
【新增】
  config/McpRemoteServerProperties.java   远程 Server 列表配置
  mcp/McpClient.java                      HTTP 客户端（发 JSON-RPC）
  mcp/McpRemoteTool.java                  ★ 适配器（实现 AiTool）
  mcp/McpToolManager.java                 远程工具管理（连接/注册/断开）
  mcp/McpClientBootstrap.java             启动钩子
  controller/McpClientDemoController.java 演示接口

【修改】
  application.yml   加 mcp.client.servers 配置块
```

### 2.3 关键设计决策

```text
决策 1：McpClient 不是 Spring 单例
  一个远程 Server 对应一个 McpClient 实例。
  所以 McpClient 不加 @Component，由 McpToolManager 手动 new。
  但构造时要传 Spring 注入的 ObjectMapper / RestClient.Builder。

决策 2：连接时机用 ApplicationRunner
  应用完全启动后才连（@PostConstruct 太早，RestClient 可能没就绪）。
  McpClientBootstrap implements ApplicationRunner。

决策 3：远程工具 key 用 "serverName:toolName"
  避免跨 Server 同名工具冲突。
  调用时要传完整 key。

决策 4：容错——单个 Server 挂了不影响其他
  connectOne 用 try-catch 包住。
  连不上的 Server 记日志跳过，不抛异常阻止应用启动。

决策 5：关闭时优雅断开（@PreDestroy）
  McpToolManager 加 @PreDestroy，对所有 McpClient 调 close()。
  发 DELETE /mcp 通知 Server 销毁会话。

决策 6：McpRemoteTool 默认 isActionTool=false
  远程工具的副作用不可控（我们不知道远端会做什么）。
  学习阶段统一按查询型处理，避免风险。
```

---

## 3. 代码层

> 代码已全部实现并编译通过。对照源码读。

### 3.1 McpRemoteServerProperties.java：远程 Server 配置

```yaml
mcp:
  client:
    servers:
      - name: local-server                          # 本地标识名
        url: http://127.0.0.1:${server.port}/mcp    # 指向自己的 Server
        enabled: true
```

**"自连自"演示**：配置连自己的 Server，这样不用起外部服务就能验证 Client 能力。
要连别的 Server（如 GitHub MCP Server），加一个新的配置项即可。

### 3.2 McpClient.java：HTTP 客户端（重点）

这个类是 Client 侧的核心，发 JSON-RPC 请求。

**核心方法**：
```text
initialize()          握手（initialize + notifications/initialized）
listTools()           拉工具列表
callTool(name, args)  调用远程工具
close()               销毁会话
```

**握手流程（对照源码）**：
```text
1. POST initialize → 从响应头拿 Mcp-Session-Id，存到 this.sessionId
2. POST notifications/initialized → 进入正式交互
3. 标记 initialized=true
```

**sendRequest 关键点**（用 exchange 拿响应头）：
```text
普通 RestClient.post().retrieve() 拿不到响应头。
initialize 时要从响应头读 Mcp-Session-Id，所以用 exchange：
  spec.body(requestBody).exchange((req, res) -> {
      String sid = res.getHeaders().getFirst("Mcp-Session-Id");
      if (sid != null) this.sessionId = sid;   // 存会话 ID
      ...
  });
```

**错误处理**：
```text
响应体有 error 字段 → 抛 IllegalStateException（协议错误）
tools/call 返回 isError=true → 抛 IllegalStateException（业务失败）
两条错误通道在 Client 侧都转成异常，调用方统一 catch。
```

### 3.3 ★ McpRemoteTool.java：适配器（本步骤灵魂）

```text
这个类是整个 step4 最值得理解的设计。

它实现 AiTool 接口的 4 个方法，但 4 个方法都是"委托"：

  name()            → 直接返回构造时传入的 toolName
  description()     → 直接返回构造时传入的 toolDescription
  parametersSchema()→ 直接返回构造时传入的 inputSchema
  execute()         → ★ 委托给 mcpClient.callTool(toolName, arguments)

为什么这么写有效？
  Agent / ToolRegistry 只通过 AiTool 接口调用工具，不关心实现类。
  它们分不清 GetCurrentTimeTool（本地）和 McpRemoteTool（远程）。
  对它们来说都是"一个 name() + execute() 的东西"。

  这就是"面向接口编程"的威力——
  接口（AiTool）是契约，实现（本地 / 远程）可替换。
```

### 3.4 McpToolManager.java：远程工具管理

**职责**：
```text
connectAll()         启动时连所有配置的 Server
connectOne(server)   连单个 Server（握手 + 拉工具 + 注册）
getRemoteTools()     获取所有远程工具
describeRemoteTools() 调试用：列工具清单
getRemoteTool(key)   按 key 取单个工具
shutdown()           @PreDestroy：断开所有连接
```

**connectOne 流程**（对照源码）：
```text
1. new McpClient（建 HTTP 客户端）
2. client.initialize()（握手）
3. client.listTools()（拉工具列表）
4. 对每个工具 new McpRemoteTool（包装成适配器）
5. 存进 remoteTools Map（key = serverName:toolName）
6. 任一步失败 → try-catch 跳过这个 Server（不影响其他）
```

### 3.5 McpClientBootstrap.java：启动钩子

```text
implements ApplicationRunner
run() 方法里调 mcpToolManager.connectAll()

为什么不用 @PostConstruct：
  @PostConstruct 在 Bean 初始化时跑，此时 RestClient 可能没就绪。
  ApplicationRunner 在整个容器启动后才跑，更安全。
```

### 3.6 McpClientDemoController.java：演示接口

```text
GET  /api/mcp/client/tools
  → 列出所有已连接的远程工具

POST /api/mcp/client/tools/{serverName}/{toolName}/call
  Body: { 工具参数 }
  → 调用某个远程工具

这个 Controller 的价值：
  远程工具注册后，没有它没法手动验证。
  有了它，Apifox 能直接调，验证"Client 连上了 + 工具能调通"。
```

### 3.7 编译验证（已通过）

```text
mvn compile → BUILD SUCCESS（133 源文件）
mvn test → Tests run: 25, Failures: 0, Errors: 0
```

---

## 4. 验证层

### 4.1 启动验证（"自连自"）

启动应用，看启动日志：

```text
预期日志（成功连接）：
  MCP initialize, ... server 支持版本=2025-06-18
  MCP 握手成功 server=http://127.0.0.1:8081/mcp, sessionId=xxx
    注册远程工具: getCurrentTime (来自 local-server)
    注册远程工具: queryUserById (来自 local-server)
    ...
  MCP Server local-server 连接成功，注册 N 个工具
  MCP 远程工具加载完成，共 N 个工具

如果看到这些，说明"自连自"成功了——我们的 Client 连上了自己的 Server。
```

### 4.2 用例：列远程工具

```text
GET http://localhost:8081/api/mcp/client/tools

预期响应：
[
  { "registryKey": "local-server:getCurrentTime", "server": "local-server",
    "name": "getCurrentTime", "description": "查询服务器当前时间..." },
  { "registryKey": "local-server:queryUserById", ... },
  ...
]

判断通过：能看到本地 Server 暴露的所有查询型工具。
```

### 4.3 用例：调用远程工具

```text
POST http://localhost:8081/api/mcp/client/tools/local-server/getCurrentTime/call
Headers: Content-Type: application/json
Body: {}

预期响应：
{
  "registryKey": "local-server:getCurrentTime",
  "success": true,
  "result": "{\"timezone\":\"Asia/Shanghai\",\"currentTime\":\"2026-06-23 ...\"}"
}

判断通过：
  ✅ success = true
  ✅ result 是 getCurrentTime 工具返回的时间 JSON

完整链路理解（这一步发生了什么）：
  1. Apifox → McpClientDemoController
  2. Controller → McpRemoteTool.execute()
  3. McpRemoteTool → McpClient.callTool("getCurrentTime", {})
  4. McpClient → POST /mcp（JSON-RPC tools/call）→ 我们自己的 McpController
  5. McpController → McpServerService.handleCallTool → ToolRegistry.execute
  6. ToolRegistry → GetCurrentTimeTool.execute()（真正的业务逻辑）
  7. 结果原路返回

  ★ 注意：第 4 步是 HTTP 调用回自己（端口 8081 → 8081）。
    这就是"自连自"——同一个应用既是 Client 又是 Server。
```

### 4.4 进阶：Agent 接入远程工具（可选）

如果想让第六阶段的 Agent 用上远程工具，思路：

```text
AgentExecutor 现在从 ToolRegistry 拿工具列表。
要让 Agent 用远程工具，把 McpToolManager.getRemoteTools() 的结果
合并进 Agent 的工具列表即可。

伪代码：
  List<AiTool> agentTools = new ArrayList<>();
  agentTools.addAll(toolRegistry 的本地工具);
  agentTools.addAll(mcpToolManager.getRemoteTools());  // 加远程工具
  // 把合并后的列表传给 AgentExecutor

  对 Agent 来说，远程工具和本地工具都是 AiTool，调用方式一样。
  这就是适配器模式的回报：Agent 零修改。
```

学习阶段这个接入是可选的，理解原理即可。
企业级 Agent 接入 MCP 是标准做法（Cursor / Claude Desktop 都是这么做的）。

---

## 5. 踩坑层

### 5.1 坑 1：启动报"连不上自己"

```text
症状：启动时 MCP 连接 local-server 失败
原因：
  ① 应用还没完全启动，端口 8081 还没监听 → Client 连不上
  ② 配置的 url 端口和 server.port 不一致
修复：
  ApplicationRunner 在容器完全启动后跑，理论上端口已就绪。
  如果还是失败，检查 url 配置（用 ${server.port} 变量最稳）。
日志关键字：McpToolManager "MCP Server 连接失败，跳过"
```

### 5.2 坑 2：远程工具 execute 报 401/403

```text
症状：callTool 报权限错误
原因：远程 Server 有鉴权（OAuth / API Key），Client 没带凭证。
修复：McpClient.sendRequest 里加 Authorization 头。
（本项目学习阶段无鉴权，不会遇到）
```

### 5.3 坑 3：会话过期

```text
症状：调了几次后报"无效 Mcp-Session-Id"
原因：
  Server 端会话是内存存储，Server 重启会丢。
  Client 还拿着旧的 sessionId 调用。
修复：Server 重启后，Client 也要重新握手。
学习阶段：重启应用即可（会重新 connectAll）。
企业级：会话持久化 + 自动重连。
```

### 5.4 坑 4：跨 Server 工具同名冲突

```text
症状：两个 Server 都有 getCurrentTime，调用时搞混
原因：McpToolManager 用 "serverName:toolName" 做 key 避免冲突，
      但如果调用方只传 toolName 就会歧义。
修复：调用接口要求传完整的 serverName + toolName。
（本项目 McpClientDemoController 的 URL 就是 /{serverName}/{toolName}）
```

### 5.5 坑 5：忘记 @PreDestroy 导致会话泄漏

```text
症状：Server 端 sessions Map 越来越大
原因：Client 应用关闭时没发 DELETE 销毁会话。
修复：McpToolManager 加 @PreDestroy 调 close()。
（本项目已加）
```

### 5.6 坑 6：把远程工具自动注入 ToolRegistry

```text
症状：Agent 启动慢 / 依赖外部服务 / 外部挂了 Agent 崩
原因：把远程工具自动加进 ToolRegistry（Agent 默认工具池）。
修复：远程工具单独放 McpToolManager，显式取用。
（本项目就是这么设计的，见 1.3 节）
```

---

## 6. 边界测试层

### 6.1 测试矩阵

| # | 场景 | 测试方法 | 验证点 |
|---|------|---------|--------|
| 1 | 依赖不可用 | `shouldSkipUnreachableServer` | Server 连不上 → 跳过，不崩 |
| 2 | 禁用的 Server | `shouldSkipDisabledServer` | enabled=false → 不连 |
| 3 | 远程工具调用失败 | `shouldPropagateRemoteError` | 远端 isError → 本地抛异常 |
| 4 | 关闭清理 | `shouldCloseAllClientsOnShutdown` | @PreDestroy 全部 close |
| 5 | 适配器契约 | `shouldImplementAiToolInterface` | McpRemoteTool 是 AiTool |
| 6 | 路径分发 | `shouldRouteByNameCorrectly` | 按 serverName:toolName 路由 |

---

## 7. 验收清单 + 下一步预告

### 7.1 本步骤交付物清单

```text
【新增】
  - config/McpRemoteServerProperties.java
  - mcp/McpClient.java
  - mcp/McpRemoteTool.java  ★ 适配器
  - mcp/McpToolManager.java
  - mcp/McpClientBootstrap.java
  - controller/McpClientDemoController.java

【修改】
  - application.yml（加 mcp.client 配置块）

【不动】
  - AgentExecutor / ToolRegistry（适配器模式让它们零修改用远程工具）
  - 所有 step1/2 的 Server 代码
```

### 7.2 复用检查（适配器模式的回报）

```text
- AgentExecutor 零修改：因为它只认 AiTool 接口
- ToolRegistry 零修改：因为它只管本地工具，远程工具走 McpToolManager
- McpController 零修改：Server 端不知道谁在调它
- 只有新增类，没有改动既有类 → 完美的"开闭原则"实践
```

### 7.3 下一步预告（步骤 5 收官）

```text
第七阶段 步骤 5：第七阶段收官
  - 闭环总结：Server + Client 形成完整 MCP 能力
  - 知识图谱：第七阶段全部概念串起来
  - 简历项目描述
  - 面试高频题
  - 第七阶段 vs 第三阶段 Tool Calling 终极对比
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. 角色互换：同一应用能同时是 Server 和 Client
2. ★ 适配器模式怎么用在 MCP（McpRemoteTool 实现 AiTool，委托给远程）
3. 为什么 Agent 能零修改用远程工具（接口契约 + 适配器）
4. McpClient 怎么走 MCP 生命周期（initialize→list→call→close）
5. 为什么远程工具不自动进 ToolRegistry（显式依赖、容错、启动速度）
6. 跨 Server 同名工具怎么处理（serverName:toolName 做 key）
7. 容错设计（单 Server 挂了不影响其他、@PreDestroy 优雅断开）
8. "自连自"验证的价值（不用外部服务就能测 Client）
```

---

## 附 2：适配器模式的代码骨架（背下来）

```text
class McpRemoteTool implements AiTool {        // ← 实现本地接口
    private final McpClient mcpClient;         // ← 持有远程客户端

    String name() { return toolName; }         // ← 委托：返回远程拿来的名
    String description() { ... }               // ← 委托
    Map parametersSchema() { ... }             // ← 委托

    String execute(JsonNode args) {
        return mcpClient.callTool(toolName, args);  // ★ 核心：转发给远程
    }
}

// 调用方（Agent）看到的：
//   AiTool tool = mcpRemoteTool;   // 当成本地工具用
//   tool.execute(args);            // 实际走了 HTTP 到远程
```

---

学习完成。下一步：读 step5 收官文档，把第七阶段全部概念串起来。
