# Agent 生产级核心机制学习推进总纲 V2

更新时间：2026-06-27

> 版本基线说明：本主纲基于 **Spring AI 2.0 GA（2026-05-28）+ Spring Boot 4.0**。
> 此前的"1.0 GA 刚发布"判断已作废——Spring AI 2.0 已于 2026-05-28 正式 GA，
> 且 Spring Boot 3.x 将于 2026-06-30 EOL。

## 与 V1 的区别（必读）

这份是 V1（`agent-production-learning-master-plan.md`）的升级版，**V1 保留不删**，作为手写阶段的历史记录和对照基准。

V2 相对 V1 的四个核心变化：

```text
1. 引入 Spring AI 2.0 GA + Spring Boot 4.0 作为生产主力框架
2. 复杂 Workflow 阶段引入 LangGraph4j（对标 Python LangGraph）
3. 代码采用"双轨并存"策略：手写版不删，新建 springai/ 子包逐步迁移
4. 新增第 0.5 阶段：技术栈升级（Spring Boot 3.3.6 → 4.0 + Spring AI 2.0）
```

为什么这样做：

- 你已经手写过 ReAct 循环、工具注册、上下文压缩、状态恢复
- Spring AI 2.0 的 ChatClient / Advisor / ChatMemory / ToolCallingAdvisor 就是把这些手写逻辑"框架化"重新封装
- 手写 + 框架双轨，能在面试时讲清"我懂底层，也懂框架的抽象边界"
- **关键时间点**：Spring Boot 3.x 于 2026-06-30 EOL（本主纲制定时仅剩 3 天），企业正大规模迁向 4.x；Spring AI 2.0 已 GA，`ToolCallingAdvisor` 把工具执行从 Model 层抽出——和你手写的 ToolGateway 思想完全一致

学习节奏基础：每天 8-15 小时全职学习，1 个阶段约 3-6 天，整个 10 个阶段约 5 周。

## 这份文档怎么用

默认顺序：

```text
1. 先看本文件（V2）
2. 每次只推进一个阶段
3. 每个阶段先改生产路径代码
4. 再按断点 debug
5. 回答本阶段面试问题
6. 写一段 3 行简历 bullet point
7. 关键阶段做 Python 对照（LangGraph 实现）
```

每阶段交付物（强制）：

```text
- 生产代码（springai/ 子包）
- 生产代码中的教学型注释（属于代码交付的一部分，不是收尾时可选项）
- 至少一个可用 Apifox 调用的调试/验收 API（优先让测试职责转成接口能力）
- 3 行简历 bullet point
- 面试问答能讲清两层：手写版怎么做、Spring AI 版怎么做
```

### 代码注释硬规则（新增，强制执行）

从本文件生效开始，**所有新增或修改的核心代码都必须写详细注释，不能只写简略说明**。

执行纠偏补充（2026-06-29，必须遵守）：

```text
1. 注释必须和代码同步完成，不能先交“能跑代码”再等后补注释。
2. 阶段完成的判定里，代码注释和总结文档、阅读指南同级，缺一不可。
3. 如果某阶段新增/修改了核心代码，但没有把注释一起写完，该阶段不能标记“已完成”。
4. 不允许连续推进到下一阶段后，再回头补前一阶段本该当场写好的注释。
5. 不能依赖用户事后多次提醒才补注释；默认要求是开发当下就写到位。
```

最低要求：

```text
1. 类级注释必须写清：
   - 这个类负责什么
   - 这个类不负责什么
   - 它和哪些类协作
   - 为什么设计成现在这样

2. 方法级注释必须写清：
   - 这个方法完整做什么
   - 它在什么时机会被调用
   - 每个参数分别是什么意思（不能只写参数名）
   - 返回值代表什么
   - 关键副作用是什么（是否落库、是否改状态、是否发请求、是否恢复执行）

3. 关键代码块必须按执行顺序写注释：
   - 用“第 1 步 / 第 2 步 / 第 3 步”解释
   - 不只解释“调用了什么”
   - 还要解释“为什么这里要这样写 / 为什么不能省 / 为什么不放到别处”

4. 协议与状态相关代码必须重点注释：
   - tool_calls
   - messagesSnapshot
   - pending_action
   - agent_run
   - stopReason
   - Advisor context
   - 恢复链路

5. 禁止：
   - 只有一句空话的注释
   - 和代码不一致的过时注释
   - “设置参数”“调用方法”这类没有教学价值的注释
```

判断标准：

```text
一个熟悉 Spring、但第一次接触这段 Agent 代码的 5 年 Java 工程师，
只看注释，也能搞清楚：
1. 入口在哪
2. 每一步在干什么
3. 为什么这样设计
4. 参数和状态分别代表什么
```

阶段执行时额外检查：

```text
1. 每次完成一个核心类后，立刻检查：类注释 / 方法注释 / 关键步骤注释是否齐全。
2. 每次准备汇报“本阶段完成”前，先检查新增或修改的代码文件是否都已补齐教学型注释。
3. 只要发现注释缺失，就先补注释，再进行阶段收尾、写总结、更新主纲状态。
```

### 阶段验收方式新规则：API 优先，不再为每阶段专门写 Test 类

从第 6 阶段开始，每个阶段默认**不要再新增一个专门的 `*Test` 类来承担主要验收职责**。

原因：本项目是学习导向，阶段目标不是只证明代码能跑，而是要能在 Apifox 里真实调用接口、打断点、单步 debug，看清 Controller -> Service -> Advisor/Executor -> Tool/DB 的完整链路。

执行规则：

```text
1. 每个阶段必须把主要测试场景设计成 HTTP API，可用 Apifox 直接调用
2. 阶段文档里的“验收结果”优先写 API 请求路径、请求 JSON、预期响应字段、真实调用结果
3. 如果原本想写 XxxTest，就先问：这个测试职责能不能转成一个 debug/verify API
4. 能转成 API 的，一律优先转 API；不要为该阶段再新增专门 Test 类
5. 只有纯算法、解析器、序列化兼容、极端边界这种不适合暴露 API 的底层逻辑，才允许补少量单测
6. 已存在的历史 Test 类不主动删除；后续改动不要为了凑验收新增“阶段专用 Test 类”
```

接口命名建议：

```text
正式能力接口：/api/v2/...
学习调试接口：/api/debug/... 或 /api/v2/.../debug
```

阶段阅读指南里必须额外写清楚：

```text
1. Apifox 调用哪个接口
2. 每个核心接口至少给 1 个可直接复制的请求 body（JSON / form-data / query 参数示例）
3. 如果本阶段有多个关键场景（如成功 / 阻断 / 降级 / 恢复），每个场景都要给对应请求示例
4. 推荐按什么顺序调用这些接口做 debug（先调哪个，再调哪个）
5. 断点打在哪些方法
6. 每个断点应该观察什么变量
7. 预期响应字段是什么、各字段如何对应本阶段核心概念
```

执行纠偏补充（2026-06-30，后续必须遵守）：

```text
1. 阅读指南不能只写“请求体怎么填”这种概括句，必须给出可复制的真实示例 body。
2. 如果接口调试依赖特定场景（例如 pending_action 未确认、RAG 缺来源、恢复执行），
   必须把该场景对应的示例请求单独写出来，不能让作者自己猜。
3. 如果文档里写了“建议先调某接口，再调某接口”，就要把调用顺序明确列出来。
4. 断点说明不能只写方法名，必须补“这个断点进去后重点看哪些变量、这些变量什么值算正常”。
5. 后续所有阶段的阅读指南都按这个标准执行，不再遗漏接口请求示例部分。
```

