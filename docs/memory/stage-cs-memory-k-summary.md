# 阶段 K 总结：引入 Kafka 接管长期记忆 embedding 投递链路

> 对应主线：把阶段 H 的"DB 表轮询 + 手写退避状态机"升级为企业级的
> "事务性 Outbox + Polling Publisher + Kafka + DLT"链路。
> 配套文档：`stage-cs-memory-k-code-reading-guide.md`

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 查证 Spring Boot 4.0.0 + SF7 + Java17 对 spring-kafka 的兼容性
   → 官方确认 spring-kafka 4.0.x GA（2025-11-18）配套 Boot 4.0
2. pom.xml 加 spring-kafka + spring-kafka-test（版本由 Boot parent 管理）
3. dependency:tree 验证：spring-kafka:4.0.0 + kafka-clients:4.1.1
4. docker/docker-compose-kafka.yml：KRaft 单节点 Kafka 4.1.1 + kafka-ui
   → 启动验证 broker healthy
5. application.yml 加 spring.kafka.* + customer.memory.kafka.* 配置块
6. schema.sql 加 kafka_published_at 列 + idx_cs_mem_embed_outbox_publish 索引
   → 本地 PG 执行 ALTER TABLE 验证
7. 新增 config/MemoryKafkaProperties（@ConfigurationProperties class）
8. 新增 config/MemoryKafkaConfig（Producer/Consumer/ListenerFactory/ErrorHandler/DLT/Topic Bean）
9. 新增 messaging/dto/MemoryEmbeddingTaskPayload（Kafka 消息体 record）
10. 改 CsMemoryEmbeddingOutboxEntity 加 kafkaPublishedAt 字段
11. 改 MemoryEmbeddingOutboxService：
    - 新增 findPendingUnpublished / markPublished / markDoneByConsumer
      / markFailedByConsumer / resetForReplay
    - processDue 标 @Deprecated（保留作双轨对照）
12. 改 CustomerAgentEventMemoryService：4 个公开写入方法加 @Transactional
13. 新增 messaging/MemoryEmbeddingOutboxPublishService（Polling Publisher 核心）
14. 新增 messaging/MemoryEmbeddingOutboxPublishScheduler（@Scheduled 触发）
15. 新增 messaging/MemoryEmbeddingKafkaListener（@KafkaListener 消费）
16. 改 MemoryGovernanceAuditService 加 ACTION_PUBLISH_EMBEDDING_OUTBOX /
    ACTION_REPLAY_EMBEDDING_DLT / TARGET_KAFKA_DLT 常量
17. 改 CustomerMemoryController：/run 改语义调 publisher，新增 /dlt/replay
18. AiAgentApplication 加 @EnableScheduling（项目首个先例）
19. 新增 lombok.config（copyableAnnotations 让 @Qualifier 在构造器生效）
20. 新增 2 个测试类（纯 Mockito 风格）
21. 全量测试：102 passed, 0 failed
22. 端到端验证：outbox PENDING → Kafka 投递 → Consumer 生成向量 → DONE
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 H 用 DB outbox 表 + 手写 worker 轮询实现 embedding 异步构建，学习阶段可用，
但生产有明显局限：

```text
1. 单表轮询无法横向扩展（多实例会重复处理，需 SELECT FOR UPDATE SKIP LOCKED）
2. 手写指数退避状态机（retryCount + nextRetryAt）维护成本高
3. 没有死信队列，FAILED 任务只能人工 SQL 补偿
4. 无法跨实例消费（embedding 服务慢时不能加 consumer 分担）
5. 企业级可靠投递语义缺失（幂等 producer / acks=all / 精确一次）
```

阶段 K 把"投递"链路升级为 Kafka：

```text
写入链路（@Transactional）：
  insertEvent + enqueue(outbox PENDING, kafka_published_at=NULL)
    ↑ DB 事务保证两者原子落库

投递链路（@Scheduled Polling Publisher）：
  扫 PENDING + kafka_published_at IS NULL
    → kafkaTemplate.send(topic, tenantId, payload)
    → ack 成功 → markPublished（条件 update，多实例幂等）

消费链路（@KafkaListener）：
  消费消息 → embedForStorage → upsertEmbedding → markDoneByConsumer
    ↑ 失败：DefaultErrorHandler 指数退避（1/2/4/8/16min，maxRetries=5）
    ↑ 耗尽：发 DLT + markFailedByConsumer
```

