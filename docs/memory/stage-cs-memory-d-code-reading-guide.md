# 客服 Agent 长期记忆治理代码阅读指南（阶段 D：主动遗忘与审计）

> 配套总结文档：`stage-cs-memory-d-summary.md`
> 阅读对象：熟悉 Spring 但第一次接触「记忆治理 / 数据合规」的工程师
> 建议先读阶段 A/B/C 的阅读指南，本指南在其基础上扩展

---

## 1. 阅读前整体认知

### 1.1 阶段 D 在记忆系统里的位置

```text
阶段 A：会话记忆槽位    —— 当前会话内的多轮指代
阶段 B：事件型长期记忆  —— 跨会话事件沉淀（写入 + 治理字段）
阶段 C：向量检索        —— 跨会话语义召回（混合召回 + prompt 注入）
阶段 D：治理与审计      —— ★ 让记忆系统"能治理"：主动遗忘 + 物理删除 + 治理 API
                          ★ A/B/C 让记忆能跑，D 让记忆合规、可控、可观测
```

### 1.2 阶段 D 的代码有几条线

```text
共 2 条主链路（都是离线批处理，非主链路）：

【召回痕迹链路】（实时，扩展阶段 C）
  searchRelatedEvents 命中 → markAccessed(事件IDs) → 更新 last_accessed_at
                                                       │
                                                       ▼
                                          归档任务据此判断"近期访问过"

【治理批处理链路】（手动 POST 触发）
  POST /api/v1/cs/memory/...
    │
    ├─ /archive-old      → archiveOldMemories   → 写 archived_at（软遗忘，召回自动排除）
    ├─ /purge-high-pii   → purgeExpiredHighPii  → 物理删除过期 HIGH PII（合规）
    ├─ /customers/{id}   → deleteCustomerMemories → 物理删除（被遗忘权，CASCADE 清向量）
    ├─ /customers/{id}   → listCustomerMemories  → 查询（治理面板用）
    └─ /governance/run   → archive + purge 一起跑（一键治理）
```

### 1.3 阶段 D 的核心巧思 —— 零侵入

```text
阶段 B/C 已经为 D 铺好了路：
  1. archived_at 字段：阶段 B 预留，阶段 C 召回 SQL 已写 `archived_at IS NULL` 过滤
     → D 只写 archived_at，召回自动排除，零侵入召回代码
  2. last_accessed_at 字段：阶段 B 预留
     → D 的 markAccessed 写它，归档任务读它
  3. embedding 表 FK ON DELETE CASCADE：阶段 C 建表时设计
     → D 物理删除事件时向量自动跟着删，零侵入 embedding 表

这就是"预留字段"哲学的回报 —— D 阶段是改动最小的阶段（只新增 1 个 service + 1 个 controller）。
```

---

## 2. 基础知识

### 知识点 1：「软遗忘」vs「物理删除」

```text
软遗忘（archived_at）：
  - UPDATE archived_at = now()
  - 事件行还在 DB，召回 SQL 自动排除（IS NULL 过滤）
  - 可恢复（archived_at 设回 NULL）
  - 用途：低价值长期未访问事件的"安全遗忘"
  - 类比：把文件移到回收站

物理删除（DELETE）：
  - DELETE FROM ... WHERE ...
  - 行彻底从 DB 移除（embedding 靠 CASCADE 自动清）
  - 不可恢复
  - 用途：HIGH PII 过期（合规硬要求）、被遗忘权（客户行权）
  - 类比：清空回收站
```

### 知识点 2：为什么 importance 衰减不能直接回写

```text
importance 是阶段 C 判断是否向量化的依据（≥0.4 才 embedding，写入 cs_customer_memory_embedding）。

如果运行时衰减 importance 并回写：
  事件 X 原 importance=0.4（已 embedding），衰减后回写 0.3
  → 按规则"该事件不该有 embedding"
  → 但 embedding 行还在
  → 状态失配（importance 说没向量，DB 里有向量）

所以本项目用 archived_at 独立字段做"是否参与召回"开关，
不影响 importance 的向量化语义，零失配。
```

### 知识点 3：FK ON DELETE CASCADE 的回报

```text
阶段 C 建表时：
  cs_customer_memory_embedding.memory_event_id BIGINT ... REFERENCES cs_customer_memory_event(id) ON DELETE CASCADE

含义：事件行被 DELETE 时，对应向量行自动跟着删。

D 阶段 deleteCustomerMemories 只 delete 事件表：
  eventMapper.delete(... WHERE customer_id = ?)
  → PG 自动级联：DELETE FROM cs_customer_memory_embedding WHERE memory_event_id IN (被删的事件)

验收实测：删 3 条事件后，embedding 表 count 也变 0。不用写一行清 embedding 的代码。
```

---

