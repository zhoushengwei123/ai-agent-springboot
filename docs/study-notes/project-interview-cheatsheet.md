# AI Agent Spring Boot 项目面试速查版

## 1. 30 秒项目介绍

```text
这是一个基于 Spring Boot 4 和 Spring AI 2.0 的 AI Agent 学习项目。
我从普通大模型聊天开始，逐步实现了多轮记忆、Tool Calling、ReAct Agent、RAG、pgvector 向量检索、Hybrid Search、Rerank、Human Approval、Workflow、Review/Evaluation、Multi-Agent 和 MCP。

这个项目的重点不是做一个聊天 Demo，而是把生产级 Agent 后端里的核心机制拆开实现，并且每一步都有 trace、数据库记录、调试接口和学习文档。
```

---

## 2. 2 分钟项目讲法

```text
这个项目我按“从底层协议到框架抽象”的路线做。

第一层是基础大模型调用：
用 Spring Boot 调 OpenAI 兼容 Chat API，支持普通聊天、SSE 流式输出、多轮会话保存。

第二层是工具调用：
我先手写 ToolGateway 和 OpenAI tool_calls 协议，理解模型如何返回工具名和参数；
然后用 Spring AI 2.0 的 @Tool、ToolCallingAdvisor 重写，形成手写版和框架版对照。

第三层是 Agent：
我实现了 ReAct 循环，支持 Thought、Action、Observation、maxIterations、stopReason、agent_run 和 agent_step 回放。
同时对动作型工具做 Human Approval，模型只能提议发送通知，真正执行前必须进入 pending_action 等用户确认。

第四层是 RAG：
先做基础文档切片、Embedding 和向量检索；
再升级到 PostgreSQL pgvector、HNSW、Hybrid Search、RRF、Rerank；
最后针对 PaddleOCR-VL 解析出来的接口协议 JSON 做结构化切片和 metadata filter。

第五层是生产化编排：
我用 LangGraph4j 实现订单退款 Workflow，支持 checkpoint 和审批后恢复；
又实现了 ReviewAdvisor 做最终输出门禁，并接 Evaluation 做回归评测；
最后做了最小 supervisor 模式的 Multi-Agent，强调轮数上限、token 预算和角色白名单。

所以这个项目可以证明我不是只会调 API，而是理解 Agent 后端里的工具、记忆、检索、审批、工作流、评测和可观测性。
```

---

## 3. 简历项目描述

### 推荐写法

```text
AI Agent 后端学习项目：基于 Spring Boot 4、Spring AI 2.0、LangGraph4j、PostgreSQL/pgvector 实现生产级 Agent 核心机制，覆盖 Chat、Memory、Tool Calling、ReAct、RAG、Human Approval、Workflow、Evaluation、Multi-Agent、MCP 等能力。
```

### 简历亮点 1：Agent 与工具调用

```text
- 实现手写版 ReAct Agent 与 Spring AI 版 Agent 双轨架构，支持 tool_calls 解析、ToolCallback 执行、maxIterations、stopReason、agent_run/agent_step trace 回放。
- 设计 ToolGateway、ToolPolicy、ToolRiskLevel，对查询型工具和动作型工具做风险隔离，并记录工具调用审计日志。
```

### 简历亮点 2：Human Approval

```text
- 基于 Spring AI Advisor 扩展实现 Human Approval 机制，在动作型工具执行前创建 pending_action 并中断，用户确认后从 Message 快照恢复 Agent 执行，避免模型直接执行高风险副作用操作。
```

### 简历亮点 3：企业级 RAG

```text
- 实现从文档上传、Tika 解析、递归切分、Embedding、pgvector/HNSW 向量检索到 Hybrid Search、RRF、Rerank、引用返回和评测闭环的完整 RAG 链路。
- 针对 PaddleOCR-VL 接口协议 JSON 设计结构化切片方案，支持 interface_spec、table_schema、section_text 等 chunk 类型及 metadata filter 检索。
```

### 简历亮点 4：Workflow 与 Multi-Agent

```text
- 使用 LangGraph4j 实现订单退款 Workflow，支持 StateGraph 节点编排、checkpoint 持久化、人工审批中断和确认后恢复。
- 实现最小 supervisor 模式 Multi-Agent，包含 Planner、Retriever、Tool、Reviewer 等角色，并加入协作轮数、token 预算和工具白名单约束。
```

