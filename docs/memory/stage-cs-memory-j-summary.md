# 阶段 J 总结:自动化回归测试与数据集固化

> 对应增强路线:`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 J
> 目标:把阶段 A-I 主要靠 curl/DB 人工验收的长期记忆能力，固化成可重复执行的自动化回归测试。

---

## 1. 本阶段做了什么(执行顺序 + 文件清单)

```text
1. 先复核阶段 I:
   - 文档完整度通过
   - 发现 MemoryEvalService 缺少 dataset tenantId 校验
   - 补 service 层校验 + 单测
2. 新增 CustomerAgentEventMemoryServiceTest:
   - ORDER_QUERIED 不投递 embedding outbox
   - RETURN_ELIGIBILITY_CHECKED 投递 embedding outbox
   - 写入失败不抛出
3. 新增 MemoryGovernanceServiceTest:
   - archiveOldMemories 查询条件包含 tenant/importance/archived/last_accessed
   - deleteCustomerMemories 删除条件包含 tenant/customer
   - purgeExpiredHighPii 删除条件包含 tenant/pii_level/expires_at
4. 新增 MemoryRecallLogServiceTest:
   - candidates_json 正确序列化
   - adopted_ids 正确提取
   - 日志写失败不影响主链路
5. 更新路线图，标记阶段 J 完成
```

---

## 2. 为什么要做(解决什么真实问题)

阶段 A-I 已经形成长期记忆生产链路，但之前大量验收依赖人工 curl、数据库查询和文档复盘。
这对学习很好，但对企业级维护还不够。

不补自动化回归的代价:

```text
1. 改 importance 阈值时，可能把 ORDER_QUERIED 误向量化，导致向量库被低价值查询污染
2. 改 Outbox 时，可能让 RETURN_ELIGIBILITY_CHECKED 这类关键事件不再进入向量索引
3. 改治理 SQL 时，最危险的是删错租户/客户/PII 范围
4. 改召回日志时，可能丢失 adopted_ids，后续 Eval Runner 就没法离线算指标
5. Eval Runner 如果少 tenant 校验，多租户场景会留下越权风险
```

阶段 J 的本质是把“我跑过一次没问题”升级为“以后每次改代码都能自动守住这些协议”。

---

## 3. 这么做的原因(设计取舍)

### 3.1 为什么优先写服务层单测

```text
Controller/API 测试适合验证 HTTP 协议；
本阶段要守住的是业务协议:
  - 是否投递 outbox
  - 是否吞掉旁路异常
  - 是否带 tenant/customer 删除条件
  - 是否正确抽取 adoptedIds

这些协议都在 service 层，Mockito 单测更快、更稳定，也不依赖本机数据库状态。
```

### 3.2 为什么治理测试要断言 SQL 片段

治理服务最怕“误删范围扩大”。返回 count=3 本身不能证明 SQL 条件正确，必须确认 wrapper
里含有关键列:

```text
deleteCustomerMemories: tenant_id + customer_id
purgeExpiredHighPii:    tenant_id + pii_level + expires_at
archiveOldMemories:    tenant_id + importance + archived_at + last_accessed_at
```

纯 Mockito 环境没有 MyBatis-Plus 的实体列缓存，所以测试里手动调用 `TableInfoHelper.initTableInfo`。
这不是业务代码需要的东西，只是让单测能稳定把 Lambda getter 解析成真实列名。

### 3.3 为什么不把 J 做成数据库集成测试

第一版选择单测而不是 Testcontainers/真实 PostgreSQL，原因是当前缺口是“回归护栏”，不是验证数据库驱动。

```text
单测优点:
  - 跑得快
  - 离线可跑
  - 能精准定位是哪条业务协议坏了

集成测试后续可以补:
  - BIGINT[] TypeHandler 真正落库/读取
  - JSONB 字段真实查询
  - FK CASCADE 删除 embedding/outbox
