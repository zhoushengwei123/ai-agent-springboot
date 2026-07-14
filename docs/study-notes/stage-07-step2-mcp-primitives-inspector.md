# 第七阶段 步骤 2：MCP 三大原语 + Inspector 联调

状态：✅ 已完工（Resources + Prompts 已在 step1 代码里实现，本文档聚焦原语理解 + 图形化联调）
对应约定：LEARNING_PLAN_TREE.md 第 7 阶段 7.2 / 7.3 联调
前置：step1 已完工（McpController + McpServerService 能跑通 initialize/list/call）

---

## 0. 当前位置与前置条件

### 0.1 本步骤在整条学习路线里的位置

```text
✅ 第七阶段 步骤 1：MCP 协议基础 + 最小 Streamable HTTP Server
⬇ 你在这里
✅ 第七阶段 步骤 2：MCP 三大原语 + Inspector 联调 ★ 本步骤
⬇ 之后
✅ 第七阶段 步骤 4：MCP Client（消费外部 Server 的工具）
✅ 第七阶段 步骤 5：第七阶段收官
```

### 0.2 ★ 学完本步骤你能掌握什么

```text
能力 1：讲清 MCP 三大原语的本质区别
  - Tools（工具）：模型主动调用的"动作"，有参数
  - Resources（资源）：应用层提供的"资料"，给模型读的
  - Prompts（提示模板）：服务端预定义的"提示词模板"
  能讲清三者各自适用什么场景。

能力 2：实现 Resources 和 Prompts 原语
  - resources/list + resources/read：暴露本地文件
  - prompts/list + prompts/get：预置代码审查 / 日志分析模板

能力 3：用 MCP Inspector 图形化联调
  - 用浏览器版 Inspector 连本地 Server
  - 图形化看到 initialize 握手、工具列表、调用结果
  - 这是企业开发 MCP 必备的调试工具
```

### 0.3 前置条件

```text
✅ step1 已完工（McpController 能正常握手和调工具）
✅ 项目能启动（mvn spring-boot:run 或 IDEA 启动，端口 8081）
✅ 能访问公网（用 MCP Inspector 网页版）
✅ 准备一个测试资源文件（见 4.1 节，放到 data/mcp-resources/）
```

### 0.4 本步骤要解决的核心问题

```text
问题 1：MCP 不只有 Tools，还有 Resources 和 Prompts，它们有什么用？
  step1 我们只用了 Tools（工具调用）。
  但 MCP 规范定义了三大原语，企业级场景下三者各有用途：
    - Tools：模型主动决定调用（"我要查时间"）
    - Resources：应用层主动提供（"这里有份文档你可以参考"）
    - Prompts：服务端预置模板（"一键插入代码审查 prompt"）

问题 2：手敲 JSON-RPC 太原始，有没有图形化工具？
  step1 用 Apifox 手敲 JSON-RPC 验证，能看清协议但很繁琐。
  MCP 官方提供了 Inspector 工具，图形化展示握手/列表/调用全过程，
  是开发调试 MCP Server 的标准工具。
```

---

## 1. 概念层

### 1.1 三大原语的本质区别（必须背下来）

```text
┌─────────────────────────────────────────────────────────────┐
│                  MCP 三大原语对比                              │
├──────────┬──────────────────┬───────────────────────────────┤
│ 原语      │ 一句话定位        │ 谁主动                       │
├──────────┼──────────────────┼───────────────────────────────┤
│ Tools    │ 模型调用的"动作"   │ 模型主动决定调用              │
│ 工具      │ 有参数，有副作用   │ "我要查当前时间"             │
│          │ 例：getCurrentTime │                              │
├──────────┼──────────────────┼───────────────────────────────┤
│ Resources│ 应用提供的"资料"   │ 应用层主动提供，模型读取      │
│ 资源      │ 只读数据，无副作用 │ "这是项目说明文档"           │
│          │ 例：readme.md     │                              │
├──────────┼──────────────────┼───────────────────────────────┤
│ Prompts  │ 预定义的"提示模板" │ 用户/应用主动选取插入        │
│ 提示模板  │ 可带参数，可复用   │ "插入代码审查 prompt"        │
│          │ 例：code-review   │                              │
└──────────┴──────────────────┴───────────────────────────────┘

记忆口诀：
  Tools 是"动词"（模型要做的事）
  Resources 是"名词"（模型可以读的东西）
  Prompts 是"模板"（人预先写好的提示词）
```

### 1.2 为什么需要 Resources（资源）

