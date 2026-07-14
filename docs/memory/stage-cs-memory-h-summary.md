# 阶段 H 总结：embedding Outbox 异步重试

> 对应增强路线：`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 H  
> 目标：把长期记忆事件写入和向量索引构建解耦，补齐可重试、可补偿、可观测的 embedding 构建链路

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 阅读阶段 H 路线图与当前同步 embedding 写入链路
2. 在 customer-service-schema.sql 新增 cs_memory_embedding_outbox 表、约束、索引、注释
3. 新增 CsMemoryEmbeddingOutboxEntity / Mapper
4. 新增 MemoryEmbeddingOutboxService：
   - enqueue 投递 PENDING 任务
   - processDue 手动批处理 PENDING/RETRYABLE
   - 成功写 cs_customer_memory_embedding，并把 event/outbox 置为 DONE
   - 失败时 retry_count+1，写 RETRYABLE 或 FAILED
   - listOutbox 给治理面板查看任务状态
5. 改造 CustomerAgentEventMemoryService：
   - importance >= 0.4 的事件不再同步调用 embedding
   - event.embeddingStatus 先写 PENDING
   - insert event 后投递 outbox
   - outbox 投递失败时事件标 FAILED
6. 改造 CustomerMemoryController：
   - 新增 GET /embedding-outbox
   - 新增 POST /embedding-outbox/run
   - 两个接口都接入 Stage F 的权限与治理审计
7. 扩展 MemoryGovernanceAuditService：
   - 新增 LIST_EMBEDDING_OUTBOX / RUN_EMBEDDING_OUTBOX
   - 新增 EMBEDDING_OUTBOX targetType
8. 新增 MemoryEmbeddingOutboxServiceTest：
   - DONE 成功路径
   - RETRYABLE 失败可重试路径
   - FAILED 超过最大重试路径
9. 本地 PostgreSQL 创建 outbox 表并完成接口验收
10. 更新路线图：阶段 H 已完成，阶段 I 为下一阶段
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 C 的同步链路是：

```text
insert event
  -> embedForStorage
  -> upsert embedding
  -> update embedding_status
```

学习阶段可接受，但生产有明显风险：

```text
1. embedding 服务慢，会拖慢用户对话和业务动作落库
2. embedding 服务失败，只能把 event 标 FAILED，没有统一重试队列
3. 大批量补向量很难做
4. 事件事实和向量索引构建耦合太紧
```

本阶段把链路改成：

```text
insert event + outbox(PENDING)
  -> worker 稍后处理
  -> 成功 DONE
  -> 失败 RETRYABLE / FAILED
