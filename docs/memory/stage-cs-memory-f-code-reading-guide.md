# 客服 Agent 长期记忆治理审计代码阅读指南（阶段 F）

> 配套总结文档：`stage-cs-memory-f-summary.md`  
> 阅读对象：熟悉 Spring / MyBatis-Plus，但第一次接触“长期记忆合规治理”的工程师

---

## 1. 阅读前整体认知

阶段 F 有两条线：

```text
线 1：治理动作执行线
  CustomerMemoryController
    -> MemoryGovernanceAuditService.requireXXXAccess()
    -> MemoryGovernanceService 执行业务动作
    -> MemoryGovernanceAuditService.recordSuccess()/recordFailure()
    -> cs_memory_governance_audit

线 2：治理审计查询线
  CustomerMemoryController.listGovernanceAudits()
    -> MemoryGovernanceAuditService.requireAuditReadAccess()
    -> MemoryGovernanceAuditService.listRecentAudits()
    -> MemoryGovernanceAuditService.recordSuccess()
```

本阶段不改变 Agent 运行时记忆召回算法。它改的是治理 API 的企业级外壳：

```text
谁能操作
为什么操作
是否二次确认
操作结果怎么留证据
```

---

## 2. 基础知识

### 2.1 什么是治理审计

治理审计不是业务日志。

对比：

```text
cs_customer_memory_event
  保存客户长期记忆事实。

cs_memory_recall_log
  保存 MemoryLoad 读取了哪些记忆。

cs_memory_governance_audit
  保存人或系统对记忆治理接口做了什么操作。
```

### 2.2 什么是权限占位

完整企业权限通常来自：

```text
登录态 -> Spring Security -> RBAC/ABAC -> 方法级鉴权
```

本项目当前还没有登录系统，所以阶段 F 先用请求参数占位：

```text
operatorId
operatorRole
```

这不是最终安全边界，但能先固定接口协议和审计字段。

### 2.3 为什么有 SUCCESS / FAILED / DENIED

```text
SUCCESS：
  权限通过，业务执行成功。

FAILED：
  权限通过，但业务执行过程中抛异常。

DENIED：
  权限或参数不满足，例如缺 reason、角色不允许、DELETE 没有 confirm=true。
```

DENIED 必须保存，因为越权尝试本身就是合规事件。

---

## 3. 按执行顺序逐文件精读

## 文件 1：`docs/sql/customer-service-schema.sql`

位置：

```text
docs/sql/customer-service-schema.sql
```

### 关键代码块

```sql
CREATE TABLE IF NOT EXISTS cs_memory_governance_audit (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    action_type        VARCHAR(64) NOT NULL,
    action_status      VARCHAR(32) NOT NULL,
    target_type        VARCHAR(64) NOT NULL,
    target_customer_id BIGINT,
    operator_id        BIGINT,
    operator_role      VARCHAR(64),
    reason             TEXT,
    request_id         VARCHAR(128),
    request_json       JSONB NOT NULL DEFAULT '{}'::JSONB,
    affected_count     INT NOT NULL DEFAULT 0,
    error_message      TEXT,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);
```

### 逐块讲解

```text
tenant_id：
  治理审计必须按租户隔离。否则一个平台多租户下，审计流水无法分清归属。

action_type：
  表示做了什么，例如 LIST、DELETE_CUSTOMER、ARCHIVE_OLD、RESTORE。

action_status：
  表示结果。SUCCESS/FAILED/DENIED 是企业审计常见三分法。

target_type / target_customer_id：
  表示操作对象。租户级批处理没有单个 customerId，所以 target_customer_id 允许为空。

operator_id / operator_role：
  当前阶段来自请求参数。后续接登录态后，这两个字段仍然保留，只是来源改变。

reason：
  操作原因。长期记忆属于敏感数据，只知道“谁操作”不够，还要知道“为什么操作”。

request_json：
  保存请求快照，例如 confirm、limit、memoryEventId。
  用 JSONB 是为了后续扩展字段不改表。

affected_count：
  保存影响条数。删除 0 条和删除 100 条的风险完全不同。

error_message：
  DENIED/FAILED 时写原因，例如 confirm=true 缺失。
```