```text
场景：MCP 客户端想读服务端的配置文件 / 文档 / 静态数据

不用 Resources 时：
  客户端要读服务端的文件，得自己写 HTTP 接口暴露。
  每个 Server 各搞一套，又不标准了。

用 Resources 后：
  Server 统一通过 resources/list 暴露资源列表，
  客户端通过 resources/read 读内容。
  和 Tools 一样走标准 JSON-RPC，跨客户端复用。

Resources vs Tools 的边界（重要，容易混淆）：
  - 工具调用 = 模型"主动决定"调用，有计算逻辑
  - 资源读取 = 应用层"提供"，模型/客户端读静态数据
  - 判断标准：有"参数 + 计算逻辑"用 Tools；只是"读数据"用 Resources

例：
  查当前时间 → Tools（要算）
  读配置文件 → Resources（纯读）
```

### 1.3 为什么需要 Prompts（提示模板）

```text
场景：团队有标准的"代码审查 prompt""日志分析 prompt"，想让所有客户端复用

不用 Prompts 时：
  每个客户端各自维护一份 prompt，更新时各客户端要同步。
  团队 A 改了审查标准，所有客户端都得跟着改。

用 Prompts 后：
  Server 统一维护 prompt 模板，客户端通过 prompts/get 拉取。
  团队改标准只改 Server 一处，所有客户端自动生效。
  → prompt 也标准化、集中管理了。

Prompts 的典型用法：
  客户端界面显示一个"模板"下拉框，用户选"代码审查"，
  客户端调 prompts/get 拿到渲染好的 prompt，插入到对话里。
```

### 1.4 三大原语的协议消息

```text
每个原语都有 list（列清单）+ 操作两个方法：

Tools（step1 已实现）
  tools/list   列出所有工具
  tools/call   调用某个工具

Resources（step2 实现）
  resources/list  列出所有资源
  resources/read  读取某个资源内容

Prompts（step2 实现）
  prompts/list  列出所有提示模板
  prompts/get   获取某个模板（可带参数渲染）
```

---

## 2. 设计层

### 2.1 Resources 实现设计

```text
本步骤的 Resources 实现：扫描 resource-dir 目录下的所有文件。

handleListResources()：
  扫描 data/mcp-resources/ 目录
  每个文件 → 一个 McpResourceDefinition
  URI 格式：file:///文件名（如 file:///readme.md）

handleReadResource(params)：
  从 params.uri 解析出文件名
  ★ 安全：路径穿越防护（只取文件名，丢弃路径前缀）
  读文件内容，返回 { contents: [{uri, mimeType, text}] }

资源 DTO（McpResourceDefinition）字段：
  uri         资源唯一标识（file:///xxx）
  name        人类可读名（文件名）
  description 描述
  mimeType    text/markdown, text/plain 等
```

### 2.2 Prompts 实现设计

```text
本步骤预置 2 个提示模板（硬编码在 McpServerService 里）：

模板 1：code-review（代码审查）
  参数：code（必填，要审查的 Java 代码）
  渲染后：包含代码审查要点 + 用户代码

模板 2：log-analyze（日志分析）
  参数：logs（必填，要分析的日志）
  渲染后：包含分析要点 + 用户日志

handleListPrompts()：
  返回这 2 个模板的元信息（name/description/arguments）

handleGetPrompt(params)：
  根据 name 和 arguments 渲染模板
  返回 { description, messages: [{role:user, content:{type:text, text:...}}] }

Prompts DTO（McpPromptDefinition）字段：
  name        模板名
  description 描述
  arguments   参数列表（每个有 name/description/required）
```

### 2.3 类清单（step2 在 step1 基础上加的）

```text
【新增 DTO】（已在 step1 代码里一起写了）
  mcp/McpResourceDefinition.java   资源定义 DTO
  mcp/McpPromptDefinition.java     提示模板定义 DTO

【扩展方法】（已在 McpServerService 里实现）
  handleListResources() / handleReadResource()
  handleListPrompts()   / handleGetPrompt()
  buildResourceDefinitions() / resolveResourcePath() / guessMimeType()
  buildPromptDefinitions() / renderPromptTemplate()

【扩展 Controller 分发】（已在 McpController 里加）
  resources/list, resources/read, prompts/list, prompts/get 四个 case

【不动】
  其他所有代码
```

---

## 3. 代码层

> 代码已在 step1 一次性实现完毕。本节对照源码讲"为什么这么写"。

### 3.1 McpResourceDefinition.java（资源 DTO）

```java
public record McpResourceDefinition(
    String uri,           // file:///readme.md
    String name,          // readme.md
    String description,   // 描述
    String mimeType,      // text/markdown
    Map<String, Object> annotations  // 可选注解
) {}
```

### 3.2 Resources 读取：路径穿越防护（重点）