```

这样长期记忆事实先稳定落库，向量索引可以异步补齐。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么用数据库 Outbox，不直接上 MQ

本项目是学习型单体后端。直接引 Kafka/RabbitMQ 会让阶段过大。

数据库 Outbox 的好处：

```text
1. 和业务数据在同一个 PostgreSQL，学习成本低
2. 状态可查，方便 Apifox / SQL 验收
3. 可重试、可补偿、可人工介入
4. 后续接 MQ 时，这张表仍可作为可靠事件源
```

### 3.2 为什么 insertEvent 只投递，不处理

embedding 是外部依赖，可能慢、失败、限流。

把它从写入线程剥离后：

```text
1. 用户对话不用等 embedding
2. 工具/业务动作落库不被 embedding 拖慢
3. 失败任务能统一排队重试
4. 可以批量处理和补偿
```

### 3.3 为什么 event.embedding_status 也要保留

outbox 是任务表，event 是业务事实表。

治理面板查客户记忆时，更希望直接看到：

```text
这条记忆是否已生成向量？
```

所以事件表保留 `embedding_status`，作为业务视角的索引状态快照：

```text
NULL      不需要向量化
PENDING   已投递，待处理
RETRYABLE 处理失败，等待重试
DONE      向量已完成
FAILED    超过重试或投递失败
```

### 3.4 为什么失败用指数退避

如果 embedding 服务短暂不可用，立即高频重试只会扩大故障。

本阶段用简化版指数退避：

```text
retry 1 -> 1 分钟后
retry 2 -> 2 分钟后
retry 3 -> 4 分钟后
...
最多 60 分钟
```

### 3.5 为什么第一版只做手动 API，不加 @Scheduled

项目现有治理风格就是手动触发：

```text
archive-old
purge-high-pii
governance/run
```

Stage H 延续这个风格：

```http
POST /api/v1/cs/memory/embedding-outbox/run
```

未来可以用 K8s CronJob、外部调度或应用内 `@Scheduled` 调这个接口/方法。

### 3.6 为什么 outbox 仍写治理审计

处理 embedding outbox 会访问长期记忆内容并写向量表，属于治理操作。

所以接口纳入 Stage F 审计：

```text
LIST_EMBEDDING_OUTBOX
RUN_EMBEDDING_OUTBOX
```

能证明是谁触发了补向量、处理了多少条。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_memory_embedding_outbox 表与索引，更新 embedding_status/审计注释 |
| `src/main/java/com/example/aiagent/customer/memory/entity/CsMemoryEmbeddingOutboxEntity.java` | 新增 | Outbox 任务实体 |
| `src/main/java/com/example/aiagent/customer/memory/mapper/CsMemoryEmbeddingOutboxMapper.java` | 新增 | Outbox Mapper |
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryEmbeddingOutboxService.java` | 新增 | 投递、批处理、重试、查询 outbox |
| `src/main/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | 同步 embedding 改为投递 outbox |
| `src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java` | 修改 | 新增 outbox 查询和运行接口，并接入审计 |
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceAuditService.java` | 修改 | 新增 outbox 治理动作和 targetType |
| `src/main/java/com/example/aiagent/customer/memory/entity/CsCustomerMemoryEventEntity.java` | 修改 | 更新 embeddingStatus 注释，说明 RETRYABLE |
| `src/test/java/com/example/aiagent/customer/memory/service/MemoryEmbeddingOutboxServiceTest.java` | 新增 | Worker 状态机单测 |
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 修改 | 标记阶段 H 完成，阶段 I 为下一阶段 |
| `docs/memory/stage-cs-memory-h-summary.md` | 新增 | 本阶段总结 |
| `docs/memory/stage-cs-memory-h-code-reading-guide.md` | 新增 | 本阶段代码阅读指南 |

---

## 5. 验收结果

### 5.1 Worker 单测（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" "-Dtest=MemoryEmbeddingOutboxServiceTest" test -q -o
```

关键真实输出：

```text
WARN MemoryEmbeddingOutboxService -- 长期记忆 embedding outbox 最终失败：outboxId=99, eventId=10, retryCount=2, error=embedding service timeout
WARN MemoryEmbeddingOutboxService -- 长期记忆 embedding outbox 处理失败，等待重试：outboxId=99, eventId=10, retryCount=1, error=embedding service timeout
Exit code: 0
```

覆盖点：

```text
1. 成功：outbox DONE，event.embeddingStatus DONE，upsertEmbedding 被调用
2. 失败未耗尽：outbox RETRYABLE，retryCount+1，event.embeddingStatus RETRYABLE
3. 失败耗尽：outbox FAILED，processedAt 写入，event.embeddingStatus FAILED
```

### 5.2 编译验证（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" compile -q -o
```

真实输出：

```text
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Exit code: 0
```

### 5.3 全量测试（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" test -q -o
```

关键真实输出：

```text
INFO com.example.aiagent.agent.AgentExecutor -- Agent 正常结束 iteration=1, thought=直接回答
WARN com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService -- 长期记忆 embedding outbox 最终失败：outboxId=99, eventId=10, retryCount=2, error=embedding service timeout
INFO com.example.aiagent.tool.KnowledgeQueryTool -- 知识库查询 query='年假', topK=3
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Exit code: 0
```

Mockito/ByteBuddy 动态 agent 警告是测试依赖提示，不是失败。

### 5.4 数据库建表验证（通过）

命令：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "\d cs_memory_embedding_outbox"
```

关键真实输出：

```text
Table "public.cs_memory_embedding_outbox"
Column          | Type
----------------+-----------------------------
id              | bigint
tenant_id       | bigint
memory_event_id | bigint
embedding_model | character varying(128)
outbox_status   | character varying(32)
retry_count     | integer
max_retries     | integer
next_retry_at   | timestamp without time zone
locked_at       | timestamp without time zone
locked_by       | character varying(128)
last_error      | text
processed_at    | timestamp without time zone
created_at      | timestamp without time zone
updated_at      | timestamp without time zone
trace_id        | character varying(128)
```

索引和约束：

```text
idx_cs_mem_embed_outbox_due
idx_cs_mem_embed_outbox_event
idx_cs_mem_embed_outbox_status_time
uk_cs_mem_embedding_outbox_event_model
FK memory_event_id -> cs_customer_memory_event(id) ON DELETE CASCADE
```

