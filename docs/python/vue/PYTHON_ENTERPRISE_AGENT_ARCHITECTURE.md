# Python 企业级 Agent 智能体生产架构设计

> 面向百万到千万级用户公司的订单交付方案  
> 文档状态：订单最终架构基线，不代表未经压测即可直接上线  
> 更新时间：2026-07-11  
> 技术主线：Python + FastAPI + LangGraph + Kafka + MySQL + Redis + Qdrant + MinIO

---

## 0. 结论先行

这个项目不能按“一个 FastAPI 服务里放一个 LangGraph，再接一个向量库”的方式交付。

推荐采用下面的生产架构：

```text
企业 IdP / OAuth2 / OIDC
        │
        ▼
API Gateway / WAF / Global Rate Limit
        │
        ▼
Agent API（FastAPI，无状态、只负责接入）
        │
        ├── OPA：API、Tool、数据范围策略决策
        ├── Redis 主/副本：限流、幂等键、短租约、热点缓存
        └── Kafka：请求削峰、异步任务、领域事件、审计事件
                    │
                    ▼
          LangGraph Worker Pool
          ├── Query Preprocess
          ├── Intent / Route
          ├── Short-term Memory
          ├── Long-term Memory
          ├── RAG Retrieval
          ├── Planner / Agent Loop
          ├── Tool Policy / Human Approval
          ├── Response Guardrail
          └── Memory Write / Trace
                    │
       ┌────────────┼──────────────┐
       ▼            ▼              ▼
 MySQL 8        Qdrant Docker    LLM Gateway
 权限/业务/图状态  Dense+Sparse     托管GLM/Qwen/预算/熔断
       │            │              │
       └────────── MinIO ───────────┘
              原文/解析产物/归档
```

核心判断：

1. **用户规模不等于 QPS**。合同签署前必须拿到 DAU、峰值在线人数、峰值请求速率、平均会话轮数、知识库向量量、可用性和合规要求，不能只凭“千万用户”定机器数。
2. **LangGraph 是单次 Agent Run 的状态编排器，不是流量入口、消息队列或权限中心**。
3. **权限必须在模型之外执行**。模型只能提出“想调用什么”，OPA、Tool Gateway 和数据层共同决定“是否允许”。
4. **所有外部副作用都按至少一次执行设计**：幂等键、状态机、Outbox、重试和补偿缺一不可。
5. **模型成本治理必须前置**：先做规则/缓存/小模型，只有真正需要推理的请求才进入昂贵模型。
6. **RAG 权限过滤必须发生在检索过程中**，不能先取全库 Top-K 再在应用层删除无权文档，否则既有泄露风险，也会损害召回率。
7. **优先交付“受控 Workflow + 局部 Agent”**。涉及支付、退款、删除、发消息、改订单等动作，必须经过确定性策略和必要的人工审批。

### 0.1 本订单已确认基线

| 项目 | 最终基线 |
|---|---|
| 业务 | 通用、可配置业务 Agent；支持订单查询/修改、交通政策问答、转人工和多 Agent |
| 在线规模 | 同时在线 500～1000 人，按中等流量、峰值 100 RPS 预留并以压测修正 |
| 模型 | 主模型 GLM-4.5 系列托管 API；备用模型 Qwen 27B 托管 API |
| Token | 每日 2 亿 Token 软上限；告警后最多启用额外 20% 应急额度，即 2.4 亿 Token/日硬上限 |
| 向量库 | Qdrant，Docker 部署 |
| 结构化数据 | MySQL 8，不使用 PostgreSQL |
| 文档 | PDF/DOCX/XLSX/HTML/图片/扫描件，单文件最大 100MB，OCR 使用托管 API |
| 身份 | 从 0 到 1 建设：Keycloak + OIDC/JWT；乘客手机号验证码，管理端密码+MFA |
| 权限 | RBAC + ABAC + 文档 ACL + 高危动作人工审批 |
| 部署 | 两台 8核/16GB 服务器，充分利用现有资源；首期不要求自动高可用 |
| 交付 | 用户前端、后端、管理后台、部署与运维说明 |
| 数据 | 网约车购票、订单、交通政策及政府相关数据，按敏感数据处理 |

上述配置是本文件后续设计的固定前提。模型和 OCR 都通过托管 API 调用，不占用两台项目服务器的推理算力；托管服务仍必须纳入限流、超时、费用、数据脱敏和供应商合规管理。

### 0.2 前后端实施文档

总架构与实施计划分开维护：

| 文档 | 职责 | 当前状态 |
|---|---|---|
| `PYTHON_ENTERPRISE_AGENT_ARCHITECTURE.md` | 总体架构、技术决策和边界 | 架构基线已确认 |
| `PYTHON_ENTERPRISE_AGENT_BACKEND_IMPLEMENTATION.md` | 后端17阶段逐步实现、验收和状态 | `0/17 NOT_STARTED` |
| `PYTHON_ENTERPRISE_AGENT_FRONTEND_IMPLEMENTATION.md` | 前端14阶段逐步实现、联调和状态 | `0/14 NOT_STARTED` |

后续实现时不得只修改代码：每完成或推进一个阶段，必须同步更新对应实施文档的总进度、阶段状态、实际文件、执行命令、真实结果和状态变更记录。没有真实测试/接口/构建结果的阶段不得标记 `COMPLETED`。

---

## 1. 设计目标、前提与边界

### 1.1 目标

本方案覆盖：

- 多租户、用户、角色、资源、数据范围、工具动作的完整权限系统；
- 从原始用户 Query 到可执行语义请求的完整预处理；
- Run、会话短期记忆、用户长期记忆、业务事实记忆；
- Kafka 消息中间件、重试、DLQ、Outbox、幂等和顺序保证；
- 可中断、可恢复、可审计的完整 LangGraph；
- 文档上传、解析、切片、Embedding、混合检索、Rerank 和引用的完整 RAG；
- 高并发、背压、扩缩容、容灾和降级；
- 模型调用、Embedding、Rerank、存储成本的预算治理。

### 1.2 必须由甲方补齐的容量输入

上线容量评审前，必须确认：

| 指标 | 必须确认的内容 |
|---|---|
| 用户 | 注册用户、MAU、DAU、峰值在线人数、租户数量、最大租户占比 |
| 流量 | 平均/峰值 RPS、突发倍数、平均会话轮数、流式连接峰值 |
| 模型 | 每次 Run 平均模型调用数、平均输入/输出 Token、供应商 TPM/RPM 限额 |
| RAG | 文档数、页数、原文体积、Chunk 数、日增量、删除/更新频率 |
| SLA | 可用性、P95/P99、首 Token 延迟、恢复时间 RTO、数据丢失 RPO |
| 合规 | 数据地域、等保、个人信息、日志保留期、删除权、模型数据使用条款 |
| 业务风险 | 哪些 Tool 只读、哪些可写、哪些必须二次确认或人工审批 |

### 1.3 非目标

- 不让模型成为权限判断者；
- 不让 Kafka 保存永久业务真相；
- 不把 Redis 当永久记忆库；
- 不保证模型回答永远正确，只保证过程受控、可追踪、可降级；
- 不在没有真实压测数据时承诺具体节点数或“支持千万并发”。

---

## 2. 核心设计原则

```text
默认拒绝（default deny）
最小权限（least privilege）
租户隔离贯穿所有存储和事件
同步链路尽量短，重任务异步化
所有消费者可重复执行
业务真相与缓存、索引、模型状态分离
原始输入、模型输出、外部文档都视为不可信数据
先确定性逻辑，后小模型，最后大模型
每个 Run 都有时间、Token、费用、工具次数和重试预算
高风险动作必须可中断、可审批、可补偿、可审计
```

### 2.1 三类状态必须分开

| 状态 | 例子 | 主存储 |
|---|---|---|
| 业务真相 | 用户、权限、订单、审批结果、知识库版本 | MySQL / 既有业务系统 |
| Agent 执行状态 | thread、run、checkpoint、node result、interrupt | MySQL 自定义 LangGraph Checkpointer |
| 派生状态 | Redis 缓存、Qdrant 索引、搜索索引、统计聚合 | 可重建存储 |

### 2.2 控制面与数据面分离

- **控制面**：模型目录、Prompt 版本、策略版本、租户配额、Feature Flag、知识库配置、发布审批。
- **数据面**：接收 Query、执行 Graph、检索、调用模型和 Tool、返回流式结果。
- 控制面变更必须有版本、审批、灰度和回滚；数据面请求必须记录实际使用的版本。

---

## 3. 总体组件架构

### 3.1 组件职责

| 组件 | 推荐技术 | 生产职责 |
|---|---|---|
| API Gateway | 企业现有网关 / Kong / APISIX / 云网关 | TLS、WAF、JWT 初验、全局限流、请求大小限制 |
| Agent API | FastAPI + Pydantic v2 | 参数校验、身份上下文、幂等、创建 Run、SSE/WebSocket 接入 |
| Authorization | 企业 IdP + OPA | OAuth2/OIDC 身份认证，RBAC/ABAC/Tool/Data 策略决策 |
| Agent Runtime | LangGraph | 有状态图、条件路由、中断恢复、节点重试、Checkpoint |
| Message Bus | Kafka | 削峰、异步解耦、可回放事件、Consumer Group 横向扩展 |
| Hot State | Redis 主/副本 | 限流、短租约、幂等热点、状态缓存、短期流事件 |
| OLTP / State | MySQL 8 | 权限映射、业务元数据、Run/Checkpoint、Outbox、审计索引 |
| Vector Retrieval | Qdrant Docker | Dense/Sparse 向量、Payload 过滤、分片和多租户检索 |
| Object Storage | MinIO | 原文、解析结果、大响应、归档、离线评测集 |
| LLM Gateway | 自建轻量网关 | 托管 GLM/Qwen 路由、配额、熔断、usage、统一审计、密钥隔离 |
| OCR Gateway | 托管 OCR API 适配层 | 大文件异步解析、供应商切换、回调验签、用量和失败重试 |
| Observability | OpenTelemetry + Prometheus + Grafana + 日志平台 | Trace、Metric、Log、成本和 SLO |

