# 阶段 K 状态快照：引入 Kafka 接管 embedding 投递链路

> 本文档是**当前进度状态快照**,不是完整阶段总结。
> 完整阶段总结(含设计取舍 + 八股文)见 `stage-cs-memory-k-summary.md`。
> 截止时间:2026-07-04。
>
> 一句话结论:**核心代码 + 测试 + 端到端验证已全部完成并跑通；工程化遗留的 Kafka topic 自动创建问题已修复，AGENTS.md 要求的代码阅读指南已补齐。**

---

## 一、已完成清单

### 1.1 代码(13 个文件,编译通过)

| 类别 | 文件 | 状态 |
|---|---|---|
| 依赖 | `pom.xml` | ✅ 加 spring-kafka 4.0.0 + spring-kafka-test |
| 基础设施 | `docker/docker-compose-kafka.yml` | ✅ KRaft 单节点 Kafka 4.1.1 + kafka-ui |
| 基础设施 | `lombok.config` | ✅ copyableAnnotations 让 @Qualifier 生效 |
| 配置 | `application.yml` | ✅ spring.kafka.* + customer.memory.kafka.* |
| 配置 | `config/MemoryKafkaProperties.java` | ✅ 新增 |
| 配置 | `config/MemoryKafkaConfig.java` | ✅ 新增(Producer/Consumer/ListenerFactory/ErrorHandler/DLT/Topic) |
| Schema | `docs/sql/customer-service-schema.sql` | ✅ 加 kafka_published_at 列 + 索引 + 注释 |
| Schema | 本地 PG DDL | ✅ ALTER TABLE 已执行 |
| DTO | `messaging/dto/MemoryEmbeddingTaskPayload.java` | ✅ 新增 |
| Entity | `CsMemoryEmbeddingOutboxEntity.java` | ✅ 加 kafkaPublishedAt 字段 |
| Service | `MemoryEmbeddingOutboxService.java` | ✅ 加 5 个 Kafka 方法,废弃 processDue(双轨保留) |
| Service | `CustomerAgentEventMemoryService.java` | ✅ 4 个写入方法加 @Transactional |
| Messaging | `MemoryEmbeddingOutboxPublishService.java` | ✅ 新增 Polling Publisher 核心 |
| Messaging | `MemoryEmbeddingOutboxPublishScheduler.java` | ✅ 新增 @Scheduled 触发 |
| Messaging | `MemoryEmbeddingKafkaListener.java` | ✅ 新增 @KafkaListener 消费 |
| Service | `MemoryGovernanceAuditService.java` | ✅ 加 3 个治理常量 |
| Controller | `CustomerMemoryController.java` | ✅ /run 改语义,新增 /dlt/replay |
| 启动类 | `AiAgentApplication.java` | ✅ 加 @EnableScheduling |
| 测试 | `MemoryEmbeddingOutboxPublishServiceTest.java` | ✅ 新增(3 用例) |
| 测试 | `MemoryEmbeddingKafkaListenerTest.java` | ✅ 新增(3 用例) |

### 1.2 验证结果(均通过)

| 验证项 | 命令 | 结果 |
|---|---|---|
| 依赖版本 | `mvn dependency:tree` | ✅ spring-kafka:4.0.0 + kafka-clients:4.1.1 |
| 全量单测 | `mvn test -q -o` | ✅ **102 passed, 0 failed, 0 skipped** |
| Kafka broker | `docker compose up` | ✅ ai-kafka healthy + ai-kafka-ui up |
| DB DDL | `psql \d cs_memory_embedding_outbox` | ✅ kafka_published_at 列 + idx_publish 索引 |
| **端到端链路** | 插 PENDING outbox → 启动应用 → 等周期 | ✅ **outbox=DONE, embedding 4000维落库, event=DONE** |
| 治理接口 | `GET /embedding-outbox` | ✅ 返回含 kafkaPublishedAt 字段 |

端到端真实日志证据:

```text
23:22:38  partitions assigned: [cs-memory-embedding-0]
23:22:40  Consumer 收到 embedding 任务：outboxId=19, eventId=19
23:22:40  Polling Publisher 投递：scanned=1, published=1, failed=0
23:22:40  Consumer 处理成功：outboxId=19, eventId=19
```

---

## 二、收尾完成清单

### 2.1 ★ 工程化遗留修复

| 问题 | 影响 | 严重度 | 修复难度 |
|---|---|---|---|
| **NewTopic Bean 没自动建 topic** | 换新环境(新 broker / 新数据库)时,topic 不会自动创建,应用启动后 Consumer 分配到 0 partition,Publisher 发送全部失败。 | ✅ 已修复 | `MemoryKafkaConfig` 显式声明 `KafkaAdmin` |