### 和其它文件的关系

```text
CsMemoryGovernanceAuditEntity 映射这张表；
MemoryGovernanceAuditService 负责插入和查询；
CustomerMemoryController 的每个治理接口都会间接写入这张表。
```

---

## 文件 2：`CsMemoryGovernanceAuditEntity`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/entity/CsMemoryGovernanceAuditEntity.java
```

### 关键代码块

```java
@TableName(value = "cs_memory_governance_audit", autoResultMap = true)
public class CsMemoryGovernanceAuditEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String requestJson;
}
```

### 逐块讲解

```text
@TableName：
  指定实体映射 cs_memory_governance_audit。

autoResultMap = true：
  MyBatis-Plus 要启用字段级 TypeHandler，必须打开它。

@TableId(type = IdType.AUTO)：
  对应 PostgreSQL BIGSERIAL 自增主键。

requestJson + JsonbTypeHandler：
  PostgreSQL jsonb 不能按普通 varchar 直接写。
  项目已有 JsonbTypeHandler，直接复用。
```

### 和其它文件的关系

```text
CsMemoryGovernanceAuditMapper 以它作为泛型；
MemoryGovernanceAuditService.record(...) 负责填充字段并 insert。
```

---

## 文件 3：`CsMemoryGovernanceAuditMapper`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/mapper/CsMemoryGovernanceAuditMapper.java
```

### 关键代码块

```java
public interface CsMemoryGovernanceAuditMapper extends BaseMapper<CsMemoryGovernanceAuditEntity> {
}
```

### 逐块讲解

```text
BaseMapper 已覆盖本阶段需要的能力：
  insert 审计流水
  selectList 查询最近审计

不写 XML 的原因：
  当前查询条件很简单，LambdaQueryWrapper 足够。
  后续如果做报表聚合，再加自定义 SQL。
```

---

## 文件 4：`MemoryGovernanceAuditService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceAuditService.java
```

### 代码块 1：动作和目标常量

```java
public static final String ACTION_LIST = "LIST";
public static final String ACTION_DELETE_CUSTOMER = "DELETE_CUSTOMER";
public static final String ACTION_RESTORE = "RESTORE";

public static final String TARGET_CUSTOMER = "CUSTOMER";
public static final String TARGET_TENANT = "TENANT";
public static final String TARGET_AUDIT_LOG = "AUDIT_LOG";
```

### 逐块讲解

```text
actionType：
  解决“这次做了什么”。

targetType：
  解决“对什么对象做”。

为什么不用 enum：
  第一版只在本服务和 Controller 内部使用字符串常量；
  数据库里也是 varchar，字符串常量更贴近落库结果。
  后续如果 actionType 变多，可以再抽 enum。
```

### 代码块 2：角色白名单

```java
private static final Set<String> READ_ROLES = Set.of("ADMIN", "SUPERVISOR", "COMPLIANCE");
private static final Set<String> MUTATION_ROLES = Set.of("ADMIN", "COMPLIANCE");
private static final Set<String> AUDIT_ROLES = Set.of("ADMIN", "COMPLIANCE");
```

### 逐块讲解

```text
READ_ROLES：
  查询客户记忆和召回日志，允许管理员、主管、合规。

MUTATION_ROLES：
  归档、清理、恢复、删除，只允许管理员和合规。

AUDIT_ROLES：
  审计日志能看到所有人的操作，敏感度更高，只允许管理员和合规。