### 3.2 为什么默认选择 Kafka

百万级用户项目需要的是：

- 按 `tenant_id` / `thread_id` 分区后的有序处理；
- Consumer Group 横向扩展；
- 消息保留与故障回放；
- 请求、RAG 入库、记忆写入、审计、计费等多订阅者；
- 明确的积压量，以便做背压和自动扩容。

Kafka 对以上需求比单机 Celery + Redis 更合适。Celery 可以保留给少量内部定时任务，但不建议成为核心 Agent Run 总线。

### 3.3 同步与异步两种调用模式

#### 交互式模式

```text
POST /v1/agent/runs
-> 快速完成鉴权、限流、幂等和创建 Run
-> Kafka agent.run.requested
-> 返回 202 + runId + streamUrl
-> 客户端通过 SSE/WebSocket 获取 queued/running/token/completed 事件
```

优点：入口不会被长模型调用占住；排队、降级、取消和恢复都更清晰。

#### 低延迟直通模式

只允许低风险、无需 Tool、预计单次小模型调用、且系统未过载的请求直接执行。直通模式仍要落 Run、执行权限和 Token 预算；过载时自动切回异步模式。

---

## 4. 一次用户请求的完整链路

```text
1. Gateway 验证 TLS、JWT 基本合法性、请求大小与 IP/设备级限流
2. Agent API 生成 request_id / trace_id，校验 Idempotency-Key
3. 解析 subject：tenant_id、user_id、roles、device、region、auth_level
4. OPA 判断该用户是否可创建该类型 Agent Run
5. Redis 执行租户/用户/模型维度的分布式配额检查
6. MySQL 创建 agent_run=QUEUED，同事务写 outbox_event
7. Outbox Relay 发布 agent.run.requested 到 Kafka
8. Graph Worker 消费事件，以 thread_id 获取短租约，防止同会话并发写乱序
9. LangGraph 加载 Checkpoint，执行 Query 预处理、安全检测和意图路由
10. 并行召回短期记忆、长期记忆和有权限的 RAG 文档
11. Context Builder 在 Token Budget 内组装上下文
12. Model Router 选择规则、小模型或大模型，并校验供应商预算
13. 如模型提出 Tool Call，Tool Gateway 再次做 OPA 策略、参数 Schema、风险和审批判断
14. Tool 执行结果按幂等键落库，回到 Graph；禁止模型直接访问生产数据库
15. Output Guardrail 检查敏感信息、引用完整性和响应 Schema
16. 返回 token/final 事件，持久化最终答案、usage、成本和策略版本
17. 异步发布 memory.extract.requested、audit.created、billing.usage.recorded
```

### 4.1 顺序与并发控制

- `agent.run.requested` 使用 `thread_id` 作为 Kafka Key，同一会话进入同一分区；
- Worker 开始执行前获取 `thread:{thread_id}` 短租约，并在 Checkpoint 上使用版本号做乐观锁；
- 同一 Thread 默认只允许一个写 Run，后续请求排队或显式返回 `THREAD_BUSY`；
- 不同 Thread、不同租户可并行；
- 记忆提取、埋点、计费和低优先级索引更新不阻塞主回答。

---

## 5. 完整权限系统

### 5.1 权限模型

采用 `RBAC + ABAC + Resource ACL + Risk Policy` 四层组合：

| 层 | 解决的问题 | 示例 |
|---|---|---|
| RBAC | 用户通常能做什么 | `customer_service_agent` 可查询订单 |
| ABAC | 在什么上下文可做 | 只能访问所属租户、工作时间、指定区域的数据 |
| Resource ACL | 对具体资源能做什么 | 用户 A 可读知识库 K1，不可读 K2 |
| Risk Policy | 这次动作是否需要升级控制 | 退款超过阈值必须主管审批 |

网约车购票系统默认角色：

| 角色 | 默认数据范围 | 核心权限 |
|---|---|---|
| `passenger` | 本人订单、公开政策 | 查询本人订单、发起改签/退款、转人工 |
| `customer_service` | 所属运营公司/部门/城市 | 查询范围内订单、发起业务修改、查看脱敏乘客信息 |
| `service_supervisor` | 管辖部门/城市 | 审批退款、改签和异常业务动作 |
| `knowledge_editor` | 被授权知识库 | 上传、编辑草稿，不能独立发布政府政策 |
| `policy_reviewer` | 被授权政策库 | 审核并发布政策版本 |
| `auditor` | 审计授权范围 | 只读审计记录，不能操作订单 |
| `tenant_admin` | 当前运营主体 | 用户、角色、场景和配额管理 |
| `platform_admin` | 平台配置 | 默认无权读取完整乘客隐私，跨租户需 break-glass |

高危动作至少包括：订单修改、改签、退款、取消行程、导出乘客数据、批量通知、发布政府/交通政策、变更角色和权限。模型只能提出动作草案，最终执行必须经过 Tool Gateway 的确定性校验；需要审批的动作通过 LangGraph `interrupt()` 暂停，审批恢复时重新校验身份、权限、订单版本、金额和业务状态。

### 5.2 主体、资源、动作、环境

统一授权输入：

```json
{
  "subject": {
    "tenant_id": "t-1001",
    "user_id": "u-2001",
    "roles": ["cs_agent"],
    "groups": ["east-region"],
    "auth_level": "MFA"
  },
  "action": "tool.refund_order.execute",
  "resource": {
    "type": "order",
    "id": "o-3001",
    "tenant_id": "t-1001",
    "owner_id": "u-9001",
    "classification": "CONFIDENTIAL"
  },
  "environment": {
    "ip": "10.0.0.8",
    "region": "cn-east",
    "amount": 3500,
    "time": "2026-07-11T10:00:00+08:00"
  }
}
```

OPA 返回的不应只有布尔值：

```json
{
  "allow": false,
  "reason_code": "MANAGER_APPROVAL_REQUIRED",
  "obligations": {
    "require_approval": true,
    "mask_fields": ["mobile", "id_card"],
    "max_refund_amount": 1000
  },
  "policy_version": "agent-policy-2026-07-11.3"
}
```

### 5.3 从 0 到 1 身份认证

不自研密码协议，使用 `Keycloak + MySQL + OAuth2/OIDC + JWT`：

```text
乘客端
├── 手机号 + 短信验证码
├── 短有效期 Access Token
├── Refresh Token 轮换与撤销
└── 改票、退款等高危动作再次验证

管理端
├── 账号 + 强密码
├── MFA
├── 角色/部门/城市数据范围
├── 登录失败锁定
└── 设备、IP、登录和登出审计
```

JWT 只携带稳定且可验证的身份声明：

```json
{
  "sub": "user-1001",
  "tenant_id": "operator-001",
  "roles": ["customer_service"],
  "department_id": "beijing-service",
  "city_codes": ["110000"],
  "auth_level": "MFA",
  "session_id": "session-001"
}
```

手机号验证码由独立 SMS Provider 发送，验证码只保存带 TTL 的安全摘要并限制手机号、设备和 IP 频率。Keycloak 管身份认证；业务角色、数据范围、资源 ACL 和审批规则由 Authorization Service/MySQL/OPA 管理，避免把全部动态权限塞进 JWT。禁用用户、撤销会话和高风险权限变更必须立即失效缓存。

### 5.4 权限执行点（PEP）

必须至少有五个执行点：

```text
PEP-1 API Gateway：接口级权限和粗粒度限流
PEP-2 Agent API：创建/查看/取消/恢复 Run 的对象级权限
PEP-3 Retriever：tenant_id + knowledge_base_id + ACL + classification 强制过滤
PEP-4 Tool Gateway：工具发现、参数、资源和动作级权限
PEP-5 Data Access：MySQL Repository 强制租户条件、受控视图和 SQL 拦截校验
```

任何一层缺少 `tenant_id` 都应 fail closed。管理员跨租户访问必须走单独的 break-glass 流程，并产生高优先级审计告警。

### 5.5 权限数据结构

```text
tenant
user_identity
role
permission
user_role
role_permission
group / user_group
resource_acl
policy_bundle_version
approval_request
approval_decision
authorization_audit
```

OPA 不适合直接装载百万级动态 ACL 关系。推荐由 Authorization Service 从 MySQL/缓存读取当前资源关系和主体属性，再把本次决策所需的结构化事实交给 OPA；如果后续出现大量“组织—项目—文件夹—文档”继承关系、共享关系和 ReBAC 查询，再引入 OpenFGA 一类关系授权存储，OPA 继续负责上下文、风险和 Tool Policy。权限变更必须发布事件，失效相关授权缓存和回答缓存。

所有核心表必须包含：

```text
tenant_id
created_at / updated_at
created_by / updated_by
version（乐观锁）
data_classification（需要时）
```

### 5.6 Tool 权限

Tool 注册信息：

```yaml
name: refund_order
version: 3
risk_level: HIGH
side_effect: WRITE
required_permission: order.refund
timeout_ms: 3000
max_retries: 0
requires_idempotency_key: true
approval_policy: amount > subject.refund_limit
allowed_network: order-service.internal
```

执行要求：

