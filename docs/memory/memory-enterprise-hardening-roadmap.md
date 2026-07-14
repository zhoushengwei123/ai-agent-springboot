# 长期记忆企业级增强路线图

> 基于阶段 A-D 的现状评估：当前系统已经不是“聊天记录塞 prompt”的 demo，而是有会话槽位、事件型长期记忆、混合召回、主动遗忘的准企业级原型。下一步重点不是“再多记一点”，而是补齐可评测、可审计、可恢复、可控成本、可合规。

---

## 1. 总结论

推荐按下面顺序推进：

```text
阶段 E：召回日志与评测闭环      P0  已完成
阶段 F：治理 API 权限与操作审计  P0  已完成
阶段 G：PII 识别、脱敏与 expires_at P1  已完成
阶段 H：embedding Outbox 异步重试 P1  已完成（DB worker 版，已被阶段 K 升级）
阶段 K：Kafka 接管 embedding 投递链路 P1  已完成
阶段 I：finalScore 排序公式 + Eval Runner P1  已完成
阶段 J：自动化回归测试与数据集固化 P2  已完成
```

判断标准：

```text
能跑 = A-D 已经做到
能解释 = E 开始补齐
能合规 = F/G 补齐
能稳定扩容 = H/K/I/J 补齐
```

---

## 2. 阶段 E：召回日志与评测闭环（P0）

### 要解决的问题

阶段 C 的 trace 只能看到：

```text
召回 3 条相关事件
```

但生产排查需要知道：

```text
1. query 是什么？
2. 召回了哪几条 memory_event？
3. 每条 score / source / confidence / importance 是多少？
4. 最终注入 prompt 的 adoptedIds 是哪些？
5. 召回耗时多少？
```

### 本阶段落地

```text
1. 新增 cs_memory_recall_log 表
2. 新增 CsMemoryRecallLogEntity / Mapper
3. 新增 MemoryRecallLogService
4. MemoryLoad 调 searchRelatedEvents 后写召回日志
5. CustomerMemoryController 新增 recall-log 查询接口
```

### 交付价值

```text
1. 后续可按 adopted_ids 直接算 Recall@K / Precision@K
2. 可复盘“为什么这轮没有召回某条历史”
3. 可对比排序权重调整前后的召回结果
4. 给前端记忆调试面板提供数据源
```

---

## 3. 阶段 F：治理 API 权限与操作审计（P0）

### 当前缺口

阶段 D 的治理 API 已经能：

```text
list / archive / purge / delete
```

但当前 Controller 注释里已经明确写了：

```text
生产应再加操作人权限校验（本学习项目省略）
```

特别是：

```text
DELETE /api/v1/cs/memory/customers/{customerId}?tenantId=1
```

这是物理删除，企业级必须有权限与审计。

### 推荐实现

```text
1. 新增 cs_memory_governance_audit
2. 删除/归档/恢复接口增加 operatorId / reason / requestId
3. deleteCustomerMemories 增加 confirm=true 或 confirmationCode
4. 所有治理动作落审计：
   - actionType: LIST / ARCHIVE / DELETE / PURGE_HIGH_PII / RESTORE
   - operatorId
   - reason
   - affectedCount
   - requestJson
   - createdAt
5. Controller 层做最小权限校验占位：
   - operatorRole in ADMIN / SUPERVISOR / COMPLIANCE
```

### 面试表达

```text
“被遗忘权”不是一个 DELETE 接口就完事，企业里必须能证明是谁、为什么、何时删了哪些记忆。
```

---

## 4. 阶段 G：PII 识别、脱敏与 expires_at（P1）

### 当前缺口

阶段 D 已经有：

```text
purgeExpiredHighPii()
```

但阶段 B/C 写入时全部：

```java
entity.setPiiLevel("LOW");
```

也就是说 HIGH PII 清理能力是“架子就位”，还没有真实 PII 进入和治理。

### 推荐实现

```text
1. 新增 MemoryPiiSanitizer
2. 写入长期事件前扫描 content / contentJson
3. 识别手机号、身份证、银行卡、详细地址
4. content 存脱敏文本
5. content_json 中敏感字段只存 masked/hash，不存明文
6. pii_level 按命中结果写 LOW / MEDIUM / HIGH
7. HIGH PII 强制写 expires_at
8. purgeExpiredHighPii 做端到端验收
```

### 边界

```text
订单号、售后单号：一般 LOW/MEDIUM，可保存
手机号、身份证、银行卡、详细地址：HIGH，必须脱敏或不入长期记忆
```

---

## 5. 阶段 H：embedding Outbox 异步重试（P1）

> 状态：已完成。阶段 H 是第一版 DB outbox + 手写 worker，解决“业务事件落库”和“embedding 生成”解耦问题。
> 阶段 K 已在此基础上升级为 Kafka 投递链路，阶段 H 的 `processDue` 保留为双轨对照和应急补偿入口。

### 当前缺口

阶段 C 现在是同步生成 embedding：

```text
insert event -> embedForStorage -> upsert embedding -> update embedding_status
```

学习阶段可接受，生产里风险是：

```text
1. embedding 服务慢会拖长写事件耗时
2. embedding 服务失败只能标 FAILED，没有统一重试队列
3. 大批量补向量不方便
```

### 推荐实现

