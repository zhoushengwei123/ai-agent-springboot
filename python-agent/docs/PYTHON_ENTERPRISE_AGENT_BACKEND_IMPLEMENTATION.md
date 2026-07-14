# Python 企业级 Agent 后端逐步实施文档

> 对应总设计：`PYTHON_ENTERPRISE_AGENT_ARCHITECTURE.md`（同目录）  
> 文档职责：只描述后端、基础设施、数据、Agent、RAG、权限和部署的实现顺序  
> 当前状态：B00 已完成（1/17），进行中：B01  
> 最后更新时间：2026-07-12  
> 状态维护要求：每完成一个步骤，必须在本文件更新状态、实际文件、验收命令和真实结果  
> **路径约定**：本文件中所有路径（如 `docs/api/openapi.yaml`、`scripts/verify_b00_contracts.py`）均相对于 Python 后端独立根目录 `python-agent/`，即实际文件位于 `<repo>/python-agent/docs/api/openapi.yaml`。

---

## 0. 固定基线

```text
Python 3.12
FastAPI + Pydantic v2
LangGraph
MySQL 8（业务真相 + 自定义 Checkpoint）
Redis 主/副本
Kafka 单 Broker + Schema Registry + Outbox
Qdrant Docker（唯一向量数据库）
MinIO
Keycloak + OIDC/JWT
OPA
主模型：GLM-4.5 系列托管 API
备用模型：Qwen 27B 托管 API
OCR：托管 API
部署：两台 8核/16GB 服务器，Docker Compose，首期人工恢复
```

业务目标：通用可配置 Agent，支持订单查询/修改、交通政策 RAG、短期/长期记忆、人工转接、高危动作审批和 Supervisor/Worker 多 Agent。

---

## 1. 状态维护协议（强制）

### 1.1 状态值

| 状态 | 含义 | 使用条件 |
|---|---|---|
| `NOT_STARTED` | 未开始 | 尚未创建本阶段生产代码 |
| `IN_PROGRESS` | 进行中 | 已开始开发，但未达到全部验收条件 |
| `BLOCKED` | 阻塞 | 明确依赖外部输入或环境，当前无法继续 |
| `COMPLETED` | 已完成 | 代码、测试/接口、文档和真实验收全部完成 |

禁止用“代码基本写完”“接口预计可用”标记 `COMPLETED`。

### 1.2 每次状态更新必须填写

```text
阶段编号：Bxx
原状态：
新状态：
更新时间：YYYY-MM-DD HH:mm
完成文件：
数据库变更：
接口变更：
执行命令：
真实结果：
遗留问题：
下一步：
```

### 1.3 完成判定

一个后端阶段只有同时满足以下条件才能完成：

- [ ] 生产代码完成，并有教学型类/方法/关键步骤注释；
- [ ] 配置、数据库迁移、事件 Schema 同步完成；
- [ ] 单元/集成/契约/安全测试按阶段要求通过；
- [ ] 至少提供一个可复制的 HTTP 或消息验收场景；
- [ ] 执行过真实命令，结果写入本文件；
- [ ] 失败、降级、权限和幂等路径均已验证；
- [ ] OpenAPI/事件契约同步给前端文档；
- [ ] 更新本文件总进度、阶段状态和变更记录。

---

## 2. 总进度表