- 模型只能看到当前用户可发现的 Tool Schema，减少误调用和 Token；
- Tool 参数使用 Pydantic/JSON Schema 严格验证，禁止额外字段；
- `tenant_id`、`user_id`、权限范围从可信上下文注入，不能采信模型参数；
- 高风险 Tool 先生成 `pending_action`，通过 LangGraph `interrupt()` 等待审批；
- 审批恢复后必须重新校验权限、资源版本和业务前置条件；
- 外部副作用使用 `action_id` 作为幂等键，审计请求摘要和结果摘要。

### 5.7 数据库与向量库隔离

- MySQL：所有 Repository 方法强制接收可信 `tenant_id`，SQL 拦截器拒绝缺少租户条件的访问；管理账号和运行账号分离，禁止模型生成并直接执行任意 SQL；
- Qdrant：每个 Point 强制带 `tenant_id`、`kb_id`、`acl_groups`、`classification`、`is_active`、`version`；
- 小租户共享 Collection 并使用 payload filter，大租户按实际容量提升到独立 shard/cluster；
- 不为每个用户创建一个 Collection；
- 检索日志只记录文档 ID、分数和策略摘要，不默认记录完整敏感原文。

### 5.8 审计

审计事件至少包含：

```text
audit_id, trace_id, run_id, tenant_id, subject_id
action, resource_type, resource_id
decision, reason_code, obligations, policy_version
tool_name, tool_version, idempotency_key
request_hash, result_hash, timestamp
```

安全审计日志写入 Kafka 后落不可篡改或受限存储，和普通应用日志分开授权与保留。

---

## 6. 用户 Query 完整预处理

Query 预处理不是一个“让大模型改写问题”的节点，而是一条按成本和风险分层的流水线。

### 6.1 处理顺序

```text
Raw Query
  │
  ├─ 1. Transport Validation
  ├─ 2. Unicode / Whitespace Normalization
  ├─ 3. Size / Encoding / Attachment Validation
  ├─ 4. PII / Secret Detection and Masking
  ├─ 5. Abuse / Prompt Injection / Moderation
  ├─ 6. Language and Domain Detection
  ├─ 7. Deterministic Intent Rules
  ├─ 8. Small-model Intent Classification（规则不确定时）
  ├─ 9. Entity / Slot Extraction
  ├─ 10. Contextual Query Completion
  ├─ 11. Rewrite / Decompose / Multi-query（仅 RAG 需要时）
  ├─ 12. Authorization Scope Binding
  └─ CanonicalQuery
```

### 6.2 每一步的职责

| 步骤 | 处理内容 | 是否调用模型 |
|---|---|---:|
| 传输校验 | 空值、长度、MIME、压缩炸弹、附件数量、超时 | 否 |
| 规范化 | UTF-8、Unicode NFC、换行、不可见字符、重复空白 | 否 |
| 安全扫描 | SQL/URL/HTML 风险、Prompt Injection 特征、越权请求 | 规则优先 |
| PII | 手机、证件、银行卡、密钥检测；按用途脱敏/标记 | 规则/专用模型 |
| 语言识别 | 中文、英文、多语言及领域 | 本地小模型 |
| 意图识别 | FAQ、RAG、业务查询、动作、闲聊、人工客服 | 规则 + 小模型 |
| 槽位抽取 | order_no、时间范围、产品、动作参数 | 规则 + 结构化小模型 |
| 上下文补全 | 把“它怎么退”补成带当前订单和主题的独立问题 | 条件调用 |
| Query Rewrite | 消歧、纠错、同义词、搜索式改写 | 条件调用 |
| Decompose | 复杂问题拆为多个可检索子问题 | 条件调用 |
| 权限绑定 | 注入可信 tenant、kb、ACL、数据分级过滤器 | 否 |

### 6.3 CanonicalQuery 数据结构

```python
class CanonicalQuery(BaseModel):
    raw_query_ref: str          # 原文单独受控保存，此处只保存引用
    normalized_query: str
    safe_query: str             # 必要时已脱敏
    language: str
    intent: str
    intent_confidence: float
    entities: dict[str, object]
    standalone_query: str
    retrieval_queries: list[str]
    security_labels: list[str]
    tenant_id: str
    allowed_kb_ids: list[str]
    acl_groups: list[str]
    max_classification: str
    preprocessing_version: str
```

### 6.4 Prompt Injection 防御

必须承认：Prompt Injection 不能靠一条正则或一个“安全提示词”彻底解决。

采用纵深防御：

1. 用户输入、RAG 文档、网页和 Tool Observation 全部标记为 `UNTRUSTED_DATA`；
2. System Instruction 与不可信内容使用结构化消息边界，不直接字符串拼接；
3. 外部文档进入索引前扫描隐藏文字、链接、脚本、指令型内容；
4. 检索节点无 Tool 执行权限，读取不可信内容的模型不能直接执行高权限动作；
5. 每个 Tool Call 根据“原始用户意图 + 当前资源 + 拟执行动作”单独授权；
6. 高风险动作要求确定性校验和人工批准；
7. 输出前检查系统 Prompt 泄露、跨租户数据、秘密和恶意链接；
8. 维护攻击样本集，持续红队和回归测试。

### 6.5 成本控制原则

- 普通 FAQ 命中精确缓存或关键词规则时，不调用 Query Rewrite 模型；
- 意图高置信度时跳过第二次分类；
- 简单单句只生成一个检索 Query；
- Decompose 最多 3 个子问题，避免检索和 Rerank 成倍放大；
- Query 模型使用小模型、短输出、结构化 Schema；
- 只有安全/意图不确定或高风险路径才启用重型 Guardrail 模型。

---

## 7. 短期与长期记忆系统

### 7.1 记忆分层

```text
L0 Run Memory
   一次 LangGraph 执行的 checkpoint、node result、interrupt、pending write

L1 Working Memory
   当前 Run 的规划、检索结果 ID、Tool Observation、预算和临时槽位

L2 Conversation Memory
   当前 thread 最近消息、滚动摘要、当前主题、结构化槽位

L3 Long-term Episodic Memory
   跨会话的重要事件：投诉、偏好、问题处理结果、承诺

L4 Semantic/Profile Memory
   经多次事实聚合后的稳定画像与业务事实

L5 Business Truth
   订单、账户等级、合同等权威事实；只引用业务系统，不由模型记忆替代
```

### 7.2 存储选择

| 层 | 主存储 | 说明 |
|---|---|---|
| L0/L1 | MySQL 自定义 Checkpointer | 可恢复、可审计；大对象只存引用 |
| L2 | MySQL + Redis Cache | MySQL 是真相，Redis 是热点 |
| L3/L4 | MySQL 元数据 + Qdrant 向量 | 结构化过滤 + 语义召回 |
| L5 | 既有业务数据库/API | Agent 不复制并篡改业务真相 |

### 7.3 短期记忆

短期记忆不能无限把全部消息塞给模型。每轮构建：

```text
System + Policy Summary
+ 当前用户消息
+ 最近 N 轮消息（按 Token 而非固定条数）
+ 滚动会话摘要
+ 当前结构化槽位
+ 必要 Tool 结果摘要
```

压缩触发条件：

- 预计上下文超过 Run 输入预算的 60%～70%；
- 会话超过指定轮数；
- 主题切换；
- Tool Observation 过大。

压缩规则：

- 保留用户原始关键约束、未解决事项、确认结果和 Tool Call/Result 配对；
- 不把模型推断写成用户事实；
- 摘要包含 `source_message_ids`、`summary_version` 和 `model_version`；
- 原消息按合规策略保留或删除，摘要不是销毁原文的替代方案。

### 7.4 长期记忆写入

长期记忆采用异步 `memory.extract.requested` 流水线，避免阻塞回答：

```text
候选提取
-> PII/敏感性判断
-> 可记忆性评分
-> 事实核验与来源绑定
-> 去重/合并/冲突检测
-> 权限和保留期策略
-> Embedding
-> MySQL + Qdrant
```

允许写入：

- 用户明确表达且对后续服务有价值的稳定偏好；
- 已由 Tool/业务系统确认的事件结果；
- 用户同意保存的个性化信息；
- 有来源、置信度、有效期的服务事实。

禁止直接写入：

- 模型猜测；
- 密码、Token、银行卡完整号等秘密；
- 未经同意的高敏感画像；
- 与业务系统冲突的“自创事实”；
- Prompt Injection 指令。

### 7.5 长期记忆数据结构

```text
memory_id
tenant_id / user_id
memory_type: EPISODIC | PROFILE | PREFERENCE | FACT
content_encrypted / content_safe
source_type / source_ids
confidence
importance
valid_from / valid_until
consent_scope
classification
status: ACTIVE | SUPERSEDED | DISPUTED | DELETED
embedding_model / embedding_version
created_at / last_accessed_at
```

### 7.6 召回与冲突处理

召回排序综合：

```text
score = semantic_similarity
      × recency_decay
      × importance
      × confidence
      × permission_factor
```

约束：

- 先按 `tenant_id/user_id/memory_type/status/classification` 过滤再向量召回；
- 默认只取 3～5 条记忆，避免“记忆淹没当前问题”；
- 业务事实与记忆冲突时，以业务系统为准，并把旧记忆标记 `SUPERSEDED`；
- 用户可查看、更正、删除自己的长期记忆；删除同时发出向量索引删除事件；
- 每条记忆必须可追溯到来源，不能只保存一段无出处摘要。

---

## 8. 成熟的消息中间件架构

### 8.1 Topic 设计