`resolveResourcePath(uri)` 是 Resources 实现里最关键的安全点：

```text
风险：客户端可能传 uri="file:///../../../etc/passwd" 想越权读文件。

防护（本项目实现）：
  1. 从 uri 提取文件名部分
  2. 用 Path.getFileName() 只取最后一段（丢弃任何路径前缀）
  3. resolve 到 resource-dir 下
  4. normalize() 后再校验

这样无论客户端传什么路径，最终都只能读 resource-dir 下的文件。
```

### 3.3 McpPromptDefinition.java（提示模板 DTO）

```java
public record McpPromptDefinition(
    String name,                      // code-review
    String description,               // 描述
    List<Map<String, Object>> arguments  // 参数列表
) {}
```

### 3.4 提示模板渲染：renderPromptTemplate

`renderPromptTemplate(name, arguments)` 用 switch 渲染：

```text
code-review 模板渲染结果（举例 arguments.code = "public void foo(){}"）：
  请审查以下 Java 代码，重点关注：
  1. 空指针风险
  2. 资源泄漏（未关闭的流/连接）
  3. 线程安全问题
  4. 异常处理是否合理

  代码：
  ```
  public void foo(){}
  ```

学习阶段用 Java 的文本块（"""..."""）+ .formatted() 渲染。
企业级可以用模板引擎（Freemarker / Thymeleaf）做更复杂的模板。
```

### 3.5 编译验证（已通过）

step1 阶段已验证：mvn compile BUILD SUCCESS（含 step2 的所有方法）。

---

## 4. 验证层：MCP Inspector 联调

### 4.1 准备测试资源文件

先在项目根目录下创建资源目录和测试文件：

```text
data/mcp-resources/
  └── readme.md   （随便写点内容，比如"# MCP 测试资源\n这是给 Resources 原语读的文件"）
```

### 4.2 用 MCP Inspector 联调（推荐方式）

MCP Inspector 是官方调试工具，图形化展示 MCP 全过程。

**步骤 1：打开 Inspector**
```text
浏览器访问：https://inspector.modelcontextprotocol.io
（这是官方在线版，不用安装）
```

**步骤 2：配置连接**
```text
Transport Type: Streamable HTTP
URL: http://localhost:8081/mcp
点 "Connect"
```

**步骤 3：观察握手**
```text
Inspector 会自动发 initialize → 拿 Mcp-Session-Id → 发 notifications/initialized
左侧面板能看到：
  - 协议版本 2025-06-18
  - 服务端名 ai-agent-learning-mcp-server
  - 能力列表（tools/resources/prompts）
```

**步骤 4：验证三大原语**
```text
Tools 标签页：
  点 "List Tools" → 看到 getCurrentTime / queryUserById 等
  选 getCurrentTime → 点 "Run Tool" → 看到时间结果

Resources 标签页：
  点 "List Resources" → 看到 file:///readme.md
  点它 → 看到文件内容

Prompts 标签页：
  点 "List Prompts" → 看到 code-review / log-analyze
  选 code-review → 填 code 参数 → 点 "Get Prompt" → 看到渲染后的 prompt
```

### 4.3 备选：用 Apifox 手动调 Resources

如果 Inspector 打不开（网络问题），用 Apifox 手动调：

```text
用例 D：resources/list
POST http://localhost:8081/mcp
Headers: Content-Type + Accept + Mcp-Session-Id（沿用 step1 的 sessionId）
Body:
{
  "jsonrpc": "2.0",
  "id": 4,
  "method": "resources/list",
  "params": {}
}

预期：
{
  "jsonrpc": "2.0",
  "id": 4,
  "result": {
    "resources": [
      { "uri": "file:///readme.md", "name": "readme.md", "description": "...", "mimeType": "text/markdown" }
    ]
  }
}
```

```text
用例 E：resources/read
POST http://localhost:8081/mcp
Body:
{
  "jsonrpc": "2.0",
  "id": 5,
  "method": "resources/read",
  "params": { "uri": "file:///readme.md" }
}

预期：
{
  "jsonrpc": "2.0",
  "id": 5,
  "result": {
    "contents": [
      { "uri": "file:///readme.md", "mimeType": "text/markdown", "text": "文件内容..." }
    ]
  }
}
```

```text
用例 F：prompts/list
Body:
{ "jsonrpc": "2.0", "id": 6, "method": "prompts/list", "params": {} }

用例 G：prompts/get
Body:
{
  "jsonrpc": "2.0",
  "id": 7,
  "method": "prompts/get",
  "params": {
    "name": "code-review",
    "arguments": { "code": "public void foo(){}" }
  }
}

预期 result.messages[0].content.text 是渲染好的完整 prompt。
```

