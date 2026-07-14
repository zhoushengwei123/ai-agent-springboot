# 阶段 G 总结：PII 识别、脱敏与 expires_at

> 对应增强路线：`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 G  
> 目标：把 HIGH PII 从“字段预留”升级为“写入前识别脱敏 + 到期物理清理”的闭环

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 阅读阶段 G 路线图和长期记忆写入链路
2. 新增 MemoryPiiSanitizer：
   - 识别手机号、身份证、银行卡、详细地址
   - content 写 masked 文本
   - contentJson 敏感值只保留 masked/hash/piiTypes
   - 命中 HIGH PII 时写 expiresAt = now + 30 天
3. 改造 CustomerAgentEventMemoryService.insertEvent：
   - 所有长期事件写入前统一调用 MemoryPiiSanitizer
   - embedding 使用脱敏后的 content
   - piiLevel/expiresAt 由脱敏结果写入
4. 改造 MemoryGovernanceService：
   - purgeExpiredHighPii 注释从“架子就位”更新为真实闭环
   - listCustomerMemories 返回 expiresAt，方便治理面板验收
5. 更新 CsCustomerMemoryEventEntity 注释，明确阶段 G PII 约定
6. 更新 customer-service-schema.sql：
   - pii_level/expires_at 注释更新
   - 新增 idx_cs_mem_event_tenant_pii_expires 局部索引
7. 新增 MemoryPiiSanitizerTest：
   - HIGH PII 脱敏与 expiresAt
   - 订单号/工单号不误判
8. 本地 PostgreSQL 同步索引，并通过接口验收 purgeExpiredHighPii
9. 更新路线图：阶段 G 已完成，阶段 H 为下一阶段
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 D 已经有治理方法：

```java
purgeExpiredHighPii()
```

但阶段 B/C 的长期事件写入一直是：

```java
entity.setPiiLevel("LOW");
```

这意味着 HIGH PII 清理只是“空壳”：

```text
1. 没有任何写入路径会把 pii_level 标成 HIGH
2. expires_at 没有真实值
3. purgeExpiredHighPii 永远只能删 0 条
4. 手机号/身份证/银行卡/地址一旦进入 content，就会被写进 DB 和 embedding
```

长期记忆比普通日志更敏感，因为它会被未来对话反复召回。生产上不能允许高敏明文进入长期记忆库。

本阶段解决的是：

```text
写入前阻断明文 PII -> 入库只留 masked/hash -> HIGH PII 到期可物理清理。
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么在写入前脱敏，而不是落库后清洗

如果先落库后清洗，会出现三个问题：

```text
1. 明文已经进过数据库，存在审计和备份风险
2. 明文可能已经进入 embedding，后续无法从向量里精确删除语义痕迹
3. 召回链路可能在清洗前把明文注入 prompt
```

所以本阶段在 `insertEvent()` 里先调用：

```java
memoryPiiSanitizer.sanitize(...)
```

再执行：

```java
eventMapper.insert(entity)
memoryEmbeddingOutboxService.enqueue(...)
// Stage H 后由 worker 使用 sanitizedMemory.content() 生成 embedding
```

### 3.2 为什么单独新增 MemoryPiiSanitizer

PII 规则会持续扩展，不能散落在四个写入点里。

统一服务的好处：

```text
1. 所有长期记忆写入点行为一致
2. 单测可以只测 PII 规则，不需要启动 Spring
3. 后续替换成 DLP/NER 服务时，只改一个类
```

### 3.3 为什么 content 只存 masked，contentJson 存 masked/hash

`content` 是给召回 prompt 和人读的自然语言，重点是不能泄露明文，所以存：

```text
138****5678
[地址已脱敏]
```

`contentJson` 是结构化审计数据，需要支持后续去重、合规证明和排查，所以敏感字段存：

```json
{
  "masked": "138****5678",
  "sha256": "...",
  "piiTypes": ["PHONE"]
}
```