已有文档定位：

| 文档 | 用途 |
|---|---|
| `docs/agent-production-master-plan-v2.md` | 本文件，唯一推进主线 |
| `docs/agent-production-learning-master-plan.md` | V1，手写阶段历史记录与对照基准 |
| `Agent开发工程师招聘要求与面试准备.md` | 面试方向、岗位要求 |
| `docs/production-agent-architectures.md` | 生产 Agent 架构理解 |
| `docs/study-notes/stage-XX-*.md` | 已完成阶段笔记 |

## 非 Demo 标准（沿用 V1）

满足下面标准才算"生产级 Agent 代码"：

- Agent 执行有 `runId`
- 每一步有 `step` / `trace`
- 每次停止有明确 `stopReason`
- 工具调用统一经过 `ToolGateway`（手写版）/ `ToolCallback`（Spring AI 版）
- 工具有元信息、风险等级、权限要求、参数 schema
- 工具执行有超时、错误归一化、耗时统计
- 动作型工具必须支持人工确认
- 中断后可恢复
- Memory 区分会话历史、长期记忆、业务状态、向量记忆
- Workflow 控制主流程，Agent 只做局部智能判断
- 关键操作可审计、可回放、可排查

## 技术选型（V2 核心决策）

| 决策项 | 选择 | 理由 |
|---|---|---|
| 主力框架 | **Spring AI 2.0 GA** + Spring Boot 4.0 | 2.0 已 GA(2026-05-28)，Boot 3.x 即将 EOL，岗位 JD 新栈 |
| Workflow 引擎 | LangGraph4j | 对标 Python LangGraph，补 Advisor 链的状态机弱项 |
| 代码组织 | 双轨并存 | 手写不删 + springai/ 子包逐步迁移 |
| Python 对照 | 关键阶段穿插 | 用上 Python 背景，讲双栈对比 |

### 为什么是 2.0 而不是 1.1.x（关键决策记录）

| 因素 | 结论 |
|---|---|
| Spring Boot 3.x EOL | **2026-06-30**（本主纲制定时剩 3 天），企业正在迁 4.x |
| Spring AI 2.0 GA | **2026-05-28**，已正式发布，不是里程碑版 |
| ToolCallingAdvisor | 2.0 把工具执行从 ChatModel 移除，统一用 `ToolCallingAdvisor`——**和你手写的 ToolGateway 思想完全一致** |
| 简历价值 | 2026 下半年"Spring Boot 4 + Spring AI 2.0"是稀缺资产 |
| 代价 | 需要先做第 0.5 阶段升级技术栈（含 MyBatis-Plus 踩坑） |

升级依据：Spring AI 官方 upgrade-notes（1.1.x → 2.0）有完整 breaking changes 指南。

### Spring AI 2.0 能力边界（清醒认知）

| 需求 | Spring AI 2.0 原生 | 是否需额外引入 |
|---|---|---|
| 工具调用 / ReAct | ChatClient + `ToolCallingAdvisor` | 不需要 |
| RAG | Advisor + VectorStore | 不需要 |
| 对话记忆 | ChatMemory + ChatMemoryAdvisor | 不需要 |
| MCP 协议集成 | 1.1 起原生支持 | 不需要（你项目已有 mcp/ 包） |
| 复杂状态机 / Workflow | Recursive Advisor 可做线性编排 | 复杂分支仍需 LangGraph4j |
| 人工审批中断/恢复 | 无原生 interrupt | 自己用 Advisor + 状态表实现 |
| 流式输出 | 原生 stream() | 不需要 |
| 评测 | Spring AI Bench（1.1 起） | 不需要 |

核心认知：2.0 解决了"单 Agent + RAG + 记忆 + MCP + 工具治理"，复杂 Workflow 状态机和人工中断仍需自己补。

## 关键技术映射（收藏反复用）

| 你手写的 | Spring AI 2.0 对应 | Python LangChain/LangGraph 对应 |
|---|---|---|
| `AgentExecutor`（ReAct 循环） | `ChatClient.prompt().tools(...).stream()` + Advisor 循环 | `create_react_agent` |
| `RestClient` 手撸 chat API | `ChatClient` / `ChatModel` | `ChatOpenAI` |
| `ToolRegistry` + `AiTool` | `@Tool` 注解 + `ToolCallingAdvisor` | `@tool` 装饰器 |
| **`ToolGateway`（手写治理层）** | **`ToolCallingAdvisor`（2.0 默认）** | 工具中间件 |
| `compressMessages`（窗口压缩） | `MessageWindowChatMemory` | `RunnableWithMessageHistory` |
| `messagesSnapshot`（状态恢复） | `ChatMemory` + Repository | `Checkpointer` |
| `pending_action`（人工审批） | 自定义 Advisor（需自己写） | `interrupt()` |
| RAG 检索注入 | `QuestionAnswerAdvisor` | `RetrievalQA` |
| `EvaluationService` | Observability + Micrometer / Spring AI Bench | LangSmith |
| `mcp/` 包（你已有） | 1.1 起原生 MCP 支持 | MCP Python SDK |

**★ 第 4 行是核心亮点**：2.0 的 `ToolCallingAdvisor` 把工具执行从 ChatModel 里抽出来（OpenAI/Anthropic/Ollama/DeepSeek 全部移除了内部工具执行），统一用 Advisor 管理——**这正是你 V1 手写 ToolGateway 想做的事**。面试故事："我手写 ToolGateway 是为了把工具治理从执行器里解耦，后来 Spring AI 2.0 的官方设计（ToolCallingAdvisor）和我不谋而合"。

注意第 5、6 行：你手写 `compressMessages` 有配对破坏隐患（保留前 2 条 + 后 K×2 条的近似策略），Spring AI 的 `MessageWindowChatMemory` 已经做对了精确配对。第 3 阶段会重点解决这个问题。

## 代码结构（双轨并存）

```text
src/main/java/com/example/aiagent/
├── controller/
├── service/            ← 手写版（保留）
├── agent/              ← 手写 AgentExecutor（保留）
├── tool/               ← 手写 ToolRegistry（保留）
└── springai/           ← 【新建】Spring AI 版逐步迁移到这里
    ├── chat/           ← 第 1 阶段：ChatClient 版 ChatService
    ├── tool/           ← 第 2 阶段：@Tool 注解版
    ├── memory/         ← 第 3 阶段：ChatMemory 版
    ├── rag/            ← 第 4 阶段：Advisor 版 RAG
    ├── agent/          ← 第 5 阶段：ChatClient 版 ReAct
    └── advisor/        ← 第 6 阶段：自定义 Advisor
```

手写版永不删除，作为对照基准。

## 核心概念（沿用 V1，保持一致）

### Agent 什么情况下结束

| 结束方式 | stopReason | 含义 |
|---|---|---|
| 模型没有返回 tool_calls | FINAL_ANSWER | 模型认为信息够了，直接给最终答案 |
| 模型调用 finish 工具 | FINISH_TOOL | 模型显式告诉后端任务完成 |
| 达到最大循环次数 | MAX_ITERATIONS | 后端强制停止 |
| 动作型工具被拦截 | BLOCKED_ON_CONFIRM | 等用户确认后恢复 |

### steps 和 messagesSnapshot 的区别

