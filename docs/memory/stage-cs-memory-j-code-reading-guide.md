# 客服 Agent 长期记忆自动化回归测试代码阅读指南(阶段 J)

> 配套总结文档:`stage-cs-memory-j-summary.md`
> 阅读对象:熟悉 Spring/JUnit/Mockito，但第一次系统阅读本项目长期记忆回归测试的人

---

## 1. 阅读前整体认知

### 1.1 阶段 J 的代码有几条线

```text
【I 阶段补丁线】
MemoryEvalService.runEvaluation
  -> selectById(datasetId)
  -> 校验 dataset.tenantId == tenantId
  -> 不通过立即抛异常，不查 item，不写 run

【事件写入回归线】
CustomerAgentEventMemoryServiceTest
  -> recordOrderQueried
  -> recordReturnEligibilityChecked
  -> 验证 embedding_status / outbox / 异常吞掉

【治理回归线】
MemoryGovernanceServiceTest
  -> archiveOldMemories
  -> deleteCustomerMemories
  -> purgeExpiredHighPii
  -> 验证 wrapper SQL 关键列

【召回日志回归线】
MemoryRecallLogServiceTest
  -> recordMemoryLoadRecall
  -> 验证 candidates_json / adopted_ids / 写失败降级
```

### 1.2 本阶段为什么都是测试代码

阶段 J 的目标不是新增生产能力，而是把已有生产能力固化成回归护栏。

```text
生产代码:只补 I 阶段发现的 tenant 校验
测试代码:新增 8 个 J 阶段 case + 1 个 I 补丁 case
文档:解释这些 case 为什么是长期记忆系统的企业级护栏
```

---

## 2. 基础知识

### 知识点 1:Mockito 单测在这里测什么

Mockito 不启动 Spring 容器，不连数据库。它通过 mock mapper/service，验证当前 service 会不会按预期调用依赖。

适合测:

```text
1. 某个分支是否调用 outboxService.enqueue
2. Mapper insert/delete/selectList 是否被调用
3. 传给 mapper 的 Entity 字段是否正确
4. 底层抛异常时，service 是否吞掉异常
```

不适合测:

```text
1. PostgreSQL JSONB/BIGINT[] 是否真的能落库
2. FK ON DELETE CASCADE 是否真的生效
3. HNSW/pgvector SQL 是否真的使用索引
```

这些后续应交给 Testcontainers 集成测试。

### 知识点 2:为什么要初始化 MyBatis-Plus TableInfo

`LambdaQueryWrapper` 里写的是:

```java
.eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
```

运行时 MyBatis-Plus 要把 `getTenantId` 解析成数据库列 `tenant_id`。Spring 容器里 Mapper 初始化时会做这件事；
纯 Mockito 单测没有 Mapper 初始化，所以阶段 J 测试手动执行:

```java
TableInfoHelper.initTableInfo(
        new MapperBuilderAssistant(new MybatisConfiguration(), ""),
        CsCustomerMemoryEventEntity.class);
```

否则调用 `wrapper.getSqlSegment()` 会报:

```text
can not find lambda cache for this entity
```

---

## 3. 按执行顺序逐文件精读

## 文件 1:`MemoryEvalService`

### 文件位置

`src/main/java/com/example/aiagent/customer/memory/eval/service/MemoryEvalService.java`

### 关键代码块

```java
CsMemoryEvalDatasetEntity dataset = datasetMapper.selectById(datasetId);
if (dataset == null) {
    throw new IllegalArgumentException("数据集不存在：datasetId=" + datasetId);
}
if (!Objects.equals(dataset.getTenantId(), tenantId)) {
    throw new IllegalArgumentException("数据集不属于当前租户：tenantId=" + tenantId + ", datasetId=" + datasetId);
}
```

### 逐块讲解

第一块 `selectById(datasetId)` 是阶段 I 原有逻辑，用主键加载评测数据集。

第二块 `dataset == null` 处理不存在的数据集，这是普通参数校验。

第三块是本次复核补丁。为什么要放在 service 层，而不是只放 Controller:

```text
1. Controller 不是唯一调用方，后续可能有定时任务/批处理直接调 service
2. tenantId 是多租户边界，必须在最靠近业务数据读取的位置校验
3. 不通过时立即抛异常，避免继续查 item 或写 run
```

### 和其它文件的关系

`MemoryEvalServiceTest.runEvaluation_rejectsDatasetFromOtherTenant` 专门覆盖这个补丁。

---

## 文件 2:`MemoryEvalServiceTest`

### 文件位置

`src/test/java/com/example/aiagent/customer/memory/eval/service/MemoryEvalServiceTest.java`

### 关键代码块