```

这里体现的是“权限占位”，不是完整 RBAC。

### 代码块 3：GovernanceAuditCommand

```java
public record GovernanceAuditCommand(Long tenantId,
                                     String actionType,
                                     String targetType,
                                     Long targetCustomerId,
                                     Long operatorId,
                                     String operatorRole,
                                     String reason,
                                     String requestId,
                                     Map<String, Object> requestPayload) {
}
```

### 逐块讲解

```text
为什么用 record：
  一次治理请求的审计上下文应该是不可变快照。
  校验、执行业务、落审计三个步骤都传同一份上下文，避免中途被改。

requestPayload：
  保存 confirm、limit、memoryEventId 等参数。
  这些字段不一定值得单独建列，但审计时又需要保留。
```

### 代码块 4：权限校验

```java
private void requireAllowed(GovernanceAuditCommand command,
                            Set<String> allowedRoles,
                            boolean requireReason,
                            boolean requireConfirm) {
    if (command.operatorId() == null) {
        deny(command, HttpStatus.BAD_REQUEST, "operatorId is required for memory governance audit");
    }
    if (!StringUtils.hasText(command.operatorRole())) {
        deny(command, HttpStatus.BAD_REQUEST, "operatorRole is required for memory governance audit");
    }
    if (!allowedRoles.contains(command.operatorRole())) {
        deny(command, HttpStatus.FORBIDDEN,
                "operatorRole " + command.operatorRole() + " is not allowed for action " + command.actionType());
    }
    if (requireReason && !StringUtils.hasText(command.reason())) {
        deny(command, HttpStatus.BAD_REQUEST, "reason is required for memory governance audit");
    }
    if (requireConfirm && !Boolean.TRUE.equals(command.requestPayload().get("confirm"))) {
        deny(command, HttpStatus.BAD_REQUEST, "confirm=true is required for irreversible memory deletion");
    }
}
```

### 逐行讲解

```text
operatorId 校验：
  没有操作人 ID，就无法审计“谁操作”。

operatorRole 校验：
  没有角色，就无法判断是否能操作。

allowedRoles.contains：
  当前阶段的最小权限白名单。

reason 校验：
  长期记忆敏感，查询也要给出原因。

confirm 校验：
  只用于不可逆物理删除，防误删。
```

### 代码块 5：拒绝也写审计

```java
private void deny(GovernanceAuditCommand command, HttpStatus status, String message) {
    record(command, STATUS_DENIED, 0, message);
    throw new ResponseStatusException(status, message);
}
```

### 逐块讲解

```text
先 record：
  把越权或缺参数尝试写入审计表。

再 throw：
  让 Controller 返回 400/403。

为什么不是直接 throw：
  直接 throw 会丢失“有人尝试过”的证据。
```

### 代码块 6：写审计

```java
private Long record(GovernanceAuditCommand command, String status, int affectedCount, String errorMessage) {
    try {
        CsMemoryGovernanceAuditEntity audit = new CsMemoryGovernanceAuditEntity();
        audit.setTenantId(command.tenantId());
        audit.setActionType(command.actionType());
        audit.setActionStatus(status);
        audit.setTargetType(command.targetType());
        audit.setTargetCustomerId(command.targetCustomerId());
        audit.setOperatorId(command.operatorId());
        audit.setOperatorRole(command.operatorRole());
        audit.setReason(command.reason());
        audit.setRequestId(command.requestId());
        audit.setRequestJson(toJson(command.requestPayload()));
        audit.setAffectedCount(Math.max(0, affectedCount));
        audit.setErrorMessage(truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH));
        audit.setCreatedAt(LocalDateTime.now());
        audit.setTraceId(command.requestId());
        auditMapper.insert(audit);
        return audit.getId();
    } catch (RuntimeException e) {
        log.warn("长期记忆治理审计写入失败：actionType={}, status={}, error={}",
                command.actionType(), status, e.getMessage());
        return null;
    }
}
```

### 逐块讲解

```text
try/catch：
  审计是治理动作的证据，但第一版不让审计写失败反向打断已完成动作。
  生产可进一步接 outbox 或 fallback log。