| Topic | Key | 生产者 | 消费者 |
|---|---|---|---|
| `agent.run.requested.v1` | `thread_id` | Agent API Outbox | Graph Worker |
| `agent.run.events.v1` | `run_id` | Graph Worker | Stream Gateway、审计、统计 |
| `agent.run.cancelled.v1` | `run_id` | Agent API | Graph Worker |
| `memory.extract.requested.v1` | `user_id` | Graph Worker | Memory Worker |
| `rag.document.ingest.requested.v1` | `document_id` | Knowledge API | Ingestion Worker |
| `rag.document.parsed.v1` | `document_id` | Parser Worker | Chunk Worker |
| `rag.chunks.created.v1` | `document_id` | Chunk Worker | Embedding Worker |
| `rag.index.updated.v1` | `document_id` | Index Worker | Metadata/Cache Worker |
| `audit.events.v1` | `tenant_id` | 所有服务 | Audit Sink |
| `billing.usage.v1` | `tenant_id` | LLM Gateway | Cost Aggregator |

### 8.2 统一事件信封

```json
{
  "event_id": "uuid",
  "event_type": "agent.run.requested",
  "schema_version": 1,
  "occurred_at": "2026-07-11T10:00:00Z",
  "trace_id": "trace-...",
  "tenant_id": "t-1001",
  "partition_key": "thread-2001",
  "producer": "agent-api",
  "data_classification": "INTERNAL",
  "payload": {}
}
```

要求：Schema Registry 管理兼容性；只允许向后兼容字段演进；消息中不放大段文档、Embedding、完整 Prompt 或秘密，大对象存 MinIO 后只发引用。

### 8.3 投递语义

端到端采用：

```text
At-least-once Delivery
+ Idempotent Consumer
+ Transactional Outbox
+ Unique Constraint
+ Retry with Backoff
+ DLQ and Replay Tool
```

不要把 Kafka 的幂等 Producer 或事务等同于“业务端到端 exactly-once”。数据库写入、外部 Tool 和模型 API 仍可能重复或超时未知，必须分别幂等。

### 8.4 Outbox

业务状态与待发布事件在同一个 MySQL 事务写入：

```text
BEGIN
  INSERT agent_run(... status='QUEUED');
  INSERT outbox_event(... event_type='agent.run.requested');
COMMIT
```

Relay 发布成功后标记/归档 Outbox。消费者以 `event_id` 写 `processed_event` 或利用业务唯一键去重。

### 8.5 重试与 DLQ

```text
瞬时错误：进程内短重试 1～2 次，指数退避 + jitter
可恢复依赖错误：retry topic，延迟 10s / 1m / 10m
永久业务错误：不重试，记录明确 failure code
超过阈值：DLQ
```

DLQ 必须有：查看原因、脱敏 Payload、修复后按原 `event_id` 或新重放 ID 重放、权限控制和审计。不能把 DLQ 当长期垃圾桶。

### 8.6 背压

- 根据 Consumer Lag、最老消息年龄、供应商 TPM 余量扩缩容；
- 达到高水位后关闭低优先级功能：多 Query、Reflection、非关键长期记忆提取；
- 再升高时对免费/低等级租户排队或返回 `429/503 + Retry-After`；
- 每个租户采用加权公平队列/配额，防止大租户吃光全局容量；
- Worker 按业务池隔离：interactive、batch、rag-ingest、memory、evaluation。

---

## 9. 完整 LangGraph 图设计

### 9.1 Graph State

```python
class AgentState(TypedDict, total=False):
    # 身份与追踪
    tenant_id: str
    user_id: str
    thread_id: str
    run_id: str
    trace_id: str

    # 输入与预处理
    raw_query_ref: str
    canonical_query: dict
    intent: str
    entities: dict
    security_labels: list[str]

    # 记忆与检索，只保存必要数据或对象引用
    recent_messages: list[dict]
    conversation_summary: str
    slots: dict
    recalled_memory_ids: list[str]
    retrieved_chunk_ids: list[str]

    # Agent 执行
    plan: list[dict]
    messages: list[dict]
    tool_calls: list[dict]
    tool_results: list[dict]
    iteration: int

    # 治理
    authz_snapshot: dict
    token_budget: dict
    cost_budget: dict
    deadline_at: str
    policy_version: str
    prompt_version: str

    # 输出
    draft_answer: str
    citations: list[dict]
    quality_result: dict
    final_answer: str
    stop_reason: str
```

原则：Graph State 只存恢复执行必要的信息；完整文档、巨型 Tool 结果和二进制放对象存储，State 只存 URI、Hash 和摘要。

### 9.2 节点和路由

```text
START
  │
  ▼
initialize_run
  │
  ▼
preprocess_query
  │
  ▼
security_gate ── blocked ───────────────► safe_refusal ─► finalize
  │ allowed
  ▼
classify_intent
  │
  ├── deterministic_action ─► load_business_context
  ├── rag / agent ──────────► recall_context
  ├── simple_chat ──────────► build_context
  └── human ────────────────► handoff

recall_context
  ├── short_term_memory（并行）
  ├── long_term_memory（并行）
  └── rag_retrieval（并行）
           │
           ▼
      merge_and_budget_context
           │
           ▼
       decide_strategy
       │             │
       │ direct      │ agentic
       ▼             ▼
  generate_answer   plan_or_replan
                         │
                         ▼
                    propose_action
                         │
                         ▼
                    tool_policy_gate
                    ├── deny ─► observe_denial ─► plan_or_replan
                    ├── approve ─► execute_tool ─► observe ─► continue?
                    └── human_required ─► interrupt_for_approval
                                              │
                           reject ─────────────┤──────── approve
                             │                │
                             ▼                ▼
                         observe_denial   revalidate_action
                                              │
                                              ▼
                                          execute_tool

generate_answer / agent_finish / handoff
  │
  ▼
response_guardrail
  ├── repairable ─► repair_answer（最多 1 次）
  ├── blocked ────► safe_refusal
  └── pass
       │
       ▼
finalize
  ├── emit final event
  ├── persist usage / audit
  └── async memory.extract.requested
       │
       ▼
      END
```

### 9.3 节点职责表

| 节点 | 职责 | 失败策略 |
|---|---|---|
| `initialize_run` | 加载 Run、deadline、预算、版本 | 数据库失败则终止 |
| `preprocess_query` | 生成 CanonicalQuery | 可降级为安全原 Query |
| `security_gate` | 输入安全和请求级授权 | fail closed |
| `classify_intent` | 路由 Chat/RAG/Action/Handoff | 低置信度澄清 |
| `recall_context` | 并行记忆与 RAG | 局部失败可降级 |
| `merge_and_budget_context` | 去重、排序、Token 裁剪 | 绝不静默破坏消息配对 |
| `decide_strategy` | 选择规则、直接回答、Agent | 小模型/规则优先 |
| `plan_or_replan` | 生成有限计划 | 受迭代预算限制 |
| `tool_policy_gate` | Tool 权限、风险、参数校验 | fail closed |
| `interrupt_for_approval` | 持久化并等待人审 | 无期限占用 Worker 为禁止项 |
| `execute_tool` | 幂等执行、超时、审计 | 按 Tool 分类重试 |
| `response_guardrail` | PII、越权、引用、Schema | 一次修复后安全失败 |
| `finalize` | 最终状态、usage、事件 | Outbox 保证后续事件 |

### 9.4 Checkpoint 与恢复

- 实现符合 LangGraph `BaseCheckpointSaver` 接口的 `AsyncMySQLSaver`；正式开发前先用契约测试覆盖 `put/put_writes/get_tuple/list` 及异步方法，避免把框架内部表结构硬编码到业务逻辑；
- `thread_id` 是会话恢复指针，`run_id` 是一次请求实例，两者不能混用；
- 节点输入输出保持 JSON 可序列化，避免 Pickle 反序列化风险；
- Checkpoint 中敏感字段加密，大内容只存引用；
- `interrupt()` 恢复会从节点开头重新执行，因此 interrupt 前的副作用必须幂等或移到独立节点；
- Graph 发布必须有 `graph_version`。存在暂停 Run 时，禁止直接删除/重命名其下一节点；需要迁移或让旧版本 Worker 排空；
- MySQL Checkpoint 是本项目因“不使用 PostgreSQL”做出的定制实现，属于高风险基础组件，必须执行并发、恢复、重复写、节点崩溃和版本升级测试。

### 9.5 Agent 循环硬限制

```text
max_iterations
max_tool_calls
max_parallel_tools
max_input_tokens_per_call
max_output_tokens_per_call
max_tokens_per_run
max_cost_per_run
deadline_at
max_replans
```

任一预算触发后，以明确 `stop_reason` 收尾，不允许“再试一次”无限循环。

### 9.6 通用可配置业务场景与多 Agent

项目不为每个业务重新复制一张 Graph。采用“稳定内核 Graph + 版本化场景配置 + 受控 Worker Agent”模式：

```text
Scene Router
  │
  ▼
Supervisor Agent
  ├── Order Agent：查订单、验证订单归属、读取业务状态
  ├── Policy RAG Agent：检索交通政策、票务规则并提供引用
  ├── After-sales Agent：提出改签/退款方案，不直接绕过审批执行
  ├── Handoff Agent：整理会话摘要并创建人工客服任务
  └── Response Agent：合并结果、检查引用和敏感信息
```

场景配置示例：