| 字段 | 给谁用 | 解决什么问题 |
|---|---|---|
| steps | 给人看 | debug、trace、审计、前端展示 |
| messagesSnapshot | 给模型看 | 暂停后恢复上下文继续推理 |

### 工具失败后会发生什么

```text
模型调用工具
-> Java 后端执行工具
-> 工具失败
-> 后端把错误归一化成 Observation
-> Observation 追加进 messages
-> 模型下一轮重新判断（重试 / 换工具 / 放弃 / finish）
```

## 总阶段路线（V2 修订）

| 阶段 | 主题 | 周期 |
|---|---|---|
| 第 0 阶段 | AgentExecutor 精读（手写基准） | 已完成 |
| 第 0.5 阶段 | 技术栈升级：Boot 3.3.6 → 4.0 + Spring AI 2.0 | ✅ 已完成（2026-06-27） |
| 第 1 阶段 | Spring AI 基座 + ChatClient 重写 ChatService | ✅ 已完成（2026-06-27） |
| 第 2 阶段 | ToolGateway（手写）→ ToolCallingAdvisor（2.0） | ✅ 已完成（2026-06-27） |
| 第 3 阶段 | ChatMemory 替换手写会话管理 | ✅ 已完成（2026-06-27） |
| 第 4 阶段 | Advisor 重写 RAG | ✅ 已完成（2026-06-28） |
| 第 5 阶段 | Spring AI 版 ReAct Agent + Trace | ✅ 已完成（2026-06-28） |
| 第 6 阶段 | Human Approval（自定义 Advisor） | 约 4-5 天 |
| 第 7 阶段 | Workflow Orchestrator（LangGraph4j） | ✅ 已完成（2026-06-29） |
| 第 8 阶段 | Reflection + Evaluation（接 Spring AI Bench） | ✅ 已完成（2026-06-29） |
| 第 9 阶段 | Multi-Agent（最小 supervisor 模式） | ✅ 已完成（2026-06-30） |
| 第 9.5 阶段 | `/chat-graph` 结构化多意图与任务总账生产化补强 | ✅ 已完成（2026-07-13） |
| 第 10 阶段 | RAG 与向量数据库补强：PaddleOCR-VL 接口协议 JSON 入库 | ✅ 已完成（2026-06-30） |

主线 10 个阶段已完成；第 10 阶段属于主线完成后的生产级补强阶段。

---

## 第 0 阶段：AgentExecutor 精读

状态：已完成。

重点文件：

```text
src/main/java/com/example/aiagent/controller/AgentController.java
src/main/java/com/example/aiagent/service/ReActAgentService.java
src/main/java/com/example/aiagent/agent/AgentExecutor.java
src/main/java/com/example/aiagent/agent/AgentExecutionResult.java
src/main/java/com/example/aiagent/tool/ToolRegistry.java
src/main/java/com/example/aiagent/tool/AiTool.java
```

---

## 第 0.5 阶段：技术栈升级（Spring Boot 3.3.6 → 4.0 + Spring AI 2.0）

> ✅ **状态：已完成（2026-06-27）**。三件套交付：`docs/study-notes/stage-0.5-boot4-upgrade-summary.md` + `stage-0.5-boot4-upgrade-code-reading-guide.md` + 带注释的 pom.xml/application.yml/Jackson2WebConfig。
>
> **实际踩坑补充（主纲预判之外）**：
> - MyBatis-Plus 不是"升 boot3-starter 版本"，是"**换坐标**到 boot4-starter:3.5.15"
> - 升级后补 `mybatis-plus-jsqlparser:3.5.15`（3.5.9+ 拆分 breaking change，GitHub #6559）
> - Spring AI 2.0 基于 Jackson 3，引入后与项目 Jackson 2 代码冲突，需新增 `Jackson2WebConfig` 强制 MVC 用 Jackson 2（详见总结文档）
> - Spring AI starter 坐标是 `spring-ai-starter-model-openai`（主纲原文的 `spring-ai-openai-spring-boot-starter` 已过时）

目标：把项目地基从 Spring Boot 3.3.6 升级到 4.0，引入 Spring AI 2.0 GA。这是后续所有 Spring AI 阶段的前置条件，绕不开。

### 为什么必须先做

- Spring Boot 3.x 在 2026-06-30 EOL，现在是 2026-06-27，只剩 3 天
- Spring AI 2.0 GA 基于 Spring Boot 4.0 + Framework 7，**不能在 3.x 上用**
- 不升地基，后面所有 Spring AI 阶段无法开展
- 升级过程本身是 5 年 Java 背景的加分项（"主导过 Spring Boot 3→4 大版本迁移"）

### 任务

```text
1. 升级 pom.xml parent：spring-boot-starter-parent 3.3.6 → 4.0.x
2. Java 版本确认（Boot 4 需 Java 17+，你已满足）
3. 升级 MyBatis-Plus：3.5.7 → 3.5.13+（Boot 4 起始支持版本）
4. 处理 MyBatis-Plus 已知坑：mybatis-spring 版本冲突（GitHub #7009）
5. 升级/移除其它依赖（Tika、postgresql、mysql-connector-j 等）
6. 跑通现有手写版所有接口（确认升级不破坏功能）
7. 引入 spring-ai-openai-spring-boot-starter（2.0 GA）
8. 配置 Spring AI 2.0 的 OpenAI 兼容模型
9. 跑通现有 AgentExecutorTest 等单测
```

### 已知坑清单（提前预警）

| 坑 | 表现 | 应对 |
|---|---|---|
| MyBatis-Plus `mybatis-spring` 版本过低 | 启动报 `Invalid...` 类错误 | 升到 3.5.13+，必要时手动指定 mybatis-spring 版本 |
| Boot 3→4 的 Jakarta EE / Servlet API 变更 | 部分导入包路径变化 | 逐个修编译错误 |
| Spring AI 2.0 starter 命名 | 与 1.x 不同 | 用 2.0 官方文档的坐标 |
| application.yml 配置 key 变化 | Spring AI 配置前缀 | 2.0 用 `spring.ai.openai.*` |

### Debug 断点

```text
AiAgentApplication.main() （启动是否成功）
各 Controller 接口冒烟测试
AgentExecutorTest 全绿
```

### 验收标准

- 项目在 Spring Boot 4.0 下正常启动
- 现有手写版所有接口（/api/chat、/api/agent/chat、/api/rag/chat 等）功能不退化
- 现有单测全绿
- Spring AI 2.0 依赖引入成功（暂不写业务代码）
- 能讲清 Spring Boot 3→4 迁移踩了哪些坑

### 简历交付

```text
主导 Spring Boot 3.3.6 → 4.0 + Spring Framework 7 大版本升级，
解决 MyBatis-Plus 等核心依赖的版本兼容问题，引入 Spring AI 2.0 GA。
```

### 本阶段面试问题

1. Spring Boot 4 相比 3 有哪些重大变化？
2. Spring Boot 3→4 迁移最容易踩什么坑？
3. 为什么 Spring Boot 3.x 要 EOL？企业迁移的策略是什么？
4. MyBatis-Plus 在 Boot 4 上的兼容问题怎么解决？
5. Spring AI 2.0 为什么要求 Boot 4？

---

## 第 1 阶段：Spring AI 基座 + ChatClient 重写 ChatService

目标：基于已升级的 Spring AI 2.0，用 `ChatClient` 重写 `/api/chat`，建立对框架的直觉。

