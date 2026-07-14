# Kafka Topic 目录（B00 契约冻结）

> 配套：`docs/events/event-envelope.md`（事件信封）
> 对应架构 §8.1 Topic 设计
> 最后更新：2026-07-12
> 状态：B00 冻结

---

## 1. Topic 命名规范

```
{domain}.{action}.v{schema_version}
```

- 全小写，点分；
- `.v1` 后缀表示 Schema 版本（与信封 `schema_version` 对应）；
- 重试 topic：`{topic}.retry.v1`；
- 死信 topic：`{topic}.dlq.v1`；
- 首期单 Broker（KRaft），不宣称高可用，可靠性由 Outbox + 幂等 + 备份兜底。

---

## 2. Topic 总览表

| # | Topic | Key | 生产者 | 消费者 | 分区策略 | 保留 |
|---|---|---|---|---|---|---|
| 1 | `agent.run.requested.v1` | `thread_id` | Agent API Outbox | Graph Worker | 按 `tenant_id` hash，每租户固定分区保证同 thread 顺序 | 7 天 |
| 2 | `agent.run.events.v1` | `run_id` | Graph Worker | Stream Gateway / 审计 / 统计 | 按 `run_id` hash | 7 天 |
| 3 | `agent.run.cancelled.v1` | `run_id` | Agent API | Graph Worker | 按 `run_id` hash | 7 天 |
| 4 | `memory.extract.requested.v1` | `user_id` | Graph Worker | Memory Worker | 按 `tenant_id` hash | 7 天 |
| 5 | `rag.document.ingest.requested.v1` | `document_id` | Knowledge API | Ingestion Worker | 按 `tenant_id` hash | 7 天 |
| 6 | `rag.document.parsed.v1` | `document_id` | Parser Worker | Chunk Worker | 按 `tenant_id` hash | 7 天 |
| 7 | `rag.chunks.created.v1` | `document_id` | Chunk Worker | Embedding Worker | 按 `tenant_id` hash | 7 天 |
| 8 | `rag.index.updated.v1` | `document_id` | Index Worker | Metadata/Cache Worker | 按 `tenant_id` hash | 7 天 |
| 9 | `audit.events.v1` | `tenant_id` | 所有服务 | Audit Sink | 按 `tenant_id` hash | 90 天 |
| 10 | `billing.usage.v1` | `tenant_id` | LLM Gateway | Cost Aggregator | 按 `tenant_id` hash | 30 天 |

---

## 3. 每个 Topic 详细规格

### 3.1 `agent.run.requested.v1`

| 项 | 值 |
|---|---|
| Key | `thread_id` |
| 生产者 | Agent API（通过 Outbox Relay） |
| 消费者 | Graph Worker（Interactive 池） |
| 分区数 | 12（按 `tenant_id` hash，同 thread 落同分区保证顺序） |
| 保留 | 7 天 |
| 幂等键 | `event_id`（消费者写 `processed_event` 去重） |
| Retry | `agent.run.requested.retry.v1`（延迟 10s / 1m / 10m） |
| DLQ | `agent.run.requested.dlq.v1` |
| 业务唯一键 | `run_id`（同 run_id 重复消费不产生重复业务动作） |

**顺序保证**：同 `thread_id` 的请求进入同一分区，Worker 获取短租约后串行处理，防止同会话并发写乱序。

### 3.2 `agent.run.events.v1`

| 项 | 值 |
|---|---|
| Key | `run_id` |
| 生产者 | Graph Worker |
| 消费者 | Stream Gateway（投影到 SSE）、审计、统计 |
| 分区数 | 12 |
| 保留 | 7 天 |
| 用途 | SSE 事件流的数据源；Stream Gateway 订阅后按 `run_id` 推送给客户端 |
| 注意 | 不放大段 token 文本（token 通过 SSE 直推，事件只记录状态变化） |

### 3.3 `agent.run.cancelled.v1`

| 项 | 值 |
|---|---|
| Key | `run_id` |
| 生产者 | Agent API |
| 消费者 | Graph Worker |
| 分区数 | 12 |
| 保留 | 7 天 |
| 用途 | 客户端取消后通知 Worker 在节点边界检查取消状态 |
| 注意 | 已发出的不可取消副作用进入对账/补偿流程 |

### 3.4 `memory.extract.requested.v1`

| 项 | 值 |
|---|---|
| Key | `user_id` |
| 生产者 | Graph Worker |
| 消费者 | Memory Worker（Memory 池，与 Interactive 池隔离） |
| 分区数 | 8 |
| 保留 | 7 天 |
| 用途 | 回答完成后异步提取长期记忆，不阻塞主链路 |
| 注意 | 候选记忆经 PII/敏感性/可记忆性/事实核验后才写入 |

### 3.5 `rag.document.ingest.requested.v1`