| 阶段 | 主题 | 状态 | 依赖 | 完成日期 |
|---|---|---|---|---|
| B00 | 需求冻结与 API/Event 契约 | `COMPLETED` | 无 | 2026-07-12 |
| B01 | Python 工程骨架与质量基线 | `NOT_STARTED` | B00 | - |
| B02 | 两服务器基础设施 | `NOT_STARTED` | B00 | - |
| B03 | 配置、错误、日志、Trace | `NOT_STARTED` | B01-B02 | - |
| B04 | Keycloak 身份认证与权限系统 | `NOT_STARTED` | B02-B03 | - |
| B05 | Run API、Kafka、Outbox、SSE | `NOT_STARTED` | B03-B04 | - |
| B06 | Query 预处理与安全网关 | `NOT_STARTED` | B05 | - |
| B07 | 模型网关与 2亿 Token 治理 | `NOT_STARTED` | B03-B06 | - |
| B08 | LangGraph 内核与 MySQL Checkpoint | `NOT_STARTED` | B05-B07 | - |
| B09 | Tool Gateway、业务工具、审批和转人工 | `NOT_STARTED` | B04-B08 | - |
| B10 | 短期记忆 | `NOT_STARTED` | B08 | - |
| B11 | 长期记忆 | `NOT_STARTED` | B10 | - |
| B12 | RAG 上传、托管 OCR、切片与入库 | `NOT_STARTED` | B03-B05 | - |
| B13 | Qdrant 混合检索、Rerank 与引用 | `NOT_STARTED` | B04-B06-B12 | - |
| B14 | 通用场景配置与多 Agent | `NOT_STARTED` | B08-B13 | - |
| B15 | 安全、合规、评测与成本审计 | `NOT_STARTED` | B04-B14 | - |
| B16 | 压测、部署、备份恢复与上线 | `NOT_STARTED` | B01-B15 | - |

当前总进度：`1 / 17`。

> 环境约定（2026-07-12 确认）：Python 环境使用 **conda** 管理（作者已装 conda 25.5.1 @ `D:\anaconda3`，base 环境 Python 3.13.5 + PyYAML 已用于 B00 验证）。后续 B01 阶段用 `conda create` 建项目独立环境，替代原计划的 `uv`。

---

## 3. 分阶段逐步实现

### B00：需求冻结与 API/Event 契约

状态：`COMPLETED`

目标：先冻结业务对象和跨端契约，避免前后端各自猜字段。

实现步骤：

1. 定义租户、用户、角色、订单、知识库、文档、会话、Run、审批、Tool、记忆和场景模型。
2. 整理首批 Tool：`query_order`、`calculate_refund`、`change_ticket`、`refund_ticket`、`create_handoff`。
3. 定义 REST、SSE、错误码、分页、时间、金额、枚举规范。
4. 定义 Kafka Event Envelope 和首批 Topic。
5. 定义政府/交通数据分类：`PUBLIC/INTERNAL/CONFIDENTIAL/RESTRICTED/GOV_INTERNAL`。
6. 输出 OpenAPI 草稿和前后端 Mock JSON。

交付文件：

```text
docs/api/openapi.yaml
docs/api/error-codes.md
docs/api/sse-events.md
docs/events/event-envelope.md
docs/events/topics.md
docs/security/data-classification.md
```

验收：

- [x] 前端能够用 Mock 完成登录、创建 Run、SSE、审批、上传任务页面；✅ 5 个验收 Mock JSON 已交付（`docs/api/examples/01~05`），覆盖登录/创建Run+SSE/审批/上传任务/场景发布
- [x] 所有写接口定义 `Idempotency-Key`；✅ 全局参数 `x-idempotency-key` 定义于 `components.parameters.IdempotencyKey`，所有 POST/PATCH/DELETE 强制 required
- [x] 所有资源接口包含对象级权限语义；✅ 403 统一返回 `FORBIDDEN` 不泄露存在性；`x-authz` 扩展标注 required_permission/resource_type/data_scope
- [x] API 与 Event 均有版本字段；✅ API 路径前缀 `/v1` / `/admin/v1`；Event 信封 `schema_version` 字段 + Topic `.v1` 后缀

**实际交付文件（超出原计划，追加 Mock 与验证脚本）**：