**根因**:Spring Kafka 的 `KafkaAdmin` 负责扫描 `NewTopic` Bean 自动建表。本项目手写 ProducerFactory/ConsumerFactory/ListenerContainerFactory 后,Spring Boot 自动装配的默认 KafkaAdmin 没有被创建,所以 NewTopic Bean 失效。

**修复结果**:已在 `MemoryKafkaConfig` 显式声明 `KafkaAdmin` Bean,传入 `spring.kafka.bootstrap-servers`。这样 `NewTopic` Bean 会被它扫描并自动建表。

### 2.2 AGENTS.md 三件套补齐

AGENTS.md 要求每个阶段交付"三件套"。当前阶段 K 已补齐阅读指南，并更新路线图:

| 文档 | 状态 | 说明 |
|---|---|---|
| 阶段总结文档 `stage-cs-memory-k-summary.md` | ✅ 已完成(含踩坑 + 八股文) | — |
| 状态快照(本文档) | ✅ 已完成 | 你现在读的这份 |
| **代码阅读指南 `docs/study-notes/stage-cs-memory-k-code-reading-guide.md`** | ✅ **已完成** | 对齐 stage-h 格式,逐文件精读 |
| **更新 roadmap `memory-enterprise-hardening-roadmap.md`** | ✅ **已完成** | 标记阶段 H 已升级,插入阶段 K 定义 |

### 2.3 已知功能限制(设计内,非 bug)

这些是本阶段明确排除的范围(总结文档第 6 节有详细说明):

| 限制 | 当前行为 | 后续阶段处理 |
|---|---|---|
| Polling Publisher 硬编码 tenantId=1 | 只扫租户 1 | 阶段 L 改成遍历活跃租户 |
| DLT 消息不被消费 | DLT topic 消息堆积(靠 kafka-ui 查看 + resetForReplay 重投) | 当前够用 |
| 无 Kafka 指标导出(Micrometer) | 无监控 | 留作可观测增强阶段 |
| DB 层 retry_count 不再推进 | 重试由 Kafka 层(DefaultErrorHandler)管 | 设计意图,字段保留作审计 |

---

## 三、风险与注意事项

### 3.1 git 状态(未提交)

所有改动都在工作区,**尚未 git commit**。改动文件较多(20 个),建议分批提交:

```text
建议提交粒度:
  commit 1: pom.xml + docker-compose + application.yml + lombok.config + schema.sql(基础设施)
  commit 2: MemoryKafkaProperties + MemoryKafkaConfig + dto(Kafka 配置层)
  commit 3: OutboxService + Entity + EventMemoryService(业务改造)
  commit 4: PublishService + Scheduler + Listener(投递链路)
  commit 5: Controller + AuditService + AiAgentApplication(接口与启动)
  commit 6: 测试 + 文档
```

### 3.2 docker 容器仍在运行

```text
ai-kafka       Up (healthy)    ← 验证用的 broker,未停
ai-kafka-ui    Up              ← 治理面板,未停
ai-pgvector    Up              ← PostgreSQL(原本就在)
ai-elasticsearch Up            ← ES(原本就在)
```

应用(18081 端口)已在验证后 taskkill 停止,无残留进程。

### 3.3 数据库测试数据已清理

端到端验证用的 outbox id=19、对应 embedding 行、event 状态都已在验证后清理(DELETE + UPDATE)。当前 outbox 表干净。

---

## 四、下一步建议(按优先级)

| 优先级 | 任务 | 工作量 |
|---|---|---|
| ✅ 完成 | 修复 NewTopic 自动建表(声明 KafkaAdmin Bean) | 已完成 |
| ✅ 完成 | 补代码阅读指南 `stage-cs-memory-k-code-reading-guide.md` | 已完成 |
| ✅ 完成 | 更新 roadmap(标记 H 升级 + 插入 K 定义) | 已完成 |
| 🟢 P2 | git 分批提交 | 10 分钟 |
| 🟢 P2 | 停掉 ai-kafka / ai-kafka-ui 容器(若暂不用) | 1 条命令 |

---

## 五、一句话总结

**阶段 K 的核心目标——"把 embedding 投递链路从 DB 轮询升级为企业级 Kafka 链路"——已经实现并端到端验证通过。** 本次已完成工程化收尾：修复 Kafka topic 自动创建问题，并补齐代码阅读指南与路线图更新。
