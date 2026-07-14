# 客服 Agent 长期记忆 Kafka 投递链路代码阅读指南（阶段 K）

阅读时间：约 90-120 分钟  
阅读方法：按“事件写入 -> outbox 投递 -> Kafka 消费 -> 状态治理”的真实执行顺序读。

---

## 阅读前整体认知

阶段 K 只有一条主线：

```text
长期记忆事件写入
  -> 同事务写 outbox(PENDING)
  -> Polling Publisher 扫描未投递任务
  -> 发送 Kafka topic
  -> @KafkaListener 消费并生成 embedding
  -> upsert 向量表
  -> outbox/event 标记 DONE
```

和阶段 H 的关系：

```text
阶段 H：DB outbox + 手写 worker + DB 层 retry_count / next_retry_at
阶段 K：DB outbox 仍保留，但“投递和消费”交给 Kafka + DefaultErrorHandler + DLT
```

核心入口有三个：

```text
自动投递入口：MemoryEmbeddingOutboxPublishScheduler.schedulePublishPending()
手动投递入口：POST /api/v1/cs/memory/embedding-outbox/run
消费入口：MemoryEmbeddingKafkaListener.onEmbeddingTask()
```

本阶段最重要的状态字段：

```text
cs_memory_embedding_outbox.status             PENDING / DONE / FAILED
cs_memory_embedding_outbox.kafka_published_at NULL=未投递；非 NULL=已发到 Kafka
cs_customer_memory_event.embedding_status     PENDING / DONE / FAILED
```

---

## 基础知识

### 1. 什么是事务性 Outbox

事务性 Outbox 的核心是：业务事务里不直接调用外部系统，只写一张“待发送任务表”。

```text
错误做法：
  insert event -> kafkaTemplate.send()

问题：
  DB 提交成功但 Kafka 发送失败，会丢消息

阶段 K 做法：
  insert event + insert outbox 在同一个 DB 事务里完成
  后台 Publisher 再从 outbox 表补发 Kafka
```

这样即使 Kafka 挂了，outbox 行仍在数据库里，下次周期还能重投。

### 2. NewTopic 和 KafkaAdmin 的关系

`NewTopic` 只是 topic 的声明，不会自己去 broker 建 topic。真正扫描 `NewTopic` 并创建 topic 的 Bean 是 `KafkaAdmin`。

阶段 K 第一版的 bug 就在这里：

```text
有 NewTopic Bean
没有稳定创建 KafkaAdmin Bean
=> 新 broker 上 topic 不会自动创建
=> Consumer 分配到 0 partition
=> Publisher 发送失败
```

修复后的关系：

```text
MemoryKafkaConfig.memoryKafkaAdmin()
  -> 扫描 memoryEmbeddingTopic()
  -> 扫描 memoryEmbeddingDltTopic()
  -> 应用启动时幂等创建 cs-memory-embedding / cs-memory-embedding-dlt
```

### 3. DLT 是什么

DLT（Dead Letter Topic）是死信 topic。Consumer 处理同一条消息多次失败后，不再一直卡住当前 partition，而是把消息发到 DLT，等待人工排查和 replay。

阶段 K 的策略：

```text
Listener 抛异常
  -> DefaultErrorHandler 指数退避重试
  -> 重试耗尽
  -> DeadLetterPublishingRecoverer 发到 cs-memory-embedding-dlt
  -> POST /embedding-outbox/dlt/replay 重置 outbox 状态
```

---

## 按执行顺序逐文件精读

## 文件 1：application.yml

**位置**：`src/main/resources/application.yml`  
**作用**：提供 Spring Kafka 标准配置和本项目自定义 memory kafka 配置。

**关键代码块**：

