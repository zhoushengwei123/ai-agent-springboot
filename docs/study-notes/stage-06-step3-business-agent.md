# 第六阶段 步骤 3：业务流程 Agent（接入 RAG + 多工具编排）

状态：✅ 已完工（KnowledgeQueryTool + 7 个边界测试全绿 + system prompt 工具指南）
对应约定：LEARNING_PLAN_TREE.md 约定 1/2/3
完成时间：2026-06-22

---

## 0. 当前位置与学完能掌握什么

### 0.1 本步骤在整条学习路线里的位置

```text
✅ 第六阶段 步骤 1：ReAct Agent 与最小循环
✅ 第六阶段 步骤 2：状态管理 + 失败恢复
⬇ 你在这里
✅ 第六阶段 步骤 3：业务流程 Agent（接入 RAG + 多工具编排）★ 第六阶段收官
⬇ 之后
⬜ 第七阶段：MCP（标准化协议）
⬜ 第八阶段：部署、监控与工程化
⬜ 第九阶段：简历与面试
```

### 0.2 ★ 学完本步骤你能掌握什么（最重要）

```text
能力 1：Agent 接入 RAG（核心）
  能让 Agent 把"查知识库"当成一个普通工具来调用，
  而不是像第五阶段那样用专用接口（RagChatService）。
  → 这是 Agent 和 RAG 的真正融合，企业面试最高频考点。

能力 2：多工具编排
  Agent 能在同一个任务里组合使用多个工具：
    查数据库（queryUserById）+ 查知识库（queryKnowledge）+ 发通知（sendNotification）
  → 这是"业务流程自动化"的本质能力。

能力 3：工具描述工程（description 写法）
  能写出让模型正确选工具的 description（不混淆、不漏选）。
  能讲清楚"为什么 queryKnowledge 的 description 要明确说'不要用它查用户资料'"。
  → description 写得好，Agent 行为对一半。

能力 4：参数校验边界（约定 2 的工程化）
  能给每个工具写完整的边界测试（空输入 / 非法参数 / 超长 / topK 越界 / 依赖不可用）。
  → 这是工具能上线的硬性标准。

能力 5：用 system prompt 引导多步推理
  能用 system prompt 给出"典型多步任务示例"，
  让模型学会"查用户 → 查政策 → 整合回答"这种推理链。
```

### 0.3 前置条件

```text
✅ 步骤 1 + 步骤 2 已完工
✅ RAG 知识库已初始化（KnowledgeBaseService.initializeKnowledgeBase 跑过）
   → 否则 queryKnowledge 工具会返回 found=false
✅ mvn test 25 个全绿
```

### 0.4 本步骤要解决的核心问题

```text
问题：Agent 只能"查数据库"，不能"查知识库"
  步骤 1/2 的 Agent 有 5 个工具：getCurrentTime / calculate / queryUserById /
  queryOrderStatus / sendNotification，都是数据库或外部 API 查询。
  
  但企业里 Agent 最高频的场景是"基于公司文档回答问题"（RAG）。
  第五阶段做的 RAG 是"专用接口"——用户问问题直接走 RagChatService。
  
  本步骤目标：把 RAG 也变成一个工具（queryKnowledge），
              让大模型在 Agent 循环里按需决定什么时候查知识库，什么时候查数据库。
              （注意：是"大模型判断"不是"Agent 判断"，详见 1.1 节）
              
  这样 Agent 才能处理真实的业务任务：
    "查用户 1 的资料，然后告诉我他可以请几天年假"
      → queryUserById(1) 查到张三
      → queryKnowledge('年假有几天') 查到年假政策
      → 整合回答：张三可以请 X 天年假
```

---

## 1. 概念层

### 1.1 30 秒能讲清的本质