```java
CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
dataset.setId(50L);
dataset.setTenantId(2L);
when(datasetMapper.selectById(50L)).thenReturn(dataset);

assertThatThrownBy(() -> service.runEvaluation(1L, 50L, 5, "tenant-guard-test"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("数据集不属于当前租户");

verifyNoInteractions(itemMapper);
verifyNoInteractions(runMapper);
```

### 逐块讲解

第一块构造“dataset 存在，但属于其它租户”的场景。

第二块断言 service 抛出明确异常。这里不是为了追求异常类型多复杂，而是为了让调用方能快速知道问题是“租户归属不对”。

第三块验证没有继续查 item、没有写 run。这个断言很关键:

```text
如果只是抛异常，但前面已经查了 item 或插了 run，仍可能留下越权痕迹或脏数据。
```

---

## 文件 3:`CustomerAgentEventMemoryServiceTest`

### 文件位置

`src/test/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryServiceTest.java`

### 关键代码块 1:测试准备

```java
MemoryRecallProperties recallProperties = new MemoryRecallProperties();

when(piiSanitizer.sanitize(any(), any(), any()))
        .thenAnswer(invocation -> new MemoryPiiSanitizer.SanitizedMemory(
                invocation.getArgument(0),
                invocation.getArgument(1),
                MemoryPiiSanitizer.PII_LOW,
                null,
                List.of()
        ));

doAnswer(invocation -> {
    CsCustomerMemoryEventEntity entity = invocation.getArgument(0);
    entity.setId(9001L);
    return 1;
}).when(eventMapper).insert(any(CsCustomerMemoryEventEntity.class));
```

### 逐块讲解

`new MemoryRecallProperties()` 使用真实默认值，目的是锁住默认 `embeddingThreshold=0.4`。

`piiSanitizer.sanitize` 这里被 mock，是因为本测试不关心 PII 正则，只关心事件写入协议。

`eventMapper.insert` 手动回填 `id=9001L`，模拟 MyBatis 插入后主键回填。Outbox 投递需要 `memoryEventId`，
如果不回填 id，测试会误伤业务逻辑。

### 关键代码块 2:ORDER_QUERIED 不向量化

```java
service.recordOrderQueried(1L, 4996L, 100L, 200L, "RO-000010", "查询订单详情");

verify(eventMapper).insert(captor.capture());
assertThat(inserted.getEventType()).isEqualTo("ORDER_QUERIED");
assertThat(inserted.getImportance()).isEqualByComparingTo(new BigDecimal("0.3000"));
assertThat(inserted.getEmbeddingStatus()).isNull();
verify(outboxService, never()).enqueue(any(), any(), any(), any());
```

### 逐块讲解

`ORDER_QUERIED` 是低价值高频事件，importance=0.3，低于默认阈值 0.4。

所以它应该:

```text
1. 落 cs_customer_memory_event，方便 SQL 最近事件兜底召回
2. 不投递 embedding outbox，避免向量库被“查过某订单”类噪声污染
```

### 关键代码块 3:RETURN_ELIGIBILITY_CHECKED 向量化

```java
when(outboxService.enqueue(eq(1L), eq(9001L), any(), any())).thenReturn(true);

service.recordReturnEligibilityChecked(...);

assertThat(inserted.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_PENDING);
verify(outboxService).enqueue(eq(1L), eq(9001L), any(), any(LocalDateTime.class));
```

### 逐块讲解

`RETURN_ELIGIBILITY_CHECKED` importance=0.4，刚好达到阈值，所以必须进入 outbox。

这里验证两个协议:

```text
1. event.embedding_status 先写 PENDING
2. outboxService.enqueue 被调用，且 memoryEventId 是插入后的 id
```

---

## 文件 4:`MemoryGovernanceServiceTest`

### 文件位置

`src/test/java/com/example/aiagent/customer/memory/service/MemoryGovernanceServiceTest.java`

### 关键代码块 1:初始化 TableInfo

```java
TableInfoHelper.initTableInfo(
        new MapperBuilderAssistant(new MybatisConfiguration(), ""),
        CsCustomerMemoryEventEntity.class);
```

### 逐块讲解

这个初始化只为测试服务，让 `LambdaQueryWrapper.getSqlSegment()` 能解析列名。

### 关键代码块 2:deleteCustomerMemories 范围断言

```java
service.deleteCustomerMemories(1L, 4996L);

verify(eventMapper).delete(queryCaptor.capture());
assertThat(queryCaptor.getValue().getSqlSegment())
        .contains("tenant_id")
        .contains("customer_id");
```

### 逐块讲解

`deleteCustomerMemories` 是物理删除，风险最高。测试不只断言返回 count，而是确认 SQL 条件里有:

```text
tenant_id   -> 防止跨租户删除
customer_id -> 防止删掉同租户其它客户
```

