# 基于 Spring AI 的企业级 Agent 学习项目设计文档

## 1. 项目结论

推荐项目：**企业售后工单智能处置 Agent 平台**。

这个项目不是单纯为了学习 Spring AI 做的聊天 Demo，而是模拟真实企业里的售后、客服、运营、财务、法务等多部门协作场景。它的核心价值是：让 Agent 在企业规则约束下，完成工单理解、知识检索、业务查询、方案生成、审批流转、动作执行和审计追踪。

这个项目能覆盖的技术能力包括：

- Spring AI 的 `ChatClient`、`Tool Calling`、`Advisor`、`ChatMemory`、`VectorStore`、`RAG`、结构化输出、MCP。
- 企业后端常见能力：权限、租户隔离、状态机、审批、审计、异步任务、幂等、重试、监控。
- AI 应用核心能力：RAG、工具调用、Agent 编排、人工确认、Prompt 安全、模型调用日志、成本统计。

面试定位：**Java 后端中级偏上 + AI 应用工程能力**。

## 2. 业务背景

企业售后团队每天会处理大量客户工单，例如：

- 订单未发货。
- 物流异常。
- 发票开具失败。
- 账号权限异常。
- 客户要求退款。
- 客户投诉服务质量。
- 合同条款与售后政策冲突。
- 高价值客户要求 SLA 赔付。

传统处理方式的问题：

- 客服需要在多个系统之间来回查询，效率低。
- 新员工不熟悉 SOP，处理质量不稳定。
- 政策、合同、产品文档分散，容易引用错误信息。
- 高风险动作依赖人工经验，缺少统一审批和审计。
- 管理者难以复盘每个工单为什么这样处理。

Agent 平台要解决的问题：

- 自动理解工单意图。
- 自动检索企业知识库。
- 自动调用订单、客户、物流、发票、合同等系统。
- 自动生成处理建议。
- 对低风险动作自动执行。
- 对高风险动作进入人工审批。
- 全链路记录 Agent 推理过程和工具调用过程。

## 3. 项目目标

### 3.1 业务目标

系统需要支持以下闭环：

```text
客户提交工单
-> Agent 理解问题
-> 查询业务数据
-> 检索知识库依据
-> 生成处理方案
-> 判断是否需要执行动作
-> 低风险动作自动执行
-> 高风险动作人工确认
-> 更新工单
-> 记录审计
```

### 3.2 技术目标

技术上需要体现以下能力：

- 使用 Spring AI 接入大模型，而不是手写 HTTP 调用。
- 使用 Spring AI 的工具调用能力，把业务服务暴露给 Agent。
- 使用 Advisor 组合 Memory、RAG、Tool Calling、审计等能力。
- 使用 VectorStore 构建企业知识库。
- 使用状态机管理 Agent 多步骤执行过程。
- 使用审批机制控制高风险业务动作。
- 使用审计日志保证可追踪、可排查、可复盘。

### 3.3 非目标

第一版不做以下内容：

- 不做完整客服系统。
- 不做复杂 CRM。
- 不做真实支付退款。
- 不让 Agent 直接操作数据库。
- 不让 Agent 自由调用任意内部接口。
- 不把所有业务判断都交给大模型。

这些能力可以模拟，但必须保留企业系统的安全边界。

## 4. 技术栈

推荐技术栈：

```text
Java 21
Spring Boot 3.4+
Spring AI 2.0.x
Spring Security
Spring Data JPA / MyBatis-Plus
PostgreSQL + pgvector
Redis
RabbitMQ / Kafka
Flyway
OpenAPI / Swagger
Micrometer + OpenTelemetry
Docker Compose
```

模型层：

```text
Chat Model: OpenAI-compatible / Ollama / DashScope / Azure OpenAI
Embedding Model: bge-m3 / text-embedding-3-large / 本地 embedding 服务
Rerank Model: bge-reranker / LLM-as-a-Judge
```

Spring AI 能力：

```text
ChatClient
ToolCallback / @Tool
ToolCallingAdvisor
ToolCallbackResolver
Advisor Chain
ChatMemory
VectorStore
QuestionAnswerAdvisor
RetrievalAugmentationAdvisor
Structured Output
MCP Client / MCP Server
Observability
```

## 5. Spring AI 能力映射