| 项 | 值 |
|---|---|
| Key | `document_id` |
| 生产者 | Knowledge API |
| 消费者 | Ingestion Worker（RAG 入库池） |
| 分区数 | 8 |
| 保留 | 7 天 |
| 幂等键 | `event_id` + `document_id` + `version` |
| 用途 | 触发文档 Hash/MIME/病毒/密级校验和解析路由 |

### 3.6 `rag.document.parsed.v1`

| 项 | 值 |
|---|---|
| Key | `document_id` |
| 生产者 | Parser Worker |
| 消费者 | Chunk Worker |
| 分区数 | 8 |
| 保留 | 7 天 |
| 用途 | 解析完成（含 OCR 结果）后触发切片 |
| 注意 | Canonical Document 存 MinIO，事件只带引用 |

### 3.7 `rag.chunks.created.v1`

| 项 | 值 |
|---|---|
| Key | `document_id` |
| 生产者 | Chunk Worker |
| 消费者 | Embedding Worker |
| 分区数 | 8 |
| 保留 | 7 天 |
| 用途 | 切片完成后触发 Dense/Sparse Embedding 批处理 |
| 注意 | 按 `content_hash + embedding_version` 去重 |

### 3.8 `rag.index.updated.v1`

| 项 | 值 |
|---|---|
| Key | `document_id` |
| 生产者 | Index Worker |
| 消费者 | Metadata/Cache Worker |
| 分区数 | 8 |
| 保留 | 7 天 |
| 用途 | Staging 写入完成、数量/Hash 对账后原子切换 `is_active/version` |
| 注意 | 切换时旧版本持续可用，不暴露半索引状态 |

### 3.9 `audit.events.v1`

| 项 | 值 |
|---|---|
| Key | `tenant_id` |
| 生产者 | 所有服务 |
| 消费者 | Audit Sink（落不可篡改或受限存储） |
| 分区数 | 12 |
| 保留 | 90 天（合规要求，可按租户配置延长） |
| 用途 | 权限/登录/Tool/审批/知识发布/场景发布/break-glass 审计 |
| 注意 | 默认脱敏；审计完整率目标 100%；与普通应用日志分开授权 |

### 3.10 `billing.usage.v1`

| 项 | 值 |
|---|---|
| Key | `tenant_id` |
| 生产者 | LLM Gateway |
| 消费者 | Cost Aggregator |
| 分区数 | 8 |
| 保留 | 30 天 |
| 用途 | 按租户/场景/模型/节点聚合 Token 与成本 |
| 注意 | 使用真实 Provider Usage（非本地估算），定时与 GLM/Qwen 账单对账 |

---

## 4. 消费者池隔离

为防止单一依赖拖死全局，Worker 按业务池隔离（架构 §13.2）：

| 池 | 消费 Topic | 资源限制 |
|---|---|---|
| Interactive | `agent.run.requested.v1` / `agent.run.cancelled.v1` | 高优先级，CPU 优先 |
| Stream | `agent.run.events.v1` | 长连接，独立进程 |
| Memory | `memory.extract.requested.v1` | 低优先级，过载时先关 |
| RAG Ingest | `rag.*.v1` | 批量，过载时先关 |
| Audit | `audit.events.v1` | 不可关，但可异步积压 |
| Billing | `billing.usage.v1` | 异步 |

**背压规则**：资源水位 >70% 告警，>85% 停止低优先级 RAG 入库/离线评测/长期记忆提取。

---

## 5. 重试与 DLQ 策略

### 5.1 重试层级（架构 §8.5）

```
瞬时错误：进程内短重试 1-2 次，指数退避 + jitter
可恢复依赖错误：retry topic，延迟 10s / 1m / 10m
永久业务错误：不重试，记录明确 failure code
超过阈值：DLQ
```

### 5.2 DLQ 要求

DLQ 必须具备：

| 能力 | 说明 |
|---|---|
| 查看原因 | 保留原始事件 + 错误堆栈 + 失败时间 |
| 脱敏 Payload | 展示前按 `data_classification` 脱敏 |
| 修复后重放 | 按原 `event_id` 或新重放 ID 重放 |
| 权限控制 | 仅授权运维可查看/重放 |
| 审计 | 重放操作本身产生审计事件 |

**禁止**：把 DLQ 当长期垃圾桶。DLQ 消息有保留期（默认 30 天），过期按合规策略删除。

---

## 6. Outbox 与 Topic 的关系

事件通过 Transactional Outbox 发布（架构 §8.4）：

```
BEGIN
  INSERT agent_run(... status='QUEUED');
  INSERT outbox_event(event_id, event_type='agent.run.requested', payload, ...);
COMMIT

-- Relay 独立进程读取 outbox_event 并发布到 Kafka
-- 发布成功后标记 outbox_event 为 PUBLISHED
```

**关键**：业务状态与待发布事件在**同一 MySQL 事务**写入，消除"数据库成功但事件丢失"窗口。消费者以 `event_id` 幂等，重复发布不产生重复业务动作。
