# 客服 Agent 长期记忆 embedding Outbox 代码阅读指南（阶段 H）

> 配套总结文档：`stage-cs-memory-h-summary.md`  
> 阅读对象：熟悉 Spring / MyBatis-Plus，但第一次接触“Outbox 异步向量构建”的工程师

---

## 1. 阅读前整体认知

阶段 H 只有一条核心主线：

```text
长期事件写入
  -> event.embedding_status = PENDING
  -> cs_memory_embedding_outbox 写 PENDING
  -> 手动 API 触发 worker
  -> worker 生成 embedding
  -> cs_customer_memory_embedding upsert
  -> event/outbox 状态推进
```

它不改变召回时怎么查向量。

召回仍然是：

```text
CustomerAgentEventMemoryService.searchRelatedEvents()
  -> vectorRecall()
  -> CsCustomerMemoryEventEmbeddingMapper.searchByVector()
```

本阶段只把“写向量”的时机从同步改成异步。

---

## 2. 基础知识

### 2.1 什么是 Outbox

Outbox 是一种可靠事件表。

业务写入时不直接调用外部系统，而是先写一条任务：

```text
业务事实表：cs_customer_memory_event
任务表：cs_memory_embedding_outbox
```

Worker 后续扫描任务表，再调用外部服务。

### 2.2 为什么适合 embedding

embedding 构建有三个特点：

```text
1. 慢：要调用模型服务
2. 易失败：模型服务可能不可用
3. 可补偿：事件 content 已经在库里，晚点生成向量也可以
```

所以它很适合从主写入链路拆出去。

### 2.3 状态机