### 为什么先做它

- 这是你技术栈迁移的第一块基石
- `/api/chat` 是最简单的入口，迁移成本最低
- 不动 Agent，先建立"Spring AI 长什么样"的认知
- 后续所有阶段都建立在 ChatClient 之上

### 任务

```text
1. application.yml 配置 Spring AI 2.0 OpenAI 兼容模型
2. 新建 springai/chat/ 子包
3. 用 ChatClient 重写 ChatService
4. 新增 /api/v2/chat 接口（不覆盖原 /api/chat）
5. 跑通后 debug ChatClient → ChatModel → RestClient 链路
```

### 重点

- `ChatModel` vs `ChatClient` 的关系：ChatModel 是底层模型抽象，ChatClient 是 fluent API 入口
- Spring AI 2.0 的 Advisor 链机制（2.0 里 Advisor 是核心，每个请求都过 Advisor 链）
- Spring AI 2.0 的 OpenAI 兼容配置（`spring.ai.openai.*`）和你现有 `application.yml` 的迁移
- `RestClient`（你手写）vs `ChatModel`（框架）如何对接同一个本地 llama.cpp / Qwen 模型
- 2.0 里 ChatModel 不再内置工具执行（移到了 ToolCallingAdvisor），本阶段先不碰工具

### 新增类（预期）

```text
src/main/java/com/example/aiagent/springai/chat/SpringAiChatService.java
src/main/java/com/example/aiagent/springai/chat/dto/SpringAiChatRequest.java
src/main/java/com/example/aiagent/springai/chat/dto/SpringAiChatResponse.java
src/main/java/com/example/aiagent/springai/chat/SpringAiChatController.java
```

### Python 对照

- LangChain `ChatOpenAI` vs Spring AI `ChatClient`
- LangChain `invoke()` vs Spring AI `.call()`
- 注意：Python 对照只在关键阶段做，不要求每次都跑通，重点是建立映射认知

### Debug 断点

```text
SpringAiChatService.chat()
ChatClient.prompt().user(...).call()
OpenAiChatModel.internalCall()
```

### 验收标准

- pom 引入 Spring AI 后项目能正常编译启动
- `/api/v2/chat` 能调通本地模型
- 能讲清 ChatClient 和手写 RestClient 调 chat API 的差别
- 能讲清 Spring AI 配置如何对接你的 OpenAI 兼容模型
- 用 Apifox 调通 `/api/v2/chat`，并能按断点观察 `SpringAiChatService -> ChatClient -> ChatModel` 链路

### 简历交付

```text
基于 Spring Boot 4 + Spring AI 2.0 构建 AI 对话服务，
用 ChatClient 抹平 OpenAI / DeepSeek / 通义多模型差异。
```

### 本阶段面试问题

1. Spring AI 的 ChatClient 和 ChatModel 有什么区别？
2. Spring AI 怎么对接 OpenAI 兼容的本地模型？
3. 手写 RestClient 调 chat API 和用 ChatClient 有什么本质差别？
4. Spring AI 2.0 的 Advisor 链机制是什么？
5. 为什么选择 Spring AI 2.0 而不是 LangChain4j 或停留在 1.1.x？

---

## 第 2 阶段：ToolGateway（手写）→ ToolCallingAdvisor（Spring AI 2.0）

目标：先手写 ToolGateway 学原理，再用 Spring AI 2.0 的 `@Tool` + `ToolCallingAdvisor` 重写，理解框架背后做了什么，并体会"官方设计与你不谋而合"。

### 为什么这样做

- 第 1 步手写：让你理解工具治理的本质（权限/校验/审计/超时）
- 第 2 步 Spring AI：让你看框架如何抽象工具调用
- 双轨对比：面试时能讲两层，体现深度

### 第 1 步：手写 ToolGateway（沿用 V1 第 1 阶段）

当前代码：

```text
AgentExecutor
-> ToolRegistry.getTool()
-> ToolRegistry.execute()
-> AiTool.execute()
```

生产目标：

```text
AgentExecutor
-> ToolGateway.execute()
   -> ToolRegistry.getTool()
   -> ToolPolicy.check()
   -> ToolArgumentValidator.validate()
   -> AiTool.execute()
   -> ToolExecutionLog
   -> ToolExecutionResult
```

新增包：

```text
src/main/java/com/example/aiagent/agent/tool/
```

新增核心类型：

```text
ToolGateway
DefaultToolGateway
ToolExecutionRequest
ToolExecutionResult
ToolExecutionContext
ToolExecutionStatus
ToolRiskLevel
ToolPolicy
ToolPolicyDecision
```

`ToolExecutionRequest`：

```text
toolCallId
toolName
arguments
conversationId
runId
userId
```

`ToolExecutionResult`：

```text
status
toolName
result
errorMessage
errorCode
retryable
costMs
```

`ToolRiskLevel`：

```text
READ_ONLY
ACTION
HIGH_RISK
INTERNAL
```

本步边界（只做最小生产改造）：

```text
- 新增 ToolGateway
- 新增请求和结果对象
- DefaultToolGateway 包装现有 ToolRegistry
- 统一处理工具不存在
- 统一记录耗时
- 统一把异常转成失败结果
- AgentExecutor 改为调用 ToolGateway
```

暂不做（留后续阶段）：

```text
- 真正权限系统
- 真正限流系统
- 真正异步超时中断
- 真正工具调用日志入库
```

### 第 2 步：Spring AI 2.0 @Tool + ToolCallingAdvisor 重写

用 Spring AI 2.0 `@Tool` 注解重写现有 5 个工具：

```text
getCurrentTime
calculate
queryUserById
sendNotification
knowledgeQuery
```

理解（**Spring AI 2.0 的关键变化**）：

```text
- @Tool 注解自动生成 schema
- 2.0 里 ChatModel 不再内置工具执行（OpenAI/Anthropic/Ollama/DeepSeek 全部移除）
- 工具执行统一由 ToolCallingAdvisor 这个 Advisor 负责
- ToolCallingAdvisor 形成工具调用循环（advisor 可 re-enter 下游链）
- 这正是你手写 ToolGateway 想做的事——治理逻辑从执行器里解耦
```

★ 核心面试故事：你手写 ToolGateway 是为了把"权限/校验/审计/超时"从 AgentExecutor 里解耦出来。Spring AI 2.0 的官方设计（ToolCallingAdvisor）和你不谋而合——把工具执行从 ChatModel 里移除，统一交给 Advisor。这说明你的工程直觉是对的。

关键问题：你的 ToolGateway 治理逻辑（权限/校验/审计）如何融入 2.0 的 ToolCallingAdvisor？

- 方案 A：自定义 ToolCallingAdvisor 子类，在工具执行前后插入治理逻辑（推荐，2.0 原生方式）
- 方案 B：保留独立 ToolGateway，在 Advisor 内部调用 ToolGateway.execute()
- 推荐方案 A，把 ToolGateway 的治理逻辑迁移进 Advisor，最贴合 2.0 架构

### Python 对照

- LangChain `@tool` 装饰器 vs Spring AI `@Tool` 注解
- LangChain `bind_tools()` vs Spring AI `.tools(...)` + `ToolCallingAdvisor`
- LangGraph 工具节点 vs Spring AI `ToolCallingAdvisor`

### Debug 断点

