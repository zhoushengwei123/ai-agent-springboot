# Kafka 事件信封（B00 契约冻结）

> 配套：`docs/events/topics.md`（Topic 目录）
> 对应架构 §8.2 统一事件信封
> 最后更新：2026-07-12
> 状态：B00 冻结

---

## 1. 统一事件信封 Schema

所有 Kafka 事件**必须**使用以下信封结构。违反信封的事件被消费者拒绝。

```json
{
  "event_id": "01907a8b-3c1d-7e2f-9a4b-1234567890ab",
  "event_type": "agent.run.requested",
  "schema_version": 1,
  "occurred_at": "2026-07-12T10:00:00Z",
  "trace_id": "trace-3001",
  "tenant_id": "t-1001",
  "partition_key": "thread-2001",
  "producer": "agent-api",
  "data_classification": "INTERNAL",
  "payload": {}
}
```

### 1.1 字段约束

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `event_id` | string (UUIDv7) | 是 | 全局唯一，时间有序。**消费者以此作为幂等键**，写入 `processed_event` 去重 |
| `event_type` | string | 是 | 格式 `domain.action`（如 `agent.run.requested`）。Topic 名带 `.v1` 后缀，`event_type` 不带版本（版本在 `schema_version`） |
| `schema_version` | integer | 是 | Payload Schema 版本，从 1 开始递增。Schema Registry 据此做兼容性检查 |
| `occurred_at` | string (RFC3339) | 是 | 事件发生时间，**UTC**（带 `Z`），如 `2026-07-12T10:00:00Z` |
| `trace_id` | string | 是 | 链路追踪 ID，从 HTTP 请求贯穿到 Kafka→Graph→Model→Tool |
| `tenant_id` | string | 是 | 租户 ID。**禁止缺失**，缺失则消费者 fail closed |
| `partition_key` | string | 是 | Kafka 分区键，按 Topic 规定（见 `topics.md`），如 `thread_id` / `run_id` / `document_id` |
| `producer` | string | 是 | 生产者服务名（如 `agent-api` / `graph-worker` / `llm-gateway`），用于审计 |
| `data_classification` | string (enum) | 是 | 数据分级，见 `docs/security/data-classification.md`。取值 `PUBLIC`/`INTERNAL`/`CONFIDENTIAL`/`RESTRICTED`/`GOV_INTERNAL`。驱动下游脱敏与 Provider 路由 |
| `payload` | object | 是 | 事件业务负载，结构由 `event_type` + `schema_version` 定义 |

### 1.2 可选字段（向后兼容新增）

| 字段 | 类型 | 说明 |
|---|---|---|
| `run_id` | string | 关联的 Run（Agent 域事件） |
| `user_id` | string | 关联的用户（记忆/审计域事件） |
| `correlation_id` | string | 跨服务协作的关联 ID |

---

## 2. 大对象规则（关键约束）

**payload 禁止包含以下内容**：

| 禁止内容 | 替代方案 |
|---|---|
| 完整文档原文 | MinIO URI + `source_hash` |
| Embedding 向量 | Qdrant Point ID + `embedding_model` + `embedding_version` |
| 完整 Prompt | MinIO URI + `prompt_version` + hash |
| Token / 密钥 / 密码 / 身份证完整号 | 永不放入事件 |
| 巨型 Tool Result | MinIO URI + 摘要 + hash |
| 完整 Checkpoint | MinIO URI（State 只存引用） |

**原因**：
1. Kafka 消息过大导致吞吐下降和消费者 OOM；
2. 敏感数据进入消息总线扩大泄露面；
3. 大对象应在对象存储中按合规策略保留，事件只做引用。

**示例（正确）**：
```json
{
  "event_id": "...",
  "event_type": "rag.document.parsed",
  "payload": {
    "document_id": "doc-1",
    "version": 3,
    "canonical_doc_uri": "minio://agent-bucket/docs/doc-1/v3/canonical.json",
    "canonical_doc_hash": "sha256:abc123...",
    "block_count": 42,
    "ocr_confidence": 0.96
  }
}
```

---

## 3. Schema Registry 兼容规则

### 3.1 兼容性策略

只允许**向后兼容**（BACKWARD）的演进：

| 变更 | 允许？ | 说明 |
|---|---|---|
| 新增可选字段（带默认值） | ✅ | 旧消费者忽略新字段 |
| 删除字段 | ❌ | 旧消费者仍会读取，禁止 |
| 修改字段类型 | ❌ | 破坏反序列化 |
| 重命名字段 | ❌ | 等价于删除+新增，禁止 |
| 新增必填字段 | ❌ | 旧生产者不会发送，消费者失败 |
| 新增 `schema_version` | ✅ | 重大不兼容变更必须升级版本号并双发 |