affectedCount：
  用 Math.max 防止意外负数写入。

errorMessage truncate：
  避免异常堆栈或超长错误把审计表撑爆。

traceId：
  当前阶段复用 requestId；后续接 MDC/Trace 后可填真实 traceId。
```

---

## 文件 5：`MemoryGovernanceService`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/service/MemoryGovernanceService.java
```

### 关键代码块

```java
public int restoreArchivedMemory(Long tenantId, Long customerId, Long memoryEventId) {
    CsCustomerMemoryEventEntity event = eventMapper.selectOne(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
            .eq(CsCustomerMemoryEventEntity::getId, memoryEventId)
            .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
            .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
            .last("LIMIT 1"));
    if (event == null || event.getArchivedAt() == null) {
        return 0;
    }

    event.setArchivedAt(null);
    event.setUpdatedAt(LocalDateTime.now());
    eventMapper.updateById(event);
    return 1;
}
```

### 逐块讲解

```text
三重条件查询：
  id + tenantId + customerId。
  不只按 id，是为了避免跨租户/跨客户误恢复。

event == null：
  事件不存在或不属于该租户/客户，返回 0。

archivedAt == null：
  本来就没归档，也返回 0。

setArchivedAt(null)：
  清空归档时间，召回 SQL 的 archived_at IS NULL 条件会让它重新进入召回池。

不改 embedding：
  软归档没有删除 embedding，所以恢复时不需要重建向量。
```

### 和其它文件的关系

```text
CustomerMemoryController.restoreArchivedMemory 调它执行业务；
MemoryGovernanceAuditService 只负责校验和审计，不直接改记忆表。
```

---

## 文件 6：`CustomerMemoryController`

位置：

```text
src/main/java/com/example/aiagent/customer/memory/controller/CustomerMemoryController.java
```

### 代码块 1：依赖注入

```java
private final MemoryGovernanceService memoryGovernanceService;
private final MemoryGovernanceAuditService memoryGovernanceAuditService;
private final MemoryRecallLogService memoryRecallLogService;
```

### 逐块讲解

```text
MemoryGovernanceService：
  执行真实治理动作，例如归档、删除、恢复。

MemoryGovernanceAuditService：
  做权限占位和审计。

MemoryRecallLogService：
  查询阶段 E 的 MemoryLoad 召回日志。
```

### 代码块 2：LIST 治理流程

```java
MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
        tenantId,
        MemoryGovernanceAuditService.ACTION_LIST,
        MemoryGovernanceAuditService.TARGET_CUSTOMER,
        customerId,
        operatorId,
        operatorRole,
        reason,
        requestId,
        payload);
memoryGovernanceAuditService.requireReadAccess(command);
try {
    List<Map<String, Object>> result = memoryGovernanceService.listCustomerMemories(tenantId, customerId, effectiveLimit);
    memoryGovernanceAuditService.recordSuccess(command, result.size());
    return result;
} catch (RuntimeException e) {
    memoryGovernanceAuditService.recordFailure(command, e);
    throw e;
}
```

### 逐块讲解

```text
command：
  把本次请求变成审计上下文。

requireReadAccess：
  校验 operatorId/operatorRole/reason。

try 里执行业务：
  权限通过后才真正查客户记忆。

recordSuccess：
  affectedCount 写 result.size()。

recordFailure：
  如果查询异常，写 FAILED 后继续抛给全局异常处理器。
```

### 代码块 3：DELETE 二次确认

```java
payload.put("confirm", confirm);
MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(...);
memoryGovernanceAuditService.requireConfirmedDeleteAccess(command);
```

### 逐块讲解

```text
confirm 放入 payload：
  审计表 request_json 会记录当时 confirm 是 true 还是 false。

requireConfirmedDeleteAccess：
  比普通写操作多检查 confirm=true。

confirm=false：
  不会执行 deleteCustomerMemories；
  会写 DELETE_CUSTOMER / DENIED 审计；
  返回 400。
```