```text
手写版：AgentExecutor.execute() → DefaultToolGateway.execute() → ToolRegistry.getTool()
Spring AI 版：ChatClient.prompt().tools(...) → ToolCallingAdvisor → 工具执行 → re-enter
```

### 验收标准

- 手写版：AgentExecutor 不再直接调用 toolRegistry.execute(...)
- 手写版：工具异常返回失败结果作为 Observation，不乱飞
- 手写版：AgentExecutorTest 继续通过
- 手写版：用现有接口或 debug API 触发 ToolGateway 成功、失败、拒绝三类路径
- Spring AI 版：5 个工具用 @Tool 重写
- Spring AI 版：治理逻辑融入 ToolCallingAdvisor
- Spring AI 版：能讲清"我的 ToolGateway 和 2.0 的 ToolCallingAdvisor 设计一致"

### 简历交付

```text
设计并实现 Agent 工具调用的分层治理：ToolGateway 负责权限、参数校验、
超时、审计和错误归一化，模型只负责选择工具和生成参数。
```

### 本阶段面试问题

1. 为什么生产环境不能让模型直接操作数据库？
2. ToolGateway 和 ToolRegistry 的区别？
3. 工具失败为什么要变成 Observation？
4. Spring AI 的 @Tool 注解背后做了什么？
5. 如何在 Spring AI 的工具调用链里加入权限和审计？

---

## 第 3 阶段：ChatMemory 替换手写会话管理

目标：用 Spring AI `ChatMemory` + `MessageWindowChatMemory` 替换手写会话管理，重点解决 `compressMessages` 配对破坏隐患。

### 为什么做它

你当前 `AgentExecutor.compressMessages()`（第 344-369 行）用"保留前 2 条 + 后 K×2 条"的近似策略，注释自己承认只覆盖 95% 场景。多轮 tool_calls 配对被破坏会直接导致 400 错误。Spring AI 的 `MessageWindowChatMemory` 已经做对了精确配对。

### 任务

```text
1. 引入 Spring AI ChatMemory
2. 实现 JdbcChatMemoryRepository 接现有 MySQL
3. 用 MessageWindowChatMemory 替换 compressMessages
4. 验证多轮 tool_calls 配对不再被破坏
5. 新增 /api/v2/chat 支持 conversationId
6. 验证多轮对话能继续上下文
```

### 重点

- `ChatMemory` 接口、`ChatMemoryRepository` 抽象
- `MessageWindowChatMemory` 如何精确保留 system + 最近的 assistant/tool 配对
- ChatMemory Advisor 如何把 memory 嵌入 Advisor 链
- 你现有 `ConversationService` 的迁移路径（不删，对照保留）

> ⚠️ **2.0 breaking change 预警**：Spring AI 2.0 对 ChatMemory Advisor 有重大调整
> （旧 `ChatMemoryAdvisor` 接口移除、`MessageChatMemoryAdvisor`/`PromptChatMemoryAdvisor`
> 被简化合并、强制要求显式 conversation ID）。本阶段真正动手时，**API 名以
> `https://docs.spring.io/spring-ai/reference/api/chat-memory.html` 和
> `https://docs.spring.io/spring-ai/reference/upgrade-notes.html` 为准**，
> 不要凭 1.x 记忆写代码。

### Python 对照

- LangChain `RunnableWithMessageHistory` vs Spring AI ChatMemory Advisor
- LangChain `ConversationBufferMemory` vs Spring AI `MessageWindowChatMemory`

### Debug 断点

```text
ChatMemory Advisor.adviseRequest()  （类名以 2.0 官方文档为准）
MessageWindowChatMemory.add()
JdbcChatMemoryRepository.save()
```

### 验收标准

- 多轮 tool_calls 配对不再被破坏
- conversationId 隔离正确
- system prompt 保留
- 能讲清 MessageWindowChatMemory 和你 compressMessages 的差别

### 简历交付

```text
基于 Spring AI ChatMemory 实现会话记忆持久化，用 MessageWindowChatMemory
精确管理上下文窗口，避免 tool_calls 配对破坏导致的 400 错误。
```

### 本阶段面试问题

1. 大模型多轮对话为什么要管理上下文窗口？
2. 为什么 compressMessages 的近似裁剪会出问题？
3. MessageWindowChatMemory 是如何保证 tool_calls 配对的？
4. ChatMemory 和 ChatMemoryRepository 的职责怎么分？
5. 会话记忆如何按 conversationId 隔离？

---

## 第 4 阶段：Advisor 重写 RAG

> ✅ **状态：已完成（2026-06-28）**。三件套交付：`docs/study-notes/stage-04-advisor-rag-summary.md` + `stage-04-advisor-rag-code-reading-guide.md` + `springai/rag` 包内带教学注释的 Advisor / VectorStore 适配器 / Service / Controller。
>
> **实际落地补充**：
> - 选择自定义 `HybridRetrievalAdvisor`，而不是直接套 `QuestionAnswerAdvisor`，因为项目已有混合检索 + RRF + Rerank。
> - 新增 `SpringAiPgVectorStoreAdapter` 实现 Spring AI `VectorStore`，但底层复用现有 pgvector halfvec/HNSW 查询，不迁移表结构。
> - `/api/v2/rag/chat` 复用第 3 阶段的 `MessageChatMemoryAdvisor`，避免业务层重复保存消息。
> - 验证结果：`mvn test` 通过，40 个测试全部成功；临时用 `18081` 启动当前代码后，`POST /api/v2/rag/chat` 返回 `StatusCode=200`。
>
目标：用 Spring AI `Advisor` + `VectorStore` 重写现有 RAG 模块。

### 为什么做它

你已经有完整的 RAG 体系：

```text
KnowledgeBaseService
VectorSearchService
KeywordSearchService
HybridSearchService
RerankService
RagChatService
```

但它们是手写编排。Spring AI 的 Advisor 模式能把 RAG 编排成可插拔的链。

### 任务

```text
1. 实现 Spring AI VectorStore 适配现有 pgvector
2. 用 QuestionAnswerAdvisor 或自定义 RetrievalAdvisor 重写 RAG
3. 把 HybridSearchService / RerankService 接进 Advisor 链
4. 新增 /api/v2/rag/chat
5. 对比手写 RagChatService
```

### 重点

- Spring AI `VectorStore` 抽象、`PgVectorStore`
- `QuestionAnswerAdvisor` 的内置实现
- 自定义 Advisor：`retrieveDocuments()` → `rerank()` → `composePrompt()`
- 你的混合检索 + rerank 如何封装成 Advisor 链

### Python 对照

- LangChain `RetrievalQA` / `Runnable.rag` vs Spring AI `QuestionAnswerAdvisor`

### Debug 断点

```text
RetrievalAdvisor.adviseRequest()
VectorStore.similaritySearch()
HybridSearchService.search()
RerankService.rerank()
```

### 验收标准

- 现有 pgvector 数据能被 Spring AI VectorStore 检索
- 自定义 Advisor 能接通混合检索 + rerank
- 能讲清 Advisor 链和手写编排的差别
- RAG 效果不退化

### 简历交付

```text
基于 Spring AI Advisor 实现可插拔 RAG 链，整合向量检索、关键词检索、
rerank，支持业务知识库问答。
```

### 本阶段面试问题

1. Spring AI 的 Advisor 是什么？它和 AOP 有什么关系？
2. QuestionAnswerAdvisor 的工作原理？
3. 如何把混合检索和 rerank 封装成 Advisor？
4. RAG 检索不到内容时如何处理？
5. Advisor 链的顺序重要吗？