### 4.4 判断通过

```text
✅ resources/list 返回文件清单
✅ resources/read 返回文件内容
✅ resources/read 传 ../etc/passwd 这类路径被防护（找不到文件）
✅ prompts/list 返回 2 个模板
✅ prompts/get 渲染后的 prompt 含用户传的参数
✅ Inspector 能连上，三大原语都能点出来
```

---

## 5. 踩坑层

### 5.1 坑 1：resources/list 返回空数组

```text
症状：Inspector 的 Resources 面板看不到任何资源
原因：data/mcp-resources/ 目录不存在或没文件。
修复：先建目录放文件（见 4.1 节）。
日志：buildResourceDefinitions 打 "资源目录不存在，返回空列表"
```

### 5.2 坑 2：resources/read 报"资源不存在"

```text
症状：传 file:///readme.md 但读不到
原因：
  ① 文件确实没建
  ② 路径穿越防护把文件名截断了（这是正常的，故意设计的）
  ③ resource-dir 配置错了
修复：检查 data/mcp-resources/ 下确实有这个文件名。
```

### 5.3 坑 3：prompts/get 模板名拼错

```text
症状：报"未知的提示模板"
原因：模板名只有 code-review 和 log-analyze，拼成 codeReview 之类找不到。
修复：先用 prompts/list 看准确名字。
```

### 5.4 坑 4：Inspector 连不上（CORS）

```text
症状：Inspector 网页版连本地 Server 报 CORS 错误
原因：浏览器跨域，Streamable HTTP 规范要求服务端校验 Origin。
修复：学习阶段可以加 @CrossOrigin 放开（生产环境必须严格白名单）。
      或者用 Inspector 的本地代理模式（npm 跑一个本地 proxy）。
```

### 5.5 坑 5：Resources 和 Tools 用混

```text
症状：把"查时间"做成 Resources，把"读文件"做成 Tools
原因：没分清原语边界。
修复：记住判断标准——
  有"参数 + 计算逻辑"用 Tools；
  只是"读静态数据"用 Resources。
  查时间要计算（取系统时间）→ Tools。
  读文件纯读取 → Resources。
```

---

## 6. 边界测试层

### 6.1 测试矩阵（建议补）

| # | 场景 | 测试方法 | 验证点 |
|---|------|---------|--------|
| 1 | 路径穿越防护 | `shouldRejectPathTraversal` | uri 含 ../ → 读不到 |
| 2 | 资源不存在 | `shouldReturnErrorForMissingResource` | 读不存在文件 → error |
| 3 | 未知模板 | `shouldRejectUnknownPrompt` | prompts/get 拼错名 → error |
| 4 | 模板必填参数缺失 | `shouldRenderPromptWithDefaultArg` | 不传 code → 用默认值渲染 |
| 5 | 空资源目录 | `shouldReturnEmptyWhenNoResources` | 目录空 → resources: [] |

---

## 7. 验收清单 + 下一步预告

### 7.1 本步骤交付物清单

```text
【新增 DTO】（已在 step1 一起写）
  - mcp/McpResourceDefinition.java
  - mcp/McpPromptDefinition.java

【扩展方法】（已在 McpServerService 实现）
  - Resources：handleListResources / handleReadResource + 安全防护
  - Prompts：handleListPrompts / handleGetPrompt + 模板渲染

【扩展 Controller】（已在 McpController 加分发）
  - resources/list, resources/read, prompts/list, prompts/get

【配置】
  - application.yml 加 resource-dir
```

### 7.2 下一步预告（步骤 4）

```text
第七阶段 步骤 4：MCP Client（我们的应用消费外部 Server 的工具）
  step1/2 我们是 Server（暴露工具给别人）。
  step4 我们做 Client（消费别人的工具）——角色互换。
  核心：McpClient + McpRemoteTool 适配器 + McpToolManager。
  最精髓：McpRemoteTool 用"适配器模式"让 Agent 不改代码就能用远程工具。
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. MCP 三大原语是什么（Tools / Resources / Prompts）
2. 三者的本质区别（动词 / 名词 / 模板；谁主动）
3. Resources 和 Tools 的边界（计算逻辑 vs 纯读数据）
4. Resources 读取的安全要点（路径穿越防护）
5. Prompts 的价值（prompt 集中管理、跨客户端复用）
6. MCP Inspector 是什么（官方调试工具，图形化看 MCP 全过程）
7. Streamable HTTP 客户端怎么连 Server（Transport Type + URL + Connect）
```

---

学习完成。下一步：读 step4 文档，理解 MCP Client + 适配器模式。