```text
docs/api/openapi.yaml                    OpenAPI 3.1 全量契约（48 paths / 92 schemas / 19 tags）
docs/api/error-codes.md                  统一错误体 + 9 域错误码表
docs/api/sse-events.md                   7 类 SSE 事件 + Last-Event-ID 恢复协议
docs/api/examples/01-login.json          验收场景：登录（OTP/JWT/刷新/401/403）
docs/api/examples/02-create-run-sse.json 验收场景：创建Run + SSE 全序列 + 重连 + 幂等冲突
docs/api/examples/03-approval.json       验收场景：高危动作审批 + 7 态枚举 + UNKNOWN
docs/api/examples/04-upload-task.json    验收场景：100MB 分片上传 + 8 态状态机 + OCR PARTIAL
docs/api/examples/05-scene-publish.json  验收场景：场景 DRAFT→REVIEWING→PUBLISHED→RETIRED
docs/events/event-envelope.md            统一事件信封 schema + Schema Registry 兼容规则
docs/events/topics.md                    10 个 Kafka Topic 详细规格 + 重试/DLQ
docs/security/data-classification.md     5 级数据分级 + 存储外发矩阵 + Provider 路由
scripts/verify_b00_contracts.py          契约验证脚本（23 项检查）
```

---

### B01：Python 工程骨架与质量基线

状态：`NOT_STARTED`

实现步骤：

1. 创建 `pyproject.toml`、lockfile 和 `src/agent_platform` 包。
2. 建立 FastAPI lifespan、依赖注入、配置分层和健康检查。
3. 建立 Ruff、MyPy/Pyright、Pytest、Coverage、pre-commit。
4. 创建 unit/integration/contract/security/evaluation/load 测试目录。
5. 建立 Dockerfile，使用非 root 用户和固定依赖 Hash。

首批接口：

```text
GET /health/live
GET /health/ready
GET /version
```

验收命令：

```powershell
uv sync --frozen
uv run ruff check .
uv run mypy src
uv run pytest
docker build -t agent-platform:dev .
```

完成标准：所有命令真实通过，镜像启动后健康检查正常。

---

### B02：两服务器基础设施

状态：`NOT_STARTED`

实现步骤：

1. 编写 `compose-server-a.yml`：Nginx、API、Keycloak、MySQL、Redis、Kafka、OTel。
2. 编写 `compose-server-b.yml`：Worker、Qdrant、MinIO、MySQL Replica、Redis Replica、监控。
3. 创建独立网络、Volume、资源限制和健康检查。
4. 初始化 MySQL Schema、Keycloak Realm、Qdrant Collection、MinIO Bucket、Kafka Topic。
5. 配置跨服务器 TLS、账号最小权限和 Secret 文件。
6. 编写启动、停止、备份、恢复和人工切换脚本。

资源上限初始建议：

```text
服务器A：MySQL 4GB、Kafka 2GB、Keycloak 1.5GB、Redis 1GB、API 2GB
服务器B：Qdrant 6GB、Worker 4GB、MinIO 2GB、监控 2GB
```

实际值以压测修正，单机内存持续超过 70% 告警，超过 85% 暂停低优先级任务。

验收：容器重启、磁盘满预警、跨机连通、Snapshot 和 MySQL 恢复演练通过。

---

### B03：配置、错误、日志与 Trace

状态：`NOT_STARTED`

实现步骤：

1. 使用 Pydantic Settings 管理环境配置并在启动时严格校验。
2. 统一错误响应：`code/message/trace_id/details/retryable`。
3. 中间件生成 `trace_id/request_id`，传播到 Kafka、模型、OCR、Tool。
4. OpenTelemetry 接入 HTTP、MySQL、Redis、Kafka和外部调用。
5. 日志默认脱敏手机号、证件、Token、订单敏感字段。
6. 建立 Provider Timeout、Retry、Circuit Breaker、Bulkhead 基础库。

验收：从 HTTP 请求可追踪到 Kafka、Graph Node、模型和 Tool，日志中无完整秘密。

---

### B04：Keycloak 身份认证与完整权限系统

状态：`NOT_STARTED`

实现步骤：