---

## 第 5 阶段：Spring AI 版 ReAct Agent + Trace

> ✅ **状态：已完成（2026-06-28）**。三件套交付：`docs/study-notes/stage-05-spring-ai-react-agent-summary.md` + `stage-05-spring-ai-react-agent-code-reading-guide.md` + `springai/agent` 包内带教学注释的显式 Spring AI ReAct 循环、v2 接口、agent_step trace 持久化。

目标：用 Spring AI `ChatClient.tools().stream()` 重写 AgentExecutor，对比手写版讲取舍，并接通 Trace。

### 为什么做它

你手写的 `AgentExecutor` 是 ReAct 循环的核心。Spring AI 帮你把循环封装了，但你要清楚：

```text
- 框架帮你做了什么（循环、工具调度、消息追加）
- 框架没做什么（你的 stopReason 体系、你的 pending_action 恢复）
```

### 任务

```text
1. 用 ChatClient.tools(...).stream() + ToolCallingAdvisor 重写 ReAct 循环
2. 自定义 ToolCallingAdvisor 子类（保留你的 stopReason 语义 + maxIterations 兜底）
3. 接通 Spring AI Observability + Micrometer
4. 把 ToolExecutionResult 落 agent_step 表
5. 新增 /api/v2/agent/chat
6. 对比手写 AgentExecutor
```

### 重点

- `ChatClient.tools(...)` + `ToolCallingAdvisor` 如何形成工具调用循环（2.0 的 advisor 可 re-enter 下游链）
- 2.0 的 ToolCallingAdvisor 和你的 AgentExecutor 对应关系
- Spring AI Observability 的 span 体系（基于 Micrometer）
- 你的 stopReason（FINAL_ANSWER / FINISH_TOOL / MAX_ITERATIONS / BLOCKED_ON_CONFIRM）如何在框架版保持
- 手写版的 maxIterations 兜底在框架版怎么实现（2.0 的 Advisor 循环需要自己加上限）

### Python 对照

- LangGraph `create_react_agent` vs Spring AI `ChatClient.tools().stream()` + Advisor 循环
- LangGraph `interrupt()` + `Checkpointer`（为下一阶段铺垫）

### Debug 断点

```text
SpringAiAgentService.chat()
ChatClient.prompt().tools(...).stream()
ToolCallingAdvisor（工具循环）
MicrometerObservationHandler.handle()
```

### 验收标准

- 框架版能完成多步 ReAct 推理
- stopReason 四种情况都能复现
- ToolExecutionResult 落表，可按 runId 回放
- 能讲清框架版和手写版的取舍
- 能讲清 maxIterations 在框架版怎么实现

### 简历交付

```text
基于 Spring AI 实现可观测 ReAct Agent，每一步 Thought/Action/Observation
带 trace_id 可回放，线上 Agent 异常可按 runId 排查。
```

### 本阶段面试问题

1. Spring AI 的 ChatClient.tools() 是怎么做 ReAct 循环的？
2. 框架版和你的手写 AgentExecutor 有什么取舍？
3. 怎么在 Spring AI 里实现 maxIterations 兜底？
4. Spring AI Observability 怎么用？
5. 线上 Agent 异常怎么排查？

---

## 第 6 阶段：Human Approval（自定义 Advisor）

目标：Spring AI 没有原生的人工审批中断/恢复，你自己实现，这是面试最强差异化亮点。

### 为什么是亮点

Spring AI 大多数教程只讲到"单 Agent + RAG + 记忆"。能实现"高风险动作暂停 → 用户确认 → 恢复执行"的人很少。你手写版已经有 `pending_action` + `messagesSnapshot` 基础，这一阶段用 Advisor 模式重新封装。

### 任务

```text
1. 自定义 ApprovalRequiredAdvisor
2. 状态持久化：pending_action + agent_run（沿用现有表结构）
3. 流式中断 + 恢复（最硬核部分）
4. 新增 /api/v2/agent/confirm 接口
5. 对比手写 PendingActionService
```

### 重点

- 自定义 Advisor 如何在工具调用前拦截
- 拦截后如何保存当前 Advisor 链状态
- 用户确认后如何恢复执行（不是从头跑）
- 流式输出时如何优雅中断
- Spring AI 的 ChatClient 调用是同步阻塞的，如何在 Advisor 里实现"暂停"
  - 方案：Advisor 里不真正阻塞，而是抛出特定异常/返回特定信号，业务层接住后持久化状态

### Python 对照

- LangGraph `interrupt()` + `Checkpointer` 是这个功能的"标准答案"
- 你的实现相当于在 Spring AI 里复刻 LangGraph 的 interrupt 机制

### Debug 断点

```text
ApprovalRequiredAdvisor.adviseRequest()
PendingActionService.createPendingForRun()
（用户确认后）
ReActAgentService.resumeWithObservation()
ApprovalRequiredAdvisor 恢复
```

### 验收标准

- 动作型工具不会自动执行
- 拦截后能创建 pending_action
- confirm 后工具真实执行
- Agent 从快照恢复，不从头跑
- 流式输出能优雅中断

### 简历交付

```text
基于 Spring AI 自定义 Advisor 实现高风险动作人工审批闭环：动作型工具调用
自动暂停、持久化 Agent 状态、用户确认后从快照恢复执行。对标 LangGraph 的
interrupt() + Checkpointer 机制。
```

### 本阶段面试问题

1. 为什么高风险动作不能让 Agent 自动执行？
2. Spring AI 没有原生人工审批，你怎么实现的？
3. 中断后如何保证 Agent 不从头跑？
4. 流式输出时怎么优雅中断？
5. 你的实现和 LangGraph 的 interrupt() 有什么异同？

---

## 第 7 阶段：Workflow Orchestrator（LangGraph4j）

> ✅ **状态：已完成（2026-06-29）**。三件套交付：`docs/study-notes/stage-07-workflow-orchestrator-summary.md` + `docs/study-notes/stage-07-workflow-orchestrator-code-reading-guide.md` + `springai/workflow/` 全量带注释代码。

目标：引入 LangGraph4j，实现复杂业务流程的图编排，对标 Python LangGraph。

### 为什么引入 LangGraph4j

Spring AI 的 Advisor 链只能做线性拦截，复杂状态机（RAG → 工具 → 审批 → 通知）表达不了。LangGraph4j 是 LangGraph 的 Java 移植，能用节点/边/状态机表达复杂流程，且能和 Spring AI 配合。

### 任务

```text
1. 引入 LangGraph4j 依赖
2. 定义 StateGraph：节点用 Spring AI ChatClient
3. 实现订单退款场景（RAG → 工具 → 审批 → 通知）
4. State 持久化 + 中断恢复
5. 新增 /api/v2/workflow/order-refund 接口
```

### 业务场景：订单售后处理

```text
用户：帮我看一下订单 O1001 是否能退款，如果能就通知客户。

Workflow:
1. queryOrderStatus(O1001)      ← 业务工具
2. queryKnowledge("退款规则")    ← RAG
3. Agent 判断是否满足退款条件    ← ChatClient
4. queryUserById(customerId)    ← 业务工具
5. queryKnowledge("通知模板")    ← RAG
6. sendNotification             ← pending_action（人工审批）
7. 用户确认后执行通知
8. Agent 总结处理结果
```

### 技术栈分工