```text
专用 RAG 接口 = 用户问 → 直接检索 → 直接回答（第五阶段）
                大模型只被调用一次，看不到工具结果就得出答案
RAG as Tool   = 大模型在 Agent 循环里多轮判断要不要查知识库
                → 调 queryKnowledge → 拿结果 → 大模型基于结果再判断 → 继续或收尾

★ 判断主体澄清（最容易讲错，也最容易被面试官抓）：
  "要不要查知识库"这个判断，是大模型做的，不是 Agent 框架做的。
  Agent 框架（AgentExecutor）本身没有任何思考能力，它只是个循环调度器：
    - callModel() 那一行才是大模型在思考
    - 后面的 if/for/execute 只是 Java 代码在执行大模型的决定
  所以严格说："Agent 自己判断要不要查知识库"是错的（拟人化简写）。
  准确说法："Agent 提供循环机制，让大模型能多轮判断要不要查知识库"。

为什么 RAG as Tool 更好：
  1. 大模型能按需查（简单问题不浪费检索）
  2. 大模型能组合多源信息（数据库 + 知识库 + API）
  3. 复用第五阶段全套 RAG 能力（向量 + BM25 + RRF + Rerank）
  4. 统一 Agent 范式（所有能力都是工具，不再是专用接口）
```

### 1.2 为什么需要把 RAG 变成工具（动机驱动）

```text
场景对比：

场景 A（专用 RAG 接口，第五阶段）：
  用户问："年假有几天"
  → /api/rag/chat → 检索 → 回答
  能解决，但只能回答"知识库里的内容"，不能查数据库。

场景 B（专用 Tool Calling，第三阶段）：
  用户问："查用户 1 的资料"
  → /api/chat/tools → queryUserById → 回答
  能解决，但只能查数据库，不能查知识库。

场景 C（本步骤：Agent + RAG 工具）★
  用户问："查用户 1 的资料，然后告诉我他可以请几天年假"
  → /api/agent/chat
  → 大模型在 Agent 循环里逐轮决定：
      第 1 步：queryUserById(1)         ← 数据库工具（大模型第 1 轮决定调）
      第 2 步：queryKnowledge('年假')    ← 知识库工具 ★ 本步骤新增
                                         （大模型第 2 轮看到用户信息后，判断"还缺年假政策"再决定调）
      第 3 步：整合回答                  ← 大模型判断"信息够了"给出 Final Answer
  → 真正的"业务流程自动化"
  （注意：每一步的"决定"都是大模型做的；AgentExecutor 只是执行决定 + 提供下一轮。
   用户看到的现象是"Agent 在编排"，内部机制是"大模型多轮决策 + 框架循环执行"。）
```

### 1.3 Agent 工具体系演进（图示）

```text
第三阶段（基础 Tool Calling）：
  getCurrentTime / calculate / queryUserById / queryOrderStatus / sendNotification
  能力：查数据库 + 算时间 + 发通知

第六阶段步骤 1/2（Agent 工作流）：
  + ReAct 循环 + 状态机 + 恢复 + 压缩
  能力：多步推理 + 拦截 + 恢复

第六阶段步骤 3（本步骤）★：
  + queryKnowledge（RAG 工具）
  能力：Agent 能查公司文档（年假/考勤/报销/薪酬等）

  这是 Agent 能力的最后一块拼图——
  查实时数据（DB）+ 查静态文档（RAG）+ 执行动作（Action），
  覆盖企业 90% 的 AI 应用场景。
```

### 1.4 多工具编排的完整链路（本步骤重点）

```text
用户问："查用户 1 的资料，然后告诉我他可以请几天年假"

Agent 执行链路（典型 3 步）：

  Iteration 1
    Thought: 我需要先查用户 1 的资料
    Action: queryUserById({"userId": 1})
    Observation: {"id":1, "name":"张三", "department":"研发部", ...}
    ↓

  Iteration 2
    Thought: 我有用户信息了，但还不知道年假政策，需要查知识库
    Action: queryKnowledge({"query": "年假有几天", "topK": 3})
    Observation: {
      "found": true,
      "count": 3,
      "results": [
        {"source": "员工手册-请假制度-年假", "content": "工作满1年5天..."}
      ]
    }
    ↓

  Iteration 3
    Thought: 我有用户信息和年假政策了，可以整合回答了
    Action: 不调工具（FINAL）
    Observation: "用户 1 是张三，研发部。根据公司年假政策，
                 工作满 1 年可以请 5 天年假..."
```