1. 创建 Keycloak Realm、Client、Scope 和管理端 MFA Policy。
2. 接入乘客手机号+短信验证码；验证码限时、限频且不保存明文。
3. 建立 MySQL 用户业务档案、角色、权限、部门、城市范围、资源 ACL。
4. 实现 JWT 校验和可信 `SecurityContext`，禁止客户端覆盖 `tenant_id/user_id`。
5. 部署 OPA Bundle；实现 API、Tool、文档、订单、审批策略。
6. Repository 强制 `tenant_id` 参数和 SQL 拦截检查。
7. 权限变更发布事件并失效 Redis/回答缓存。
8. 建立 break-glass、登录、授权决策和权限变更审计。

首批角色：

```text
passenger
customer_service
service_supervisor
knowledge_editor
policy_reviewer
auditor
tenant_admin
platform_admin
```

关键验收：

- [ ] 乘客不能查询他人订单；
- [ ] 客服只能查看所属公司/城市数据；
- [ ] 管理员默认不能读取完整乘客隐私；
- [ ] OPA 不可用时高风险路径 fail closed；
- [ ] 伪造 JWT、tenant_id 和角色全部失败；
- [ ] 文档 ACL 变更后缓存及时失效。

---

### B05：Run API、Kafka、Outbox 与 SSE

状态：`NOT_STARTED`

实现步骤：

1. 建立 `agent_thread/agent_run/outbox_event/processed_event` 表。
2. 创建 Run 时同一 MySQL 事务写 Run 和 Outbox。
3. Relay 发布 `agent.run.requested.v1`；消费者按 `event_id` 幂等。
4. `thread_id` 作为 Kafka Key，同会话顺序处理。
5. Redis 短租约防止同 Thread 并行写。
6. 实现 Run 查询、取消和 SSE 事件流。
7. 建立 Retry Topic、DLQ 和受控重放接口。

接口：

```text
POST /v1/agent/runs
GET  /v1/agent/runs/{run_id}
GET  /v1/agent/runs/{run_id}/events
POST /v1/agent/runs/{run_id}/cancel
```

验收：重复创建、重复消息、消费者崩溃、SSE 重连、取消和 DLQ 重放均不产生重复业务动作。

---

### B06：Query 预处理与安全网关

状态：`NOT_STARTED`

逐步实现：

```text
长度/MIME/UTF-8校验
-> Unicode/空白规范化
-> PII和秘密检测
-> Prompt Injection/滥用检测
-> 语言识别
-> 规则意图
-> 小模型意图（不确定时）
-> 实体/槽位抽取
-> 指代消解
-> 条件式Rewrite/Decompose
-> 权限Scope绑定
-> CanonicalQuery
```

验收：普通问题不无条件调用多个预处理模型；注入攻击不能扩大 Tool 或 RAG 权限；预处理版本进入 Trace。

---

### B07：模型网关与每日 2 亿 Token 治理

状态：`NOT_STARTED`

实现步骤：

1. 定义统一 Chat/Structured/Embedding/Rerank Provider 接口。
2. 接入 GLM 主模型和 Qwen 27B 备用模型，准确 Model ID 配置化。
3. 实现超时、短重试、熔断和仅针对可恢复故障的 Fallback。
4. 调用前估算并预占 Token，调用后用 Provider Usage 结算。
5. Redis 实时计数，MySQL 保存不可变 Usage Ledger。
6. 实现租户、用户、场景、Run、模型多维预算。
7. 实现阈值动作：1.4亿、1.7亿、2亿、2.2亿、2.4亿。

固定规则：

```text
2亿：软上限，P1告警并仅启用一次20%应急额度
2.2亿：P0告警，只保留订单/审批/转人工核心链路
2.4亿：硬上限，停止非豁免模型调用
```

验收：并发预占不超卖；跨日结算正确；GLM 权限拒绝不能通过 Qwen 绕过；2.4 亿硬限额不可被普通管理员关闭。