这就是**事务性 Outbox 模式**（microservices.io/patterns/transactional-outbox）的标准实现。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么用 Polling Publisher 而不是事务后直接 send

`kafkaTemplate.send` 不在 DB 事务内（Kafka 不是 XA 资源），
会有"DB 提交了但消息丢了"的一致性窗口。

Polling Publisher 保证 outbox 表的记录一定不会丢——即使发送时 broker 挂了、
应用崩了，outbox 记录还在 DB，下个周期还会重投。

### 3.2 为什么 partition key = tenantId

同一租户的消息进同一 partition，保证该租户内 embedding 任务按投递顺序消费。
embedding 顺序不影响正确性（upsert 幂等），但便于排查问题。

### 3.3 为什么 enable.idempotence=true

防止 Polling Publisher 重试时同一条消息发两次。
是"至少一次"投递升级到"精确一次"的前提（Consumer 侧仍需配合幂等 upsert 才完整）。

### 3.4 为什么用独立列 kafka_published_at 而不是复用 outbox_status

outbox_status 表达"embedding 构建状态"（Consumer 侧），
kafka_published_at 表达"是否已投递到 Kafka"（Publisher 侧）。

两者正交：Publisher 只扫 kafka_published_at IS NULL，
Consumer 只关心 outbox_status=DONE/FAILED。
职责彻底分离，互不干扰。

### 3.5 为什么 @EnableScheduling 是项目首个先例

项目原架构刻意避免 @Scheduled（见 MemoryGovernanceService 注释：
"避免线程池配置复杂度，多实例时人工可控"）。

阶段 K 破例的理由：
1. Polling Publisher 的硬需求——必须有"周期触发源"
2. 多实例重复执行已被 markPublished 条件 update 兜底
3. 退路保留：@Scheduled 失效时 POST /embedding-outbox/run 仍能手动触发

### 3.6 为什么 /dlt/replay 不直接消费 DLT topic

消费 DLT 需要额外的 Consumer 配置 + offset 管理，复杂度高。
本方案：DLT topic 里的消息作为"只读审计副本"（kafka-ui 可查），
真正的重投走 DB 状态重置（resetForReplay 把 FAILED → PENDING）。
DLT 的核心价值（消息不丢、可查可审计）保留了，重投实现极简。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `pom.xml` | 修改 | 加 spring-kafka 4.0.x + spring-kafka-test |
| `docker/docker-compose-kafka.yml` | 新增 | KRaft 单节点 Kafka 4.1.1 + kafka-ui |
| `src/main/resources/application.yml` | 修改 | 加 spring.kafka.* + customer.memory.kafka.* 配置块 |
| `lombok.config` | 新增 | copyableAnnotations 让 @Qualifier 在 Lombok 构造器生效 |
| `docs/sql/customer-service-schema.sql` | 修改 | outbox 加 kafka_published_at 列 + 索引 + 更新注释 |
| `AiAgentApplication.java` | 修改 | 加 @EnableScheduling（项目首个先例）|
| `config/MemoryKafkaProperties.java` | 新增 | Kafka 业务配置（topic/retry/publisher 调度）|
| `config/MemoryKafkaConfig.java` | 新增 | Producer/Consumer/ListenerFactory/ErrorHandler/DLT/Topic Bean |
| `customer/memory/messaging/dto/MemoryEmbeddingTaskPayload.java` | 新增 | Kafka 消息体 record |
| `customer/memory/entity/CsMemoryEmbeddingOutboxEntity.java` | 修改 | 加 kafkaPublishedAt 字段 |
| `customer/memory/service/MemoryEmbeddingOutboxService.java` | 修改 | 加 Kafka 投递/消费/重投方法，废弃 processDue |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | 4 个写入方法加 @Transactional |
| `customer/memory/messaging/MemoryEmbeddingOutboxPublishService.java` | 新增 | Polling Publisher 核心 |
| `customer/memory/messaging/MemoryEmbeddingOutboxPublishScheduler.java` | 新增 | @Scheduled 触发 publisher |
| `customer/memory/messaging/MemoryEmbeddingKafkaListener.java` | 新增 | @KafkaListener 消费 |
| `customer/memory/service/MemoryGovernanceAuditService.java` | 修改 | 加 Kafka 相关 action/target 常量 |
| `customer/memory/controller/CustomerMemoryController.java` | 修改 | /run 改语义，新增 /dlt/replay |
| `src/test/.../messaging/MemoryEmbeddingOutboxPublishServiceTest.java` | 新增 | Publisher 单测（3 用例）|
| `src/test/.../messaging/MemoryEmbeddingKafkaListenerTest.java` | 新增 | Listener 单测（3 用例）|