---

## 4. 面试官常问追问与回答

### 4.1 你这个项目和普通 ChatGPT 套壳有什么区别？

回答：

```text
普通套壳主要是把用户消息转发给模型，再把答案返回。

我这个项目重点在后端 Agent 机制：
1. 有多轮会话持久化和窗口记忆；
2. 有工具调用和工具风险控制；
3. 有 ReAct 循环和每一步 trace；
4. 有 Human Approval，模型不能直接执行高风险动作；
5. 有 RAG 的入库、检索、Rerank、引用和评测；
6. 有 Workflow checkpoint 和恢复；
7. 有 Multi-Agent supervisor 治理；
8. 有 MCP 标准化工具协议。

所以它不是单纯问答页面，而是学习生产级 Agent 后端架构的项目。
```

---

### 4.2 为什么要保留手写版和 Spring AI 版两套？

回答：

```text
手写版用于理解底层协议，比如 OpenAI messages、tool_calls、role=tool、工具参数 JSON、循环终止条件。

Spring AI 版用于学习框架抽象，比如 ChatClient、Advisor、ChatMemory、ToolCallback、ToolCallingAdvisor。

两套并存的好处是：
1. 面试时能讲清框架背后到底做了什么；
2. 出问题时知道是协议层问题还是框架使用问题；
3. 后续迁移框架时，手写版可以作为行为基准。
```

---

### 4.3 RAG 为什么要做 Hybrid Search 和 Rerank？

回答：

```text
单纯向量检索适合语义相似问题，但对字段名、接口编号、订单号、政策条款这类精确匹配不一定稳定。

Hybrid Search 把向量召回和关键词召回结合起来：
1. 向量检索负责语义相似；
2. 关键词/BM25 负责精确命中；
3. RRF 把两路结果融合；
4. Rerank 再对候选结果做精排。

这样比单纯 topK 向量搜索更接近企业知识库的真实做法。
```

---

### 4.4 Human Approval 为什么不能简单地 confirm 后重新问一遍模型？

回答：

```text
不能从头重跑，因为用户确认的是上一次模型提出的那个具体动作。

如果重新问一遍模型，模型可能重新规划：
1. 参数可能变；
2. 工具可能变；
3. 执行路径可能变；
4. 用户确认对象和真正执行对象不一致。

所以正确做法是：
模型提出动作时保存上下文快照和工具参数；
confirm 后执行同一个工具调用；
再把执行结果作为 Observation 追加回原上下文，从快照恢复。
```

---

### 4.5 Workflow 和 ReAct Agent 怎么选？

回答：

```text
如果任务是开放式探索，比如用户问一个复杂问题，需要模型自己决定查什么工具、怎么分步推理，可以用 ReAct Agent。

如果业务流程稳定，比如退款、审批、通知、风控，这类步骤和分支都比较明确，就应该用 Workflow。

Workflow 的好处是：
1. 节点清楚；
2. 状态可见；
3. 审批点明确；
4. 可以 checkpoint 恢复；
5. 出错能定位是哪一步。

所以我的项目里，普通工具问答用 ReAct，订单退款这种固定业务流程用 LangGraph4j Workflow。
```

---

### 4.6 Multi-Agent 是不是越多越好？

回答：

```text
不是。

Multi-Agent 会带来更高 token 成本、更长链路、更难调试的问题。
只有当子任务真的异构，比如规划、检索、工具调用、审查这些角色目标差异明显时，才值得拆成多个 Agent。

我的项目没有做自由群聊式 Multi-Agent，而是做最小 supervisor 模式：
Supervisor 控制流程，Planner 规划，Retriever 检索，Tool 补事实，Reviewer 收口。
同时加了最大协作轮数、token 预算和工具白名单，避免系统失控。
```

---

## 5. 项目功能和接口速查