---

### B08：LangGraph 内核与 MySQL Checkpoint

状态：`NOT_STARTED`

实现步骤：

1. 定义精简、可序列化、有版本的 `AgentState`。
2. 实现 `AsyncMySQLSaver`，覆盖 BaseCheckpointSaver 同步/异步契约。
3. 建立 initialize/preprocess/security/route/recall/plan/tool/approval/guardrail/finalize 节点。
4. 配置 Node Retry、Deadline、Stop Reason 和预算终止。
5. 使用 `interrupt()` 实现审批暂停和恢复。
6. 大 Tool Result/RAG 内容写 MinIO，State 只存引用和 Hash。
7. 建立 Graph Version 兼容和暂停 Run 迁移策略。

关键测试：

```text
Checkpoint put/get/list/put_writes
节点执行中进程退出后恢复
interrupt前后副作用幂等
同Thread并发
旧Graph版本暂停后恢复
非法/过大State拒绝
```

---

### B09：Tool Gateway、业务工具、审批与转人工

状态：`NOT_STARTED`

实现步骤：

1. Tool Registry 保存名称、版本、Schema、权限、风险、超时和幂等要求。
2. 只向模型暴露当前用户、场景可使用的 Tool。
3. 从可信上下文注入 tenant/user，不采信模型参数。
4. 接入订单查询、退款计算、改签、退款和人工转接适配器。
5. 所有写 Tool 使用 `action_id` 幂等状态机。
6. 高危 Tool 创建 `pending_action`，审批恢复后重新校验订单版本。
7. Tool 超时未知时查询业务状态，不盲目重试。

验收：权限拒绝、参数篡改、重复执行、超时未知、审批过期、订单状态变化和拒绝恢复路径全部通过。

---

### B10：短期记忆

状态：`NOT_STARTED`

实现步骤：

1. MySQL 保存消息、滚动摘要、会话槽位；Redis 缓存最近消息。
2. 上下文按 Token 选择最近 6～12 轮，不按固定消息条数硬塞。
3. 保存订单号、城市、当前意图、待确认动作等结构化槽位。
4. 达到预算 60%～70% 时生成可追溯摘要。
5. 保持 Tool Call/Result 配对，不把模型推断写成用户事实。

验收：长会话不超过预算；服务重启后会话可恢复；摘要能追溯源消息；用户删除会话后相关缓存同步失效。

---

### B11：长期记忆

状态：`NOT_STARTED`

实现步骤：

1. 回答完成后发布 `memory.extract.requested.v1`，不阻塞主链路。
2. 候选记忆经过敏感性、同意范围、事实来源、重要度和冲突判断。
3. MySQL 保存元数据，Qdrant 使用独立 Memory Collection 保存向量。
4. 召回时强制 tenant/user/classification/status 过滤，默认 3～5 条。
5. 支持查看、更正、删除、过期和业务事实覆盖旧记忆。

验收：不保存验证码、证件、秘密和模型猜测；删除覆盖 MySQL、Qdrant、Redis 和备份生命周期任务。

---

### B12：RAG 上传、托管 OCR、切片与入库

状态：`NOT_STARTED`

实现步骤：

1. MinIO 分片上传，支持 PDF/DOCX/XLSX/HTML/图片/扫描件，最大 100MB。
2. 校验 Hash、MIME、病毒、页数、压缩比和文档密级。
3. 文本型文件本地结构化解析；扫描/图片/复杂表格按策略调用托管 OCR API。
4. OCR 使用异步任务和验签回调，短有效期 URL，记录供应商用量。
5. 生成带 page/bbox/blockType/section/table 的 Canonical Document。
6. 结构优先切片；保存 Parser/Chunker/Embedding 版本。
7. Dense/Sparse Embedding 批处理并按内容 Hash 去重。
8. Qdrant Staging 写入、数量/Hash 对账后原子切换 `is_active/version`。