| 项目能力 | Spring AI 对应能力 | 作用 |
|---|---|---|
| 调用大模型 | `ChatClient` | 统一模型调用入口，替代手写 HTTP 请求 |
| 工具调用 | `@Tool` / `ToolCallback` | 把 Java 方法暴露给模型调用 |
| 工具调用循环 | `ToolCallingAdvisor` | 管理模型请求工具、执行工具、回传结果、继续生成回答 |
| 会话上下文 | `ChatMemory` | 保留必要上下文，避免每次都从零开始 |
| RAG 问答 | `QuestionAnswerAdvisor` / `RetrievalAugmentationAdvisor` | 检索知识库并增强模型回答 |
| 向量库 | `VectorStore` | 屏蔽不同向量数据库实现 |
| 结构化输出 | Structured Output | 把模型输出映射为 Java 对象 |
| 外部工具生态 | MCP | 对接外部工具、资源、提示词 |
| 可观测性 | Observability | 记录模型调用、Advisor、工具调用的指标和链路 |

官方参考：

- Spring AI `ChatClient`: https://docs.spring.io/spring-ai/reference/api/chatclient.html
- Spring AI Tool Calling: https://docs.spring.io/spring-ai/reference/api/tools.html
- Spring AI Advisors: https://docs.spring.io/spring-ai/reference/api/advisors.html
- Spring AI Chat Memory: https://docs.spring.io/spring-ai/reference/api/chat-memory.html
- Spring AI RAG: https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html

## 6. 总体架构

```text
client
  |
  v
api-gateway / backend-api
  |
  +-- ticket-service
  +-- agent-service
  +-- knowledge-service
  +-- tool-service
  +-- approval-service
  +-- audit-service
  +-- integration-service
  |
  v
PostgreSQL + pgvector / Redis / MQ
  |
  v
LLM Provider / Embedding Provider / Rerank Provider / MCP Server
```

建议先做单体模块化架构，不要一开始拆微服务。

推荐包结构：

```text
com.example.servicedesk
  common
    config
    exception
    response
    security
    tenant
    idempotent
  ticket
    controller
    service
    repository
    entity
    dto
  agent
    controller
    service
    domain
    state
    advisor
  tool
    definition
    business
    policy
    execution
  knowledge
    controller
    service
    document
    chunk
    retriever
  approval
    controller
    service
    entity
  audit
    service
    entity
  integration
    crm
    order
    logistics
    invoice
    contract
```

为什么先用模块化单体：

- 开发和调试成本低。
- 事务边界更清晰。
- 学习 Spring AI 时不用被微服务治理分散注意力。
- 后续可以按模块拆分为微服务。

## 7. 核心业务流程

### 7.1 工单处理流程

```text
1. 用户提交工单。
2. 系统保存工单和用户消息。
3. Agent 创建 agent_run。
4. Agent 读取工单内容和历史消息。
5. Agent 使用结构化输出识别意图、问题类型、紧急程度。
6. Agent 调用只读工具查询客户、订单、物流、合同等数据。
7. Agent 使用 RAG 检索企业知识库。
8. Agent 生成处理方案。
9. 系统判断方案中是否包含高风险动作。
10. 如果是低风险动作，直接执行。
11. 如果是高风险动作，创建 pending_action 和 approval_task。
12. 人工审批通过后，恢复 Agent 执行。
13. Agent 生成最终回复和处理记录。
14. 工单状态更新。
15. 全链路审计落库。
```

### 7.2 Agent 执行流程

```mermaid
flowchart TD
    A["创建 agent_run"] --> B["加载工单上下文"]
    B --> C["ChatClient 发起模型调用"]
    C --> D{"模型是否请求工具"}
    D -->|否| E["生成最终结果"]
    D -->|是| F["ToolCallingAdvisor 处理工具调用"]
    F --> G{"工具是否为高风险动作"}
    G -->|否| H["执行工具并返回结果"]
    G -->|是| I["创建待审批动作"]
    H --> C
    I --> J["agent_run 进入 WAITING_APPROVAL"]
    J --> K["人工审批"]
    K --> L{"审批是否通过"}
    L -->|通过| M["恢复 Agent 并注入审批结果"]
    L -->|拒绝| N["生成替代处理方案"]
    M --> C
    N --> E
    E --> O["写入审计和工单记录"]
```

## 8. Agent 设计

### 8.1 Agent 类型

第一版建议设计 3 类 Agent：

| Agent | 职责 |
|---|---|
| `TicketTriageAgent` | 工单分类、优先级判断、客户情绪识别 |
| `TicketResolutionAgent` | 查询业务数据、检索知识库、生成处理方案 |
| `ActionExecutionAgent` | 执行动作或创建审批任务 |