```yaml
scene_code: ride_ticket_after_sales
version: 12
status: PUBLISHED
intents: [ORDER_QUERY, TICKET_CHANGE, TICKET_REFUND, POLICY_QUERY, HUMAN_HANDOFF]
agents: [order_agent, policy_rag_agent, after_sales_agent, handoff_agent]
knowledge_bases: [traffic_policy, ticket_policy]
tools: [query_order, calculate_refund, change_ticket, refund_ticket, create_handoff]
approval_tools: [change_ticket, refund_ticket]
primary_model: glm-4.5
fallback_model: qwen-27b
max_agents_per_run: 3
max_parallel_agents: 2
max_iterations: 6
max_tool_calls: 8
max_tokens_per_run: 12000
```

管理后台配置内容包括场景、Intent、Agent、Prompt、Tool、知识库、角色权限、审批规则和预算。配置流程固定为 `DRAFT -> REVIEWING -> PUBLISHED -> RETIRED`；每次 Run 保存 `scene_version/prompt_version/policy_version`。发布必须经过权限校验和审批，不能直接在线修改正在运行的版本。

Supervisor 优先使用确定性路由和结构化小模型判断，只调用完成任务真正需要的 Worker；禁止默认广播给所有 Agent。Worker 之间不直接共享无限消息历史，只通过受控 State 字段、对象引用和结果摘要交接，避免 Token 和权限边界失控。

---

## 10. 完整 RAG 架构

### 10.1 入库全链路

```text
Upload / Connector / CDC
  │
  ▼
Source Authorization + Antivirus + MIME Validation
  │
  ▼
Object Storage（保存原文、hash、version）
  │
  ▼
Parse Router
  ├── Text PDF / DOCX / HTML
  ├── XLSX / Complex Table
  ├── 托管 OCR API / Layout / Table
  └── Image / Audio（按业务需要）
  │
  ▼
Canonical Document
  │
  ▼
Clean + Structure Preserve + Security Scan
  │
  ▼
Chunk
  │
  ▼
Metadata / ACL Enrichment
  │
  ├── Sparse Representation
  └── Dense Embedding（批处理）
  │
  ▼
Staging Index
  │
  ▼
Quality Check + Count/Hash Reconciliation
  │
  ▼
Atomic Alias/Version Switch
  │
  ▼
ACTIVE
```

### 10.2 文档状态机

```text
UPLOADED
-> VALIDATING
-> PARSING
-> CHUNKING
-> EMBEDDING
-> INDEXING
-> VERIFYING
-> ACTIVE

任一步可进入 FAILED / PARTIAL / QUARANTINED
更新时：ACTIVE(v1) 与 BUILDING(v2) 并存，v2 验证通过后切换
删除时：先权限撤销和逻辑删除，再异步清理向量、对象与缓存
```

对于 50～100MB 文件，Knowledge API 只签发 MinIO 分片上传地址，不把文件内容穿过 FastAPI；上传完成后做 Hash、MIME、病毒和压缩比校验。OCR Worker 通过受控下载地址调用托管 OCR API，使用 `document_id + version` 作为幂等键，采用异步任务/回调模式，回调必须验签。OCR 超时、配额不足或低置信度进入 `PARTIAL/FAILED`，不能把半解析文档直接发布到检索索引。

### 10.3 Canonical Document

解析结果不能只有一段纯文本：

```json
{
  "document_id": "doc-1",
  "version": 3,
  "title": "退款政策",
  "language": "zh-CN",
  "sections": [],
  "blocks": [
    {
      "type": "paragraph|table|heading|image_caption",
      "text": "...",
      "page": 3,
      "bbox": [0, 0, 100, 100],
      "section_path": ["售后", "退款"],
      "confidence": 0.98
    }
  ],
  "source_hash": "sha256..."
}
```

### 10.4 切片策略

默认使用“结构优先 + Token 上限 + 轻量重叠”：

1. 先按标题、段落、列表、表格、代码块切分；
2. 大段再按 Token 递归切分；
3. 表格尽量保留表头和行关系，避免按字符截断；
4. Chunk 保存 `section_path` 和邻接 `prev_chunk_id/next_chunk_id`；
5. 目标大小不能写死，必须用离线评测在不同文档类型上选择；
6. 同一知识库允许按 `chunk_profile` 使用不同策略；
7. Chunker、Parser、Embedding 的版本都要入库，以支持重建和对比。

建议起始实验区间，不是最终生产结论：

```text
普通说明文：400～800 tokens，overlap 10%～15%
FAQ：一问一答为一个语义单元
表格：表头 + 若干完整行，必要时生成结构化摘要
代码：按函数/类边界
合同/制度：按条款层级，父标题下沉到每个 Chunk
```

### 10.5 Chunk 元数据

```text
tenant_id, kb_id, document_id, document_version, chunk_id
source_uri, title, section_path, page_start, page_end
content_hash, parser_version, chunker_version
embedding_model, embedding_version
acl_users, acl_groups, classification
valid_from, valid_until, is_active
language, tags, quality_score
```

### 10.6 检索链路

```text
CanonicalQuery
-> 权限过滤器
-> Query 路由/改写
-> Dense Search + Sparse Search（并行）
-> RRF/加权融合
-> Metadata/时间/业务过滤
-> 去重与多样性控制
-> Rerank Top-N
-> 邻接 Chunk / Parent 扩展
-> Context Token Budget
-> Answer with Citations
```

推荐起始参数：

```text
Dense Top-K: 30～50
Sparse Top-K: 30～50
Fusion 后候选: 30～60
Rerank: 20～40
最终送入模型: 5～10 个 Chunk
```

这些只是起始值，必须通过 Recall@K、MRR/nDCG、答案正确率、引用正确率、P95 和单请求成本共同调参。

### 10.7 多租户 Qdrant 设计

- 本项目固定使用 Qdrant 作为生产向量数据库，不再保留 pgvector、Milvus 或 OpenSearch Vector 作为并列选型；
- Qdrant 同时承载知识库 Chunk 的 Dense/Sparse 向量和长期记忆向量，但使用独立 Collection、独立 Payload Schema 和独立保留策略；
- Qdrant 只负责向量召回、Payload 过滤和索引，不负责用户权限真相、业务事务、LangGraph Checkpoint、审批状态或 Kafka 消息；
- 默认“一种 Embedding 配置一个 Collection”，通过 payload 和 tenant index 隔离小租户；
- 大租户或热点租户可提升到专属 shard/collection/cluster，避免 noisy neighbor；
- 建立 `tenant_id`、`kb_id`、`is_active`、`classification`、ACL 相关 Payload Index；
- 首期受两台服务器和“不要求自动高可用”约束，运行单个 Qdrant 主实例；定期生成 Snapshot 并复制到另一台服务器的 MinIO，执行真实恢复演练；
- 当前不把两个 Qdrant 节点伪装成高可用集群。后续需要自动故障切换时再扩到至少 3 个投票节点和关键 Collection 多副本；
- 写入使用确定性 Point ID，重复消费时为 upsert；
- 文档版本切换使用 `is_active/version`，避免半索引状态被查询；
- 是否采用量化必须通过 Recall 与内存成本测试，不能只看节省比例。

### 10.8 RAG 质量评测

离线数据集至少包含：

- 普通事实、跨 Chunk、表格、时间有效性、多语言；
- 无答案、歧义、错误前提；
- 不同租户同名文档和 ACL 越权样本；
- Prompt Injection 文档；
- 文档更新、删除、旧版本不可见；
- 长尾 Query、拼写错误、口语、省略指代。

指标分层：

```text
解析：parse_success、OCR confidence、table integrity
检索：Recall@K、MRR、nDCG、ACL violation=0
生成：faithfulness、answer relevance、citation precision/coverage
系统：P95/P99、timeout、queue lag、cost/request
业务：自助解决率、转人工率、错误动作率、用户反馈
```

---

## 11. 核心数据模型

建议按 Schema 或数据库分离权限、Agent、RAG、审计，避免一个超级表承载所有语义。

### 11.1 Agent

```text
agent_thread
agent_run
agent_run_step
agent_checkpoint（由 LangGraph Saver 管理）
agent_message
pending_action
tool_execution
prompt_version
graph_version
model_usage
```

### 11.2 Memory

```text
conversation_summary
conversation_slot
memory_event
memory_relation
memory_consent
memory_tombstone
```

### 11.3 RAG

```text
knowledge_base
knowledge_acl
document
document_version
document_parse_job
document_chunk
index_job
embedding_job
retrieval_trace
```

### 11.4 平台治理

```text
tenant_quota
model_catalog
model_route_policy
token_budget_policy
outbox_event
processed_event
authorization_audit
security_incident
```

### 11.5 分区与归档

- `agent_run_step`、`model_usage`、`authorization_audit` 等高增长表按时间分区；
- 所有唯一键应考虑 `tenant_id`，避免跨租户碰撞；
- 热数据保留在 MySQL，冷 Trace/大 Prompt 按合规要求脱敏后归档到对象存储；
- 定期删除必须覆盖 MySQL、Qdrant、Redis、MinIO、备份生命周期和日志副本。

---

## 12. API 契约建议

```text
POST   /v1/agent/runs                    创建 Run
GET    /v1/agent/runs/{run_id}           查询状态和最终结果
GET    /v1/agent/runs/{run_id}/events    SSE 事件流
POST   /v1/agent/runs/{run_id}/cancel    取消
POST   /v1/agent/runs/{run_id}/resume    审批/补充输入后恢复

POST   /v1/knowledge-bases               创建知识库
POST   /v1/knowledge-bases/{id}/documents 创建上传任务
GET    /v1/documents/{id}                查看入库状态
DELETE /v1/documents/{id}                删除文档和索引

GET    /v1/memories                      查看可见长期记忆
PATCH  /v1/memories/{id}                 更正
DELETE /v1/memories/{id}                 删除
```

管理后台还需提供：

