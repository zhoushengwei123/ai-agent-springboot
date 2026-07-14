# 阶段 E 总结：长期记忆召回日志与评测闭环

> 对应增强路线：`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 E
> 目标：把长期记忆从“能召回”升级到“可复盘、可评测、可调参”

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 新增企业级增强总规划文档 memory-enterprise-hardening-roadmap.md
2. 在 customer-service-schema.sql 新增 cs_memory_recall_log 表
3. 新增 CsMemoryRecallLogEntity，映射 JSONB candidates_json 与 BIGINT[] adopted_ids
4. 新增 CsMemoryRecallLogMapper
5. 新增 MemoryRecallLogService
6. 改造 CustomerServiceAgentGraphService.executeMemoryLoad：
   - 计算长期记忆召回耗时
   - 调 MemoryRecallLogService 写召回日志
7. 改造 CustomerMemoryController：
   - 按 customerId 查询召回日志
   - 按 conversationId 查询召回日志
8. 修正 CustomerAgentEventMemoryService 中 SQL 召回注释：
   - 它实际是“最近事件兜底”，不是严格“低 importance 召回”
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 C 已经能在 MemoryLoad 里召回长期记忆，但 trace 只告诉你：

```text
召回 3 条相关事件
```

这在 demo 里够用，生产排查不够。

不做召回日志的代价：

```text
1. 不知道 query 到底是什么，无法复现召回
2. 不知道召回了哪些 eventId，无法做 Recall@K / Precision@K
3. 不知道 score/source/confidence/importance，无法解释排序
4. 改了排序公式后，没有基线对比
5. 用户问“为什么没记住我上次的问题”时，只能看最终回答，不能查 MemoryLoad 过程
```

本阶段补的是长期记忆系统的“黑盒记录仪”。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么新增 cs_memory_recall_log，而不是只靠 trace

trace 是给前端展示节点轨迹的轻量摘要：

```text
[memory_load] DONE | 加载会话记忆：activeOrderNo=无，槽位数=0，召回 3 条相关事件
```

它不适合存完整候选集。

召回日志表保存结构化细节：

```text
query_text
candidates_json
adopted_ids
recall_ms
agent_run_id
```

这样后续 Eval Runner 可以直接从表里拿 adopted_ids 计算指标。

### 3.2 为什么 MemoryRecallLogService 独立出来

`CustomerAgentEventMemoryService` 的职责是：

```text
写事件 + 找事件
```

`MemoryRecallLogService` 的职责是：

```text
记录“这次找事件的过程”
```

两者分开后，后续做 Eval、召回报表、调参对比时，只扩展日志服务，不污染实时召回主逻辑。

### 3.3 为什么 adopted_ids 用 BIGINT[]

Eval 最常用的是集合比较：

```text
retrievedIds vs expectedIds
```

`BIGINT[]` 可以直接表达 eventId 列表，和项目现有 `PgLongArrayTypeHandler` 复用一致。

`candidates_json` 则保存完整可读细节：

```json
[
  {
    "eventId": 6,
    "eventType": "RETURN_ELIGIBILITY_CHECKED",
    "score": 0.83,
    "source": "VECTOR"
  }
]
```

### 3.4 为什么 agent_run_id 不加外键

`cs_memory_recall_log` 放在 schema 的记忆域，`cs_agent_run` 在后面的 Agent 域才创建。

如果在这里直接写：

```sql
agent_run_id BIGINT REFERENCES cs_agent_run(id)
```

全量建库会因为表创建顺序失败。

所以本阶段先做逻辑关联：

```sql
agent_run_id BIGINT
```

查询时仍可按 runId 串联一次图执行。

### 3.5 为什么日志写失败不能影响主链路

长期记忆召回日志是旁路观测能力。最坏情况是少一条日志，不应该让用户对话 500。

所以：

```text
MemoryRecallLogService.recordMemoryLoadRecall()
  try/catch 全包
  失败 log.warn
  不抛异常
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 新增 | 记录长期记忆企业级增强路线 E-J |
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_memory_recall_log 表与索引 |
| `customer/memory/entity/CsMemoryRecallLogEntity.java` | 新增 | 召回日志实体，映射 JSONB 与 BIGINT[] |
| `customer/memory/mapper/CsMemoryRecallLogMapper.java` | 新增 | 召回日志 Mapper |
| `customer/memory/service/MemoryRecallLogService.java` | 新增 | 写召回日志 + 查询召回日志 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | MemoryLoad 召回后写日志 |
| `customer/memory/controller/CustomerMemoryController.java` | 修改 | 新增 recall-log 查询接口 |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | 修正 SQL 召回注释，说明最近事件兜底语义 |
| `docs/memory/stage-cs-memory-e-summary.md` | 新增 | 本阶段总结 |
| `docs/memory/stage-cs-memory-e-code-reading-guide.md` | 新增 | 本阶段阅读指南 |

---

## 5. 验收结果

### 5.1 编译验证（通过）