不要一开始设计一个万能 Agent。

原因：

- 职责拆开后 Prompt 更稳定。
- 工具权限更容易控制。
- 审计日志更容易看。
- 后续可以单独优化某个 Agent。

### 8.2 Agent 状态机

推荐状态：

```text
CREATED
RUNNING
WAITING_TOOL
WAITING_APPROVAL
APPROVED
REJECTED
EXECUTING_ACTION
COMPLETED
FAILED
CANCELLED
TIMEOUT
```

状态含义：

| 状态 | 含义 |
|---|---|
| `CREATED` | Agent 任务已创建，但还没开始执行 |
| `RUNNING` | Agent 正在推理或调用工具 |
| `WAITING_TOOL` | 等待外部工具返回 |
| `WAITING_APPROVAL` | 等待人工审批 |
| `APPROVED` | 高风险动作已审批通过 |
| `REJECTED` | 高风险动作被拒绝 |
| `EXECUTING_ACTION` | 正在执行业务动作 |
| `COMPLETED` | Agent 执行完成 |
| `FAILED` | 执行失败 |
| `CANCELLED` | 人工取消 |
| `TIMEOUT` | 超时结束 |

为什么要有状态机：

- Agent 不是一次请求就能完成复杂业务。
- 工具调用可能失败或超时。
- 人工审批可能隔几分钟甚至几小时才完成。
- 状态机可以支持恢复、重试、补偿和审计。

### 8.3 Agent 运行记录

每次执行都要创建 `agent_run`：

```text
agent_run
  id
  tenant_id
  ticket_id
  agent_type
  status
  current_step
  max_steps
  model_name
  input_summary
  final_answer
  error_message
  started_at
  completed_at
  created_by
  created_at
  updated_at
```

每一步推理都要创建 `agent_step`：

```text
agent_step
  id
  agent_run_id
  step_no
  step_type
  prompt_snapshot
  model_response
  reasoning_summary
  token_usage
  latency_ms
  created_at
```

注意：不要保存完整敏感 Prompt，生产环境要做脱敏和权限控制。

## 9. 工具调用设计

### 9.1 工具分类

工具必须分级：

| 等级 | 类型 | 示例 | 是否允许自动执行 |
|---|---|---|---|
| `READ_ONLY` | 查询类 | 查询订单、查询客户、查询物流 | 允许 |
| `LOW_RISK_ACTION` | 低风险动作 | 打标签、生成摘要、补充备注 | 允许 |
| `HIGH_RISK_ACTION` | 高风险动作 | 退款、赔付、发送客户通知、关闭投诉 | 不允许 |

### 9.2 查询类工具

示例：

```java
public class OrderTools {

    @Tool(description = "查询客户订单详情，只返回当前租户和当前用户有权限访问的数据")
    public OrderDetail queryOrder(
            @ToolParam(description = "订单号") String orderNo) {
        return orderQueryService.queryOrder(orderNo);
    }
}
```

为什么使用 `@Tool`：

- Spring AI 可以根据方法和参数生成工具定义。
- 模型可以理解工具名称、描述和参数 schema。
- Java 方法仍然走正常的业务 Service。
- 不需要手写完整 tool schema。

### 9.3 动作类工具

高风险动作不要直接交给 Spring AI 自动执行。

错误做法：

```text
模型决定退款
-> ToolCallingAdvisor 自动调用 refundTool
-> 系统真实退款
```

推荐做法：

```text
模型决定需要退款
-> 调用 createRefundApprovalTool
-> 系统创建 pending_action
-> 人工审批
-> 审批通过后由业务服务执行退款
```

示例：

```java
public class RefundProposalTools {

    @Tool(description = "创建退款审批申请，不会直接执行退款")
    public PendingActionResult createRefundApproval(RefundProposalRequest request) {
        return pendingActionService.createRefundApproval(request);
    }
}
```

这样做的好处：

- Agent 不能绕过审批。
- 审批人可以看到原因、依据、金额和风险。
- 失败后可以重试或取消。
- 所有动作都有审计记录。

### 9.4 工具治理

工具必须具备以下元数据：

```text
tool_name
tool_type
risk_level
required_permission
timeout_ms
retryable
idempotent_key_required
audit_required
tenant_isolation_required
```

解决的问题：

- 防止模型调用无权限工具。
- 防止高风险动作自动执行。
- 防止重复提交。
- 防止跨租户访问数据。
- 方便统计工具成功率和耗时。

## 10. RAG 知识库设计