---

## 5. 验收结果（如实报告，含踩坑过程）

### 5.1 ★ 端到端链路验证（通过，但踩了 5 个坑才跑通）

这是本阶段最值得记录的部分——5 个坑全是"凭记忆写 API"导致的，
完美印证了 AGENTS.md "不要凭记忆写 Spring AI 2.0 API，必须查官方文档"的要求
（同样适用于 spring-kafka）。

#### 坑 1：docker-compose inter.broker.listener.name 配置

```text
现象：apache/kafka:4.1.1 启动报
  "inter.broker.listener.name must be a listener name defined in advertised.listeners"
根因：我配了独立的 BROKER listener 但 advertised 只写了 PLAINTEXT
修复：单节点不需要独立 inter-broker listener，统一走 PLAINTEXT
教训：apache/kafka 官方镜像的 listener 约束比 confluent 严格
```

#### 坑 2：ExponentialBackOffWithMaxRetries 包路径

```text
现象：编译报 "找不到符号 org.springframework.util.backoff.ExponentialBackOffWithMaxRetries"
根因：凭记忆写成了 Spring core 的包（org.springframework.util.backoff）
实际：在 spring-kafka 自己的 support 包（org.springframework.kafka.support）
查证：GitHub issue #3849 确认这个类和 spring-retry 库无关，spring-kafka 自带
教训：退避类的包路径有三个易混源（spring-core / spring-kafka / spring-retry），必须查
```

#### 坑 3：@ConfigurationProperties record 嵌套绑定

```text
现象：启动报 "Could not bind properties to MemoryKafkaProperties"
      topic/dltTopic=null, partitions/replicas=0
根因：record + 嵌套 record（Publisher/Consumer）在 Boot 4 绑定有问题
      record 没有 setter，嵌套块绑定时顶层字段没有默认值机制
修复：改成 class + getter/setter（对齐 MemoryRecallProperties 风格 B）
教训：EmbeddingModelProperties 能用 record 是因为它没有嵌套 record；
      有嵌套块的配置类必须用 class
```

#### 坑 4：yaml 缩进（customer.kafka vs customer.memory.kafka）

```text
现象：Properties 绑定时 topic/dltTopic 仍然是 null
根因：kafka: 块缩进写成 2 空格，被解析成 customer.kafka（在 customer 下）
      而不是 customer.memory.kafka（在 memory 下）
修复：kafka: 改成 4 空格缩进，和 recall: 同级（都在 memory: 下）
教训：yaml 缩进错误不会报错，只会静默绑到错误的 prefix，最难排查
```

#### 坑 5：手写 Factory 漏配 bootstrap.servers

```text
现象：启动报 "No resolvable bootstrap urls given in bootstrap.servers"
根因：手写 ProducerFactory/ConsumerFactory 不像 Spring Boot 自动装配那样
      自动读 spring.kafka.bootstrap-servers，必须手动 put 到 config map
修复：两个 Factory 都加 @Value("${spring.kafka.bootstrap-servers}") 注入
教训：手写 Bean 的代价就是要自己补齐自动装配替你做的事
```

#### 坑 6：NewTopic Bean 没自动建 topic