| 模块 | 技术 | 职责 |
|---|---|---|
| Workflow 主流程 | LangGraph4j StateGraph | 节点/边/状态机 |
| 节点内部 LLM 调用 | Spring AI ChatClient | 单节点智能 |
| 工具执行 | Spring AI @Tool + 你的 ToolGateway | 受控工具 |
| RAG 检索 | Spring AI Advisor | 知识检索 |
| 人工审批 | 自定义 Advisor + pending_action | 高风险拦截 |
| Trace | Micrometer Observability | 全链路追踪 |

### 新增包

```text
src/main/java/com/example/aiagent/springai/workflow/
```

### Python 对照

- LangGraph4j 就是 LangGraph 的 Java 移植，对应关系几乎是 1:1
- 这一阶段的 Python 对照最直接：你写的每个 StateGraph 节点都能在 LangGraph 里找到对应

### Debug 断点

```text
WorkflowOrchestrator.run()
StateGraph.next()
节点内 ChatClient.prompt()
pending_action 创建 / 恢复
```

### 验收标准

- 复杂任务不是靠 prompt 硬凑
- 每个 workflow step 有状态
- step 失败可以重试或终止
- Agent 只在需要判断的步骤出现
- 高风险动作仍走 Human Approval

### 简历交付

```text
基于 LangGraph4j + Spring AI 实现图编排工作流，将复杂企业流程拆解为节点/边/状态机，
Agent 只在需要智能判断的局部步骤出现，主流程由后端 Workflow 控制。
```

### 本阶段面试问题

1. 为什么复杂业务不用纯 ReAct，要用 Workflow？
2. LangGraph4j 和 Spring AI 的 Advisor 链有什么区别？
3. Workflow 节点状态怎么持久化？
4. Workflow 失败如何重试？
5. 你怎么决定一段业务用 Workflow 还是纯 Agent？

---

## 第 8 阶段：Reflection + Evaluation

> ✅ **状态：已完成（2026-06-29）**。三件套交付：`docs/study-notes/stage-08-reflection-evaluation-summary.md` + `docs/study-notes/stage-08-reflection-evaluation-code-reading-guide.md` + `springai/review/` 带教学注释代码。
>
> **实际落地补充**：
> - 第八阶段先落“规则门禁 + 可开关 LLM Judge”，不强依赖额外 Spring AI Bench starter。
> - `ReviewAdvisor` 当前先接到 Spring AI RAG 主链路，优先验证“引用来源 / JSON 合法 / 未确认动作幻觉”三类规则。
> - 新增 `/api/v2/review/verify` 作为第八阶段独立验收接口，方便在 Apifox 和断点里单独观察门禁行为。
> - `EvaluationService` 已把 `dimensions.answer` 从占位字段补成真实执行链路，并新增 `answerPassRate` 指标。

目标：模型输出前做校验，接通你现有的评测模块，形成"trace → 指标 → 回归评测"闭环。

### 任务

```text
1. 自定义 ReviewAdvisor（输出前校验）
2. 规则校验：RAG 来源引用、JSON 合法性、未执行动作幻觉
3. LLM-as-Judge：用另一个 LLM 评审输出
4. 接现有 EvaluationService 做回归评测
5. 形成指标闭环：trace → 指标 → 评测
```

### 校验内容

```text
- 是否引用了 RAG 来源
- 工具结果是否为空
- JSON 是否合法
- 是否声称执行了实际没有执行的动作（幻觉拦截）
- 是否越权访问数据
- 是否触发敏感内容
- 是否需要人工兜底
```

### 新增类

```text
src/main/java/com/example/aiagent/springai/advisor/ReviewAdvisor.java
src/main/java/com/example/aiagent/springai/advisor/RuleBasedReviewer.java
src/main/java/com/example/aiagent/springai/advisor/LlmJudgeReviewer.java
```

### 验收标准

- 至少能拦住"我已经发送通知"但 pending_action 未确认的幻觉
- RAG 问答能检查是否有引用来源
- JSON 输出能检查格式合法性
- 高风险失败能返回诚实兜底信息
- 评测指标能回归

### 简历交付

```text
设计输出质量门禁：自定义 ReviewAdvisor 在最终输出前做规则校验和 LLM-as-Judge
评审，拦截动作幻觉、格式错误，并接入回归评测形成指标闭环。
```

### 本阶段面试问题

1. 什么是 LLM-as-Judge？
2. 如何拦住"已经执行动作"的幻觉？
3. Reflection 应该在什么时机做？
4. 评测指标怎么设计？
5. 质量门禁失败后如何降级？

---

## 第 9 阶段：Multi-Agent（最小 supervisor 模式）

> ✅ **状态：已完成（2026-06-30）**。三件套交付：`docs/study-notes/stage-09-multi-agent-supervisor-summary.md` + `docs/study-notes/stage-09-multi-agent-supervisor-code-reading-guide.md` + `springai/multiagent/` 带教学注释代码。
>
> **实际落地补充**：
> - 第九阶段没有做“自由协作群聊”，而是刻意收缩成 `Supervisor -> Planner / Retriever / Tool / Reviewer` 的最小 supervisor 模式。
> - 继续复用第七阶段的 `LangGraph4j + agent_run` 账本，不新开 multi-agent 专用表，重点演示“编排层变化，但运行总账统一”。
> - 当前 `ToolAgent` 白名单只放 `queryOrderStatus` / `queryUserById`，不把动作型工具审批再掺进来，避免第九阶段重点跑偏。
> - 已验证结果：`mvn -Dtest=MultiAgentSupervisorServiceTest test` 通过，覆盖 reviewer 正常收口和 supervisor 超轮数主动刹车两条关键路径。

结论：最后做，且重点是"能讲清为什么大多数业务不该用 Multi-Agent"。

### 角色划分

```text
SupervisorAgent
-> PlannerAgent
-> RetrieverAgent
-> ToolAgent
-> ReviewerAgent
```

| Agent | 职责 |
|---|---|
| SupervisorAgent | 总控、分配任务、决定结束 |
| PlannerAgent | 拆任务 |
| RetrieverAgent | 查知识库 |
| ToolAgent | 调业务工具 |
| ReviewerAgent | 检查结果 |

### 上线约束

```text
- 最大协作轮数
- 最大 token 成本
- 每个 Agent 有工具白名单
- 最终答案只能由 Supervisor 或 Reviewer 汇总
- 每个 Agent 的输入输出都要 trace
```

### 验收标准

- 实现最小 supervisor 模式
- 能讲清 Multi-Agent 的成本和不可控性
- 能讲清"什么场景才值得上 Multi-Agent"

### 简历交付

```text
研究并实现 LangGraph4j supervisor 多智能体协作模式，明确其适用场景边界，
在实际业务中优先用单 Agent + Workflow + 多工具解决问题。
```

### 本阶段面试问题

1. 多 Agent 协作的成本有哪些？
2. 什么场景才值得上 Multi-Agent？
3. Supervisor 模式如何防止失控？
4. Multi-Agent 和单 Agent + Workflow 怎么选？
5. 多 Agent 系统如何 trace 和审计？

---

## 第 9.5 阶段：`/chat-graph` 结构化多意图与任务总账生产化补强

> ✅ **状态：已完成（2026-07-13）**。三件套交付：
> `docs/study-notes/stage-09.5-customer-multi-intent-orchestration-summary.md` +
> `stage-09.5-customer-multi-intent-orchestration-code-reading-guide.md` +
> `customer/agent/orchestration/` 与 AgentGraph 内带教学注释的结构化多意图代码。