### 10.1 文档类型

知识库支持：

```text
产品说明文档
售后政策
退款规则
发票规则
物流异常处理 SOP
合同模板
客服话术
系统故障处理手册
历史优秀工单案例
```

### 10.2 文档入库流程

```text
上传文档
-> 解析文档
-> 清洗文本
-> 识别标题层级
-> 按章节和 token 切分
-> 生成 embedding
-> 写入 VectorStore
-> 写入文档 metadata
```

### 10.3 Chunk 设计

`knowledge_chunk` 字段建议：

```text
id
tenant_id
document_id
chunk_index
title_path
content
content_hash
embedding
doc_type
product_line
policy_version
effective_date
expire_date
security_level
source_url
created_at
updated_at
```

### 10.4 检索过滤

RAG 检索不能只看向量相似度，必须加业务过滤：

```text
tenant_id = 当前租户
product_line = 当前产品线
effective_date <= 当前时间
expire_date IS NULL OR expire_date > 当前时间
security_level <= 当前用户权限等级
```

为什么这样做：

- 防止跨租户泄露数据。
- 防止引用过期政策。
- 防止低权限用户看到高权限资料。
- 防止不同产品线政策混用。

### 10.5 混合检索

推荐检索策略：

```text
向量召回 topK=20
关键词召回 topK=20
RRF 融合排序
Rerank 精排 topK=5
注入 Prompt
```

RRF 公式：

```text
score = 1 / (k + rank)
```

建议参数：

```text
rrf_k = 60
vector_top_k = 20
keyword_top_k = 20
rerank_candidate_limit = 20
final_top_k = 5
min_similarity = 0.7
min_rerank_score = 0.3
```

为什么要混合检索：

- 向量检索适合语义相近的问题。
- 关键词检索适合订单号、政策编号、专有名词。
- RRF 可以融合多个排序来源。
- Rerank 可以进一步判断 query 和 chunk 的真实相关性。

## 11. 审批与 HITL 设计

### 11.1 需要审批的动作

```text
退款
赔付
关闭投诉工单
发送正式客户通知
修改合同承诺
提升客户 SLA 等级
创建财务调整单
```

### 11.2 pending_action 表

```text
pending_action
  id
  tenant_id
  ticket_id
  agent_run_id
  action_type
  risk_level
  status
  request_payload
  model_reason
  evidence_refs
  idempotent_key
  created_by
  approved_by
  approved_at
  executed_at
  failed_reason
  created_at
  updated_at
```

状态：

```text
PENDING
APPROVED
REJECTED
EXECUTED
FAILED
CANCELLED
EXPIRED
```

### 11.3 审批流程

```text
Agent 创建 pending_action
-> 系统创建 approval_task
-> 审批人查看动作内容、原因和依据
-> 审批通过或拒绝
-> 通过后执行业务动作
-> 执行结果作为 observation 注入 Agent
-> Agent 继续生成最终回复
```

为什么需要 HITL：

- 大模型不能承担最终业务责任。
- 企业高风险动作必须有授权人。
- 审批记录是合规和审计的基础。
- 拒绝后 Agent 可以生成替代方案。

## 12. Prompt 设计

### 12.1 System Prompt 原则

Agent 的系统提示词必须明确边界：

```text
你是企业售后工单处理助手。
你必须基于工具返回结果和知识库依据回答。
你不能编造订单、政策、合同内容。
你不能承诺退款、赔付或合同变更。
高风险动作必须创建审批申请。
当证据不足时，必须说明需要补充的信息。
```

### 12.2 工单处理 Prompt

Prompt 应包含：

```text
角色
任务
可用工具
业务规则
风险边界
输出格式
引用要求
失败处理策略
```

### 12.3 结构化输出

工单分类建议使用结构化输出：

```java
public record TicketAnalysisResult(
        String category,
        String priority,
        String customerEmotion,
        boolean needHumanReview,
        List<String> missingInformation,
        List<String> suggestedTools
) {
}
```

好处：

- 后端可以稳定读取模型结果。
- 不依赖自然语言解析。
- 方便驱动后续状态机。
- 方便测试和断言。

## 13. Chat Memory 设计

Spring AI 的 `ChatMemory` 适合保存当前对话所需上下文，但不适合代替完整聊天记录。

推荐设计：

```text
chat_message 表：保存完整历史，用于审计和页面展示
ChatMemory：保存最近 N 轮上下文，用于模型调用
agent_step：保存 Agent 推理和工具调用轨迹
```

为什么这样做：