### 1.5 工具描述工程（关键认知）

```text
为什么 queryKnowledge 的 description 要这么写：

  ❌ 错误写法（模糊）：
     description = "查询知识库"
     → 模型不知道"知识库"是什么，可能拿它查用户资料（错选工具）

  ✅ 正确写法（具体，本步骤采用）：
     description = "查询公司知识库（员工手册、考勤制度、请假制度、
                     报销制度等公司政策）。当用户询问公司制度、年假天数、
                     报销流程、考勤规则、薪酬福利等问题时使用。
                     不要用本工具查询用户资料（用 queryUserById）或
                     订单状态（用 queryOrderStatus）。"

  三要素：
    1. 明确范围（公司制度 / 员工手册）
    2. 列举典型问题（年假 / 报销 / 考勤）
    3. 显式排除（不要用它查用户 / 订单）

  这就是"工具描述工程"——description 写得好，Agent 行为对一半。
```

---

## 2. 设计层

### 2.1 整体架构图

```text
┌─────────────────────────────────────────────────────────────┐
│                    AgentController                           │
│                POST /api/agent/chat                          │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│                  ReActAgentService                           │
│  system prompt 含工具选择指南 + 多步任务示例 ★               │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│                    AgentExecutor                             │
│                   （步骤 1+2 完整能力）                       │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│                     ToolRegistry                             │
│  ┌──────────────────────────────────────────────────────┐   │
│  │ 步骤 3 新增 ★                                       │   │
│  │   KnowledgeQueryTool                                 │   │
│  │     ↓ 调用                                           │   │
│  │   HybridSearchService（第五阶段完整 RAG）             │   │
│  │     向量检索 + BM25 + RRF + Rerank                   │   │
│  └──────────────────────────────────────────────────────┘   │
│                                                             │
│  已有 5 个工具：                                             │
│    getCurrentTime / calculate / queryUserById               │
│    queryOrderStatus / sendNotification                      │
└─────────────────────────────────────────────────────────────┘
```

### 2.2 设计原则（企业标准）

```text
原则 1：RAG 作为普通工具，不是专用接口
  queryKnowledge 实现 AiTool 接口，注册到 ToolRegistry。
  Agent 像调用其他工具一样调用它。
  → 范式统一，扩展性好（以后加新工具只需实现 AiTool）。

原则 2：复用第五阶段全套 RAG 能力
  KnowledgeQueryTool 内部调 HybridSearchService.search，
  自动获得：向量检索 + 关键词检索 + RRF 融合 + Rerank 精排。
  → 零重复代码，第五阶段的优化直接生效。

原则 3：查询型工具，无副作用
  isActionTool() = false，可以直接执行，不需要人工确认。
  （RAG 是只读操作）

原则 4：参数严格校验
  query 必填、长度限制（防 Prompt 注入）。
  topK 默认 3、上限 5（防超大检索拖垮性能）。

原则 5：工具描述工程化
  description 明确范围 + 列举典型问题 + 显式排除。
  system prompt 给出多步任务示例引导。
```

### 2.3 类清单（实际代码）

```text
【新增】
  tool/KnowledgeQueryTool.java          ★ Agent 调 RAG 的工具
  test/KnowledgeQueryToolTest.java      7 个边界测试

【修改】
  ReActAgentService.buildAgentSystemPrompt()
    加工具选择指南 + 多步任务示例（教模型多工具编排）

【不动】
  ToolRegistry（自动扫描 @Component 注册新工具）
  HybridSearchService（第五阶段完整 RAG 链路）
  其他 5 个工具
```

### 2.4 关键设计决策（已实施）

