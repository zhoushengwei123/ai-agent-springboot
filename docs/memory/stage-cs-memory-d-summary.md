# 阶段 D 总结：长期记忆治理与审计

> 对应计划：`docs/study-notes/customer-agent-long-term-memory-implementation-plan.md` 阶段 D
> 目标：让记忆系统从「能跑」升级到「能治理」—— 主动遗忘 + 物理删除 + 治理 API

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. CustomerAgentEventMemoryService 加 markAccessed（召回后更新 last_accessed_at）
2. 新建 MemoryGovernanceService（4 个治理方法：archive/delete/purge/list）
3. 新建 CustomerMemoryController（5 个治理 API：手动触发模式，对齐项目现有风格）
4. 复用阶段 B/C 预留字段：archived_at / last_accessed_at（schema 已建好，零 SQL 改动）
5. 复用阶段 C 召回链路的 archived_at IS NULL 过滤（写 archived_at 即软遗忘，零侵入召回代码）
6. 复用 embedding 表的 FK ON DELETE CASCADE（事件物理删除时向量自动清）
```

---

## 2. 为什么要做（解决什么真实问题）

A/B/C 让记忆系统形成完整闭环，但**没有治理的记忆库会无限膨胀**：

```text
问题 1（质量退化）：低价值高频事件（ORDER_QUERIED）长期累积，向量召回候选集越来越大，
                  噪声事件挤掉真正相关的，召回质量持续下降。
问题 2（合规风险）：HIGH PII（手机号/身份证）过期的没删，违反 GDPR / 个保法。
问题 3（被遗忘权）：客户要求"清空我的记忆"时，系统做不到。
问题 4（不可观测）：无法回答"这个客户到底有哪些记忆、哪些还在用、哪些归档了"。
```

**不做的代价**：

```text
1. 记忆库越大召回越差，最终变成"什么都记着但什么都召不准"
2. 数据合规审计过不了
3. 客户行权（被遗忘权）无法响应，法务风险
4. 客服/运营无法手动管理记忆（查/删/归档都没接口）
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么手动 POST 触发而不是 @Scheduled 定时

```text
项目现有 0 个 @Scheduled（PendingActionController.expireOverdue / QualityController.check
都是手动 POST 触发）。阶段 D 对齐这个风格，原因：
  - 不引 @EnableScheduling，避免线程池配置复杂度
  - 多实例时人工可控（@Scheduled 多实例会重复执行，要加 ShedLock）
  - 学习项目优先简单，未来需要自动化可由外部调度（K8s CronJob / Airflow）调这些 API
```

### 3.2 为什么用 archived_at 软遗忘而不是 importance 衰减重算

```text
计划书 §9.5 原本设计 importance 衰减（effective_importance = importance * exp(-Δt/720h)）。
但探索发现：importance 是 NOT NULL 写死值，阶段 C 靠它判断是否向量化（≥0.4 才 embedding）。
如果运行时重算 importance 并回写，会让已入库事件的向量化状态失配 ——
例如 importance 从 0.4 衰减到 0.3 后，embedding 行还在但按规则「不该有」。

软遗忘（archived_at）等价覆盖业务目标：
  - 召回链路已自动尊重 archived_at（阶段 C 写的 IS NULL 过滤）
  - 写 archived_at = 降到 0 权重（不召回）
  - 事件行保留（审计可回溯）
  - 零侵入召回代码、零向量化状态失配
```

### 3.3 为什么归档条件要 `last_accessed_at < cutoff OR IS NULL`

```text
阶段 B/C 早期事件写入时，markAccessed 还没接入，last_accessed_at 全是 NULL。
如果只判 `last_accessed_at < cutoff`，NULL 行不会被命中（SQL 三值逻辑：NULL < anything = NULL ≈ false），
这些老事件就永远不会被归档，违背"主动遗忘"目标。

用 `.and(w -> w.lt(...).or().isNull(...))` 兜底 NULL：
  近期被召回的（last_accessed_at 新）→ 不归档
  老事件（last_accessed_at NULL）→ 归档
```

### 3.4 为什么物理删除不用单独清 embedding 表

```text
cs_customer_memory_embedding.memory_event_id 外键带 ON DELETE CASCADE（阶段 C 建表时设计的）。
事件行物理删除时，PG 自动级联删除对应向量行。
deleteCustomerMemories 只 delete 事件表即可，不用碰 embedding 表。

验收实测：删了 3 条事件后，embedding 表 count 也变 0（CASCADE 生效）。
这就是阶段 C 预留 FK CASCADE 的回报 —— D 阶段删除逻辑极简。
```