## 3. 按执行顺序逐文件精读

## 文件 1：CustomerAgentEventMemoryService 加 markAccessed（扩展阶段 C）

### 改造点：searchRelatedEvents 召回后标记痕迹

```java
public List<Map<String, Object>> searchRelatedEvents(...) {
    // ... 阶段 C 的双路召回 + 合并 ...
    List<Map<String, Object>> merged = mergeAndRank(vectorHits, sqlHits, topK);

    // 阶段 D 新增：标记召回痕迹，更新 last_accessed_at
    try {
        List<Long> hitIds = merged.stream()
                .map(m -> (Long) m.get("eventId"))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        markAccessed(hitIds);
    } catch (Exception e) {
        log.warn("markAccessed 失败（不影响召回返回）", e);
    }
    return merged;
}

public void markAccessed(List<Long> eventIds) {
    if (eventIds == null || eventIds.isEmpty()) return;
    eventMapper.update(null, new LambdaUpdateWrapper<CsCustomerMemoryEventEntity>()
            .in(CsCustomerMemoryEventEntity::getId, eventIds)
            .set(CsCustomerMemoryEventEntity::getLastAccessedAt, LocalDateTime.now()));
}
```

**为什么 try/catch 包住 markAccessed**：它是召回的"副产物"，失败不该影响召回结果返回。最坏情况是归档任务把近期访问的也归档了（可恢复），比"召回失败"轻得多。

**为什么用 LambdaUpdateWrapper 而非循环 updateById**：批量 update 一条 SQL 搞定 N 行，比 N 次 updateById 快。`eventMapper.update(null, wrapper)` 第一个参数 null 表示"只 SET wrapper 里指定的字段"。

---

## 文件 2：MemoryGovernanceService（核心）

4 个治理方法，逐个精读。

### 方法 1：archiveOldMemories（主动遗忘归档）

```java
public int archiveOldMemories(Long tenantId) {
    LocalDateTime cutoff = LocalDateTime.now().minusDays(ARCHIVE_INACTIVE_DAYS);  // 180 天前
    List<CsCustomerMemoryEventEntity> stale = eventMapper.selectList(new LambdaQueryWrapper<>()
            .eq(...getTenantId, tenantId)
            .lt(...getImportance, ARCHIVE_THRESHOLD)        // importance < 0.3
            .isNull(...getArchivedAt)                       // 未归档
            .and(w -> w.lt(...getLastAccessedAt, cutoff)    // last_accessed_at < 180天前
                    .or().isNull(...getLastAccessedAt)));   // OR NULL（老事件兜底）
    // 逐条写 archived_at + updated_at
}
```

**3 个归档条件的含义**：
1. `importance < 0.3`：低价值事件（高频查询类，长期看没必要保留在主召回池）。
2. `archived_at IS NULL`：尚未归档（避免重复归档）。
3. `last_accessed_at < cutoff OR IS NULL`：长期未访问。NULL 兜底很重要 —— 阶段 B 早期事件写入时 markAccessed 还没接入，last_accessed_at 全是 NULL，必须 OR isNull 才能归档它们。

**为什么用 selectList + 循环 updateById 而非一条 UPDATE**：要同时更新 updated_at（项目约定手动 set），用一条 UPDATE 也能做（`UPDATE ... SET archived_at=now(), updated_at=now() WHERE ...`），但循环 updateById 更直观、对学习项目足够。生产可优化为单条 UPDATE。

### 方法 2：deleteCustomerMemories（被遗忘权物理删除）

```java
public int deleteCustomerMemories(Long tenantId, Long customerId) {
    int count = eventMapper.delete(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
            .eq(...getTenantId, tenantId)
            .eq(...getCustomerId, customerId));
    return count;
}
```

**最简洁的方法**：一行 delete。embedding 行靠 FK CASCADE 自动清（见知识点 3）。

**为什么必须带 tenantId**：多租户硬隔离，防止跨租户误删（A 租户的运维不能删 B 租户的客户）。

**为什么是物理删除而非归档**：被遗忘权（GDPR/个保法）要求"从存储层彻底删除"，归档（行还在）不满足要求。

### 方法 3：purgeExpiredHighPii（HIGH PII 过期清理）

```java
public int purgeExpiredHighPii(Long tenantId) {
    return eventMapper.delete(new LambdaQueryWrapper<>()
            .eq(...getTenantId, tenantId)
            .eq(...getPiiLevel, "HIGH")
            .isNotNull(...getExpiresAt)
            .lt(...getExpiresAt, LocalDateTime.now()));
}
```

**第一版返回 0**：当前无 HIGH PII 数据（阶段 B/C 全写 LOW），expires_at 也无写入路径（NULL）。逻辑正确但实际删 0 行。