```text
决策 1：queryKnowledge 是查询型工具（isActionTool=false）
  RAG 是只读操作，没有副作用，Agent 可以直接调用。
  和 sendNotification（动作型）形成对比。

决策 2：topK 默认 3，上限 5
  3 是 RAG 经验值（足够上下文，不过多）。
  上限 5 防止模型生成 topK=100 拖垮检索。

决策 3：query 最大 500 字符
  防 Prompt 注入（用户可能把恶意指令塞进 query）。
  防 token 爆炸（超长 query 会污染上下文）。

决策 4：复用 HybridSearchService，不重写检索逻辑
  直接调 search(query, topK)，向量 + BM25 + RRF + Rerank 全自动。
  第五阶段调过的所有参数（min-similarity / rrf-k / rerank provider）
  在 Agent 调用时全部生效。

决策 5：在 system prompt 里给多步任务示例
  示例："查用户 1 + 年假政策"
    第1步 queryUserById(1)
    第2步 queryKnowledge('年假有几天')
    第3步 整合回答
  → 教模型学会多工具编排，本地小模型尤其需要这种引导。
```

### 2.5 KnowledgeQueryTool 的参数 schema

```text
参数：
  query  (string, 必填)  查询问题，例如"年假有几天"
  topK   (integer, 可选) 返回结果数，默认 3，最大 5

返回格式（喂给模型的 Observation）：
{
  "query": "年假有几天",
  "found": true,
  "count": 3,
  "results": [
    {
      "rank": 1,
      "source": "员工手册 - 请假制度 - 年假",
      "content": "工作满 1 年 5 天...",
      "similarity": 0.85
    }
  ]
}

found=false 时模型知道"知识库里没有"，可以诚实回答"资料中未提供"。
```

---

## 3. 代码层

### 3.1 KnowledgeQueryTool：核心新增

文件：`src/main/java/com/example/aiagent/tool/KnowledgeQueryTool.java`

**对象级注释**（类职责）：

```java
/**
 * 知识库查询工具（第六阶段步骤 3 新增）。
 *
 * 作用：
 *   让 RAG 知识库能被大模型当成一个普通工具来调用。这是"业务流程 Agent"的核心能力——
 *   大模型可以在多步任务里组合：查数据库 + 查知识库 + 发通知。
 *
 * ★ 判断主体澄清（避免概念混淆）：
 *   "要不要查知识库"这个判断，是大模型做的，不是 Agent 框架做的。
 *   Agent 框架（AgentExecutor）本身没有思考能力，它只是个循环调度器：
 *     - callModel() 那一行才是大模型在思考
 *     - 后面的 if/for/execute 只是 Java 代码在执行大模型的决定
 *
 * 设计思路：
 *   和第五阶段的 RagChatService 区别：
 *     RagChatService 是"专用 RAG 接口"——用户问问题 → 直接检索 → 直接回答，
 *     模型只被调用一次，没有"先查别的再看要不要查知识库"的余地。
 *     KnowledgeQueryTool 是"通用工具"——大模型可以在 Agent 循环里多轮判断要不要查。
 */
```

**方法级注释**（execute 流程）：

```text
execute(arguments) 流程：
  1. 读取 query 并校验（非空、长度 ≤ 500）
  2. 读取 topK 并校验（默认 3，负数重置，超过 5 截断）
  3. 调用 HybridSearchService.search(query, topK)
     → 自动走 向量 + BM25 + RRF + Rerank
  4. formatResults 格式化成 JSON 返回给模型
```

**关键代码片段**：

```java
@Override
public String execute(JsonNode arguments) {
    // 第 1 步：读取 query 并校验
    String query = arguments.path("query").asText("").trim();
    if (!StringUtils.hasText(query)) {
        throw new IllegalArgumentException("queryKnowledge 工具缺少必填参数 query");
    }
    if (query.length() > MAX_QUERY_LENGTH) {
        throw new IllegalArgumentException("query 长度不能超过 " + MAX_QUERY_LENGTH);
    }

    // 第 2 步：读取 topK 并校验
    int topK = arguments.path("topK").asInt(DEFAULT_TOP_K);
    if (topK < 1) topK = DEFAULT_TOP_K;
    if (topK > MAX_TOP_K) topK = MAX_TOP_K;

    // 第 3 步：调用混合检索（复用第五阶段完整 RAG 链路）
    List<SearchResult> results = hybridSearchService.search(query, topK);

    // 第 4 步：格式化结果
    return formatResults(query, results);
}
```