### 3.5 为什么 purgeExpiredHighPii 第一版返回 0

```text
当前无 HIGH PII 数据（阶段 B/C 写入全部硬编码 pii_level=LOW），
expires_at 也无任何写入路径（NULL）。
所以 purgeExpiredHighPii 逻辑正确但实际删 0 行。

架子先就位的好处：等后续接入 PII 脱敏 + expires_at 写入时，本接口自动生效，
不用再改代码。符合项目「预留字段」哲学（同 archived_at / last_accessed_at）。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | 加 markAccessed + searchRelatedEvents 召回后调用 |
| `customer/memory/service/MemoryGovernanceService.java` | 新增 | 4 个治理方法（archive/delete/purge/list） |
| `customer/memory/controller/CustomerMemoryController.java` | 新增 | 5 个治理 API（手动触发模式） |
| `docs/study-notes/stage-cs-memory-d-summary.md` | 新增 | 本文档（三件套之一） |
| `docs/study-notes/stage-cs-memory-d-code-reading-guide.md` | 新增 | 阅读指南（三件套之二） |

无 pom / application.yml / 启动类 / SQL 改动（schema 字段阶段 B/C 已预留，复用现有 mapper）。

---

## 5. 验收结果

### 5.1 编译验证（通过）

```powershell
mvn compile -q -o    # BUILD SUCCESS
```

### 5.2 端到端 curl 验收（✅ 5 个场景全过，真实链路）

环境：llama-server (8080) + 应用 (PID 19664, 8081)
前置数据：customer 4996 有 3 条事件（阶段 B/C 写的）

**场景 1：listCustomerMemories（查询治理面板）**

```powershell
GET /api/v1/cs/memory/customers/4996?tenantId=1&limit=10
```

返回 3 条，字段全对（eventType/importance=0.3-0.4/archived=False/content）。

**场景 2：archiveOldMemories（主动遗忘归档）**

```powershell
# 前置：把 id=4 的 importance 改 0.2（模拟归档候选，原 0.3 不严格小于阈值）
POST /api/v1/cs/memory/archive-old?tenantId=1
```

返回 `{"archivedCount":1}`。DB 验证：id=4 的 `archived_at` 被写入时间戳，id=5/6（importance=0.4）不变。

**场景 3：归档后召回排除（核心验收 —— 软遗忘生效）**

```powershell
# 用之前能召回 3 条的相同问题再问
POST /api/v1/cs/agent/chat-graph  messageText="我之前那个订单查得怎么样了"
```

trace 显示：

```text
[memory_load] DONE | ...召回 2 条相关事件    ★ 之前是 3 条，归档的 id=4 被排除
```

**场景 4：deleteCustomerMemories（被遗忘权 + CASCADE 验证）**

```powershell
DELETE /api/v1/cs/memory/customers/4996?tenantId=1
```

返回 `{"deletedCount":3}`。DB 验证（CASCADE）：

```text
event_count     | 0
embedding_count | 0    ★ FK CASCADE 自动清
```

**场景 5：purgeExpiredHighPii（架子就位）**

```powershell
POST /api/v1/cs/memory/purge-high-pii?tenantId=1
```

返回 `{"purgedCount":0}`（无 HIGH PII 数据，逻辑正确）。

**场景 6（额外）：governance/run 一键治理**

```powershell
POST /api/v1/cs/memory/governance/run?tenantId=1
```

返回 `{"archivedCount":0,"purgedHighPiiCount":0}`（数据已清空，无候选）。

验收点逐条核对：

| 验收点 | 期望 | 真实结果 |
|---|---|---|
| list API 返回客户记忆列表 | 含 archived 标记 | ✓ 3 条，archived=False |
| archive 触发归档 | archived_at 写入 | ✓ count=1，DB 验证 |
| 归档后召回自动排除 | 召回条数减少 | ✓ 3→2（archived_at IS NULL 过滤生效）|
| delete 物理删除 + CASCADE | 事件表 + embedding 表都清 | ✓ count 都 0 |
| purge 架子就位 | 返回 0（无 HIGH PII） | ✓ purgedCount=0 |
| 所有 API 强制 tenantId | 多租户硬隔离 | ✓ @RequestParam Long tenantId |

---

## 6. ★ 面试常问八股文题目

### 题目：Agent 长期记忆为什么需要主动遗忘？被动 expiresAt 不够吗？

**标准答案（分点）**：

```text
1. 被动 expiresAt 的局限：
   - 只能处理「明确知道什么时候该过期」的记忆（如优惠券活动结束）。
   - 但大量记忆没有明确过期点（ORDER_QUERIED / BUSINESS_ACTION_EXECUTED），
     如果只靠 expiresAt，这些记忆永久驻留，记忆库无限膨胀。
   - 膨胀的后果：向量召回候选集越来越大，噪声挤掉真正相关的，召回质量持续下降；
     存储/检索成本线性增长；旧记忆可能含已失效信息，召回后误导决策。