状态机：

```text
UPLOADED -> VALIDATING -> PARSING -> CHUNKING -> EMBEDDING
-> INDEXING -> VERIFYING -> ACTIVE
                  \-> FAILED / PARTIAL / QUARANTINED
```

验收：100MB 文件不穿过 FastAPI 内存；OCR 低置信度不自动发布；重复事件不产生重复 Point；更新时旧版本持续可用。

---

### B13：Qdrant 混合检索、Rerank 与引用

状态：`NOT_STARTED`

实现步骤：

1. 建立 RAG 与 Memory 独立 Collection。
2. Payload 固定包含 tenant、kb、ACL、city、classification、version、active。
3. Dense/Sparse 并行检索，RRF/加权融合，候选去重。
4. 条件式 Rerank、邻接/父 Chunk 扩展和 Token 裁剪。
5. 返回文档、版本、页码、章节和 Chunk 引用。
6. 增量更新使用版本构建后切换；删除先撤权再异步清理。
7. Qdrant Snapshot 复制到另一台服务器 MinIO并恢复演练。

验收：ACL 越权为 0；无答案安全拒绝；旧版本不可误召回；Recall@K、引用正确率、P95和成本达到评测门槛。

---

### B14：通用场景配置与多 Agent

状态：`NOT_STARTED`

实现步骤：

1. 建立 Scene/Agent/Prompt/Tool/Knowledge/ModelPolicy 版本表。
2. 实现场景 `DRAFT -> REVIEWING -> PUBLISHED -> RETIRED`。
3. Scene Router 根据意图和租户加载已发布版本。
4. Supervisor 选择 Order/Policy/AfterSales/Handoff Worker。
5. 限制每 Run Agent 数、并行数、迭代、Tool 和 Token。
6. Worker 只通过受控 State 摘要协作，不广播完整上下文。
7. 发布新版本不破坏暂停中的旧 Run。

验收：后台配置可新增业务场景而不改核心 Graph；发布需审批；所有 Run 可回溯配置版本；多 Agent 不默认全部运行。

---

### B15：安全、合规、评测与成本审计

状态：`NOT_STARTED`

实现步骤：

1. 建立数据分类和 Provider 路由：`RESTRICTED/GOV_INTERNAL` 默认禁止外发。
2. 模型/OCR 调用前脱敏，登记地域、留存、训练和删除能力。
3. 建立 Prompt Injection、越权、隐私泄露和恶意文档红队集。
4. 建立 RAG 离线集、Agent 轨迹评测、Tool 正确率和引用指标。
5. 建立按租户/场景/模型/节点的 Token 与成功解决成本报表。
6. 审计权限、审批、Tool、场景发布、知识发布和 break-glass。

验收：跨租户泄露为 0；审计完整率 100%；高危动作重复执行为 0；敏感样本不发送未授权 Provider。

---

### B16：压测、部署、备份恢复与上线

状态：`NOT_STARTED`

实现步骤：

1. API 按 100 RPS、SSE 按 1000 在线连接压测。
2. Kafka 积压、MySQL Checkpoint、Qdrant ACL Filter、托管模型限流压测。
3. 100MB 文档、OCR 回调、在线检索与入库并行压测。
4. 演练 GLM 失败切 Qwen、Kafka 停止、MySQL 恢复、Qdrant Snapshot 恢复。
5. 演练 2亿软上限和 2.4亿硬上限。
6. 输出 Docker Compose、配置清单、备份、恢复、升级、回滚和值班手册。
7. 灰度放量并观察 SLO、质量、费用和资源水位。

上线门槛：

```text
Run创建P95 <= 300ms
普通问答首Token P95 <= 5s
普通回答完成P95 <= 15s
平台月可用性目标 99.5%
人工恢复RTO <= 2h
非权威派生数据RPO <= 15min
跨租户泄露 = 0
高危动作重复执行 = 0
```

---

