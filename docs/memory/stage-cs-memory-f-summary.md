# 阶段 F 总结：治理 API 权限与操作审计

> 对应增强路线：`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 F  
> 目标：把长期记忆治理接口从“能手动操作”升级为“有权限占位、有二次确认、有审计证据”

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

```text
1. 在 customer-service-schema.sql 新增 cs_memory_governance_audit 表、注释与索引
2. 新增 CsMemoryGovernanceAuditEntity，映射治理审计表
3. 新增 CsMemoryGovernanceAuditMapper
4. 新增 MemoryGovernanceAuditService：
   - 统一构造治理审计上下文
   - 校验 operatorId/operatorRole/reason/confirm
   - 写 SUCCESS / FAILED / DENIED 审计流水
   - 提供审计日志查询能力
5. 改造 MemoryGovernanceService：
   - 新增 restoreArchivedMemory，支持误归档记忆恢复
6. 改造 CustomerMemoryController：
   - 所有治理接口增加 operatorId/operatorRole/reason/requestId
   - DELETE 增加 confirm=true
   - list / recall-log / archive / purge / run / restore / audit-list 全部落审计
7. 更新 memory-enterprise-hardening-roadmap.md：
   - 标记阶段 E/F 已完成，阶段 G 为下一步
8. 同步本地 PostgreSQL 容器建表并做接口验收
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 D 的治理 API 已经能做：

```text
list / archive / purge / delete
```

但这还不是企业级方案。

特别是这个接口：

```http
DELETE /api/v1/cs/memory/customers/{customerId}?tenantId=1
```

它是物理删除，embedding 行还会通过 FK CASCADE 一起清掉。没有权限和审计时，生产会有三个硬伤：

```text
1. 不知道是谁删的
2. 不知道为什么删
3. 不知道删了多少、失败或拒绝原因是什么
```

长期记忆里可能包含客户偏好、投诉历史、售后结论、PII 线索。企业系统必须能证明：

```text
谁，在什么时候，因为什么理由，对哪个租户/客户，执行了什么治理动作，结果如何。
```

本阶段补的是长期记忆系统的“合规操作台地基”。

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么先做“权限占位”，不直接接 Spring Security

当前项目是学习导向的 Agent 后端，主线是记忆内核机制。直接接完整认证体系会引入登录态、JWT、RBAC 表、过滤器链、前端登录流，阶段过大。

本阶段先固定接口契约：

```text
operatorId
operatorRole
reason
requestId
```

这样后续接 Spring Security 时，只需要把这些字段从请求参数迁移到认证上下文，不需要重写治理业务逻辑。

### 3.2 为什么 DENIED 也要写审计

越权访问本身就是安全事件。

例如：

```text
SUPERVISOR 尝试物理删除客户记忆
DELETE 缺少 confirm=true
```

这些请求虽然没有真正执行，但企业审计要能看到“有人尝试过”。所以本阶段定义三种状态：

```text
SUCCESS：执行成功
FAILED：执行中异常
DENIED：权限/参数校验拒绝
```

### 3.3 为什么查询接口也要求 reason

查询客户长期记忆不是普通读操作。它可能暴露客户投诉、偏好、售后历史、PII 线索。

所以本阶段对 LIST / LIST_RECALL_LOG / LIST_AUDIT 也要求：

```text
reason=case-review
```

这能回答合规问题：

```text
这个人为什么看过客户记忆？
```

### 3.4 为什么 DELETE 必须 confirm=true

`deleteCustomerMemories` 是不可逆物理删除。

本阶段的二次确认是：

```text
confirm=true
```

未来可以升级为：

```text
confirmationCode
approvalId
ticketNo
```

但第一版先把“破坏性动作必须二次确认”的协议固定下来。

### 3.5 为什么 request_id 不做唯一约束

`request_id` 用来串联前端请求、工单、审批单或 trace，不用于强幂等。

不加唯一约束的原因：

```text
1. 同一个工单可能触发多次治理动作
2. 接口失败重试不应因为审计 requestId 重复而插入失败
3. 当前阶段关注可追溯，不做幂等语义
```

### 3.6 为什么新增 RESTORE

阶段 D 的 archive 是软遗忘：

```sql
archived_at = now()
```

召回 SQL 通过：

```sql
archived_at IS NULL
```

把它排除出召回池。

软遗忘天然应该可恢复，所以本阶段新增：

```text
POST /customers/{customerId}/memories/{memoryEventId}/restore
```

它只清空 `archived_at`，不改 content/embedding。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_memory_governance_audit 表、注释和索引 |
| `src/main/java/com/example/aiagent/customer/memory/entity/CsMemoryGovernanceAuditEntity.java` | 新增 | 治理审计实体，映射 operator/reason/requestJson/affectedCount |
| `src/main/java/com/example/aiagent/customer/memory/mapper/CsMemoryGovernanceAuditMapper.java` | 新增 | 治理审计 BaseMapper |
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceAuditService.java` | 新增 | 权限占位校验 + SUCCESS/FAILED/DENIED 审计落库 |
| `src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceService.java` | 修改 | 新增 restoreArchivedMemory，恢复误归档记忆 |
| `src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java` | 修改 | 所有治理 API 增加 operator/reason/confirm 审计流程 |
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 修改 | 标记阶段 E/F 完成，阶段 G 为下一阶段 |
| `docs/memory/stage-cs-memory-f-summary.md` | 新增 | 本阶段总结 |
| `docs/memory/stage-cs-memory-f-code-reading-guide.md` | 新增 | 本阶段代码阅读指南 |

---

## 5. 验收结果

### 5.1 编译验证（通过）

命令：

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" compile -q -o
```

真实输出：

```text
Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8
Exit code: 0
```

### 5.2 测试验证（通过）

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