```text
PENDING
  待处理

PROCESSING
  Worker 正在处理

DONE
  向量已写入

RETRYABLE
  失败但未超过最大重试次数

FAILED
  超过最大重试次数或无法恢复
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：`docs/sql/customer-service-schema.sql`

位置：

```text
docs/sql/customer-service-schema.sql
```

### 关键代码块

```sql
CREATE TABLE IF NOT EXISTS cs_memory_embedding_outbox (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    memory_event_id BIGINT NOT NULL REFERENCES cs_customer_memory_event(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    outbox_status   VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    retry_count     INT NOT NULL DEFAULT 0,
    max_retries     INT NOT NULL DEFAULT 5,
    next_retry_at   TIMESTAMP NOT NULL DEFAULT NOW(),
    locked_at       TIMESTAMP,
    locked_by       VARCHAR(128),
    last_error      TEXT,
    processed_at    TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_mem_embedding_outbox_event_model UNIQUE (tenant_id, memory_event_id, embedding_model)
);
```

### 逐块讲解

```text
tenant_id：
  多租户边界。Worker 每次只处理一个租户的任务。

memory_event_id：
  指向长期记忆事件。ON DELETE CASCADE 表示事件被删除时，待处理任务也自动删除。

embedding_model：
  同一个事件可以在换模型后重新生成向量；模型名是任务维度的一部分。

outbox_status：
  任务状态机字段。

retry_count / max_retries：
  控制最多重试次数。

next_retry_at：
  指数退避的核心字段。Worker 只拉取已经到期的任务。

locked_at / locked_by：
  第一版手动 API 用于观察谁领取了任务；后续多实例可升级为行锁领取。

last_error：
  保存最近失败原因，方便治理面板排查。

processed_at：
  DONE 或 FAILED 的终态时间。

唯一约束：
  同一租户、同一事件、同一模型只允许一条 outbox，避免重复投递。
```

### 索引

```sql
CREATE INDEX IF NOT EXISTS idx_cs_mem_embed_outbox_due
    ON cs_memory_embedding_outbox(tenant_id, outbox_status, next_retry_at);
```

讲解：

```text
Worker 查询条件就是：
  tenant_id = ?
  outbox_status in ('PENDING','RETRYABLE')
  next_retry_at <= now()

所以这个索引服务 due 任务扫描。
```

---

## 文件 2：`CsMemoryEmbeddingOutboxEntity`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/entity/CsMemoryEmbeddingOutboxEntity.java
```

### 关键代码块

```java
@TableName(value = "cs_memory_embedding_outbox")
public class CsMemoryEmbeddingOutboxEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long memoryEventId;
    private String embeddingModel;
    private String outboxStatus;
    private Integer retryCount;
    private Integer maxRetries;
    private LocalDateTime nextRetryAt;
}
```

### 逐块讲解

```text
@TableName：
  指定映射 outbox 表。

@TableId：
  对应 BIGSERIAL。

memoryEventId：
  Worker 靠它回查事件 content。

embeddingModel：
  Worker 写入 embedding 表时必须使用同一个模型名。

outboxStatus / retryCount / nextRetryAt：
  构成重试状态机。
```

---

## 文件 3：`CsMemoryEmbeddingOutboxMapper`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/mapper/CsMemoryEmbeddingOutboxMapper.java
```

### 关键代码块

```java
public interface CsMemoryEmbeddingOutboxMapper extends BaseMapper<CsMemoryEmbeddingOutboxEntity> {
}
```

### 逐块讲解

第一版只需要：

```text
insert
selectList
updateById
```

BaseMapper 足够。

后续多实例并发时，推荐在这里新增：

```sql
SELECT ... FOR UPDATE SKIP LOCKED
```

---

## 文件 4：`CustomerAgentEventMemoryService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryService.java
```

### 代码块 1：注入 outbox 服务

```java
private final MemoryEmbeddingOutboxService memoryEmbeddingOutboxService;
```

讲解：

```text
这个服务只负责投递任务，不在写入线程里生成向量。
```

### 代码块 2：判断是否需要向量化

```java
boolean needsEmbedding = importance != null && importance.compareTo(EMBEDDING_THRESHOLD) >= 0;
entity.setEmbeddingStatus(needsEmbedding ? MemoryEmbeddingOutboxService.STATUS_PENDING : null);
```

逐块讲解：

```text
importance>=0.4：
  BUSINESS_ACTION/HIGH_RISK/RETURN_ELIGIBILITY 这类高价值事件需要向量化。

embeddingStatus=PENDING：
  表示事件已落库，但向量还没生成。

importance<0.4：
  ORDER_QUERIED 保持 NULL，表示不需要向量化，走 SQL 结构化召回。
```

### 代码块 3：投递 outbox

```java
if (needsEmbedding) {
    boolean enqueued = memoryEmbeddingOutboxService.enqueue(
            tenantId,
            entity.getId(),
            entity.getTraceId(),
            now);
    if (!enqueued) {
        entity.setEmbeddingStatus(MemoryEmbeddingOutboxService.STATUS_FAILED);
        entity.setUpdatedAt(LocalDateTime.now());
        eventMapper.updateById(entity);
    }
}
```

逐块讲解：

```text
entity.getId()：
  eventMapper.insert 后主键已回填，outbox 需要引用它。

enqueue：
  写 cs_memory_embedding_outbox(PENDING)。

投递失败标 FAILED：
  避免 event 永远停在 PENDING 但实际没有任务。
```

### 和其它文件的关系

```text
MemoryPiiSanitizer：
  仍然先做脱敏，确保 outbox worker 读取到的 content 已经无高敏明文。

MemoryEmbeddingOutboxService：
  后续 worker 读取 event.content 生成向量。
```

---

## 文件 5：`MemoryEmbeddingOutboxService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryEmbeddingOutboxService.java
```

### 代码块 1：状态常量

```java
public static final String STATUS_PENDING = "PENDING";
public static final String STATUS_PROCESSING = "PROCESSING";
public static final String STATUS_RETRYABLE = "RETRYABLE";
public static final String STATUS_DONE = "DONE";
public static final String STATUS_FAILED = "FAILED";
```

讲解：

```text
避免字符串散落。
event.embeddingStatus 和 outbox.outboxStatus 复用同一组语义。
```

### 代码块 2：enqueue

```java
public boolean enqueue(Long tenantId, Long memoryEventId, String traceId, LocalDateTime now) {
    try {
        CsMemoryEmbeddingOutboxEntity outbox = new CsMemoryEmbeddingOutboxEntity();
        outbox.setTenantId(tenantId);
        outbox.setMemoryEventId(memoryEventId);
        outbox.setEmbeddingModel(embeddingProperties.model());
        outbox.setOutboxStatus(STATUS_PENDING);
        outbox.setRetryCount(0);
        outbox.setMaxRetries(DEFAULT_MAX_RETRIES);
        outbox.setNextRetryAt(now);
        outbox.setCreatedAt(now);
        outbox.setUpdatedAt(now);
        outboxMapper.insert(outbox);
        return true;
    } catch (RuntimeException e) {
        return false;
    }
}
```

逐块讲解：

```text
embeddingModel：
  从配置拿当前模型名，保证写入向量表时模型一致。

outboxStatus=PENDING：
  新任务默认待处理。

nextRetryAt=now：
  立即可被 worker 拉取。

catch 返回 false：
  写入侧会把 event.embeddingStatus 标 FAILED。
```

### 代码块 3：processDue

```java
List<CsMemoryEmbeddingOutboxEntity> jobs = outboxMapper.selectList(new LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity>()
        .eq(CsMemoryEmbeddingOutboxEntity::getTenantId, tenantId)
        .in(CsMemoryEmbeddingOutboxEntity::getOutboxStatus, STATUS_PENDING, STATUS_RETRYABLE)
        .le(CsMemoryEmbeddingOutboxEntity::getNextRetryAt, now)
        .orderByAsc(CsMemoryEmbeddingOutboxEntity::getNextRetryAt)
        .orderByAsc(CsMemoryEmbeddingOutboxEntity::getId)
        .last("LIMIT " + effectiveLimit));
```

逐块讲解：

```text
tenantId：
  多租户隔离。

status in PENDING/RETRYABLE：
  DONE/FAILED 不再处理，PROCESSING 不重复处理。

nextRetryAt <= now：
  尊重退避时间。

order by nextRetryAt/id：
  先处理更早到期的任务。

LIMIT：
  防止一次接口处理太多导致超时。
```

### 代码块 4：processOne 成功路径

```java
CsCustomerMemoryEventEntity event = eventMapper.selectById(job.getMemoryEventId());
float[] vector = embeddingService.embedForStorage(event.getContent());
String encoded = HalfvecCodec.encode(vector);

embeddingMapper.upsertEmbedding(
        job.getTenantId(),
        job.getMemoryEventId(),
        job.getEmbeddingModel(),
        vector.length,
        encoded);

event.setEmbeddingStatus(STATUS_DONE);
eventMapper.updateById(event);
markDone(job);
```

逐块讲解：

```text
selectById：
  从事件表拿 content。这个 content 已经在 Stage G 脱敏。

embedForStorage：
  生成落库向量，并按配置截断到 halfvec 支持维度。

HalfvecCodec：
  把 float[] 编成 "[0.1,...]"，Mapper SQL 中 ::halfvec 转型。

upsertEmbedding：
  幂等写入，重试不会重复。

event DONE + outbox DONE：
  任务视角和业务视角同时完成。
```

### 代码块 5：失败与退避

```java
int retryCount = safeInt(job.getRetryCount()) + 1;
boolean exhausted = retryCount >= maxRetries;
if (exhausted) {
    job.setOutboxStatus(STATUS_FAILED);
    updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_FAILED);
    return STATUS_FAILED;
}