```yaml
spring:
  kafka:
    bootstrap-servers: 127.0.0.1:9092

customer:
  memory:
    kafka:
      topic: cs-memory-embedding
      dlt-topic: cs-memory-embedding-dlt
      partitions: 1
      replicas: 1
      publisher:
        fixed-delay-ms: 10000
        batch-size: 100
        initial-delay-ms: 15000
      consumer:
        max-attempts: 6
        back-off-interval-ms: 60000
        back-off-multiplier: 2.0
        back-off-max-interval-ms: 3600000
```

**逐块讲解**：

- `spring.kafka.bootstrap-servers`：给 Producer、Consumer、KafkaAdmin 都用，表示 broker 地址。
- `customer.memory.kafka.topic`：主 topic，Publisher 发这里，Listener 消费这里。
- `customer.memory.kafka.dlt-topic`：死信 topic，重试耗尽的消息进入这里。
- `publisher.batch-size`：单次最多扫多少条 outbox，防止一次性把 Kafka 和 DB 打满。
- `consumer.max-attempts=6`：总尝试次数是 6，也就是首次 1 次 + 重试 5 次，对齐阶段 H 的 `maxRetries=5`。

**和其它文件的关系**：  
这些配置由 `MemoryKafkaProperties` 绑定，再被 `MemoryKafkaConfig`、`MemoryEmbeddingOutboxPublishService`、`MemoryEmbeddingOutboxPublishScheduler` 复用。

---

## 文件 2：MemoryKafkaProperties.java

**位置**：`src/main/java/com/example/aiagent/config/MemoryKafkaProperties.java`  
**作用**：把 `customer.memory.kafka.*` 绑定成强类型配置对象。

**关键代码块**：

```java
@Validated
@ConfigurationProperties(prefix = "customer.memory.kafka")
public class MemoryKafkaProperties {
    @NotBlank
    private String topic;
    @NotBlank
    private String dltTopic;
    @Min(1)
    private int partitions = 1;
    @Min(1)
    private int replicas = 1;
    private Publisher publisher = new Publisher();
    private Consumer consumer = new Consumer();
}
```

**逐块讲解**：

- `@ConfigurationProperties(prefix = "customer.memory.kafka")`：告诉 Spring Boot 从 yml 的这个前缀读取配置。
- `@Validated` + `@NotBlank` / `@Min`：启动时校验，配置缺失或非法时直接失败，避免运行到投递时才暴雷。
- `Publisher`：调度和批量扫描参数。
- `Consumer`：重试次数和指数退避参数。

**为什么这里用 class 而不是 record**：  
本类有 `publisher` / `consumer` 嵌套配置。class + getter/setter 对 Spring Boot 4 的嵌套绑定更稳，还能给默认值。

---

## 文件 3：MemoryKafkaConfig.java

**位置**：`src/main/java/com/example/aiagent/config/MemoryKafkaConfig.java`  
**作用**：定义 KafkaAdmin、topic、Producer、Consumer、ListenerFactory、ErrorHandler。

### 代码块 1：KafkaAdmin 自动建 topic

```java
@Bean
public KafkaAdmin memoryKafkaAdmin(
        @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
    Map<String, Object> config = new HashMap<>();
    config.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    return new KafkaAdmin(config);
}
```

**逐行/逐块讲解**：

- `@Bean`：把 KafkaAdmin 放进 Spring 容器。
- `bootstrapServers`：复用 `spring.kafka.bootstrap-servers`，不要在代码里写死 broker 地址。
- `AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG`：Kafka AdminClient 连接 broker 的标准配置键。
- `new KafkaAdmin(config)`：创建 Spring Kafka 的管理 Bean，它会在启动时扫描下面两个 `NewTopic`。

**为什么这是 bug 修复点**：  
`NewTopic` 只是声明，`KafkaAdmin` 才负责执行创建。没有这个 Bean 时，换新 broker 后 topic 不会自动出现。

### 代码块 2：主 topic 和 DLT topic