2. 主动遗忘的常见策略：
   a) 重要性衰减：importance 随时间下降，低于阈值则归档。
   b) 访问频率：长期未访问（last_accessed_at 过老）的归档。
   c) 来源优先级：模型摘要（AGENT_SUMMARY）时效最短，优先清理。
   d) PII 强制：HIGH PII 过期必须物理删除（不只是过滤）。

3. 主动遗忘 vs 被动过期：
   - 被动过期：用户/系统显式设 expiresAt，到点自动删。
   - 主动遗忘：系统按规则（importance + recency）自动判断哪些该遗忘。
   - 两者互补：被动处理"已知时效"，主动处理"未知时效但低价值"。

4. 这是 Agent 记忆和 RAG 知识库的本质区别：
   - 知识库文档稳定（售后政策几年不变），不需要遗忘。
   - Agent 记忆是个人化的、有时效的、有 PII 风险的，必须遗忘。
```

**本项目如何体现**：

```text
- archiveOldMemories：归档 importance<0.3 + (last_accessed_at<180天 OR NULL) 的事件。
  归档 = 写 archived_at（软遗忘），召回 SQL 自动 IS NULL 过滤。
- purgeExpiredHighPii：物理删除过期 HIGH PII（合规硬要求，不只是软遗忘）。
- deleteCustomerMemories：被遗忘权（客户行权时清空全部记忆）。
- markAccessed：召回后更新 last_accessed_at，让"近期访问的"不被误归档。
- 关键设计：召回链路（阶段 C）已自动尊重 archived_at，D 阶段只写 archived_at 即软遗忘，
  零侵入召回代码。embedding 行靠 FK CASCADE 自动清，删除极简。
```

**加分点 / 深挖追问**：

```text
追问 1：归档（软删除）和物理删除有什么区别？为什么不直接删？
答：归档是不参与召回但保留行，企业数据治理要求"可审计"。
    一旦有客诉/合规调查可以回溯"系统当时为什么这么做"。
    只有 PII 过期 / 被遗忘权才允许物理删除（不可恢复）。

追问 2：归档后还能恢复吗？
答：能。archived_at 是普通字段，UPDATE 设回 NULL 即恢复召回。
    物理删除（DELETE）才不可恢复。所以归档是"安全的遗忘"，物理删除是"终局"。

追问 3：为什么不直接衰减 importance 而要单独 archived_at 字段？
答：importance 是阶段 C 判断是否向量化的依据（≥0.4 才 embedding）。
    如果运行时重算 importance 并回写，会让已入库事件的向量化状态失配
    （importance 从 0.4 衰减到 0.3 后，embedding 行还在但按规则"不该有"）。
    archived_at 是独立的"是否参与召回"开关，不影响 importance 的向量化语义，
    零侵入召回代码。这是"关注点分离"。

追问 4：多实例部署时手动触发会不会有的实例漏跑？
答：手动触发是"按需跑"，不是"每实例都跑"。运维通过 API 网关调一次即可，
    请求只会被一个实例处理。如果未来要 @Scheduled 自动跑，才需要 ShedLock
    防止多实例重复执行。本学习项目单实例，手动触发最简单。

追问 5：HIGH PII 物理删除为什么不能用归档？
答：归档只是"不召回"，数据行还在 DB 里。HIGH PII（手机号/身份证原文）
    过期后必须从存储层彻底删除，否则一旦 DB 被脱库就泄露了。
    这是 GDPR / 个保法的硬要求，不是"召回质量"问题。所以 purgeExpiredHighPii
    用 DELETE 而不是 UPDATE archived_at。
```

---

## 7. 不在本阶段范围（明确划界）

```text
❌ @Scheduled 自动定时（手动 POST 触发，对齐项目风格；未来加外部调度即可）
❌ importance 衰减重算（archived_at 软遗忘已覆盖业务目标，避免向量化状态失配）
❌ PII 脱敏逻辑（当前无 HIGH PII 写入路径，purgeExpiredHighPii 架子先就位）
❌ expires_at 主动写入（当前无场景写 expires_at）
❌ 前端记忆调试面板（后端 API 已就位，前端独立任务）
❌ cs_memory_recall_log 召回日志表（独立评测任务）
❌ ShedLock 分布式锁（单实例假设，多实例时再加）
```