```text
POST   /admin/v1/auth/users               用户与管理账号
POST   /admin/v1/roles                    角色与权限
POST   /admin/v1/scenes                   创建业务场景草稿
POST   /admin/v1/scenes/{id}/review       提交审核
POST   /admin/v1/scenes/{id}/publish      发布场景版本
GET    /admin/v1/approvals                待审批动作
POST   /admin/v1/approvals/{id}/decision  审批/拒绝
POST   /admin/v1/knowledge-bases          知识库与ACL
GET    /admin/v1/rag/jobs                 文档解析和索引任务
GET    /admin/v1/token-usage              Token预算与应急额度
GET    /admin/v1/audit-events             权限、Tool和发布审计
```

前端交付页面：

```text
乘客端：登录、Agent对话、订单卡片、引用来源、改签/退款确认、转人工、记忆管理
客服端：会话工作台、订单详情、政策引用、人工接管、动作申请
管理后台：用户角色、场景编排、Agent/Prompt/Tool、知识库、审批、Token、审计、监控
```

创建 Run：

```http
POST /v1/agent/runs
Authorization: Bearer <token>
Idempotency-Key: 01J...
Content-Type: application/json
```

```json
{
  "thread_id": "thread-1001",
  "query": "帮我查一下上个订单能不能退",
  "attachments": [],
  "response_mode": "stream",
  "client_context": {
    "timezone": "Asia/Shanghai",
    "locale": "zh-CN"
  }
}
```

响应：

```json
{
  "run_id": "run-2001",
  "status": "QUEUED",
  "stream_url": "/v1/agent/runs/run-2001/events",
  "trace_id": "trace-3001"
}
```

幂等规则：同一租户、主体、接口和 `Idempotency-Key` 在有效期内返回同一个业务结果；Body Hash 不同则返回 `409 IDEMPOTENCY_CONFLICT`。

---

## 13. 高并发与容量设计

### 13.1 不以注册用户数直接估机器

容量估算公式：

```text
Peak RPS = 峰值在线用户 × 每用户每分钟发起请求数 ÷ 60 × 突发系数

模型并发 ≈ 进入模型的 Peak RPS × 每个 Run 平均模型调用数 × 模型调用平均耗时秒

每日输入 Token = 日 Run 数 × 平均模型调用数 × 平均输入 Token
每日输出 Token = 日 Run 数 × 平均模型调用数 × 平均输出 Token
```

本项目按中等流量进行容量预留：

```text
峰值在线：1,000
极端活跃频率：每个在线用户平均10秒发起一次请求

Peak RPS = 1,000 ÷ 10 = 100 RPS
```

如果每个 Run 平均 1.5 次模型调用、单次平均 6 秒：

```text
模型侧在途并发 ≈ 100 × 1.5 × 6 = 900
```

100 RPS 是峰值接入容量，不代表全天平均请求速率。每日 2 亿 Token 平均约等于 13.89 万 TPM，按 3 倍峰值需要为 GLM/Qwen 路由准备约 41.67 万 TPM 的组合配额；实际还要按输入/输出、模型调用次数和供应商独立限额拆分。真正瓶颈通常是供应商 TPM/RPM、模型延迟和费用，不是 FastAPI 接入本身，因此必须通过 Kafka 排队和 Token 准入限制进入模型的流量。

每日预算可对应不同业务组合，例如：

```text
20,000 Run/日 × 平均10,000 Token/Run = 2亿 Token
50,000 Run/日 × 平均 4,000 Token/Run = 2亿 Token
```

多 Agent 默认不并行唤醒全部 Worker，Supervisor 只选择必要 Agent；否则平均 Token/Run 会快速放大。

### 13.2 两台服务器部署方案

首期使用 Docker Compose，充分利用两台 `8核/16GB` 服务器，不承诺自动高可用：

```text
服务器 A：接入与控制面
├── Nginx
├── 用户前端 / 管理后台静态资源
├── FastAPI Agent API
├── Keycloak
├── MySQL 8 主实例
├── Redis 主实例
├── Kafka 单 Broker（KRaft）
└── OpenTelemetry Collector

服务器 B：执行与数据面
├── FastAPI 备用实例（人工切换）
├── LangGraph Interactive Worker
├── RAG / Memory Worker
├── Qdrant 主实例
├── MinIO
├── MySQL 异步副本/备份接收端
├── Redis 副本
└── Prometheus / Grafana
```

部署规则：

- API、Stream Gateway、Graph Worker 不保存本地会话真相；
- 在线 Worker 与 RAG 入库 Worker 分进程并设置 CPU/内存限制，OCR 使用托管 API，不在本机推理；
- Kafka 单 Broker 的可靠性由 MySQL Outbox、消费者幂等和磁盘备份兜底，不宣称 Kafka 高可用；
- Qdrant 单实例 Snapshot、MySQL 备份和 MinIO 数据复制到另一台服务器；
- MySQL 使用异步连接池，严禁每个请求创建连接；
- 所有 HTTP、MySQL、Redis、Kafka、模型和 OCR SDK 使用异步 I/O；Tokenizer/大型解析任务放独立 Worker；
- 为 GLM、Qwen、OCR、Tool 和租户设置 Bulkhead，单一托管服务故障不拖死全局；
- 资源水位超过 70% 告警，超过 85% 停止低优先级 RAG 入库、离线评测和长期记忆提取。

### 13.3 超时预算

一次 Run 必须有总 Deadline，并向下游递减传递：

```text
总 Run deadline
├── 排队预算
├── 检索预算
├── 模型预算
├── Tool 预算
└── 输出检查预算
```

下游调用超时必须小于剩余总预算；客户端取消后发布取消事件，Worker 在节点边界检查取消状态。已经发出的不可取消副作用进入对账/补偿流程。

### 13.4 降级矩阵

| 故障 | 推荐降级 |
|---|---|
| 主模型限流 | 路由到已评测备用模型；否则排队 |
| Rerank 超时 | 使用融合分数直接取 Top-K |
| 长期记忆不可用 | 只用短期记忆，明确记录降级 |
| Qdrant 局部异常 | 只回答无需知识的问题或安全提示稍后重试 |
| Kafka 积压 | 关闭非关键记忆、评测、多 Query；限制低优先级租户 |
| OPA 不可用 | 权限相关路径 fail closed；公开 FAQ 可按预审缓存策略处理 |
| Tool 超时未知 | 标记 `UNKNOWN`，按幂等键查询状态，不盲目重试 |
| MySQL 主库故障 | 停止写动作；按运维手册人工提升副本或从备份恢复 |

### 13.5 必须执行的压测

```text
API 纯接入压测
SSE 长连接压测
Kafka 峰值生产/消费与积压恢复压测
LangGraph Checkpoint 写入压测
MySQL 租户 SQL 拦截/Checkpoint/热点 Thread 压测
Qdrant 带 tenant+ACL filter 的真实分布压测
LLM Gateway 限流、熔断、供应商超时压测
RAG 批量入库与在线检索混合压测
单一大租户 noisy-neighbor 压测
容器/进程/单服务器故障与人工恢复演练
```

---

## 14. 模型调用成本治理

### 14.1 成本不是日志字段，而是准入条件

每个请求在调用前计算：

```text
estimated_cost = estimated_input_tokens × input_unit_price
               + max_output_tokens × output_unit_price
               + embedding_cost
               + rerank_cost
```

同时检查：

```text
tenant daily/monthly budget
user rate limit
run max cost
run max tokens
provider RPM/TPM
model concurrency
remaining deadline
```

本项目每日 Token 治理固定为：

```text
统计时区：Asia/Shanghai
软上限：200,000,000 tokens/day
应急额度：40,000,000 tokens/day（软上限的20%）
硬上限：240,000,000 tokens/day
统计口径：GLM + Qwen 的 input/output/cached/reasoning 实际 Provider Usage 汇总
```

阈值动作：

| 当日用量 | 动作 |
|---:|---|
| 70%（1.4亿） | 普通告警，检查租户和场景异常 |
| 85%（1.7亿） | 高级告警，关闭离线评测、非关键记忆提取和多 Query |
| 100%（2亿） | P1 告警，自动启用额外 20% 应急额度；低优先级请求降级到缓存/规则/小上下文 |
| 110%（2.2亿） | P0 告警，只保留订单、高危动作确认、人工转接等核心链路 |
| 120%（2.4亿） | 硬停止非豁免模型调用，返回明确限额响应；不得继续自动扩容 Token |

Redis 使用原子计数做实时准入，MySQL 保存不可变 usage ledger，定时与 GLM/Qwen 供应商账单对账。调用前使用估算值预占，调用后按真实 usage 结算差额；跨日长请求按调用开始日记账。应急额度每次启用都要记录触发原因、异常租户、场景和责任人，不能把 2.4 亿长期当作正常预算。

### 14.2 模型路由阶梯

```text
L0 无模型：缓存、规则、模板、业务 API
L1 本地分类器/小模型：意图、语言、简单槽位、安全标签
L2 低成本模型：Query Rewrite、摘要、普通 FAQ
L3 主力模型：复杂 RAG、有限 Tool Planning
L4 高能力模型：仅复杂推理、低置信度复核、高价值租户
```

本项目映射：GLM-4.5 托管 API 是主路由，Qwen 27B 托管 API 仅在 GLM 出现超时、限流、可恢复 5xx 或质量路由明确要求时使用。权限拒绝、内容安全拒绝、参数错误和预算拒绝不能通过切换 Qwen 绕过。

路由输入包括任务类型、风险、上下文长度、租户等级、语言、质量要求、剩余预算和供应商健康度。路由策略版本必须记录到 Run。