```java
@Bean
public NewTopic memoryEmbeddingTopic(MemoryKafkaProperties properties) {
    return TopicBuilder.name(properties.getTopic())
            .partitions(properties.getPartitions())
            .replicas(properties.getReplicas())
            .build();
}

@Bean
public NewTopic memoryEmbeddingDltTopic(MemoryKafkaProperties properties) {
    return TopicBuilder.name(properties.getDltTopic())
            .partitions(properties.getPartitions())
            .replicas(properties.getReplicas())
            .build();
}
```

**讲解**：

- 主 topic 存正常 embedding 任务。
- DLT topic 存重试耗尽的失败消息。
- `partitions/replicas` 从配置读，本地单 broker 用 1，生产可改 3。
- Topic 定义和代码同源，部署新环境时不再依赖手动 `kafka-topics --create`。

### 代码块 3：ProducerFactory + KafkaTemplate

```java
config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
config.put(ProducerConfig.ACKS_CONFIG, "all");
config.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
```

**讲解**：

- `enable.idempotence=true`：Producer 重试时避免同一条消息被 broker 重复写入。
- `acks=all`：所有 ISR 副本确认才算成功，本地单 broker 会退化成 leader 确认。
- `max.in.flight<=5`：Kafka 幂等 Producer 的顺序与幂等约束。

**和其它文件的关系**：  
`MemoryEmbeddingOutboxPublishService` 注入这里的 `memoryEmbeddingKafkaTemplate` 发消息。

### 代码块 4：ConsumerFactory

```java
config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
config.put(JsonDeserializer.TRUSTED_PACKAGES, "com.example.aiagent.*");
config.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, false);
config.put(JsonDeserializer.VALUE_DEFAULT_TYPE, MemoryEmbeddingTaskPayload.class.getName());
```

**讲解**：

- `enable.auto.commit=false`：禁止自动提交 offset，必须业务处理成功后手动 ack。
- `TRUSTED_PACKAGES`：Spring Kafka JSON 反序列化安全白名单。
- `USE_TYPE_INFO_HEADERS=false`：不依赖消息头里的 Java 类型信息，跨语言更友好。
- `VALUE_DEFAULT_TYPE`：固定反序列化成 `MemoryEmbeddingTaskPayload`。

### 代码块 5：DefaultErrorHandler + DLT

```java
ExponentialBackOffWithMaxRetries backOff =
        new ExponentialBackOffWithMaxRetries(properties.getConsumer().getMaxAttempts() - 1);

DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
        kafkaTemplate,
        (record, ex) -> new TopicPartition(properties.getDltTopic(), record.partition()));

DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
```

**讲解**：

- `maxAttempts - 1`：Spring Kafka 这里要的是“重试次数”，不是“总尝试次数”。
- `DeadLetterPublishingRecoverer`：重试耗尽后把原消息发到 DLT。
- `record.partition()`：DLT 分区和原消息分区一致，便于排查顺序和来源。

---

## 文件 4：CustomerAgentEventMemoryService.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryService.java`  
**作用**：长期记忆事件写入入口，阶段 K 要保证 event insert 和 outbox enqueue 同事务。

**关键代码块**：

```java
@Transactional
public void recordReturnEligibilityChecked(...) {
    insertEvent(...);
}
```

```java
if (shouldCreateEmbedding(importance)) {
    outboxService.enqueue(savedEvent);
}
```

**逐块讲解**：

- 公开写入方法加 `@Transactional`：保证事件和 outbox 是一个事务提交。
- `insertEvent`：先写业务事实，再按重要性决定是否写 outbox。
- `outboxService.enqueue(savedEvent)`：只写任务，不同步调用 embedding 服务。

**为什么不直接发 Kafka**：  
Kafka 发送不受当前 DB 事务保护。这里先写 outbox，后续 Publisher 再发，才能避免消息丢失窗口。

---

## 文件 5：MemoryEmbeddingOutboxService.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/service/MemoryEmbeddingOutboxService.java`  
**作用**：outbox 状态机服务，阶段 H 和阶段 K 双轨共用。