### 3.2 工具描述工程（description 的写法）

```java
@Override
public String description() {
    return "查询公司知识库（员工手册、考勤制度、请假制度、报销制度等公司政策）。"
            + "当用户询问公司制度、年假天数、报销流程、考勤规则、薪酬福利等问题时使用。"
            + "不要用本工具查询用户资料（用 queryUserById）或订单状态（用 queryOrderStatus）。";
}
```

三要素（必背）：
1. **明确范围**：公司知识库 / 员工手册 / 公司政策
2. **列举典型问题**：年假 / 报销 / 考勤 / 薪酬
3. **显式排除**：不要查用户资料（用 queryUserById）/ 不要查订单（用 queryOrderStatus）

### 3.3 system prompt 加工具选择指南

文件：`src/main/java/com/example/aiagent/service/ReActAgentService.java`

```text
buildAgentSystemPrompt() 末尾追加：

可用工具选择指南（重要）：
- queryKnowledge：查公司制度（年假、考勤、报销、薪酬等员工手册内容）
- queryUserById：查用户资料（姓名、部门、联系方式）
- queryOrderStatus：查订单状态（需要订单号）
- getCurrentTime：查当前时间
- calculate：四则运算
- sendNotification：发通知（需用户确认）

典型多步任务示例：
- "查用户 1 的资料然后告诉他年假有几天"：
  第1步 queryUserById(1) → 拿到用户信息
  第2步 queryKnowledge('年假有几天') → 拿到年假政策
  第3步 整合两个结果给出最终回答
```

### 3.4 注册机制（零配置）

```text
KnowledgeQueryTool 加 @Component 注解。
Spring 启动时扫描到它，自动注入到 ToolRegistry 构造方法的 List<AiTool> 参数。
ToolRegistry 把它转成 Map<String, AiTool>，按 name() 索引。
AgentExecutor 调 ToolRegistry.getOpenAiToolSchemas() 时自动包含它。

→ 加新工具零配置，符合"开闭原则"（对扩展开放，对修改封闭）。
```

### 3.5 编译验证

```text
命令：mvn compile
结果：BUILD SUCCESS
全量测试：mvn test
  Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
  （含 KnowledgeQueryToolTest 的 7 个）
```

---

## 4. 验证层

### 4.1 验证用例（3 个核心场景）

| # | 用例 | 验证点 |
|---|------|--------|
| E | 查年假政策（单工具）★ | queryKnowledge 单独使用 |
| F | 查用户 + 年假（多工具编排）★ | queryUserById + queryKnowledge 组合 |
| G | 知识库没数据（found=false） | Agent 诚实回答"资料中未提供" |

### 4.2 用例 E：查年假政策（单工具）

```text
POST http://localhost:8081/api/agent/chat
Body:
{
  "message": "公司年假有几天？"
}

预期响应：
{
  "steps": [
    {
      "stepIndex": 1,
      "actionType": "TOOL",
      "toolName": "queryKnowledge",      ★ 调了知识库
      "arguments": {"query": "年假有几天", "topK": 3},
      "observation": {
        "found": true,
        "count": 3,
        "results": [
          {"source": "员工手册-请假制度-年假", "content": "工作满1年5天..."}
        ]
      }
    },
    {
      "stepIndex": 2,
      "actionType": "FINAL",
      "observation": "根据公司年假政策，工作满 1 年 5 天，满 5 年 10 天..."
    }
  ]
}
```

### 4.3 用例 F：多工具编排（本步骤重点）