---

## 文件 5:`MemoryRecallLogServiceTest`

### 文件位置

`src/test/java/com/example/aiagent/customer/memory/service/MemoryRecallLogServiceTest.java`

### 关键代码块 1:candidates_json + adopted_ids

```java
List<Map<String, Object>> memories = List.of(
        memory(201L, "RETURN_ELIGIBILITY_CHECKED", 0.91),
        memory("202", "BUSINESS_ACTION_EXECUTED", 0.88)
);

service.recordMemoryLoadRecall(..., memories, 42);

assertThat(inserted.getAdoptedIds()).containsExactly(201L, 202L);
JsonNode candidates = objectMapper.readTree(inserted.getCandidatesJson());
assertThat(candidates).hasSize(2);
assertThat(candidates.get(0).get("finalScore").asDouble()).isEqualTo(0.91);
```

### 逐块讲解

第一条 eventId 是 Long，第二条 eventId 是 String。这样能覆盖 `extractEventIds` 的兼容逻辑:

```text
Number -> longValue()
String -> Long.parseLong()
```

`candidates_json` 里保留 `finalScore`，说明阶段 I 的排序解释数据没有被日志层丢掉。

### 关键代码块 2:日志写失败不抛出

```java
doThrow(new RuntimeException("log table unavailable"))
        .when(recallLogMapper).insert(any(CsMemoryRecallLogEntity.class));

service.recordMemoryLoadRecall(...);
```

### 逐块讲解

召回日志是旁路观测数据，失败不能影响用户对话。这个 case 没有显式 `assertDoesNotThrow`，
因为只要方法抛异常，JUnit 就会失败。

---

## 4. 阶段总流程图

```text
阶段 J 自动化回归
|
|-- I 阶段复核
|   |-- MemoryEvalService.runEvaluation
|   |-- dataset tenant 校验
|   `-- MemoryEvalServiceTest tenant guard
|
|-- 写入侧回归
|   |-- ORDER_QUERIED -> insert event -> no outbox
|   |-- RETURN_ELIGIBILITY_CHECKED -> insert event -> outbox enqueue
|   `-- insert throws -> public method catch warn
|
|-- 治理侧回归
|   |-- archiveOldMemories -> tenant/importance/archive/access 条件
|   |-- deleteCustomerMemories -> tenant/customer 条件
|   `-- purgeExpiredHighPii -> tenant/pii/expires 条件
|
`-- 观测侧回归
    |-- relatedMemories -> candidates_json
    |-- relatedMemories.eventId -> adopted_ids
    `-- insert log throws -> catch warn
```

---

## 5. 阅读完成自测题(带答案)

### 题 1:为什么 ORDER_QUERIED 不应该投递 embedding outbox?

答:因为它是低价值高频事件，importance=0.3，低于默认阈值 0.4。保留在事件表可用于 SQL 最近事件兜底，但不进入向量索引，避免污染语义召回。

### 题 2:RETURN_ELIGIBILITY_CHECKED 为什么刚好要向量化?

答:它 importance=0.4，达到默认 embeddingThreshold=0.4，属于售后资格判断类关键事件，后续用户用模糊表达追问时需要向量召回。

### 题 3:为什么 EventMemoryService 写入失败要吞异常?

答:长期记忆写入是旁路能力，主链路是业务动作/工具调用/用户回答。旁路失败最多丢一条记忆，不应该让用户请求失败。

### 题 4:治理测试为什么重点看 tenant_id/customer_id?

答:治理操作涉及归档和物理删除，最大风险是越权影响其它租户或客户。tenant_id/customer_id 是多租户硬隔离边界。

### 题 5:为什么 RecallLogService 要保存 adopted_ids?

答:adopted_ids 是最终注入 prompt 的 memory_event_id 数组，后续 Eval 可以直接和 expected_event_ids 比较，计算 Recall@K、Precision@K、MRR、NDCG。

### 题 6:为什么 I 阶段 Eval Runner 要校验 dataset.tenantId?

答:datasetId 是全局主键，不能只凭 ID 读取。必须确认它属于当前 tenant，避免跨租户触发评测、查看结果或留下错误 run。

### 题 7:为什么纯 Mockito 测试里要手动初始化 TableInfoHelper?

答:因为 `LambdaQueryWrapper` 需要 MyBatis-Plus 的实体列缓存把 getter 解析成列名。Spring 容器会自动初始化，纯 Mockito 不会，所以测试要手动初始化。

### 题 8:阶段 J 还缺什么测试?

答:还缺数据库集成测试，例如 JSONB/BIGINT[] 真正落库、FK CASCADE 删除、Outbox 表唯一约束、pgvector 查询等。这些适合后续用 Testcontainers 补。