hash 可以证明“同一个敏感值曾出现过”，但不暴露原文。

### 3.4 为什么 HIGH PII 保留 30 天

第一版用 30 天作为保守默认：

```text
1. 足够短期客服追溯
2. 能让 expires_at + purgeExpiredHighPii 端到端跑通
3. 后续可配置化，按租户/法规地区/PII 类型区分
```

### 3.5 为什么订单号、工单号不标 HIGH

路线图边界已经明确：

```text
订单号、售后单号：一般 LOW/MEDIUM，可保存
手机号、身份证、银行卡、详细地址：HIGH，必须脱敏或不入长期记忆
```

本阶段单测明确覆盖：

```text
RO-000001
TK-20260704-001
```

不会被误判为 HIGH。

### 3.6 为什么给 purge 建局部索引

清理 SQL 的核心条件是：

```sql
tenant_id = ?
AND pii_level = 'HIGH'
AND expires_at IS NOT NULL
AND expires_at < now()
```

所以新增：

```sql
CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_pii_expires
ON cs_customer_memory_event(tenant_id, pii_level, expires_at)
WHERE expires_at IS NOT NULL;
```

局部索引只覆盖有过期时间的记录，体积比全量索引小。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryPiiSanitizer.java` | 新增 | 长期记忆写入前识别并脱敏手机号、身份证、银行卡、地址 |
| `src/main/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | insertEvent 接入脱敏结果，写 piiLevel/expiresAt，embedding 使用脱敏 content |
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceService.java` | 修改 | 更新 HIGH PII 清理语义，治理列表返回 expiresAt |
| `src/main/java/com/example/aiagent/customer/memory/entity/CsCustomerMemoryEventEntity.java` | 修改 | 补充阶段 G 的 PII 字段注释 |
| `docs/sql/customer-service-schema.sql` | 修改 | 更新 pii_level/expires_at 注释，新增 HIGH PII 清理索引 |
| `src/test/java/com/example/aiagent/customer/memory/service/MemoryPiiSanitizerTest.java` | 新增 | 覆盖高敏脱敏、expiresAt、业务编号不误判 |
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 修改 | 标记阶段 G 完成，阶段 H 为下一阶段 |
| `docs/memory/stage-cs-memory-g-summary.md` | 新增 | 本阶段总结 |
| `docs/memory/stage-cs-memory-g-code-reading-guide.md` | 新增 | 本阶段代码阅读指南 |

---

## 5. 验收结果

### 5.1 PII 单测（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" "-Dtest=MemoryPiiSanitizerTest" test -q -o
```

真实输出：

```text
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Exit code: 0
```

覆盖点：

```text
1. content 里的手机号/地址被替换
2. contentJson 里的 phone/idCard/bankCardNo/shippingAddress 不保留明文
3. piiLevel=HIGH
4. expiresAt=now+30 days
5. orderNo/ticketNo 保持 LOW，不误判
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
WARN com.example.aiagent.agent.tool.DefaultToolGateway -- ToolGateway 策略拒绝 toolName=someTool, reason=权限不足
INFO com.example.aiagent.tool.KnowledgeQueryTool -- 知识库查询 query='年假', topK=3
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Exit code: 0
```

Mockito/ByteBuddy 动态 agent 警告是测试依赖提示，不是失败。

### 5.4 数据库索引验证（通过）

命令：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "\d cs_customer_memory_event"
```

关键真实输出：

```text
Indexes:
    "idx_cs_mem_event_tenant_customer_time" btree (tenant_id, customer_id, created_at)
    "idx_cs_mem_event_tenant_pii_expires" btree (tenant_id, pii_level, expires_at) WHERE expires_at IS NOT NULL
    "idx_cs_mem_event_tenant_source" btree (tenant_id, source_type, source_id)
    "idx_cs_mem_event_tenant_type" btree (tenant_id, customer_id, event_type)