| 功能 | 接口 |
|---|---|
| 普通聊天 | `POST /api/chat` |
| 流式聊天 | `POST /api/chat/stream` |
| 手写工具调用 | `POST /api/chat/tools` |
| Spring AI Chat | `POST /api/v2/chat` |
| Spring AI Memory | `POST /api/v2/chat/memory` |
| Spring AI Tool Calling | `POST /api/v2/agent/tools` |
| 手写 ReAct Agent | `POST /api/agent/chat` |
| Spring AI Agent | `POST /api/v2/agent/chat` |
| Agent 流式输出 | `POST /api/v2/agent/stream` |
| Agent 审批确认 | `POST /api/v2/agent/confirm/{pendingActionId}` |
| pending action 查询 | `GET /api/pending-actions/{id}` |
| pending action 确认 | `POST /api/pending-actions/{id}/confirm` |
| 知识库上传 | `POST /api/knowledge/upload` |
| 知识库检索 | `POST /api/knowledge/search` |
| RAG 聊天 | `POST /api/chat/rag` |
| Spring AI RAG | `POST /api/v2/rag/chat` |
| Rerank 调试 | `POST /api/knowledge/rerank/debug` |
| Workflow 退款 | `POST /api/v2/workflow/order-refund` |
| Workflow 审批确认 | `POST /api/v2/workflow/order-refund/{pendingActionId}/confirm` |
| Review 门禁验证 | `POST /api/v2/review/verify` |
| Evaluation 运行 | `POST /api/evaluation/run` |
| Multi-Agent | `POST /api/v2/multi-agent/supervisor` |
| MCP 单端点 | `POST /mcp` |
| MCP Client 工具列表 | `GET /api/mcp/client/tools` |
| OCR JSON RAG 导入 | `POST /api/debug/rag/jtb/import` |
| OCR JSON RAG 检索 | `POST /api/debug/rag/jtb/search` |

---

## 6. 最推荐现场演示路线

如果面试官让现场演示，不要把所有功能都点一遍，推荐只演示三条线。

### 演示 1：Agent 工具调用 + 审批

```text
POST /api/v2/agent/chat
问题：请给用户 user:1 发送一条站内通知，内容是测试消息。

预期：
返回 stopReason = BLOCKED_ON_CONFIRM
返回 pendingActionId
说明模型没有直接执行动作型工具。

再调用：
POST /api/v2/agent/confirm/{pendingActionId}

预期：
通知模拟发送成功，Agent 从快照恢复并返回最终答案。
```

讲解重点：

```text
这条线证明项目有工具风险控制和 Human Approval。
```

### 演示 2：RAG 检索

```text
POST /api/knowledge/search
问题：退款规则 / 年假有几天 / baseInfoCompany 接口怎么调用
```

讲解重点：

```text
这条线证明项目不是只调模型，而是有知识库、向量检索、关键词检索、Rerank 和引用来源。
```

### 演示 3：Workflow 订单退款

```text
POST /api/v2/workflow/order-refund
orderNo = O1001
userMessage = 帮我看一下订单 O1001 是否能退款，如果能就通知客户。
```

讲解重点：

```text
这条线证明复杂业务流程没有完全交给 Agent 自由发挥，而是用 Workflow 明确控制节点、状态、审批和恢复。
```

---

## 7. 面试风险点和诚实说法

### 风险点 1：这是学习项目，不是生产系统

建议说法：

```text
这个项目主要用于学习和面试展示，还没有按真实生产系统补齐鉴权、租户隔离、限流、审计合规、监控告警和压测。
但 Agent 核心链路，比如工具调用、RAG、审批、trace、workflow、评测，都已经按生产思路拆出来了。
```

### 风险点 2：本地模型能力有限

建议说法：

```text
项目默认可以接本地 llama.cpp / Qwen，也可以通过 OpenAI 兼容配置切到 DeepSeek 或其他在线模型。
本地模型主要用于低成本学习和调试，真实效果上线还需要根据业务选择更稳定的模型和评测集。
```

### 风险点 3：Multi-Agent 不一定适合所有业务

建议说法：

```text
我在项目里刻意没有把 Multi-Agent 做成自由群聊，而是做 supervisor 模式。
因为企业项目更关注可控性、成本和可追踪性，不是 Agent 数量越多越好。
```

---

## 8. 最后一句收口

```text
这个项目最大的价值是：我不是只学会了 Spring AI 怎么调模型，而是把 Agent 后端真正难的部分，包括工具、记忆、RAG、审批、工作流、评测、多 Agent 和 MCP，都用 Java / Spring Boot 体系落了一遍。
```