### 代码块 1：扫描未投递任务

```java
public List<CsMemoryEmbeddingOutboxEntity> findPendingUnpublished(Long tenantId, int limit) {
    return outboxMapper.selectList(new LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity>()
            .eq(CsMemoryEmbeddingOutboxEntity::getTenantId, tenantId)
            .eq(CsMemoryEmbeddingOutboxEntity::getStatus, "PENDING")
            .isNull(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt)
            .orderByAsc(CsMemoryEmbeddingOutboxEntity::getId)
            .last("LIMIT " + limit));
}
```

**讲解**：

- 只扫 `PENDING`：DONE/FAILED 不会重复投递。
- 只扫 `kafkaPublishedAt IS NULL`：已经发到 Kafka 的任务不再发。
- `ORDER BY id`：保证扫描顺序稳定，方便 debug。

### 代码块 2：标记已投递

```java
public boolean markPublished(Long outboxId) {
    int updated = outboxMapper.update(null, new LambdaUpdateWrapper<CsMemoryEmbeddingOutboxEntity>()
            .eq(CsMemoryEmbeddingOutboxEntity::getId, outboxId)
            .isNull(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt)
            .set(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt, LocalDateTime.now()));
    return updated > 0;
}
```

**讲解**：

- 条件里带 `kafkaPublishedAt IS NULL`，这是多实例幂等关键。
- 多个 Publisher 同时处理同一条 outbox 时，只有第一个 update 成功。
- 其他实例即使已经冗余发送，也不会破坏最终状态；Consumer 侧 upsert 仍是幂等的。

### 代码块 3：Consumer 推进成功/失败

```java
public void markDoneByConsumer(Long outboxId) { ... }
public void markFailedByConsumer(Long outboxId, String errorMessage) { ... }
public void resetForReplay(Long outboxId) { ... }
```

**讲解**：

- `markDoneByConsumer`：向量写入成功后，outbox 和 event 都推进为 DONE。
- `markFailedByConsumer`：不可恢复失败时使用，例如 event 已被删除。
- `resetForReplay`：治理接口调用，把 FAILED 任务重置成 PENDING 且清空 `kafkaPublishedAt`，让 Publisher 下个周期重投。

---

## 文件 6：MemoryEmbeddingTaskPayload.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/messaging/dto/MemoryEmbeddingTaskPayload.java`  
**作用**：Kafka 消息体，只携带“任务指针”，不携带完整 content。

**关键代码块**：

```java
public record MemoryEmbeddingTaskPayload(
        Long tenantId,
        Long memoryEventId,
        Long outboxId,
        String embeddingModel,
        String traceId) {
}
```

**讲解**：

- `tenantId`：多租户隔离。
- `memoryEventId`：Consumer 用它回查事件内容。
- `outboxId`：Consumer 用它推进 outbox 状态。
- `embeddingModel`：写入向量表时保留模型版本。
- `traceId`：排查链路用。

**为什么不把 content 放进消息体**：  
content 已经在 DB 中，Kafka 只传指针能减少消息体积，也避免敏感内容在消息队列里多存一份。

---

## 文件 7：MemoryEmbeddingOutboxPublishService.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/messaging/MemoryEmbeddingOutboxPublishService.java`  
**作用**：Polling Publisher 核心逻辑。

### 代码块 1：扫描一批并逐条投递

```java
public PublishResult publishPending(Long tenantId) {
    int batchSize = properties.getPublisher().getBatchSize();
    List<CsMemoryEmbeddingOutboxEntity> pending =
            outboxService.findPendingUnpublished(tenantId, batchSize);

    int published = 0;
    int failed = 0;
    for (CsMemoryEmbeddingOutboxEntity job : pending) {
        boolean ok = publishOne(job);
        if (ok) {
            published++;
        } else {
            failed++;
        }
    }
    return new PublishResult(pending.size(), published, failed);
}
```

**讲解**：