### 5.3 数据库建表验证（通过）

命令：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "\d cs_memory_governance_audit"
```

关键真实输出：

```text
Table "public.cs_memory_governance_audit"
Column             | Type
-------------------+-----------------------------
id                 | bigint
tenant_id          | bigint
action_type        | character varying(64)
action_status      | character varying(32)
target_type        | character varying(64)
target_customer_id | bigint
operator_id        | bigint
operator_role      | character varying(64)
reason             | text
request_id         | character varying(128)
request_json       | jsonb
affected_count     | integer
error_message      | text
created_at         | timestamp without time zone
trace_id           | character varying(128)
```

索引也已创建：

```text
idx_cs_mem_gov_audit_action_status
idx_cs_mem_gov_audit_operator
idx_cs_mem_gov_audit_request
idx_cs_mem_gov_audit_tenant_time
```

### 5.4 接口验收（通过）

当前 `8081` 已有进程监听，所以临时用 `18081` 启动本次代码。

启动关键输出：

```text
Tomcat initialized with port 18081 (http)
Tomcat started on port 18081 (http) with context path '/'
Started AiAgentApplication in 5.953 seconds
```

#### 5.4.1 LIST 成功审计

命令：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/customers/999999?tenantId=1&limit=5&operatorId=100&operatorRole=COMPLIANCE&reason=stage-f-read-check&requestId=REQ-STAGE-F-READ'
```

结果：当前本地库没有 memory event，接口返回空列表，审计落库 `LIST / SUCCESS / affected_count=0`。

#### 5.4.2 DELETE 缺 confirm 被拒绝

命令：

```powershell
Invoke-RestMethod -Method Delete -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/customers/999999?tenantId=1&operatorId=100&operatorRole=COMPLIANCE&reason=stage-f-delete-denied-check&requestId=REQ-STAGE-F-DENIED&confirm=false'
```

真实输出：

```text
STATUS=400
```

数据库审计记录：

```text
DELETE_CUSTOMER | DENIED | confirm=true is required for irreversible memory deletion
```

#### 5.4.3 审计查询接口

命令：

```powershell
Invoke-RestMethod -Method Get -Uri 'http://127.0.0.1:18081/api/v1/cs/memory/governance/audits?tenantId=1&limit=10&operatorId=100&operatorRole=COMPLIANCE&reason=stage-f-audit-check&requestId=REQ-STAGE-F-AUDIT'
```

关键真实返回：

```json
{
  "actionType": "LIST",
  "actionStatus": "SUCCESS",
  "operatorId": 100,
  "requestId": "REQ-STAGE-F-READ",
  "affectedCount": 0
}
```

数据库最终确认：

```text
 id |   action_type   | action_status | operator_id | operator_role |     request_id     | affected_count | error_message
----+-----------------+---------------+-------------+---------------+--------------------+----------------+-----------------------------------------------------------
  1 | DELETE_CUSTOMER | DENIED        |         100 | COMPLIANCE    | REQ-STAGE-F-DENIED |              0 | confirm=true is required for irreversible memory deletion
  2 | LIST            | SUCCESS       |         100 | COMPLIANCE    | REQ-STAGE-F-READ   |              0 |
  3 | LIST_AUDIT      | SUCCESS       |         100 | COMPLIANCE    | REQ-STAGE-F-AUDIT  |              2 |
```

临时 `18081` 服务已关闭，只剩 `TIME_WAIT`，没有遗留监听进程。

---

## 6. ★ 一道面试常问八股文题目

### 题目

在包含长期记忆的 AI Agent 系统里，为什么“被遗忘权”不能只实现一个 DELETE 接口？企业级记忆治理审计应该怎么设计？

### 标准答案

```text
1. DELETE 只是数据动作，不等于合规闭环
   企业需要证明谁删了、为什么删、何时删、删了多少、是否经过确认。

2. 破坏性动作必须有权限控制
   至少区分 ADMIN / SUPERVISOR / COMPLIANCE。
   普通客服或主管不应随意物理删除客户长期记忆。

3. 物理删除必须有二次确认
   confirm=true、confirmationCode、approvalId 或工单号都可以。
   目的是防误删、防脚本误调用。

4. 审计要记录成功、失败、拒绝
   SUCCESS 说明执行结果；
   FAILED 说明业务异常；
   DENIED 说明越权或参数不满足。

5. 审计内容要结构化
   actionType、operatorId、operatorRole、reason、requestId、requestJson、affectedCount、createdAt。

6. 查询也要审计
   长期记忆可能包含敏感信息，“谁看过客户记忆”同样要可追溯。
```

### 本项目如何体现

```text
cs_memory_governance_audit：
  保存治理动作流水。

MemoryGovernanceAuditService：
  统一做 operatorRole 校验、reason 校验、confirm 校验和审计落库。

CustomerMemoryController：
  所有治理接口都先构造 GovernanceAuditCommand，再执行 requireXXXAccess，最后写 SUCCESS/FAILED/DENIED。

deleteCustomerMemories：
  必须 confirm=true，否则直接 400，并写 DELETE_CUSTOMER / DENIED 审计。
```

### 加分点 / 深挖追问

```text
1. 为什么 request_id 不做唯一约束？
   因为它用于追踪，不一定表达幂等；同一工单可能触发多次治理动作。

2. 为什么 DENIED 也要审计？
   越权尝试本身就是安全事件。

3. 为什么审计写失败不应影响已完成动作？
   第一版为了主链路可用性，审计失败只 warn；生产可补 fallback log / MQ / outbox。

4. 下一步怎么升级？
   接 Spring Security / RBAC，把 operatorId/operatorRole 从请求参数迁移到认证上下文；
   接 PII 识别和 expires_at，让 HIGH PII 清理端到端生效。
```