### 代码块 4：审计查询接口

```java
@GetMapping("/governance/audits")
public List<Map<String, Object>> listGovernanceAudits(...) {
    MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
            tenantId,
            MemoryGovernanceAuditService.ACTION_LIST_AUDIT,
            MemoryGovernanceAuditService.TARGET_AUDIT_LOG,
            null,
            operatorId,
            operatorRole,
            reason,
            requestId,
            payload);
    memoryGovernanceAuditService.requireAuditReadAccess(command);
    List<Map<String, Object>> result = memoryGovernanceAuditService.listRecentAudits(tenantId, targetOperatorId, actionType, limit);
    memoryGovernanceAuditService.recordSuccess(command, result.size());
    return result;
}
```

### 逐块讲解

```text
ACTION_LIST_AUDIT：
  查询审计日志本身也是治理动作，所以也写审计。

TARGET_AUDIT_LOG：
  表示目标不是客户记忆，而是审计流水。

requireAuditReadAccess：
  只允许 ADMIN/COMPLIANCE。

listRecentAudits：
  支持按 targetOperatorId 和 actionType 过滤最近审计。
```

---

## 4. 阶段总流程图

```text
HTTP 请求
  |
  |-- 带 tenantId / operatorId / operatorRole / reason / requestId
  v
CustomerMemoryController
  |
  |-- 组装 GovernanceAuditCommand
  v
MemoryGovernanceAuditService.requireXXXAccess()
  |
  |-- 缺 operatorId / role / reason / confirm
  |      |
  |      v
  |   record DENIED -> throw ResponseStatusException(400/403)
  |
  |-- 校验通过
  v
MemoryGovernanceService / MemoryRecallLogService
  |
  |-- 执行业务：list / archive / purge / delete / restore / audit-list
  v
MemoryGovernanceAuditService.recordSuccess()
  |
  v
cs_memory_governance_audit
```

---

## 5. 阅读完成自测题（带答案）

### 1. 阶段 F 为什么不直接接 Spring Security？

答案：因为当前主线是长期记忆治理能力，完整认证会引入登录、JWT、RBAC、过滤器链等额外复杂度。阶段 F 先用 operatorId/operatorRole 固定接口契约，后续可把参数来源替换成登录态。

### 2. DENIED 为什么也要落库？

答案：越权尝试或缺少 confirm 的请求本身就是安全事件。审计不仅记录成功操作，也记录被拒绝的敏感操作尝试。

### 3. DELETE_CUSTOMER 比 ARCHIVE_OLD 多了什么校验？

答案：DELETE_CUSTOMER 必须 `confirm=true`，因为它是不可逆物理删除；ARCHIVE_OLD 是软归档，不要求 confirm。

### 4. 为什么查询客户记忆也要求 reason？

答案：长期记忆可能包含敏感信息。企业审计要能回答“谁为什么看过客户记忆”，所以 LIST 也要求 reason。

### 5. `request_json` 为什么用 JSONB？

答案：治理请求参数会不断扩展，例如 confirm、limit、memoryEventId、approvalId、ticketNo。JSONB 能保存快照并支持扩展，不需要每次加字段都改表。

### 6. `restoreArchivedMemory` 为什么按 id + tenantId + customerId 三重条件查？

答案：防止跨租户或跨客户误恢复。只按 memoryEventId 虽然能命中主键，但治理 API 必须显式守住租户和客户边界。

### 7. 为什么 `request_id` 没有唯一约束？

答案：当前 requestId 用于追踪，不表达幂等。同一个工单或请求链路可能触发多次治理动作，唯一约束反而会让审计插入失败。

### 8. 审计写入失败为什么没有抛出异常？

答案：第一版为了不让审计旁路反向打断已完成治理动作，只记录 warn 并返回 null。生产级可继续加 fallback log、MQ 或 outbox。