### 3.2 版本升级流程

当必须做不兼容变更时：

1. 新 Topic 或 `schema_version` + 1；
2. 生产者双发（新旧版本并行）一段时间；
3. 消费者全部升级到新版本；
4. 旧版本停止生产并归档。

**禁止**：直接修改 `schema_version=1` 的 payload 结构。

---

## 4. `data_classification` 如何驱动下游

事件信封中的 `data_classification` 字段影响下游处理：

| 分级 | 下游行为 |
|---|---|
| `PUBLIC` | 可记录完整内容到日志/审计 |
| `INTERNAL` | 可记录到内部审计，按租户隔离 |
| `CONFIDENTIAL` | 日志脱敏（手机/证件/姓名），审计只存摘要+hash |
| `RESTRICTED` | 默认禁止发往外部 Provider；审计记录需更高权限查看 |
| `GOV_INTERNAL` | 同 RESTRICTED，且仅限授权节点处理，禁止跨地域复制 |

详见 `docs/security/data-classification.md`。

---

## 5. 投递语义（架构 §8.3）

端到端采用：

```
At-least-once Delivery
+ Idempotent Consumer（以 event_id 写 processed_event 去重）
+ Transactional Outbox（业务状态与事件同事务写入 MySQL）
+ Unique Constraint（业务唯一键防重复副作用）
+ Retry with Backoff（瞬时错误短重试 + retry topic）
+ DLQ and Replay（超阈值进 DLQ，可审计重放）
```

**关键**：Kafka 的幂等 Producer 或事务**不等于**业务端到端 exactly-once。数据库写入、外部 Tool 和模型 API 仍可能重复或超时未知，必须分别幂等。

消费者伪代码：

```python
async def consume(event):
    # 1. 幂等检查：event_id 是否已处理
    if await processed_event.exists(event.event_id):
        return  # 已处理，跳过

    # 2. 执行业务逻辑（含业务唯一键去重）
    await handle(event)

    # 3. 标记已处理（同事务）
    await processed_event.mark(event.event_id, tenant_id=event.tenant_id)
```

---

## 6. 完整示例

### 6.1 `agent.run.requested.v1`

```json
{
  "event_id": "01907a8b-3c1d-7e2f-9a4b-1234567890ab",
  "event_type": "agent.run.requested",
  "schema_version": 1,
  "occurred_at": "2026-07-12T10:00:00Z",
  "trace_id": "trace-3001",
  "tenant_id": "t-1001",
  "partition_key": "thread-1001",
  "producer": "agent-api",
  "data_classification": "INTERNAL",
  "payload": {
    "run_id": "run-2001",
    "thread_id": "thread-1001",
    "user_id": "u-2001",
    "query_ref": "minio://agent-bucket/queries/run-2001/raw.txt",
    "query_hash": "sha256:def456...",
    "response_mode": "stream",
    "scene_code": "ride_ticket_after_sales",
    "client_context": { "timezone": "Asia/Shanghai", "locale": "zh-CN" }
  }
}
```

### 6.2 `memory.extract.requested.v1`

```json
{
  "event_id": "01907a8b-4d2e-8f3a-1b5c-9876543210ba",
  "event_type": "memory.extract.requested",
  "schema_version": 1,
  "occurred_at": "2026-07-12T10:00:12Z",
  "trace_id": "trace-3001",
  "tenant_id": "t-1001",
  "partition_key": "u-2001",
  "producer": "graph-worker",
  "data_classification": "CONFIDENTIAL",
  "payload": {
    "run_id": "run-2001",
    "thread_id": "thread-1001",
    "user_id": "u-2001",
    "answer_ref": "minio://agent-bucket/runs/run-2001/final.json",
    "answer_hash": "sha256:abc789..."
  }
}
```

### 6.3 `billing.usage.v1`

```json
{
  "event_id": "01907a8b-5e3f-9a4b-2c6d-1357924680ab",
  "event_type": "billing.usage",
  "schema_version": 1,
  "occurred_at": "2026-07-12T10:00:13Z",
  "trace_id": "trace-3001",
  "tenant_id": "t-1001",
  "partition_key": "t-1001",
  "producer": "llm-gateway",
  "data_classification": "INTERNAL",
  "payload": {
    "run_id": "run-2001",
    "model": "glm-4.5",
    "provider": "zhipu",
    "input_tokens": 1200,
    "output_tokens": 80,
    "cached_input_tokens": 0,
    "estimated_cost": "0.0240",
    "currency": "CNY",
    "graph_node": "generate_answer"
  }
}
```