job.setOutboxStatus(STATUS_RETRYABLE);
job.setNextRetryAt(now.plusMinutes(backoffMinutes(retryCount)));
updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_RETRYABLE);
return STATUS_RETRYABLE;
```

逐块讲解：

```text
retryCount+1：
  每失败一次累计。

exhausted：
  超过最大重试次数后进入 FAILED，不再被 worker 扫描。

RETRYABLE：
  未耗尽时等待 nextRetryAt 到期。

event 状态同步：
  客户记忆列表能直接看到这条事件向量是否失败。
```

---

## 文件 6：`CustomerMemoryController`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java
```

### 代码块 1：查询 outbox

```java
@GetMapping("/embedding-outbox")
public List<Map<String, Object>> listEmbeddingOutbox(...) {
    MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
            tenantId,
            MemoryGovernanceAuditService.ACTION_LIST_EMBEDDING_OUTBOX,
            MemoryGovernanceAuditService.TARGET_EMBEDDING_OUTBOX,
            null,
            operatorId,
            operatorRole,
            reason,
            requestId,
            payload);
    memoryGovernanceAuditService.requireReadAccess(command);
    List<Map<String, Object>> result = memoryEmbeddingOutboxService.listOutbox(tenantId, status, limit);
    memoryGovernanceAuditService.recordSuccess(command, result.size());
    return result;
}
```

逐块讲解：

```text
ACTION_LIST_EMBEDDING_OUTBOX：
  查询 outbox 也记录治理审计。

requireReadAccess：
  ADMIN/SUPERVISOR/COMPLIANCE 可查。

recordSuccess：
  affectedCount 写返回条数。
```

### 代码块 2：手动运行 worker