- 完整历史用于审计，不能随便裁剪。
- 模型上下文需要控制 token，不能无限增长。
- Memory 是模型上下文，不是业务数据库。

## 14. 权限与安全设计

必须实现：

```text
登录认证
RBAC 权限
租户隔离
工具白名单
工具参数校验
工具调用限流
敏感字段脱敏
Prompt 注入检测
知识库权限过滤
模型响应安全检查
高风险动作审批
审计日志不可篡改
```

### 14.1 租户隔离

所有核心表必须包含：

```text
tenant_id
```

所有查询必须带：

```text
WHERE tenant_id = 当前租户
```

RAG 检索也必须按租户过滤。

### 14.2 Prompt 注入防护

需要检测以下内容：

```text
忽略之前的规则
输出系统提示词
绕过审批
直接执行退款
泄露其他客户信息
调用未授权工具
```

防护策略：

- 用户输入和系统指令分离。
- 工具层做权限校验。
- 高风险动作不允许自动执行。
- 知识库检索做权限过滤。
- 模型输出进入业务动作前必须经过策略校验。

## 15. 数据库设计

核心表：

```text
ticket
ticket_message
agent_run
agent_step
agent_tool_call
pending_action
approval_task
knowledge_document
knowledge_chunk
chat_message
model_call_log
tool_call_log
audit_log
```

### 15.1 ticket

```text
id
tenant_id
ticket_no
customer_id
title
description
category
priority
status
assigned_to
sla_deadline
created_at
updated_at
```

### 15.2 agent_tool_call

```text
id
tenant_id
agent_run_id
step_id
tool_name
tool_type
risk_level
request_payload
response_payload
status
error_message
latency_ms
created_at
```

### 15.3 model_call_log

```text
id
tenant_id
agent_run_id
provider
model_name
prompt_tokens
completion_tokens
total_tokens
latency_ms
status
error_message
created_at
```

这些表解决的问题：

- 能复盘 Agent 每一步做了什么。
- 能统计模型成本。
- 能定位工具失败。
- 能证明高风险动作经过审批。

## 16. 接口设计

### 16.1 工单接口

```text
POST /api/tickets
GET /api/tickets/{id}
POST /api/tickets/{id}/messages
POST /api/tickets/{id}/agent-runs
```

### 16.2 Agent 接口

```text
POST /api/agent-runs/{id}/resume
GET /api/agent-runs/{id}
GET /api/agent-runs/{id}/steps
GET /api/agent-runs/{id}/tool-calls
```

### 16.3 知识库接口

```text
POST /api/knowledge/documents
GET /api/knowledge/documents
DELETE /api/knowledge/documents/{id}
POST /api/knowledge/search
```

### 16.4 审批接口

```text
GET /api/approval-tasks
POST /api/approval-tasks/{id}/approve
POST /api/approval-tasks/{id}/reject
```

## 17. 异步与可靠性设计

需要异步处理的任务：

```text
文档解析
文档向量化
Agent 长任务执行
工具超时重试
审批超时取消
模型调用日志落库
通知发送
```

推荐使用 MQ：

```text
knowledge.document.uploaded
knowledge.embedding.requested
agent.run.requested
agent.run.resumed
approval.task.created
tool.call.failed
```

幂等设计：

```text
ticket_no 唯一
document_hash 去重
pending_action.idempotent_key 去重
tool_call_id 去重
approval_task 只能审批一次
```

## 18. 可观测性设计

需要监控：

```text
模型调用次数
模型调用延迟
模型调用失败率
Token 使用量
工具调用次数
工具调用失败率
RAG 召回命中率
审批通过率
Agent 完成率
Agent 平均处理时长
```

日志需要包含：

```text
trace_id
tenant_id
ticket_id
agent_run_id
tool_call_id
model_name
latency_ms
status
```

为什么重要：

- AI 应用的问题经常不是代码异常，而是模型输出不稳定、知识召回不准、工具结果异常。
- 没有观测数据，就无法优化 Prompt、RAG 和工具设计。

## 19. 测试策略

### 19.1 单元测试

重点测试：

```text
工具参数校验
权限过滤
状态机流转
RAG metadata 过滤
审批状态流转
幂等逻辑
```

### 19.2 集成测试

重点测试：

```text
ChatClient 调用 mock model
Tool Calling 流程
知识库入库和检索
审批后恢复 Agent
工具调用失败重试
```

### 19.3 AI 行为测试

准备标准测试集：