### 为什么补强

第 9 阶段证明了最小 supervisor 模式，但它是独立教学接口，没有客服域的 tenant/customer/order 权限、
Human Approval 和 `/chat-graph` checkpoint。核心接口仍依赖一次 ToolExecution LLM 自行处理全部诉求，
存在多意图静默遗漏风险。

### 本阶段任务

```text
1. 定义 CustomerTaskPlan / TaskSpec / TaskResult / TaskStatus
2. Spring AI Structured Output Planner + 规则超时兜底
3. TaskCompletenessGate 校验和恢复显式遗漏
4. taskType -> AgentRole -> ToolCallback 确定性路由
5. ToolExecution 按 taskId 逐项执行和隔离上下文
6. TaskAggregator 核对全部任务终态并表达部分成功
7. 响应和前端暴露 taskPlan/taskResults/taskSummary/outcome
8. 修复重复意图识别、request.orderNo 丢失、跨租户 resume 三个安全问题
```

### 实际验收

```text
mvn test
Tests run: 121, Failures: 0, Errors: 0, Skipped: 0

frontend/npm run build
vue-tsc + vite build 成功，2382 modules transformed

真实 HTTP（安全降级模式）
“我要退货，另外帮我开票”
-> 2 个 task
-> AFTER_SALES_AGENT / INVOICE_AGENT
-> 两项 NEED_CLARIFICATION
-> terminalComplete=true
```

同时验证：body `orderNo` 真正进入授权上下文、同租户跨客户订单被拒绝、跨租户手动 resume 返回 HTTP 400。

### 后续商用路线

完整路线见：

```text
docs/customer-service-agent-enterprise-commercialization-master-plan.md
```

第 9.6 阶段已完成：`CustomerSpecialistAgentRegistry` 为七个客服角色提供可验证的任务类型、工具声明和执行协议；
`CustomerKnowledgeRetrievalRouter` 为 KnowledgeAgent 增加受预算的 Multi-Query 与 Exact Recall，仍复用现有
Dense + Sparse + RRF + Rerank。`mvn test` 实测 127 tests 全绿。下一阶段只推进第 9.7：并行、超时、重试、幂等与成本预算。

---

## 第 10 阶段：RAG 与向量数据库补强（PaddleOCR-VL 接口协议 JSON）

> ✅ **状态：已完成（2026-06-30）**。三件套交付：`docs/study-notes/stage-10-rag-vector-jtb-summary.md` + `docs/study-notes/stage-10-rag-vector-jtb-code-reading-guide.md` + `springai/rag/jtb/`、`pgmapper/rag_*` 带教学注释代码。
>
> **实际落地补充**：
> - 基于 `JTB.pdf_by_PaddleOCR-VL-1.6.json` 做真实 OCR 版面文档入库，而不是固定长度切片 demo。
> - 新增 `rag_document` / `rag_chunk` / `rag_chunk_embedding` / `rag_retrieval_log`，字段全部带数据库注释。
> - 切片策略采用 `section_text` / `interface_spec` / `table_schema` / `code_reference` / `image_context`。
> - 新增 `/api/debug/rag/jtb/import`、`/api/debug/rag/jtb/search`、`/api/debug/rag/jtb/chunks/{chunkId}` 三个可 Apifox 调试接口。
> - 已验证结果：`mvn -DskipTests compile` 通过；接口运行需先执行 `docs/sql/postgresql-schema.sql` 并确保 embedding 服务可用。

目标：把通用 RAG 能力补强到“接口协议类 OCR JSON 文档”的生产级入库、切片、向量化和 debug 检索。

### 为什么做它

普通 Tika 文本解析 + 固定字符切片无法处理接口协议文档中的表格关系。

这类文档的知识单元往往是：

```text
接口标题
+ 业务描述
+ 接口定义表
+ 请求报文字段表
+ 表号 / 页码 / IPCType / URL / HTTP 方法
```

如果切散，RAG 会漏字段、漏 URL 或把同名字段混到其他接口。

### 本阶段面试问题

1. 为什么接口协议文档不能按固定长度切片？
2. `interface_spec` 和 `table_schema` 为什么要同时保留？
3. pgvector 的 HNSW 查询为什么强调 `ORDER BY embedding <=> query LIMIT n`？
4. metadata filter 在 RAG 里解决什么问题？
5. 为什么 OCR 入库要保留 `content_raw`？

---

## 每次 debug 的固定汇报格式

```text
阶段：第 X 阶段
断点：类名.方法名()
当前变量：
- toolName =
- arguments =
- hasToolCalls =
- stopReason =
- messages.size =
- steps.size =
我不理解的是：
```

工具调用问题：

```text
toolCallId =
toolName =
arguments =
ToolExecutionResult.status =
ToolExecutionResult.errorMessage =
Observation =
```

恢复问题：

```text
runId =
pendingActionId =
run.status =
iterationOffset =
messagesSnapshot 最后一条 role =
恢复前是否追加 tool message =
```

## 面试总表达

```text
我做的是一个基于 Spring Boot 4 + Spring AI 2.0 的企业级 AI Agent 后端系统。
我先手写了 ReAct 循环、工具注册、上下文压缩、状态恢复的底层实现，理解原理后
用 Spring AI 2.0 重新实现了一遍，清楚框架帮我省了什么、隐藏了什么。
有意思的是，我手写 ToolGateway 是为了把工具治理从执行器里解耦，
后来发现 Spring AI 2.0 的官方设计（ToolCallingAdvisor）和我不谋而合——
把工具执行从 ChatModel 里移除，统一交给 Advisor。
系统支持 ReAct 多步推理、Tool Calling、RAG、MCP、动作型工具人工确认、
Agent run 状态持久化和恢复。模型只负责理解任务、选择工具和生成参数，
真正的工具执行、权限校验、参数校验、审计、超时和错误兜底都在后端完成。
对复杂业务流程，我用 LangGraph4j 控制主流程，让 Agent 只处理局部智能判断。
```

重点突出：

- Java 后端工程能力 + Spring Boot 3→4 大版本迁移经验
- Spring Boot 4 + Spring AI 2.0 最新栈生产代码组织能力
- Agent / RAG / Tool Calling / MCP 落地能力
- 工具安全意识（ToolGateway → ToolCallingAdvisor + 人工审批）
- Trace 和可观测性意识
- Workflow 控制复杂业务的能力
- 手写底层 + 框架抽象的双层理解（差异化亮点）

## 下一步执行指令

下一次直接说：

```text
开始第 0.5 阶段技术栈升级，请你带我落地并 debug。
```

我会按下面顺序带你做：

```text
1. 备份当前 pom.xml（双轨并存，确认升级不影响 git 历史）
2. 升级 Spring Boot parent 3.3.6 → 4.0.x
3. 升级 MyBatis-Plus，处理 mybatis-spring 版本冲突坑
4. 逐个修编译错误（Jakarta EE / Servlet API 变更）
5. 跑通现有所有接口冒烟测试
6. 现有单测作为辅助回归可跑，但阶段学习验收以 Apifox 接口调用和断点 debug 为主
7. 引入 spring-ai-openai-spring-boot-starter 2.0
8. 配置 Spring AI 2.0 的 OpenAI 兼容模型
9. 回答本阶段 5 个面试问题
10. 写简历 bullet point
```