```text
现象：Consumer "partitions assigned: []"，Polling Publisher 发送失败
根因：Spring Kafka 的 KafkaAdmin 需要被正确自动装配才会扫 NewTopic Bean 建表
      本项目手写 Factory 的配置方式下，KafkaAdmin 没生效
临时修复：手动 kafka-topics.sh --create 建了两个 topic
正式修复：已在 MemoryKafkaConfig 显式声明 KafkaAdmin Bean，让 NewTopic 自动生效
教训：手写 Kafka 配置链路时，KafkaAdmin 也是需要显式管理的 Bean
```

#### 最终成功的端到端证据

```text
23:22:30  Polling Publisher 投递：scanned=1, published=0, failed=1  ← topic 还没建
23:22:38  partitions assigned: [cs-memory-embedding-0]               ← 手动建 topic 后 rebalance
23:22:40  Consumer 收到 embedding 任务：outboxId=19, eventId=19
23:22:40  Polling Publisher 投递：scanned=1, published=1, failed=0   ← 重投成功
23:22:40  Consumer 处理成功：outboxId=19, eventId=19

DB 验证：
  outbox: outbox_status=DONE, kafka_published_at=2026-07-04 23:22:40
  event:  embedding_status=DONE
  embedding: memory_event_id=19, dim=4000  ← 向量真的落库了
```

### 5.2 全量单测（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" test -q -o
```

真实输出：

```text
[INFO] Tests run: 102, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

新增 6 个测试用例（Publisher 3 + Listener 3）全绿，原有 96 个测试不受影响。

### 5.3 治理接口验证（通过）

```powershell
curl "http://127.0.0.1:18081/api/v1/cs/memory/embedding-outbox?tenantId=1&limit=5&operatorId=100&operatorRole=COMPLIANCE&reason=e2e-check&requestId=REQ-E2E"
```

返回包含 `kafkaPublishedAt` 字段，治理面板能看到投递状态。

### 5.4 Kafka broker 验证（通过）

```text
docker exec ai-kafka kafka-topics.sh --bootstrap-server localhost:9092 --list
→ cs-memory-embedding
→ cs-memory-embedding-dlt
→ __consumer_offsets
```

---

## 6. 已知遗留问题（后续阶段处理）

| 问题 | 影响 | 建议处理 |
|---|---|---|
| NewTopic Bean 没自动建 topic | 已修复 | MemoryKafkaConfig 已显式声明 KafkaAdmin Bean |
| Polling Publisher 硬编码 tenantId=1 | 多租户场景只扫一个租户 | 阶段 L 改成遍历活跃租户 |
| DLT 消息不被消费（只读审计） | DLT topic 消息堆积 | 当前靠 kafka-ui 查看 + resetForReplay 重投，够用 |
| 未做 Kafka 指标导出 | 无 Micrometer 监控 | 留作后续可观测增强阶段 |
| spring-retry 的 ExponentialBackOffWithMaxRetries 语义 | 退避由 Kafka 层管，DB 层 retry_count 不再推进 | 这是设计意图（Kafka 接管重试），DB 字段保留作审计 |

---

## 7. ★ 一道面试常问八股文题目

### 题目

在 AI Agent 长期记忆系统里，如何保证"业务事件落库"和"Kafka 消息投递"的一致性？
事务性 Outbox 模式怎么落地？Polling Publisher 和 Debezium 各有什么取舍？

### 标准答案