```

### 3.4 为什么阶段 I 补丁放在本次一起做

用户要求“先评估 I 阶段是否还有问题，如果没有问题再开发 J”。复核发现 I 阶段只有一个明确问题：
Eval Runner 缺少 dataset 租户归属校验。它属于 I 阶段质量补丁，先修再做 J，避免在有已知风险的基础上继续推进。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/customer/memory/eval/service/MemoryEvalService.java` | 修改 | 阶段 I 补丁:runEvaluation 校验 dataset tenantId |
| `src/test/java/com/example/aiagent/customer/memory/eval/service/MemoryEvalServiceTest.java` | 修改 | 新增跨租户 dataset 拒绝执行单测 |
| `src/test/java/com/example/aiagent/customer/memory/service/CustomerAgentEventMemoryServiceTest.java` | 新增 | 固化事件写入、选择性 embedding、旁路异常协议 |
| `src/test/java/com/example/aiagent/customer/memory/service/MemoryGovernanceServiceTest.java` | 新增 | 固化治理 SQL 的 tenant/customer/PII 范围条件 |
| `src/test/java/com/example/aiagent/customer/memory/service/MemoryRecallLogServiceTest.java` | 新增 | 固化 recall log JSON/数组/异常降级协议 |
| `docs/memory/stage-cs-memory-i-summary.md` | 修改 | 记录 I 阶段复核补丁 |
| `docs/memory/stage-cs-memory-j-summary.md` | 新增 | 本阶段总结文档 |
| `docs/memory/stage-cs-memory-j-code-reading-guide.md` | 新增 | 本阶段代码阅读指南 |
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 修改 | 标记阶段 J 已完成 |

---

## 5. 验收结果

### 5.1 定向测试(通过)

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" "-Dtest=MemoryEvalServiceTest,CustomerAgentEventMemoryServiceTest,MemoryGovernanceServiceTest,MemoryRecallLogServiceTest" test -o
```

```text
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

说明:

```text
MemoryEvalServiceTest: 5 个 case(I 阶段原 4 个 + tenant 校验 1 个)
CustomerAgentEventMemoryServiceTest: 3 个 case
MemoryGovernanceServiceTest: 3 个 case
MemoryRecallLogServiceTest: 2 个 case
```

### 5.2 全量验证

编译验证:

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" compile -o | Select-String -Pattern "BUILD SUCCESS|BUILD FAILURE|Total time"
```

```text
[INFO] BUILD SUCCESS
[INFO] Total time:  2.922 s
```

全量测试:

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" test -o | Select-String -Pattern "Tests run:|BUILD SUCCESS|BUILD FAILURE|Total time"
```

```text
[INFO] Tests run: 96, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  11.426 s
```

说明:测试日志里的 WARN 来自故意模拟的异常降级场景，例如 embedding service down、记忆写入失败、
召回日志写入失败；这些 WARN 对应的测试均通过。

---

## 6. ★ 一道面试常问八股文题目

### 题目

单元测试、集成测试、端到端测试有什么区别？在后端项目里应该如何设计测试金字塔？

### 标准答案

```text
1. 单元测试:
   - 测一个类/一个方法的业务逻辑
   - 依赖用 mock/stub 隔离
   - 速度最快，适合覆盖边界条件和异常分支

2. 集成测试:
   - 测多个组件组合后的行为
   - 常见依赖真实数据库、消息队列、缓存或 Testcontainers
   - 适合验证 SQL、事务、TypeHandler、序列化、外键等基础设施问题

3. 端到端测试:
   - 从 HTTP/API/UI 入口模拟真实用户路径
   - 覆盖面最大，但最慢、最脆弱
   - 适合验证关键主流程，不适合覆盖大量边界

4. 测试金字塔:
   - 底层大量单元测试，保证业务规则快速回归
   - 中层少量集成测试，验证基础设施和跨组件协议
   - 顶层少量 E2E，验证最核心用户路径
```

### 本项目如何体现

```text
阶段 A-I:
  - 大量 curl + DB 验证，偏 E2E/人工集成验收

阶段 J:
  - 新增服务层单测，固化长期记忆最关键的业务协议
  - EventMemoryServiceTest 固化“哪些事件向量化”
  - GovernanceServiceTest 固化“删除/归档不能越界”
  - RecallLogServiceTest 固化“Eval 所需日志字段不能丢”
```

### 加分点 / 深挖追问

```text
Q: 为什么治理服务只做 Mockito 单测还不够？
A: 因为 Mockito 能验证 wrapper 里有关键列，但不能证明 SQL 在 PostgreSQL 上真实执行正确。
   后续应补 Testcontainers，验证 BIGINT[]/JSONB/FK CASCADE/索引等数据库行为。

Q: 为什么不全做 E2E？
A: E2E 慢且定位成本高。比如 adopted_ids 提取错了，服务层单测一眼能定位；
   E2E 只会告诉你最终评测指标不对，中间要查很多层。
```