- 先根据配置拿 `batchSize`。
- 调 `findPendingUnpublished` 找未投递任务。
- 每条任务调用 `publishOne`，失败不抛出，留给下个周期重试。
- 返回统计结果给定时任务日志或 Controller 响应。

### 代码块 2：发送 Kafka 并等待 ack

```java
CompletableFuture<SendResult<String, Object>> future = kafkaTemplate.send(
        properties.getTopic(),
        job.getTenantId().toString(),
        payload);
future.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

boolean marked = outboxService.markPublished(job.getId());
```

**讲解**：

- key 用 `tenantId`：同租户消息进入同一 partition，便于保持租户内顺序。
- `future.get(30s)`：同步等 broker ack。这里故意不用 fire-and-forget，因为要知道消息是否真的被 Kafka 接收。
- ack 成功后才 `markPublished`：如果 Kafka 不可用，`kafkaPublishedAt` 保持 NULL，下个周期继续扫到。

---

## 文件 8：MemoryEmbeddingOutboxPublishScheduler.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/messaging/MemoryEmbeddingOutboxPublishScheduler.java`  
**作用**：定时触发 Polling Publisher。

**关键代码块**：

```java
@Scheduled(fixedDelayString = "${customer.memory.kafka.publisher.fixed-delay-ms:10000}",
        initialDelayString = "${customer.memory.kafka.publisher.initial-delay-ms:15000}")
public void schedulePublishPending() {
    try {
        Long tenantId = 1L;
        publishService.publishPending(tenantId);
    } catch (Exception e) {
        log.error("Polling Publisher 周期任务异常（下次周期会重试）", e);
    }
}
```

**讲解**：

- `fixedDelay`：上次执行结束后再等一段时间，比 `fixedRate` 更适合可能变慢的投递任务。
- `initialDelay`：应用启动后先等 broker 和 DB 稳定，再开始扫描。
- `tenantId=1L`：当前阶段的已知限制，阶段 L 再改成遍历活跃租户。
- try/catch：避免单次异常影响下次调度。

**和启动类的关系**：  
`AiAgentApplication` 加了 `@EnableScheduling`，否则 `@Scheduled` 不会生效。

---

## 文件 9：MemoryEmbeddingKafkaListener.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/messaging/MemoryEmbeddingKafkaListener.java`  
**作用**：消费 Kafka embedding 任务并生成向量。

### 代码块 1：监听入口

```java
@KafkaListener(
        topics = "${customer.memory.kafka.topic}",
        groupId = "cs-memory-embedding-worker",
        containerFactory = "memoryEmbeddingKafkaListenerContainerFactory")
public void onEmbeddingTask(MemoryEmbeddingTaskPayload payload, Acknowledgment ack) {
    try {
        processEmbedding(payload);
        ack.acknowledge();
    } catch (RuntimeException e) {
        throw e;
    }
}
```

**讲解**：

- `topics`：消费主 topic。
- `groupId`：同组消费者负载均衡。
- `containerFactory`：必须指定阶段 K 自定义 factory，因为里面挂了 `DefaultErrorHandler + DLT`。
- 成功后手动 ack：只有向量落库完成才提交 offset。
- 失败时重新抛出：交给 `DefaultErrorHandler` 重试，不在业务代码里吞掉。

### 代码块 2：真正生成向量

```java
CsCustomerMemoryEventEntity event = eventMapper.selectById(payload.memoryEventId());
if (event == null) {
    outboxService.markFailedByConsumer(payload.outboxId(),
            "memory event not found: " + payload.memoryEventId());
    return;
}

float[] vector = embeddingService.embedForStorage(event.getContent());
String encoded = HalfvecCodec.encode(vector);
embeddingMapper.upsertEmbedding(...);
outboxService.markDoneByConsumer(payload.outboxId());
```

**逐块讲解**：