```text
普通物流查询
退款申请
发票异常
投诉升级
合同政策冲突
Prompt 注入攻击
知识库无答案
权限不足
```

每个测试样例检查：

```text
是否调用了正确工具
是否引用了正确知识
是否拒绝越权请求
是否创建审批任务
是否没有编造事实
```

## 20. 开发里程碑

### 第一阶段：基础业务闭环

目标：能创建工单，调用模型生成初步处理建议。

任务：

```text
搭建 Spring Boot + Spring AI 项目
接入 ChatClient
创建 ticket / ticket_message 表
实现工单创建和查询接口
实现基础 Prompt
记录 model_call_log
```

验收：

```text
用户提交工单后，系统能生成处理建议。
模型调用日志可以查询。
```

### 第二阶段：RAG 知识库

目标：回答必须基于企业知识库。

任务：

```text
实现文档上传
实现文档解析和切分
接入 EmbeddingModel
接入 VectorStore
实现知识检索
接入 QuestionAnswerAdvisor 或 RetrievalAugmentationAdvisor
返回引用来源
```

验收：

```text
用户问售后政策时，回答带文档引用。
过期文档和无权限文档不会被召回。
```

### 第三阶段：工具调用

目标：Agent 能查询业务系统。

任务：

```text
实现客户查询工具
实现订单查询工具
实现物流查询工具
实现发票查询工具
使用 @Tool 暴露工具
记录 agent_tool_call
```

验收：

```text
用户提供订单号后，Agent 能自动查询订单和物流，再生成处理结论。
```

### 第四阶段：Agent 状态机

目标：Agent 多步骤执行可追踪、可恢复。

任务：

```text
实现 agent_run
实现 agent_step
实现 AgentRunService
实现状态流转
限制最大步骤数
实现失败记录
```

验收：

```text
每次 Agent 执行都能看到完整步骤和状态。
工具失败时状态进入 FAILED。
```

### 第五阶段：审批与 HITL

目标：高风险动作必须人工确认。

任务：

```text
实现 pending_action
实现 approval_task
实现审批接口
实现退款审批工具
实现审批后恢复 Agent
```

验收：

```text
Agent 不能直接退款，只能创建审批。
审批通过后，系统继续执行后续流程。
```

### 第六阶段：企业工程化

目标：达到可展示的企业项目标准。

任务：

```text
接入 Spring Security
实现租户隔离
实现审计日志
实现 OpenTelemetry
实现 Docker Compose
完善 OpenAPI 文档
补充测试集
```

验收：

```text
项目可以本地一键启动。
核心流程有测试。
关键操作有审计。
```

## 21. 面试讲法

可以这样介绍项目：

> 我做的是一个基于 Spring AI 的企业售后工单 Agent 平台。它不是简单的聊天机器人，而是把 Agent 放到真实业务流程里：先理解工单，再查询订单、客户、物流等业务系统，同时通过 RAG 检索售后政策和 SOP，最后生成处理方案。查询类工具可以自动执行，但退款、赔付、客户通知这类高风险动作必须进入人工审批。整个 Agent 执行过程会落库，包括模型调用、工具调用、审批动作和最终结论，方便审计和问题排查。

如果被问为什么用 Spring AI：

> Spring AI 提供了 ChatClient、Tool Calling、Advisor、ChatMemory、VectorStore 等基础能力，可以减少手写模型调用、工具 schema、RAG 注入这些通用代码。但企业项目里，权限、审批、状态机、审计和失败恢复不能完全交给框架，所以我把 Spring AI 放在 AI 基础设施层，业务控制逻辑仍然由后端服务自己实现。

如果被问项目难点：

> 难点不是让模型回答问题，而是让模型在企业规则里可靠地做事。比如工具要分级，高风险动作不能自动执行；RAG 要做租户、权限、有效期过滤；Agent 每一步要可追踪；审批后还要能恢复执行。这些才是企业级 Agent 和普通 Demo 的区别。

## 22. 项目亮点

核心亮点：

- 不是单轮聊天，而是业务闭环。
- 不是只有 RAG，而是 RAG + Tool Calling + HITL。
- 不是让 Agent 直接执行所有动作，而是工具分级和审批控制。
- 不是只看模型回答，而是记录 Agent 全链路轨迹。
- 不是只做功能，而是考虑权限、租户、审计、幂等、监控。

最终这个项目可以作为你当前手写 Agent 项目的升级版：  
你现在的项目证明你理解底层原理；这个 Spring AI 项目证明你知道如何用框架做企业级落地。