**架子先就位的哲学**：等后续接入 PII 脱敏 + expires_at 写入，本接口自动生效。这和 archived_at/last_accessed_at 一样，是项目"预留字段"思路的延续。

**为什么 HIGH PII 必须物理删除而非归档**：归档只是"不召回"，数据行还在 DB。HIGH PII（手机号/身份证原文）过期后必须从存储层删除，否则 DB 被脱库就泄露了。这是合规硬要求。

### 方法 4：listCustomerMemories（治理面板查询）

```java
public List<Map<String, Object>> listCustomerMemories(Long tenantId, Long customerId, int limit) {
    List<CsCustomerMemoryEventEntity> events = eventMapper.selectList(new LambdaQueryWrapper<>()
            .eq(...getTenantId, tenantId)
            .eq(...getCustomerId, customerId)
            .orderByDesc(...getCreatedAt)
            .last("LIMIT " + Math.max(1, Math.min(limit, 500))));   // 钳制到 [1,500]
    // 组装 Map，含 archived boolean（前端友好）
}
```

**`Math.max(1, Math.min(limit, 500))`**：钳制 limit 到 [1, 500]，防止前端传 limit=99999 拖死 DB。

**为什么返回 `archived` boolean 而非 archivedAt 时间戳**：前端判断"这条是否归档"只需 boolean，比判断 `archivedAt != null` 直接。Map 里同时放了 archivedAt（需要时序信息时用）。

---

## 文件 3：CustomerMemoryController（5 个治理 API）

### 注解风格（对齐项目）

```java
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/memory", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerMemoryController {
    private final MemoryGovernanceService memoryGovernanceService;
    ...
}
```

**对齐 PendingActionController / QualityController 风格**：手动触发模式，返回 `Map<String, Integer>`（`{archivedCount: N}`），简洁直接。

### 5 个接口的关键设计

| 接口 | HTTP 方法 | 路径 | 返回 | 用途 |
|---|---|---|---|---|
| listCustomerMemories | GET | /customers/{id} | List<Map> | 治理面板查询 |
| deleteCustomerMemories | DELETE | /customers/{id} | {deletedCount} | 被遗忘权 |
| archiveOldMemories | POST | /archive-old | {archivedCount} | 主动遗忘 |
| purgeExpiredHighPii | POST | /purge-high-pii | {purgedCount} | HIGH PII 合规 |
| runGovernance | POST | /governance/run | {archivedCount, purgedHighPiiCount} | 一键治理 |

**所有接口强制 `@RequestParam Long tenantId`**：多租户硬隔离，DELETE 尤其重要（防越权删别人租户）。

**为什么 DELETE 也用 query param 传 tenantId 而非 body**：HTTP DELETE 规范上不应该有 body。用 query param 是 RESTful 惯例（DELETE /customers/4996?tenantId=1）。

**为什么 runGovernance 用 LinkedHashMap**：保证 JSON 字段顺序固定（archivedCount 在前，purgedHighPiiCount 在后），便于日志/前端展示。`Map.of()` 不保证顺序。

---

## 4. 阶段总流程图（治理数据流）

### 4.1 召回痕迹 + 归档联动

```text
用户问"我之前那个订单"
  │
  ▼
searchRelatedEvents（阶段 C）
  │
  ├─ 召回 N 条事件
  └─ markAccessed(eventIds) ──► UPDATE last_accessed_at = now()
                                  │
                                  ▼
                       这些事件被标记"近期访问过"
                                  │
                                  ▼
          归档任务下次跑时（180 天阈值）
          这些事件 last_accessed_at 很新 → 不归档 ✓
```

### 4.2 治理批处理（手动触发）

```text
运维触发 POST /api/v1/cs/memory/governance/run?tenantId=1
  │
  ├─ archiveOldMemories(tenantId)
  │   ├─ 查询候选：importance<0.3 AND archived_at IS NULL AND (last_accessed_at<180d OR NULL)
  │   ├─ 逐条 UPDATE archived_at = now()
  │   └─ 返回 archivedCount
  │       │
  │       ▼
  │   这些事件被召回 SQL 自动排除（阶段 C 的 IS NULL 过滤）
  │
  └─ purgeExpiredHighPii(tenantId)
      ├─ DELETE WHERE pii_level='HIGH' AND expires_at < now
      ├─ embedding 行靠 FK CASCADE 自动清
      └─ 返回 purgedCount（第一版 0）
```

### 4.3 被遗忘权（物理删除 + CASCADE）

```text
客户行权：DELETE /api/v1/cs/memory/customers/4996?tenantId=1
  │
  ▼
deleteCustomerMemories
  └─ DELETE FROM cs_customer_memory_event WHERE tenant_id=1 AND customer_id=4996
       │
       ▼
  PG FK CASCADE 自动执行：
  DELETE FROM cs_customer_memory_embedding WHERE memory_event_id IN (被删的事件)
       │
       ▼
  事件表 count=0，embedding 表 count=0 ✓
```