- 先回查 event：Kafka 里只有指针，真实内容仍以 DB 为准。
- event 不存在：这是不可恢复失败，直接标 FAILED，不进入 Kafka 重试。
- `embedForStorage`：生成用于长期记忆检索的向量。
- `HalfvecCodec.encode`：把 float[] 编码为 pgvector halfvec 可存储格式。
- `upsertEmbedding`：幂等写入向量表，重复消费不会插重复行。
- `markDoneByConsumer`：最后推进 outbox/event 状态。

---

## 文件 10：CustomerMemoryController.java

**位置**：`src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java`  
**作用**：治理和手动补偿接口。

### 接口 1：查看 outbox

```text
GET /api/v1/cs/memory/embedding-outbox
```

可复制请求：

```powershell
Invoke-RestMethod -Method Get -Uri "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox?tenantId=1&limit=5&operatorId=100&operatorRole=COMPLIANCE&reason=stage-k-list&requestId=REQ-STAGE-K-LIST"
```

重点看响应字段：

```text
kafkaPublishedAt = NULL      表示还没投递到 Kafka
kafkaPublishedAt = 有时间    表示 Publisher 已发送并收到 ack
status = DONE                表示 Consumer 已处理完成
status = FAILED              表示失败，可能需要 replay
```

### 接口 2：手动触发投递

```text
POST /api/v1/cs/memory/embedding-outbox/run
```

可复制请求：

```powershell
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox/run?tenantId=1&operatorId=100&operatorRole=COMPLIANCE&reason=stage-k-manual-publish&requestId=REQ-STAGE-K-RUN"
```

阶段 K 语义变化：

```text
阶段 H：/run = 直接消费 outbox 生成 embedding
阶段 K：/run = 立即触发一次 Polling Publisher，把任务投递到 Kafka
```

### 接口 3：DLT replay

```text
POST /api/v1/cs/memory/embedding-outbox/dlt/replay
```

可复制请求：

```powershell
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox/dlt/replay?tenantId=1&outboxId=19&operatorId=100&operatorRole=COMPLIANCE&reason=stage-k-dlt-replay&requestId=REQ-STAGE-K-DLT"
```

这个接口不会直接消费 DLT topic，而是把 DB outbox 任务重置成可重投状态：

```text
status = PENDING
kafka_published_at = NULL
error_message 清理或更新
```

然后由 Publisher 下个周期重新发送到主 topic。

---

## 阶段总流程图

```text
用户触发客服业务动作
  ↓
CustomerAgentEventMemoryService.recordXxx()
  ↓
insertEvent()
  ├─ 写 cs_customer_memory_event
  └─ MemoryEmbeddingOutboxService.enqueue()
       写 cs_memory_embedding_outbox(status=PENDING, kafka_published_at=NULL)

自动路径：
MemoryEmbeddingOutboxPublishScheduler.schedulePublishPending()
  ↓
MemoryEmbeddingOutboxPublishService.publishPending(tenantId=1)
  ↓
MemoryEmbeddingOutboxService.findPendingUnpublished()
  ↓
kafkaTemplate.send(cs-memory-embedding, tenantId, payload)
  ↓
future.get(30s) 等 broker ack
  ↓
MemoryEmbeddingOutboxService.markPublished()
  ↓
Kafka broker
  ↓
MemoryEmbeddingKafkaListener.onEmbeddingTask()
  ↓
processEmbedding()
  ├─ eventMapper.selectById(memoryEventId)
  ├─ embeddingService.embedForStorage(event.content)
  ├─ HalfvecCodec.encode(vector)
  ├─ embeddingMapper.upsertEmbedding(...)
  └─ outboxService.markDoneByConsumer(outboxId)

失败路径：
Listener 抛 RuntimeException
  ↓
DefaultErrorHandler 指数退避重试
  ↓
重试耗尽
  ↓
DeadLetterPublishingRecoverer -> cs-memory-embedding-dlt
  ↓
人工排查
  ↓
POST /embedding-outbox/dlt/replay
  ↓
重新进入 Publisher 扫描链路
```