```text
POST http://localhost:8081/api/agent/chat
Body:
{
  "message": "查一下用户 1 的资料，然后告诉我他可以请几天年假"
}

预期响应（3 步推理链）：
{
  "steps": [
    {
      "stepIndex": 1,
      "toolName": "queryUserById",          ← 第 1 步查数据库
      "arguments": {"userId": 1},
      "observation": {"name":"张三", "department":"研发部"}
    },
    {
      "stepIndex": 2,
      "toolName": "queryKnowledge",          ← 第 2 步查知识库 ★
      "arguments": {"query": "年假有几天"},
      "observation": {"results": [{"content": "工作满1年5天..."}]}
    },
    {
      "stepIndex": 3,
      "actionType": "FINAL",                 ← 第 3 步整合回答
      "observation": "用户 1 是张三，研发部。根据年假政策..."
    }
  ]
}

★ 这是 Agent 真正的价值——多源信息整合。
  没有 queryKnowledge 工具，Agent 只能回答"张三是研发部的"，
  无法回答"他可以请几天年假"（缺政策信息）。
```

### 4.4 用例 G：知识库没数据

```text
POST /api/agent/chat
Body: {"message": "公司股票期权政策是什么？"}  ← 知识库里没有

预期：queryKnowledge 返回 found=false，Agent 诚实回答"资料中未提供"

{
  "steps": [
    {
      "toolName": "queryKnowledge",
      "observation": {"found": false, "count": 0}
    },
    {
      "actionType": "FINAL",
      "observation": "抱歉，公司知识库中没有找到股票期权相关内容..."
    }
  ]
}
```

### 4.5 验证步骤（操作顺序）

```text
第 1 步：确认知识库已初始化
  调 KnowledgeBaseController 的初始化接口（如果还没初始化）
  → 知识库应该有 14 段公司制度文本

第 2 步：启动应用
第 3 步：Apifox 或 agent.html 跑用例 E（单工具查知识库）
第 4 步：Apifox 或 agent.html 跑用例 F（多工具编排）
第 5 步：跑用例 G（found=false 兜底）
```

---

## 5. 踩坑层

### 5.1 坑 1：模型不选 queryKnowledge，直接编答案

```text
症状：问"年假有几天"，模型直接编一个数字，不调 queryKnowledge
原因：
  ① description 不够明确（没说"必须用本工具查公司政策"）
  ② temperature 太高（模型自信地编）
  ③ 模型把"年假"理解成"通用知识"而非"公司政策"
修复：
  强化 description，明确说"公司制度"而不是泛泛的"知识库"。
  system prompt 加"询问公司制度必须调 queryKnowledge"。
日志关键字：看 steps[0].actionType，如果是 FINAL 就是没调工具
```

### 5.2 坑 2：模型选错工具（用 queryUserById 查年假）

```text
症状：问"年假有几天"，模型调 queryUserById({"userId": "年假"})
原因：description 没有显式排除"用户资料 ≠ 公司政策"
修复：
  description 末尾加："不要用本工具查询用户资料（用 queryUserById）"
  → 本步骤已经这么写了
```

### 5.3 坑 3：queryKnowledge 返回 found=false 但模型编答案

```text
症状：知识库没数据，模型仍然编一个看似合理的回答
原因：system prompt 没强调"found=false 就要诚实说不知道"
修复：
  system prompt 加："工具返回 found=false 时，必须告诉用户资料中未提供，
                     不要编造。"
  → 这是 RAG 的核心规矩（第五阶段立的，本步骤沿用）
```

### 5.4 坑 4：topK 过大导致 token 爆炸

```text
症状：模型生成 topK=20，返回 20 条 chunk，messages 爆炸
原因：没限制 topK 上限
修复：
  KnowledgeQueryTool.execute 里：
    if (topK > MAX_TOP_K) topK = MAX_TOP_K;  // 上限 5
  → 本步骤已经这么写了
```

### 5.5 坑 5：多步任务 Agent 跑偏（只查 1 步就 FINAL）