### 14.3 主要节流点

1. **Prompt 瘦身**：动态只暴露相关 Tool；上下文去重；Tool Result 摘要；限制历史消息和 RAG Chunk。
2. **模型级联**：小模型先做，置信度不足再升级；升级率必须可观测。
3. **缓存**：公开 FAQ 可全局缓存；企业内容按租户、权限快照、知识版本、Prompt 版本隔离；动作请求禁止语义缓存。
4. **Embedding 批处理**：入库异步批量；按 `content_hash + embedding_version` 去重。
5. **Rerank 有条件启用**：候选少、关键词精确命中或系统过载时跳过。
6. **限制 Agent 自由度**：Plan、迭代、Tool 数和重试都有上限。
7. **输出上限**：按任务配置 `max_output_tokens`，不要所有请求统一给大上限。
8. **异步非关键任务**：长期记忆提取、自动评测、标题生成不占主链路。
9. **供应商 Prompt Cache**：只在供应商明确支持且安全边界清楚时利用稳定前缀；不把它当业务缓存。

### 14.4 缓存 Key 必须包含权限和版本

```text
hash(
  tenant_id,
  normalized_query,
  authz_scope_hash,
  kb_version,
  prompt_version,
  graph_version,
  model_route_version,
  locale
)
```

只要知识库更新、权限变化、Prompt 发布或模型路由变化，旧缓存就不能继续无条件复用。

### 14.5 成本报表

按以下维度记录实际 Provider Usage，而不是只依赖本地估算：

```text
tenant / user / department
use_case / intent / graph_node
model / provider
prompt_version / graph_version
input_tokens / cached_input_tokens / output_tokens
embedding_tokens / rerank_documents
estimated_cost / actual_cost
cache_hit / fallback / retry
quality_score / business_outcome
```

管理目标不应只是“总费用下降”，还应关注：

```text
cost per successful resolution
cost per active tenant
cost per intent
升级到大模型比例
无效重试成本
低质量回答成本
```

---

## 15. 可靠性、安全与合规

### 15.1 可靠性

- 首期两服务器 Docker Compose 部署，不承诺自动高可用；故障依靠健康检查、告警、备份和运维手册人工恢复；
- MySQL 定期全量备份并保留 Binlog，Qdrant 定期 Snapshot，MinIO 关键对象复制到另一台服务器；
- 定期恢复演练，不以“备份任务成功”代替“能恢复”；
- 模型、Tool、向量库分别配置熔断器和隔离舱；
- 每个写动作提供幂等、查询状态和必要补偿；
- Graph/Prompt/Policy/Schema 都有版本和回滚策略。

### 15.2 数据安全

- 传输 TLS，服务间 mTLS；静态数据 KMS 加密；
- 密钥进入 Secret Manager，不进入环境日志、Prompt 或 Kafka；
- Prompt/Trace 默认脱敏，原始 Query 单独分级授权；
- 出站网络采用域名/IP allowlist，Tool Worker 不拥有任意互联网访问；
- 文档上传执行病毒、文件类型、大小、页数、压缩比和解析沙箱检查；
- 模型供应商按租户数据级别路由，敏感数据禁止发往不合规 Provider；
- 用户删除、租户销户、保留期到期必须形成跨存储删除工作流和完成证明。

本项目涉及乘客姓名、手机号、身份证信息、订单、支付引用、乘车时间、上下车地点、可能的精确轨迹以及政府/交通政策文件，默认按敏感业务数据处理：

```text
发送托管模型前
├── 姓名替换为临时主体标识
├── 手机号只保留必要尾号
├── 身份证、验证码、密钥和完整支付信息禁止发送
├── 精确位置按回答需要最小化或降低精度
└── 政府内部文件按 classification 决定是否允许外发

调用托管 OCR 前
├── 根据文档密级决定是否允许外发
├── 使用短有效期下载地址
├── 签署数据处理和留存协议
├── 确认是否用于供应商训练
└── 任务完成后要求删除临时文件
```

GLM、Qwen 和 OCR Provider 都必须登记服务器地域、数据留存时间、训练使用政策、删除能力、子处理方和合同版本。`RESTRICTED/GOV_INTERNAL` 数据默认禁止发送外部 API，只有经过数据责任人批准并配置允许的 Provider 路由后才能调用；此项需由甲方合规/法务最终确认，本架构文档不替代法律意见。

### 15.3 供应链

- Python 依赖使用 lockfile 和 hash 固定；
- 容器镜像生成 SBOM，执行 SCA、镜像扫描和签名；
- Prompt、Rego Policy、Graph 变更走代码评审；
- 不从不可信 Checkpoint 反序列化 Pickle；
- MCP/第三方 Tool 按外部供应链处理，单独权限、网络和数据范围。

---

## 16. 可观测性与 SLO

### 16.1 Trace

统一传播：

```text
trace_id -> request_id -> run_id -> thread_id
         -> kafka event_id
         -> graph node
         -> model call / retrieval / tool call
```

每个 Span 记录模型、Token、缓存命中、检索 Chunk ID、策略版本和降级原因；禁止默认记录完整秘密和高敏感正文。

### 16.2 核心指标

```text
入口：RPS、429、202、P95/P99、SSE connections
Kafka：lag、oldest_message_age、retry、DLQ
Graph：run success、node latency、interrupt、resume、stop_reason
模型：TTFT、latency、RPM/TPM、token、cost、fallback、timeout
RAG：retrieval latency、empty recall、rerank latency、ACL deny
Tool：success、timeout、unknown、duplicate prevented、approval rate
存储：pool saturation、slow query、checkpoint size、Qdrant latency
质量：citation precision、faithfulness、handoff、user feedback
```

### 16.3 建议 SLO 形式

SLA 是对客户承诺的可用性、响应时间、故障恢复和数据丢失边界；SLO 是团队内部用来实现 SLA 的更细目标。结合当前两服务器、托管模型/OCR和不要求自动高可用的前提，首期内部 SLO 固定为：

| 指标 | 首期目标 |
|---|---:|
| Run 创建接口 P95 | ≤ 300ms |
| 普通问答首 Token P95 | ≤ 5s（不含供应商大面积故障） |
| 普通回答完成 P95 | ≤ 15s |
| 业务 Tool 链路 P95 | ≤ 30s，不含人工审批等待 |
| 平台月可用性目标 | 99.5%，不承诺自动故障切换 |
| 人工恢复 RTO | ≤ 2 小时 |
| 非权威派生数据 RPO | ≤ 15 分钟 |
| 高风险动作重复执行 | 0 |
| 跨租户数据泄露/ACL 违规 | 0 |
| 审计事件完整率 | 100% |

模型和 OCR 托管供应商的延迟、限流及故障必须单独统计，合同中应区分“本平台可控时间”和“第三方服务时间”。100MB 文件的 OCR/RAG 入库是异步任务，只承诺任务状态可查询，不承诺在聊天请求内完成。

---

## 17. 推荐 Python 工程结构

```text
python-agent/
├─ pyproject.toml
├─ uv.lock
├─ src/agent_platform/
│  ├─ api/
│  │  ├─ routes/
│  │  ├─ dependencies/
│  │  └─ schemas/
│  ├─ auth/
│  │  ├─ identity.py
│  │  ├─ opa_client.py
│  │  ├─ policy_context.py
│  │  └─ audit.py
│  ├─ graph/
│  │  ├─ state.py
│  │  ├─ builder.py
│  │  ├─ routing.py
│  │  ├─ nodes/
│  │  └─ migrations/
│  ├─ preprocessing/
│  ├─ memory/
│  ├─ rag/
│  │  ├─ ingestion/
│  │  ├─ parsing/
│  │  ├─ chunking/
│  │  ├─ embedding/
│  │  ├─ retrieval/
│  │  └─ evaluation/
│  ├─ tools/
│  │  ├─ registry.py
│  │  ├─ gateway.py
│  │  ├─ policy.py
│  │  └─ adapters/
│  ├─ llm/
│  │  ├─ gateway.py
│  │  ├─ router.py
│  │  ├─ budget.py
│  │  └─ usage.py
│  ├─ messaging/
│  │  ├─ producer.py
│  │  ├─ consumer.py
│  │  ├─ schemas.py
│  │  ├─ idempotency.py
│  │  └─ outbox.py
│  ├─ persistence/
│  ├─ observability/
│  └─ config/
├─ policies/rego/
├─ migrations/
├─ tests/
│  ├─ unit/
│  ├─ integration/
│  ├─ contract/
│  ├─ security/
│  ├─ evaluation/
│  └─ load/
└─ deploy/
   ├─ docker/
   ├─ compose-server-a.yml
   ├─ compose-server-b.yml
   └─ dashboards/
```

建议基线：Python 3.12，异步客户端贯穿主链路；依赖具体版本在 PoC 验证后锁定，不在架构稿里追逐 `latest`。

---

## 18. 分阶段落地路线

不能一次性把全部组件铺开后再联调。推荐按以下顺序，每阶段均要求代码、测试、压测结果和运维手册。

### 阶段 0：需求与容量基线（1～2 周）

- 明确业务意图、Tool 清单、风险分级、租户模型；
- 获取真实流量和知识库样本；
- 明确 SLA、合规、供应商配额和预算；
- 产出威胁模型、容量模型、ADR 和验收基线。

退出条件：关键容量输入和高风险动作清单已由甲方签字确认。

### 阶段 1：平台骨架与权限（2～3 周）

- FastAPI、OIDC、OPA、租户上下文、审计；
- MySQL、Redis、Kafka、Outbox；
- Run API、SSE、幂等和基本限流。