---

## 推荐 Debug 顺序

1. 先启动 Kafka：

```powershell
docker compose -f docker/docker-compose-kafka.yml up -d
```

2. 启动应用，观察 topic 自动创建：

```powershell
mvn spring-boot:run
```

3. 在这些位置打断点：

```text
MemoryKafkaConfig.memoryKafkaAdmin()
  看 bootstrapServers 是否为 127.0.0.1:9092

MemoryEmbeddingOutboxPublishScheduler.schedulePublishPending()
  看 fixedDelay 是否生效、tenantId 是否为 1

MemoryEmbeddingOutboxPublishService.publishPending()
  看 pending.size、batchSize

MemoryEmbeddingOutboxPublishService.publishOne()
  看 payload、topic、future.get 是否成功返回

MemoryEmbeddingKafkaListener.onEmbeddingTask()
  看 payload.outboxId / memoryEventId / traceId

MemoryEmbeddingKafkaListener.processEmbedding()
  看 event 是否存在、vector.length、upsert 是否执行

MemoryEmbeddingOutboxService.markDoneByConsumer()
  看 outbox.status 和 event.embeddingStatus 是否推进到 DONE
```

4. 调手动投递接口：

```powershell
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox/run?tenantId=1&operatorId=100&operatorRole=COMPLIANCE&reason=debug-stage-k&requestId=REQ-DEBUG-K"
```

5. 查询 outbox：

```powershell
Invoke-RestMethod -Method Get -Uri "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox?tenantId=1&limit=10&operatorId=100&operatorRole=COMPLIANCE&reason=debug-stage-k-list&requestId=REQ-DEBUG-K-LIST"
```

---

## 阅读完成自测题

1. 阶段 K 为什么不在 `insertEvent` 里直接 `kafkaTemplate.send()`？  
   答：Kafka 发送不受 DB 事务保护，会出现 DB 提交成功但消息发送失败的丢消息窗口；事务性 Outbox 先同事务写 DB，再由 Publisher 补发。

2. `NewTopic` 和 `KafkaAdmin` 分别负责什么？  
   答：`NewTopic` 是 topic 定义；`KafkaAdmin` 扫描这些定义并连接 broker 自动创建 topic。

3. `kafka_published_at` 的含义是什么？  
   答：表示该 outbox 任务已经成功发送到 Kafka 并收到 broker ack；为 NULL 表示仍待投递。

4. Publisher 为什么要 `future.get(30s)` 等 ack？  
   答：只有确认 Kafka 收到消息后才能标记已投递；否则失败时要保持 `kafka_published_at=NULL` 让下个周期重投。

5. Consumer 成功处理后为什么手动 ack？  
   答：要保证向量 upsert 和状态推进完成后才提交 offset，避免“消息已提交但向量没落库”。

6. Listener 抛异常后谁负责重试？  
   答：`DefaultErrorHandler` 根据 `ExponentialBackOffWithMaxRetries` 做指数退避重试，耗尽后由 `DeadLetterPublishingRecoverer` 发 DLT。

7. 为什么 event 不存在时不抛异常进入重试？  
   答：event 不存在是不可恢复错误，重试也不会成功；直接标 FAILED 更节省资源。

8. DLT replay 接口为什么重置 DB outbox，而不是直接消费 DLT？  
   答：本项目把治理入口统一放在 DB outbox 状态机上，重置后复用 Publisher 主链路重投，逻辑更简单也更可审计。

9. 当前阶段最大的已知限制是什么？  
   答：Scheduler 只扫 `tenantId=1`，生产应在阶段 L 改成遍历活跃租户。

10. 阶段 H 和阶段 K 的核心区别是什么？  
    答：阶段 H 用 DB worker 手写重试；阶段 K 用 Kafka 承接投递与消费，用 `DefaultErrorHandler + DLT` 管理失败消息。