```text
症状：问"查用户 1 + 年假"，Agent 只调 queryUserById 就 FINAL，没查年假
原因：
  ① system prompt 没给多步任务示例
  ② maxIterations 太小（默认 8 应该够）
  ③ 模型规划能力不足（qwen3.5-9b 弱项）
修复：
  system prompt 加典型多步任务示例（本步骤已加）。
  如果还是跑偏，把 maxIterations 调大到 12，给模型更多试错空间。
```

### 5.6 ★ 概念坑：把"判断主体"讲错（面试致命点）

```text
症状（不是 bug，是认知错误，但面试会翻车）：
  把"Agent 自己判断要不要查知识库 / Agent 自己决定调哪个工具"当成事实讲出去。

为什么这是坑：
  Agent 框架（AgentExecutor）本身没有任何思考能力。
  "判断"这件事 100% 发生在 callModel() 那一行，100% 是大模型做的。
  AgentExecutor 里的 if/for/execute 只是 Java 代码在执行大模型的决定。
  说"Agent 自己判断"是一种拟人化简写，自己复习没问题，面试讲就翻车。

准确的心智模型（按这个记）：
  ① 大模型有思考能力，Agent 框架没有。
  ② 每一轮：大模型看 messages + 工具 description → 在 tool_calls 里下达指令
     （调什么工具、传什么参数）。
  ③ Agent 框架执行工具 → 拿到结果 → 把结果塞回 messages → 进入下一轮。
  ④ 下一轮大模型基于新结果重新判断"信息够不够"：
       够了 → 给 Final Answer（不再调工具，循环结束）
       不够 → 继续调工具（可能换工具、调参数、或重试）
  ⑤ Agent 框架配套防护：maxIterations 防死循环，compressMessages 防 token 爆炸。

  注意"信息够不够"≠"结果对不对"：
    工具结果没有"对错"，found=false 也是个事实。
    大模型判断的是"这个事实够不够支撑我回答用户"，不是"结果对不对"。

面试标准回答模板：
  Q："Agent 是怎么决定调哪个工具的？"
  A："工具选择是大模型做的。Agent 框架每一轮把工具 schema（含 description）
      和当前 messages 发给大模型，大模型在 tool_calls 字段返回它选的工具和参数。
      框架执行这个决定，把结果塞回 messages，进入下一轮。
      所以工具 description 写得好不好，直接决定大模型选得准不准——
      这就是'工具描述工程'的价值。"
```

---

## 6. 边界测试层（约定 2 的工具上线闸门）

### 6.1 测试矩阵（7 个边界用例）

| # | 场景类别 | 测试方法名 | 验证点 |
|---|---------|-----------|--------|
| 1 | 空输入 | `shouldRejectEmptyQuery` | query="" 抛异常 |
| 2 | 空输入 | `shouldRejectMissingQuery` | query 字段缺失抛异常 |
| 3 | 非法参数 | `shouldClampTopK` | topK=-1 重置为 3，topK=100 截断为 5 |
| 4 | 超长输入 | `shouldRejectTooLongQuery` | query>500 字符抛异常 |
| 5 | 依赖不可用 | `shouldReturnNotFoundWhenEmptyResults` | 检索返回空 → found=false |
| 6 | 正常路径 | `shouldFormatResultsCorrectly` | 返回 found=true + 正确格式 |
| 7 | 工具属性 | `shouldBeQueryToolNotActionTool` | isActionTool()=false |

### 6.2 测试结果

```text
命令：mvn test -Dtest=KnowledgeQueryToolTest
结果：Tests run: 7, Failures: 0, Errors: 0
全量回归：Tests run: 25, Failures: 0, Errors: 0
```

---

## 7. 验收清单 + 第六阶段收官

### 7.1 本步骤交付物清单

```text
【新增】
  - tool/KnowledgeQueryTool.java（Agent 调 RAG 的工具）
  - test/KnowledgeQueryToolTest.java（7 个边界测试）

【修改】
  - ReActAgentService.buildAgentSystemPrompt()：加工具选择指南 + 多步任务示例

【不动】
  - ToolRegistry（自动扫描注册）
  - HybridSearchService（第五阶段完整 RAG 复用）
  - 其他 5 个工具
  - AgentExecutor / AgentRunService（步骤 1/2 能力完整保留）
```