```

### 5.5 purgeExpiredHighPii 端到端验收（通过）

当前 `18081` 没有监听进程，因此临时启动应用做接口验收。

启动关键输出：

```text
Tomcat initialized with port 18081 (http)
Tomcat started on port 18081 (http) with context path '/'
Started AiAgentApplication in 5.745 seconds
```

插入一条测试用已过期 HIGH PII 记录：

```sql
INSERT INTO cs_customer_memory_event (...)
VALUES (..., 'HIGH', NOW() - INTERVAL '1 day', ..., 'STAGE-G-PURGE-TEST')
RETURNING id, pii_level, expires_at, trace_id;
```

真实输出：

```text
 id | pii_level |         expires_at         |      trace_id
----+-----------+----------------------------+--------------------
  7 | HIGH      | 2026-07-03 09:31:23.355719 | STAGE-G-PURGE-TEST
```

调用治理接口：

```powershell
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/purge-high-pii?tenantId=1&operatorId=100&operatorRole=COMPLIANCE&reason=stage-g-expired-high-pii-purge-check&requestId=REQ-STAGE-G-PURGE'
```

真实返回：

```json
{
  "purgedCount": 1,
  "auditId": 4
}
```

确认测试行已删除：

```text
 stage_g_test_remaining
------------------------
                      0
```

确认治理审计落库：

```text
 id |  action_type   | action_status | operator_id | operator_role |    request_id     | affected_count
----+----------------+---------------+-------------+---------------+-------------------+----------------
  4 | PURGE_HIGH_PII | SUCCESS       |         100 | COMPLIANCE    | REQ-STAGE-G-PURGE |              1
```

临时 `18081` 服务已关闭，只剩 `TIME_WAIT`，没有监听进程。

---

## 6. ★ 一道面试常问八股文题目

### 题目

AI Agent 长期记忆系统里，为什么 PII 不能只靠“后置清理”？应该如何设计写入前脱敏与到期清理？

### 标准答案

```text
1. 后置清理存在明文落库窗口
   数据库、日志、备份、binlog、向量索引里都可能已经出现明文。

2. embedding 一旦包含明文语义，很难精确清除
   所以必须在生成 embedding 之前先脱敏。

3. content 和 contentJson 要分层处理
   content 面向 prompt 和人读，保存 masked 文本；
   contentJson 面向审计，保存 masked/hash，不保存 raw。

4. PII 要分级
   LOW/MEDIUM/HIGH 决定保留策略、召回策略、清理策略。

5. HIGH PII 必须有 expires_at
   没有过期时间就无法做可证明的定期清理。

6. 清理任务要物理删除
   HIGH PII 到期后不能只归档，应该物理删除，并保留治理审计。
```

### 本项目如何体现

```text
MemoryPiiSanitizer：
  写入前识别手机号/身份证/银行卡/地址。

CustomerAgentEventMemoryService.insertEvent：
  eventMapper.insert 和 outbox 投递之前先 sanitize；Stage H worker 后续也只读取脱敏后的 content 生成 embedding。

cs_customer_memory_event：
  pii_level=HIGH，expires_at=now+30 days。

MemoryGovernanceService.purgeExpiredHighPii：
  删除 pii_level=HIGH 且 expires_at<now 的记忆。

CustomerMemoryController.purgeExpiredHighPii：
  通过 Stage F 的治理审计记录 operator/reason/requestId/affectedCount。
```

### 加分点 / 深挖追问

```text
1. 为什么 hash 不能替代脱敏？
   hash 适合比对和证明同值出现，不适合给客服或模型阅读；content 仍需要 masked。

2. 为什么地址识别要保守？
   地址自由文本误判率高，第一版只识别带“地址/住址/收货地址”前缀的文本。

3. 为什么 purge 要物理删除？
   HIGH PII 到期是合规删除，不是业务降权；归档仍然保留数据，不满足删除要求。

4. 下一步怎么增强？
   引入 DLP/NER、配置化 retentionDays、按租户策略区分、把清理任务接调度和报表。
```