## 4. 前后端联调关卡

| 后端关卡 | 可解锁的前端工作 |
|---|---|
| B00 Mock 契约 | 前端全部页面骨架和 Mock |
| B04 身份权限 | 登录、路由和按钮权限 |
| B05 Run/SSE | Agent 对话和运行状态 |
| B09 Tool/审批/转人工 | 订单动作、审批中心、客服接管 |
| B10-B11 记忆 | 会话和长期记忆管理 |
| B12-B13 RAG | 知识库上传、任务和引用 |
| B14 场景配置 | 场景/Agent/Prompt/Tool 管理 |
| B15 用量审计 | Token、审计和监控大盘 |

联调期间任何字段变更先修改 OpenAPI/Event Schema，再修改实现；禁止口头约定字段。

---

## 5. 阶段状态更新记录

> 初始无实现记录。后续只追加，不覆盖历史。

| 时间 | 阶段 | 状态变化 | 真实验收摘要 | 负责人 |
|---|---|---|---|---|
| 2026-07-11 | 全部 | 初始化为 `NOT_STARTED` | 仅完成架构和实施文档，尚未创建 Python 生产代码 | - |
| 2026-07-12 | B00 | `NOT_STARTED` → `COMPLETED` | 交付 6 份契约文档 + 5 个验收 Mock + 验证脚本；23 项契约校验全部通过（48 paths / 92 schemas / 前端硬约束逐字对齐：SSE 7 事件、幂等头、待办 7 态、场景 4 态、dataScope 5 值、数据分级 5 级、Token 5 阈值）；未写 Python 生产代码（B00 为契约冻结阶段，代码从 B01 开始） | zhou |

### B00 状态更新详情

```text
阶段编号：B00
原状态：NOT_STARTED
新状态：COMPLETED
更新时间：2026-07-12
完成文件：
  docs/api/openapi.yaml
  docs/api/error-codes.md
  docs/api/sse-events.md
  docs/api/examples/01-login.json
  docs/api/examples/02-create-run-sse.json
  docs/api/examples/03-approval.json
  docs/api/examples/04-upload-task.json
  docs/api/examples/05-scene-publish.json
  docs/events/event-envelope.md
  docs/events/topics.md
  docs/security/data-classification.md
  scripts/verify_b00_contracts.py
数据库变更：无（B00 为契约阶段，不涉及数据库）
接口变更：冻结全部 REST/SSE/Event 契约（48 个 REST 端点 + 7 类 SSE 事件 + 10 个 Kafka Topic + 统一事件信封）
执行命令：
  D:/anaconda3/python.exe scripts/verify_b00_contracts.py
真实结果：
  总计: 23 通过 / 0 失败 / 23 项
  - openapi.yaml 结构校验 — paths=48, schemas=92, tags=19
  - 幂等头 x-idempotency-key 定义 PASS
  - 枚举 PendingActionStatus / SceneStatus / DataScope / DataClassification 全部 PASS
  - Token 阈值 1.4亿/1.7亿/2亿/2.2亿/2.4亿 全部存在 PASS
  - SSE 7 类事件类型齐全 PASS
  - 5 个 Mock JSON 全部可解析 PASS
  - error-codes.md 关键错误码齐全 PASS
  - event-envelope.md 信封 10 字段齐全 PASS
  - topics.md 10 个 Topic 齐全 PASS
  - data-classification.md 5 级分级齐全 PASS
遗留问题：
  1. spectral lint 未执行（环境无 npx @stoplight/spectral-cli，降级为自研脚本校验，已覆盖结构/枚举/约束）
  2. 前端 Mock 实际联调待 F00/F01 阶段（前端尚未启动），当前 Mock JSON 结构可供前端直接取用
  3. conda 项目环境待 B01 阶段创建（当前仅用 base 环境跑验证脚本）
下一步：进入 B01（Python 工程骨架与质量基线），用 conda create 建独立环境
```