```text
1. 新增 cs_memory_embedding_outbox
2. insertEvent 只写 event + outbox(PENDING)
3. 新增 MemoryEmbeddingWorker 手动 API / 后续定时任务
4. worker 拉 PENDING / RETRYABLE，生成 embedding
5. 成功：embedding_status=DONE，outbox=DONE
6. 失败：retry_count+1，next_retry_at 指数退避
7. 超过阈值：FAILED，保留 error_message
```

### 面试表达

```text
同步 embedding 是第一版最简单闭环；生产级要把“业务事件落库”和“向量索引构建”解耦，用 Outbox 保证可重试、可补偿。
```

---

## 5.1 阶段 K：Kafka 接管 embedding 投递链路（P1）

### 要解决的问题

阶段 H 的 DB worker 已经能重试，但仍有几个生产化短板：

```text
1. 重试、退避、毒丸消息处理都在业务代码里手写，逻辑容易膨胀
2. 多实例扩容时，DB 轮询竞争和锁策略会变复杂
3. 失败消息缺少标准死信队列，排查和 replay 不够直观
4. 换环境部署时需要保证 topic 自动创建，不能依赖人工 kafka-topics 命令
```

### 本阶段落地

```text
1. 引入 spring-kafka 4.0.0 与 Kafka 4.1.1 本地 docker-compose
2. 保留阶段 H outbox 表，新增 kafka_published_at 表示“已投递到 Kafka”
3. 新增 Polling Publisher：扫描 PENDING + kafka_published_at IS NULL，发送 Kafka 后标记已投递
4. 新增 @KafkaListener：消费任务，生成 embedding，upsert 向量表，推进 outbox/event DONE
5. 使用 DefaultErrorHandler + ExponentialBackOffWithMaxRetries + DLT 接管消费重试
6. 新增 /embedding-outbox/dlt/replay，把 FAILED 任务重置为可重投
7. 显式声明 KafkaAdmin Bean，让 NewTopic 在新环境自动创建主 topic 与 DLT topic
```

### 当前链路

```text
业务写入事件
  -> 同事务写 cs_memory_embedding_outbox(PENDING)
  -> Polling Publisher 周期扫描未投递任务
  -> Kafka topic: cs-memory-embedding
  -> @KafkaListener 生成向量并落库
  -> 成功：outbox DONE + event embedding_status DONE
  -> 失败：Kafka 重试耗尽后进入 cs-memory-embedding-dlt
  -> 人工 POST /embedding-outbox/dlt/replay 重投
```

### 交付价值

```text
1. 业务事务只依赖数据库，不被 embedding 服务和 Kafka 可用性直接拖垮
2. 消费失败由 Kafka 标准重试与 DLT 管理，业务代码更聚焦
3. Kafka topic 配置随代码启动自动创建，换环境部署不再需要手工建 topic
4. 阶段 H 手写 worker 保留，面试时能讲清 DB worker 与 Kafka worker 的演进取舍
```

### 面试表达

```text
阶段 H 解决的是“先解耦”；阶段 K 解决的是“解耦后如何稳定扩容”。
我没有在业务事务里直接发 Kafka，而是用事务性 Outbox + Polling Publisher，避免 DB 提交成功但消息丢失；
消费侧用 Kafka 的 DefaultErrorHandler 和 DLT 接管重试，把毒丸消息隔离出来，保证 partition 不被一直卡死。
```

---

## 6. 阶段 I：finalScore 排序公式 + Eval Runner（P1）

### 当前缺口

阶段 C 第一版排序是：

```text
vector score = 1 - cosine_distance
sql score    = recency 0.5 上限
merge        = 去重 + score desc
```

这能跑，但还不是可调优的生产排序。

### 推荐公式

```text
finalScore =
  semanticScore * 0.45
+ importance    * 0.25
+ recencyScore  * 0.15
+ sourceTrust   * 0.15
```

### 推荐 Eval Runner

```text
1. 新增 memory_eval_dataset / memory_eval_item 或复用现有 evaluation 表
2. 每条 item 标注：
   - queryText
   - customerId
   - expectedMemoryEventIds
3. 调 searchRelatedEvents
4. 计算：
   - Recall@K
   - Precision@K
   - MRR
   - NDCG
5. 保存 run 结果，支持调参前后对比
```

---

## 7. 阶段 J：自动化回归测试与数据集固化（P2） 已完成

### 当前缺口

阶段 A-D 主要靠真实 curl + DB 核对验收，学习效果很好，但企业回归还需要自动化覆盖。

### 推荐测试

```text
1. CustomerAgentEventMemoryService：
   - ORDER_QUERIED 不向量化
   - RETURN_ELIGIBILITY_CHECKED 向量化
   - 写入失败不抛出

2. MemoryGovernanceService：
   - archiveOldMemories 排除近期访问事件
   - deleteCustomerMemories 只删当前 tenant/customer
   - purgeExpiredHighPii 只删过期 HIGH

3. MemoryRecallLogService：
   - candidates_json 正确序列化
   - adopted_ids 正确提取
   - 日志写失败不影响主链路
```

---

## 8. 最终成熟度标准

完成 E-J 后，长期记忆可以这样描述：

```text
本项目没有把聊天记录直接向量化，而是采用事件型长期记忆：
写入侧只沉淀可验证业务事件；
读取侧用向量 + SQL 混合召回；
召回过程全量落日志，可评测、可复盘；
治理侧支持归档、物理删除、PII 过期清理和操作审计；
embedding 构建通过事务性 Outbox + Kafka + DLT 异步处理，保证主链路稳定且便于扩容排障。
```