```text
1. 问题本质
   Kafka 不是 XA 资源，kafkaTemplate.send 不在 DB 事务内。
   "先提交事务再发消息" → 提交成功但发送失败 = 消息丢失
   "先发消息再提交事务" → 发送成功但提交失败 = 消息误发（幻读）
   两者都有不一致窗口。

2. 事务性 Outbox 模式（业界标准解法）
   业务事务里同时写：业务表 + outbox 表（同一 DB 事务，原子落库）
   outbox 表 = "待发送事件的可靠镜像"
   异步组件扫 outbox 表，发送到 Kafka，成功后标记已发送

3. 两种 Outbox 投递实现
   a) Polling Publisher（本阶段用的）
      - 应用内 @Scheduled 周期扫 outbox 表
      - 优点：实现简单，无额外组件
      - 缺点：投递有延迟（一个周期）；多实例需条件 update 防重复
   b) Debezium / Kafka Connect JDBC Source
      - 用 CDC（Change Data Capture）监听 outbox 表的 WAL 日志
      - 优点：近实时；不污染应用代码
      - 缺点：引入 Debezium Connect 集群，运维复杂

4. 至少一次 vs 精确一次
   Polling Publisher 重试时可能重发同一条消息（至少一次语义）
   要达到精确一次，需要：
   - Producer: enable.idempotence=true（防重试重发）
   - Consumer: 业务幂等（本项目用 upsert ON CONFLICT DO UPDATE）
   两者配合 = "效果上的精确一次"

5. 消费端失败处理
   DefaultErrorHandler + 指数退避 + DLT（死信队列）
   重试耗尽 → 发 DLT → commit offset（避免毒丸阻塞 partition）
   DLT 消息等人工 replay（治理接口）
```

### 本项目如何体现

```text
事务性 Outbox：
  CustomerAgentEventMemoryService.insertEvent（@Transactional）
  → event insert + outbox enqueue 同事务

Polling Publisher：
  MemoryEmbeddingOutboxPublishScheduler（@Scheduled 10s）
  → MemoryEmbeddingOutboxPublishService.publishPending
  → kafkaTemplate.send + 同步等 ack
  → markPublished（条件 update WHERE kafka_published_at IS NULL）

幂等投递：
  Producer: enable.idempotence=true（MemoryKafkaConfig 强制）
  Consumer: upsertEmbedding ON CONFLICT DO UPDATE

消费重试 + DLT：
  DefaultErrorHandler + ExponentialBackOffWithMaxRetries（maxRetries=5）
  → 失败耗尽 → DeadLetterPublishingRecoverer 发 cs-memory-embedding-dlt
  → POST /embedding-outbox/dlt/replay 重投
```

### 加分点 / 深挖追问

```text
1. 为什么不用 spring-kafka 的 @RetryableTopic？
   @RetryableTopic 会为每个重试级别建独立 topic（retry-0/1/2...），
   topic 数量爆炸。DefaultErrorHandler + DLT 只需 1 个 DLT topic，更简洁。

2. Polling Publisher 多实例怎么防重复发送？
   findPendingUnpublished 不锁记录，多实例会扫到同一批。
   但 markPublished 用条件 update（WHERE kafka_published_at IS NULL），
   只有一个实例的 update 会成功（affectedRows=1），其他实例 affectedRows=0 跳过。
   即使重复发送，Producer 幂等 + Consumer 幂等也保证最终一致。

3. 为什么消息体只带指针（memoryEventId）不带数据（content）？
   解耦：Listener 永远从 DB 读权威版本，不会拿到过期 content
   瘦身：content 可能几 KB，消息体小则 Kafka 吞吐高
   安全：content 可能含 PII，不让它在 Kafka 多一份副本

4. spring-kafka 4 的 ExponentialBackOffWithMaxRetries 在哪个包？
   org.springframework.kafka.support（不是 spring-core，也不是 spring-retry）
   这是写代码最容易踩的坑——三个包名太像了
```

---

## 8. 阶段定位与价值复盘

阶段 K 在 Agent 开发里的定位：**把"记忆系统的可靠性地基"从单机版升级为企业级**。

```text
阶段 H（地基 1.0）：DB 表 + 手写 worker
  → 讲清了"为什么要解耦、状态机怎么设计、重试退避怎么做"
  → 局限：单机、无 DLT、手写状态机维护成本高

阶段 K（地基 2.0）：事务性 Outbox + Kafka + DLT
  → 讲清了"企业级怎么保证 DB 和消息一致性、怎么横向扩展、怎么处理死信"
  → 价值：能落地商用的投递链路
```

**面试价值**：阶段 H 让你能讲"为什么解耦 + Outbox 设计"，
阶段 K 让你能讲"事务性 Outbox + Polling Publisher + 至少一次/精确一次 + DLT"。
这两个加起来，是"做过生产级 Agent 记忆系统"的完整证据链。