### 7.2 复用检查

```text
- 第五阶段的 RAG 能力（向量 + BM25 + RRF + Rerank）零修改复用
- 第三阶段的 5 个工具零修改
- 步骤 1/2 的 Agent 引擎和状态机零修改
- 唯一新增的是"一个工具类 + system prompt 调整"
  → 这就是"Agent 范式统一"的威力：加能力 = 加工具
```

### 7.3 ★ 第六阶段收官：你的能力栈

```text
学完第六阶段三个步骤，你具备了完整的 Agent 工程能力：

  大模型接入（第一阶段）
  → 多轮对话（第二阶段）
  → Tool Calling（第三阶段）
  → RAG 基础（第四阶段）
  → 企业级 RAG（第五阶段：pgvector + Tika + 混合检索 + Rerank + 评测）
  → Agent 工作流（第六阶段：ReAct + 状态机 + 恢复 + 多工具编排）★

这是"AI 应用后端工程师"的完整核心能力栈。
可以写进简历了：
  - 企业级 RAG 知识库问答系统
  - ReAct Agent 工作流平台（含状态机、失败恢复、上下文压缩）
  - 业务流程自动化 Agent（多工具编排：DB + RAG + Action）
```

### 7.4 下一步预告（第七阶段）

```text
第七阶段：MCP（Model Context Protocol）
  - 把工具标准化，让 Agent 能跨客户端复用
  - 实现 MCP Server（时间查询 / 数据库查询 / 文件读取）
  - 和 AI 客户端（Cursor / Claude Desktop）联调
  - 这是 2025 兴起的标准协议，企业招聘开始要求
```

---

## 附：本步骤学完后你应该能讲清的几件事（面试准备）

```text
1. 为什么把 RAG 做成工具而不是专用接口（Agent 范式统一，按需调用，多源整合）
2. queryKnowledge 的 description 三要素（明确范围 + 列举问题 + 显式排除）
3. Agent 多工具编排的典型链路（查 DB → 查知识库 → 整合回答）
4. 工具参数校验的边界场景（空输入 / 超长 / topK 越界 / 依赖不可用）
5. 工具描述工程（description 写得好，大模型选得准——本质是给大模型看，不是给框架看）
6. 为什么 queryKnowledge 是查询型工具（isActionTool=false，RAG 只读）
7. system prompt 里给多步任务示例的作用（教模型学会编排，小模型尤其需要）
8. ★ 判断主体：工具选择是"大模型"做的，不是 Agent 框架做的——
   Agent 框架只是循环调度器（callModel 那一行才是思考，其余是执行决定）
9. ★ 信息够不够 ≠ 结果对不对：大模型判断的是"够不够支撑回答"，不是"结果对错"
```

---

## 附 2：第六阶段完整知识图谱（三个步骤串起来）

```text
步骤 1：ReAct Agent 与最小循环
  核心：Thought → Action → Observation 循环
  关键词：AgentExecutor / maxIterations / finish 工具 / 拦截即停止
  能回答："Agent 和 Tool Calling 的区别是什么？"

步骤 2：状态管理 + 失败恢复
  核心：agent_run 状态机 + messages 快照 + 滑动窗口压缩
  关键词：5 状态机 / BLOCKED_ON_CONFIRM / resumeWithObservation / @Lazy / iterationOffset
  能回答："Agent 怎么处理人工确认环节？怎么不爆 token？"

步骤 3：业务流程 Agent（本步骤）
  核心：RAG as Tool + 多工具编排
  关键词：KnowledgeQueryTool / 工具描述工程 / 多步推理链
  能回答："Agent 怎么同时查数据库和知识库？"

三个步骤合起来：
  一个完整的、能上线的企业级 Agent 平台。
  能处理：查实时数据 + 查静态文档 + 执行动作 + 多步推理 + 失败恢复。
  这就是简历上"ReAct Agent 工作流平台"的完整内容。
```

---

学习完成。