---

## 5. 阅读完成自测题（带答案）

### 题 1：归档（软遗忘）和物理删除有什么区别？分别用在什么场景？

**答**：
- 归档：UPDATE archived_at = now()，行还在，召回 SQL 自动排除（IS NULL 过滤），可恢复。用在低价值长期未访问事件的"安全遗忘"。
- 物理删除：DELETE，行彻底移除，不可恢复，embedding 靠 CASCADE 自动清。用在 HIGH PII 过期（合规硬要求）和被遗忘权（客户行权）。

### 题 2：archiveOldMemories 的归档条件为什么有 `last_accessed_at < cutoff OR IS NULL`？

**答**：阶段 B/C 早期事件写入时 markAccessed 还没接入，last_accessed_at 全是 NULL。SQL 三值逻辑里 `NULL < anything = NULL ≈ false`，如果只判 `last_accessed_at < cutoff`，NULL 行永远不会被命中，这些老事件就永远不归档。用 `.or().isNull(...)` 兜底 NULL，让老事件也能被归档。

### 题 3：markAccessed 为什么用 try/catch 包住？失败会怎样？

**答**：markAccessed 是召回的"副产物"（标记痕迹），失败不该影响召回结果返回。最坏情况：last_accessed_at 没更新，归档任务下次跑时把近期访问的也归档了（可恢复，把 archived_at 设回 NULL 即可）。这比"召回失败导致用户拿不到答案"轻得多。

### 题 4：为什么 importance 衰减不能直接回写 importance 字段？

**答**：importance 是阶段 C 判断是否向量化的依据（≥0.4 才 embedding）。如果运行时衰减 importance 并回写，会让已入库事件的向量化状态失配 —— 例如 importance 从 0.4 衰减到 0.3 后，按规则"该事件不该有 embedding"，但 embedding 行还在 DB 里。所以用独立的 archived_at 字段做"是否召回"开关，零失配。

### 题 5：deleteCustomerMemories 为什么不用单独清 embedding 表？

**答**：阶段 C 建表时 cs_customer_memory_embedding.memory_event_id 外键带 ON DELETE CASCADE。事件行被 DELETE 时，PG 自动级联删除对应向量行。验收实测：删 3 条事件后，embedding 表 count 也变 0。不用写一行清 embedding 的代码。这是阶段 C 预留 FK CASCADE 的回报。

### 题 6：purgeExpiredHighPii 第一版为什么返回 0？还要不要写？

**答**：当前无 HIGH PII 数据（阶段 B/C 写入全部硬编码 pii_level=LOW），expires_at 也无写入路径（NULL），所以逻辑正确但删 0 行。要写 —— 架子先就位，等后续接入 PII 脱敏 + expires_at 写入时本接口自动生效，不用再改代码。符合项目"预留字段"哲学（同 archived_at/last_accessed_at）。

### 题 7：阶段 D 为什么是改动最小的阶段（只 1 service + 1 controller）？

**答**：因为阶段 B/C 已经为 D 铺好了路 —— archived_at 字段预留 + 召回 SQL 已写 IS NULL 过滤 + last_accessed_at 预留 + embedding FK CASCADE。D 只需"写"这些字段，不用改召回代码、不用清 embedding 表、不用改 schema。这就是"预留字段"哲学的回报 —— 后续阶段改动极小。

### 题 8：为什么手动 POST 触发而不是 @Scheduled？

**答**：项目现有 0 个 @Scheduled（PendingActionController.expireOverdue / QualityController.check 都是手动 POST）。对齐这个风格：不引 @EnableScheduling 避免线程池配置复杂度；多实例时人工可控（@Scheduled 多实例会重复执行，要加 ShedLock）；未来需要自动化可由外部调度（K8s CronJob / Airflow）调这些 API。

### 题 9：HIGH PII 过期为什么必须物理删除而非归档？

**答**：归档只是"不召回"，数据行还在 DB 里。HIGH PII（手机号/身份证/银行卡原文）过期后必须从存储层彻底删除 —— 否则一旦 DB 被脱库就泄露了。这是 GDPR / 个保法的硬要求，不是"召回质量"问题。所以 purgeExpiredHighPii 用 DELETE 而不是 UPDATE archived_at。

### 题 10：所有治理 API 为什么强制 @RequestParam Long tenantId？

**答**：多租户硬隔离。DELETE 尤其重要 —— 防止跨租户误删（A 租户的运维不能删 B 租户的客户）。GET 查询也要带，防止跨租户信息泄露。tenantId 用 query param 而非 body，是因为 HTTP DELETE 规范上不应该有 body（RESTful 惯例）。