### 5.5 接口验收（通过）

当前 outbox 表为空：

```text
outbox_status | count
---------------+-------
(0 rows)
```

临时在 `18081` 启动应用，关键输出：

```text
Tomcat initialized with port 18081 (http)
Tomcat started on port 18081 (http) with context path '/'
Started AiAgentApplication in 5.963 seconds
```

#### 5.5.1 查询 outbox

命令：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox?tenantId=1&status=PENDING&limit=10&operatorId=100&operatorRole=COMPLIANCE&reason=stage-h-outbox-list-check&requestId=REQ-STAGE-H-LIST'
```

真实返回：

```json
{
  "value": [],
  "Count": 0
}
```

#### 5.5.2 手动运行 worker

命令：

```powershell
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox/run?tenantId=1&limit=10&operatorId=100&operatorRole=COMPLIANCE&reason=stage-h-outbox-run-check&requestId=REQ-STAGE-H-RUN'
```

真实返回：

```json
{
  "pickedCount": 0,
  "doneCount": 0,
  "retryableCount": 0,
  "failedCount": 0,
  "auditId": 6
}
```

#### 5.5.3 审计确认

命令：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "SELECT id, action_type, action_status, operator_id, operator_role, request_id, affected_count FROM cs_memory_governance_audit WHERE request_id IN ('REQ-STAGE-H-LIST','REQ-STAGE-H-RUN') ORDER BY id;"
```

真实输出：

```text
 id |      action_type      | action_status | operator_id | operator_role |    request_id    | affected_count
----+-----------------------+---------------+-------------+---------------+------------------+----------------
  5 | LIST_EMBEDDING_OUTBOX | SUCCESS       |         100 | COMPLIANCE    | REQ-STAGE-H-LIST |              0
  6 | RUN_EMBEDDING_OUTBOX  | SUCCESS       |         100 | COMPLIANCE    | REQ-STAGE-H-RUN  |              0
```

临时 `18081` 服务已关闭，无监听进程残留。

---

## 6. ★ 一道面试常问八股文题目

### 题目

在 AI Agent 长期记忆系统里，为什么 embedding 构建应该从业务写入链路中解耦？Outbox 模式怎么设计？

### 标准答案

```text
1. embedding 是外部依赖
   可能慢、失败、限流；同步调用会拖慢用户请求。

2. 业务事实和索引构建不是同一类可靠性要求
   事件事实必须先落库；向量索引可以稍后补齐。

3. Outbox 提供可靠缓冲
   业务写入时同时写 outbox(PENDING)，worker 后续处理。

4. 要有状态机
   PENDING -> PROCESSING -> DONE
   失败 -> RETRYABLE -> FAILED

5. 要有重试和退避
   retry_count、max_retries、next_retry_at、last_error。

6. 要有幂等写入
   embedding 表用唯一约束 + upsert，worker 重跑不产生重复向量。

7. 要有治理可观测
   能查询 backlog、失败原因、重试次数，并审计谁触发了 worker。
```

### 本项目如何体现

```text
cs_memory_embedding_outbox：
  保存待生成向量任务。

CustomerAgentEventMemoryService.insertEvent：
  importance>=0.4 时只写 event(PENDING) + outbox(PENDING)。

MemoryEmbeddingOutboxService.processDue：
  拉取 PENDING/RETRYABLE，生成 embedding，成功 DONE，失败退避或 FAILED。

CsCustomerMemoryEventEmbeddingMapper.upsertEmbedding：
  ON CONFLICT DO UPDATE，保证重试幂等。

CustomerMemoryController：
  /embedding-outbox 和 /embedding-outbox/run 提供治理入口，并写治理审计。
```

### 加分点 / 深挖追问

```text
1. 多实例 worker 怎么避免重复处理？
   用 SELECT ... FOR UPDATE SKIP LOCKED 或原子 update claim。

2. 为什么 event 表也保留 embedding_status？
   outbox 是任务视角，event 是业务视角；治理面板查记忆时需要直接看到索引状态。

3. outbox 投递失败怎么办？
   本项目会把 event.embeddingStatus 标 FAILED，便于人工补偿；生产可加事务或告警。

4. 下一步怎么增强？
   加调度器、批量 backfill、死信队列、worker 指标、失败告警、模型版本重建。
```