第一次离线编译误用了 Codex 沙箱 Maven 仓库：

```powershell
mvn compile -q -o
```

失败原因不是 `spring-boot-starter-parent:4.0.0` 不存在，而是当前 shell 默认 local repo 指向：

```text
C:\Users\CodexSandboxOffline\.m2\repository
```

而项目实际依赖在：

```text
C:\Users\dev\.m2\repository
```

修正命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" compile -q -o
```

真实结果：

```text
Exit code: 0
BUILD SUCCESS（-q 模式无 Maven 正文输出）
```

终端仍打印：

```text
Access is denied.
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 ...
```

这不是编译失败，命令退出码为 0。

### 5.2 建表验证（通过）

确认容器：

```powershell
docker ps --format "table {{.Names}}\t{{.Status}}\t{{.Ports}}"
```

输出：

```text
NAMES              STATUS          PORTS
ai-elasticsearch   Up 22 minutes   0.0.0.0:9200->9200/tcp
ai-pgvector        Up 23 minutes   0.0.0.0:5432->5432/tcp
```

创建新增表：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "CREATE TABLE IF NOT EXISTS cs_memory_recall_log (...)"
```

结果：

```text
CREATE TABLE
```

创建索引：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_customer ON cs_memory_recall_log(tenant_id, customer_id, created_at)"
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_conversation ON cs_memory_recall_log(tenant_id, conversation_id, created_at)"
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_run ON cs_memory_recall_log(tenant_id, agent_run_id, created_at)"
```

结果均为：

```text
CREATE INDEX
```

查看表结构：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "\d cs_memory_recall_log"
```

关键字段确认：

```text
query_text      | text
top_k           | integer
candidates_json | jsonb    default '[]'::jsonb
adopted_count   | integer  default 0
adopted_ids     | bigint[]
recall_ms       | integer
```

关键索引确认：

```text
idx_cs_mem_recall_tenant_conversation
idx_cs_mem_recall_tenant_customer
idx_cs_mem_recall_tenant_run
```

### 5.3 API 验收（待实际请求）

本阶段新增接口：

```text
GET /api/v1/cs/memory/recall-logs/customers/{customerId}?tenantId=1&limit=20
GET /api/v1/cs/memory/recall-logs/conversations/{conversationId}?tenantId=1&limit=20
```

由于本轮没有重新启动应用并发起 chat-graph 请求，接口端到端返回未实测。

已完成：

```text
编译通过 + 表结构落库通过
```

---

## 6. ★ 面试常问八股文题目

### 题目：Agent 长期记忆为什么必须有召回日志和 Eval，而不能只看最终回答？

**标准答案（分点）**：

```text
1. 最终回答不能说明召回质量
   模型答错可能是没召回，也可能是召回了但没用，也可能是工具实时确认失败。

2. 长期记忆召回是一个可优化链路
   里面有 query、vector candidates、SQL candidates、score、rerank、topK、prompt 注入。
   没有日志就无法定位是哪一步出错。

3. Eval 需要 retrievedIds
   Recall@K / Precision@K / MRR / NDCG 都依赖“实际召回了哪些 ID”和“期望召回哪些 ID”。

4. 生产调参必须有基线
   改 finalScore 权重、embedding 模型、topK 后，必须能和历史结果对比，否则只是凭感觉调。

5. 可解释性与合规
   客户质疑“你为什么说我之前处理过这个问题”，系统要能查到当时召回了哪条记忆。
```

**本项目如何体现**：

```text
- cs_memory_recall_log 保存 query_text / candidates_json / adopted_ids / recall_ms
- MemoryLoad 调 searchRelatedEvents 后立即写日志
- candidates_json 记录 eventId/eventType/content/score/source/confidence/importance
- adopted_ids 用 BIGINT[]，后续 Eval Runner 可直接与 expectedMemoryEventIds 比较
- Controller 提供按 customerId / conversationId 查询日志的接口
```

**加分点 / 深挖追问**：

```text
追问 1：召回日志和 trace 有什么区别？
答：trace 是给人快速看节点状态的摘要；召回日志是结构化评测数据。
    trace 说“召回 3 条”，日志说“是哪 3 条、分数多少、来自哪一路”。

追问 2：为什么 adopted_ids 不只存在 JSON 里？
答：Eval 计算最常用的是 ID 集合比较。单独存 BIGINT[]，后续 SQL/Java 都能直接取出来算指标，
    不必每次解析 candidates_json。

追问 3：日志写失败怎么办？
答：不能影响主链路。长期记忆日志是观测数据，不是业务结果。
    所以本项目 recordMemoryLoadRecall 内部 catch 异常，只打 warn。
```

---

## 7. 下一步

推荐进入阶段 F：

```text
治理 API 权限与操作审计
```

重点补：

```text
1. 删除/归档接口增加 operatorId / reason / confirmation
2. 新增 cs_memory_governance_audit
3. deleteCustomerMemories 物理删除前做二次确认语义
4. 所有治理动作可追溯
```