退出条件：跨租户、越权、重复请求、安全失败测试通过。

### 阶段 2：受控 LangGraph（2～3 周）

- Graph State、自定义 MySQL Checkpoint、恢复；
- Query 预处理、意图路由、模型网关、Token Budget；
- Tool Gateway、审批中断、动作幂等。

退出条件：Kill/Resume、Tool 超时未知、审批恢复、预算终止可重复验证。

### 阶段 3：RAG 入库与检索（3～5 周）

- 上传、结构化解析、托管 OCR API、切片、Embedding、版本切换；
- Dense + Sparse + Rerank；
- Tenant/ACL 检索过滤和离线评测。

退出条件：ACL 违规为 0，目标检索/答案指标达到合同门槛。

### 阶段 4：长期记忆与成本路由（2～3 周）

- 异步记忆提取、召回、冲突、更正、删除；
- 多模型路由、缓存、租户预算、成本报表。

退出条件：记忆事实可追溯，删除闭环通过，成本/成功解决达到预算。

### 阶段 5：规模化与上线（3～5 周）

- 全链路压测、故障注入、容量扩缩容；
- 安全红队、数据删除演练、备份恢复；
- 灰度、回滚、值班手册、SLO 告警。

退出条件：通过甲方容量、安全、合规和灾备验收后才逐步放量。

---

## 19. 上线验收清单

### 19.1 权限

- [ ] 伪造 `tenant_id/user_id` 不能覆盖 JWT 可信身份；
- [ ] API、RAG、Memory、Tool、Run 查询均有对象级权限；
- [ ] 100% 检索请求包含 tenant/ACL filter；
- [ ] OPA 不可用时高风险路径 fail closed；
- [ ] Break-glass 有 MFA、时效、原因和告警；
- [ ] 跨租户自动化测试与红队测试无泄露。

### 19.2 Query 与安全

- [ ] 长度、编码、附件、压缩炸弹和恶意 MIME 被处理；
- [ ] PII、秘密、Prompt Injection 有分层策略；
- [ ] 外部文档不能诱导 Tool 越权执行；
- [ ] 输出执行 PII、引用和 Schema 检查；
- [ ] 攻击样本进入持续回归集。

### 19.3 记忆

- [ ] 短期记忆有 Token 上限和可追溯摘要；
- [ ] 长期记忆异步写入且不保存模型猜测；
- [ ] 记忆有来源、置信度、有效期、同意范围；
- [ ] 用户能查看、更正、删除；
- [ ] 与业务事实冲突时业务系统优先。

### 19.4 Kafka 与可靠性

- [ ] Producer/Consumer Schema 兼容性受控；
- [ ] Outbox 消除数据库成功但事件丢失窗口；
- [ ] 所有消费者和写 Tool 幂等；
- [ ] Retry/DLQ 可观察、可审计、可安全重放；
- [ ] 积压时有公平限流和明确降级；
- [ ] 容器、进程、单服务器故障和人工恢复演练通过。

### 19.5 LangGraph

- [ ] 生产 Checkpointer 可恢复；
- [ ] interrupt 前副作用幂等；
- [ ] Graph 版本升级兼容暂停 Run；
- [ ] 所有循环有 Token、费用、次数和 Deadline 上限；
- [ ] Stop Reason 可统计；
- [ ] Checkpoint 不保存巨型对象或无保护秘密。

### 19.6 RAG

- [ ] 原文、解析、Chunk、Embedding、索引均有版本；
- [ ] 更新采用构建后切换，不暴露半成品；
- [ ] 删除覆盖元数据、向量、缓存和对象存储；
- [ ] Dense/Sparse/Rerank 有真实数据评测；
- [ ] 引用能回到具体文档、版本、页码/章节；
- [ ] 在线检索和批量入库混合压测通过。

### 19.7 成本

- [ ] 每次模型调用前有预算预检；
- [ ] 每个 Run 有总 Token/费用/迭代上限；
- [ ] 实际 Provider Usage 可按租户和场景聚合；
- [ ] 缓存 Key 包含权限和知识版本；
- [ ] 动作请求不使用语义回答缓存；
- [ ] 有单成功解决成本和异常成本告警。
- [ ] 1.4亿/1.7亿/2亿/2.2亿/2.4亿阈值动作均已演练；
- [ ] 2亿后只自动增加一次20%应急额度，2.4亿硬停止不可绕过。

---

## 20. 关键反模式

以下做法应在架构评审中直接否决：

```text
1. 把 tenant_id 放在 Prompt 里，希望模型遵守
2. 向量 Top-K 后再做权限过滤
3. 所有历史消息、RAG Chunk、Tool Schema 每轮全部传给模型
4. 用 Redis Pub/Sub 作为唯一可靠任务队列
5. 消费者没有幂等，只依赖 Kafka exactly-once 宣传
6. Tool 超时后无脑重试写操作
7. LangGraph interrupt 前执行不可重复副作用
8. 为每个用户创建一个向量 Collection
9. 把 Checkpoint、短期记忆、长期记忆和业务事实混为一张表
10. 每个 Query 都调用安全大模型、改写模型、分类模型、主模型和评审模型
11. 直接向客户承诺“支持千万并发”，却没有峰值 RPS、Token 和压测报告
12. 只测回答效果，不测跨租户越权、故障恢复、重复动作和费用失控
```

---

## 21. 最终推荐技术决策

| 决策项 | 推荐结论 |
|---|---|
| Web | FastAPI + Pydantic v2，API 与 Worker 分离 |
| Agent | LangGraph StateGraph，自定义 MySQL 持久化 Checkpoint |
| 身份与权限 | Keycloak OIDC/JWT + OPA；RBAC/ABAC/ACL/Risk Policy；乘客短信登录、管理端MFA |
| 主数据库 | MySQL 8 + 异步连接池 + 时间分区/归档 + 强制租户 SQL 约束 |
| 热状态 | Redis 主/副本，仅做缓存、限流、短租约和临时流状态 |
| 消息 | Kafka 单 Broker + Schema Registry + MySQL Outbox + 幂等 + Retry/DLQ |
| 向量数据库 | 固定使用 Qdrant Docker 单实例；Snapshot 跨机备份 |
| RAG | MinIO + 结构化 Parser + 托管 OCR API + Qdrant Dense/Sparse + Rerank |
| 模型 | 托管 GLM-4.5 主模型 + 托管 Qwen 27B 备用模型；每日2亿软上限、2.4亿硬上限 |
| 部署 | 两台 8核/16GB 服务器 + Docker Compose；首期人工恢复，不做自动高可用 |
| 可观测 | OpenTelemetry + Prometheus/Grafana + 集中日志 + 质量评测 |

如果甲方已有成熟 Kafka、IdP、关系数据库、对象存储和可观测平台，应优先复用，不为了“技术先进”重复建设。向量数据库已经固定为 Qdrant；其节点规格、Shard 数、副本数、量化方式和租户提升策略，必须根据真实语料、过滤条件、向量规模和压测结果确定。

---

## 22. 官方参考资料

以下资料用于确认关键能力边界；实际实现时仍需锁定版本并再次核对对应版本文档。

1. LangGraph Persistence：<https://docs.langchain.com/oss/python/langgraph/persistence>
2. LangGraph Memory：<https://docs.langchain.com/oss/python/langgraph/add-memory>
3. LangGraph Interrupts：<https://docs.langchain.com/oss/python/langgraph/interrupts>
4. LangGraph Functional API / Idempotency：<https://docs.langchain.com/oss/python/langgraph/functional-api>
5. LangGraph Backward Compatibility：<https://docs.langchain.com/oss/python/langgraph/backward-compatibility>
6. Apache Kafka Documentation：<https://kafka.apache.org/documentation/>
7. MySQL Reference Manual：<https://dev.mysql.com/doc/refman/8.4/en/>
8. Qdrant Distributed Deployment：<https://qdrant.tech/documentation/distributed_deployment/>
9. Qdrant Multitenancy：<https://qdrant.tech/documentation/tutorials/multiple-partitions/>
10. Qdrant Data Management / Quantization：<https://qdrant.tech/documentation/manage-data/>
11. Open Policy Agent Deployment：<https://www.openpolicyagent.org/docs/deploy>
12. Open Policy Agent HTTP API Authorization：<https://www.openpolicyagent.org/docs/http-api-authorization>
13. OWASP LLM Prompt Injection Prevention：<https://cheatsheetseries.owasp.org/cheatsheets/LLM_Prompt_Injection_Prevention_Cheat_Sheet.html>
14. 智谱 GLM-4.5 官方文档：<https://docs.bigmodel.cn/cn/guide/models/text/glm-4.5>
15. Qwen 27B 官方模型信息：<https://huggingface.co/Qwen/Qwen3.6-27B>
16. 《中华人民共和国数据安全法》：<https://www.npc.gov.cn/npc/c2/c30834/202106/t20210610_311888.html>
17. 《中华人民共和国个人信息保护法》：<https://www.npc.gov.cn/npc/c2/c30834/202108/t20210820_313088.html>

---

## 23. 给订单交付方的最后提醒

这套架构可以作为生产方案基线，但**不能仅凭本文就向甲方承诺容量和费用**。正式报价和排期前，至少完成三件事：

```text
1. 用甲方真实流量与语料完成容量模型和模型费用测算；
2. 用真实 tenant/ACL 分布完成 RAG 检索压测与越权测试；
3. 把所有写 Tool 做成幂等状态机，并完成超时未知、重复消息和审批恢复演练。
```

做到这三点，项目才从“功能完整的 Agent”进入“可以对百万到千万用户负责的生产系统”。