```java
@PostMapping("/embedding-outbox/run")
public Map<String, Object> runEmbeddingOutbox(...) {
    memoryGovernanceAuditService.requireMutationAccess(command);
    MemoryEmbeddingOutboxService.ProcessResult result = memoryEmbeddingOutboxService.processDue(tenantId, limit);
    Long auditId = memoryGovernanceAuditService.recordSuccess(command, result.affectedCount());
    return result.toMap(auditId);
}
```

逐块讲解：

```text
requireMutationAccess：
  worker 会写 embedding 表和事件状态，所以按写类治理动作处理。

processDue：
  拉取到期任务并处理。

affectedCount：
  done + retryable + failed，表示本次实际处理过多少任务。
```

---

## 文件 7：`MemoryEmbeddingOutboxServiceTest`

位置：

```text
src/test/java/com/example/aiagent/customer/memory/service/MemoryEmbeddingOutboxServiceTest.java
```

### 覆盖点

```text
1. processDueShouldGenerateEmbeddingAndMarkDone
   成功生成向量，outbox/event 都 DONE。

2. processDueShouldMarkRetryableWhenEmbeddingFailsBeforeMaxRetries
   embedding 服务抛异常，未耗尽重试次数，进入 RETRYABLE。

3. processDueShouldMarkFailedWhenMaxRetriesExhausted
   embedding 服务抛异常，达到 maxRetries，进入 FAILED。
```

### 为什么用 mock

```text
Worker 单测不应该依赖真实模型服务、PostgreSQL、halfvec。
mock EmbeddingService 和 Mapper，就能稳定验证状态机。
```

---

## 4. 阶段总流程图

```text
写入链路：

recordXxx()
  |
  v
insertEvent()
  |
  |-- MemoryPiiSanitizer.sanitize()
  |-- event.embedding_status = PENDING
  |-- eventMapper.insert(event)
  |-- MemoryEmbeddingOutboxService.enqueue()
  v
cs_memory_embedding_outbox(PENDING)


Worker 链路：

POST /api/v1/cs/memory/embedding-outbox/run
  |
  v
MemoryGovernanceAuditService.requireMutationAccess()
  |
  v
MemoryEmbeddingOutboxService.processDue()
  |
  |-- select PENDING/RETRYABLE where next_retry_at <= now
  |-- mark PROCESSING
  |-- load memory event
  |-- EmbeddingService.embedForStorage(event.content)
  |-- CsCustomerMemoryEventEmbeddingMapper.upsertEmbedding()
  |
  |-- success: event DONE, outbox DONE
  |-- failure: event RETRYABLE/FAILED, outbox RETRYABLE/FAILED
  v
record governance audit
```

---

## 5. 阅读完成自测题（带答案）

### 1. Stage H 为什么不再在 insertEvent 里同步生成 embedding？

答案：embedding 是外部依赖，可能慢或失败。同步调用会拖慢长期记忆写入和用户对话；Outbox 可以先落业务事实，再异步补向量。

### 2. `embedding_status=NULL` 和 `PENDING` 有什么区别？

答案：NULL 表示这条事件不需要向量化，例如低 importance 的 ORDER_QUERIED；PENDING 表示需要向量化，任务已投递但还没处理。

### 3. Worker 为什么只查 PENDING/RETRYABLE？

答案：DONE/FAILED 是终态，不应再处理；PROCESSING 表示正在处理，第一版不重复拉取。

### 4. 为什么写 embedding 用 upsert？

答案：Worker 重试或重复运行时，同一事件同一模型可能再次写入。upsert 能保证幂等，不产生重复向量。

### 5. 为什么失败后要写 nextRetryAt？

答案：防止立即高频重试打爆 embedding 服务。nextRetryAt 配合指数退避控制下一次处理时间。

### 6. 为什么 outbox 查询和运行都要写治理审计？

答案：outbox 涉及长期记忆内容和向量索引构建，是治理动作。企业需要知道谁查看了积压、谁触发了补向量。

### 7. 多实例下当前 BaseMapper 扫描有什么风险？

答案：多个 worker 可能同时拿到同一批任务。生产应升级为 `SELECT ... FOR UPDATE SKIP LOCKED` 或原子 claim。

### 8. 为什么 Stage H 仍保留原来的向量表？

答案：Outbox 只是改变构建时机，最终检索仍依赖 `cs_customer_memory_embedding` 和 HNSW 索引，不需要改召回路径。

