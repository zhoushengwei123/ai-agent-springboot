# Stage 18 Human Approval / pending_action 安全动作链路代码阅读指南

> 配套总结文档：`docs/study-notes/stage-18-human-approval-summary.md`
> 本指南假设你已经读过 stage-17（Spring AI Tool Calling）的阅读指南，熟悉 `CustomerAgentTools` / `CustomerAgentToolContext` / ToolCallingAdvisor 的基本机制。

---

## 1. 阅读前整体认知

阶段 5.6 在阶段 5.5 的「只读 Tool Calling」基础上，加了「动作请求工具」和「待审批动作链路」。
整体有 **三条主线**，建议按顺序读：

```text
主线 A（动作生命周期）：
  BusinessActionService.createPendingAction
    → 生成 cs_business_action + cs_pending_action + cs_action_audit
    → 用户/主管放行
    → BusinessActionExecutor.approveAndExecute（三事务隔离）
    → 业务 Service 执行
    → SUCCEEDED / FAILED

主线 B（模型如何「提议」动作）：
  CustomerAgentActionChatService.chat
    → ChatClient.tools(customerAgentTools, customerAgentActionTools)
    → 模型自主调用 proposeCreateAfterSales / proposeIssueCoupon / proposeCreateInvoice
    → 工具内部只生成 pending_action，不执行业务
    → 返回给模型 pendingActionId / confirmToken / nextStep

主线 C（HTTP 入口）：
  POST /api/v1/cs/agent/chat-with-actions          ← 模型提议入口
  GET  /api/v1/cs/pending-actions                   ← 待审批列表
  GET  /api/v1/cs/pending-actions/{id}              ← 详情（含审计流水）
  POST /api/v1/cs/pending-actions/{id}/confirm      ← 用户确认（仅低风险）
  POST /api/v1/cs/pending-actions/{id}/approve      ← 主管审批（高风险必须走这条）
  POST /api/v1/cs/pending-actions/{id}/reject       ← 拒绝
  POST /api/v1/cs/pending-actions/{id}/cancel       ← 取消
  POST /api/v1/cs/pending-actions/expire-overdue    ← 过期扫描
```

执行顺序概览（用户场景）：

```text
用户「我要退掉 RO-000001，质量问题」
  → 主线 B：模型自主 proposeCreateAfterSales
  → 主线 A：生成 pending_action（PENDING_APPROVAL）
  → 主线 C：用户 POST /confirm
  → 主线 A：approveAndExecute 三事务推进 → 业务执行 → SUCCEEDED
```

---

## 2. 基础知识

### 2.1 什么是 Human-in-the-loop（HITL）

AI 系统里有一类动作（退款、发券、开票、删除、转账）一旦执行就很难撤销，
生产上不允许模型「自己决定做完」。
HITL 的核心契约是：

```text
模型只能「提议」（propose），不能「执行」（execute）；
执行权交给人类（用户确认或主管审批），由后端在审批通过后才真正调用业务系统。
```

本项目用三张表落地这个契约：

| 表 | 角色 |
|---|---|
| `cs_business_action` | 动作主体：动作类型、状态、请求/响应快照、风险等级 |
| `cs_pending_action` | 审批单：审批状态、过期时间、审批人 |
| `cs_action_audit` | 不可篡改的审计流水：CREATED/APPROVAL_REQUESTED/APPROVED/REJECTED/EXECUTED/FAILED |

### 2.2 和阶段 5.5 的关系

```text
阶段 5.5（只读工具）：模型自主查询订单、物流、RAG、退款资格，不改业务状态。
阶段 5.6（动作工具）：模型自主「提议」退款/发券/开票，但不执行；
                    执行权交给 pending_action 链路。
```

阶段 5.5 的 `/chat-tool-calling` **保留不动**（双轨并存原则）；
阶段 5.6 新增 `/chat-with-actions` 同时挂载只读工具和动作请求工具。

### 2.3 为什么审批推进 + 业务执行要拆三个事务（本阶段最难点）

详见总结文档第 3.2 节和八股文。一句话：

```text
业务 Service 抛 RuntimeException 时 Spring 会把当前事务标记 rollback-only，
即使外层 catch 了异常，后续 commit 仍会抛 UnexpectedRollbackException，
导致想写的 FAILED 状态也被回滚。
解法：用三个独立 REQUIRES_NEW 事务把「状态推进」「业务执行」「落最终状态」隔离开。
```

读代码时如果看到 `BusinessActionExecutor` 里有 `advanceToApproved` / `executeBusinessInTx` / `recordSucceeded` / `recordFailed` 四个 `@Transactional(REQUIRES_NEW)` 方法，
而 `approveAndExecute` 本身**没有** `@Transactional`，就是这个设计。

---

## 3. 按执行顺序逐文件精读

### 3.1 三张表的实体：`customer/approval/entity/*`

文件位置：
- `src/main/java/com/example/aiagent/customer/approval/entity/CsBusinessActionEntity.java`
- `src/main/java/com/example/aiagent/customer/approval/entity/CsPendingActionEntity.java`
- `src/main/java/com/example/aiagent/customer/approval/entity/CsActionAuditEntity.java`

这三个实体都按 `CsRetailAfterSalesCaseEntity` 的模式写：

```java
@TableName(value = "cs_business_action", autoResultMap = true)
public class CsBusinessActionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;          // 多租户隔离
    private String actionStatus;    // 状态机核心字段
    // ...
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String requestPayload;  // JSONB 快照
}
```

关键点：
1. `autoResultMap = true` 是用 `JsonbTypeHandler` 的前提（MyBatis-Plus 要求）。
2. `request_payload` / `response_payload` / `audit_payload` 都是 JSONB，存的是 JSON 字符串，
   读出来后用 `ObjectMapper.readValue(..., new TypeReference<Map<String,Object>>(){})` 反序列化。
3. 类注释里明确写了「职责边界」和「协作对象」，符合 AGENTS.md 硬性要求。

读这三个实体时重点理解：
- `cs_business_action.actionStatus` 的状态机（DRAFT→PENDING_APPROVAL→APPROVED→EXECUTING→SUCCEEDED/FAILED/REJECTED/CANCELLED/EXPIRED）。
- `cs_pending_action.approvalStatus` 的状态机（PENDING→APPROVED/REJECTED/EXPIRED/CANCELLED）。
- 为什么 business_action 和 pending_action 拆两张表（1:N，一个动作可能多次挂审批）。
- 为什么 cs_action_audit 只追加不修改（不可篡改审计）。

### 3.2 DTO 层：`customer/approval/dto/*`

本阶段 DTO 分三类：

**内部命令**（工具层 → Service）：
- `CreateActionCommand` — 创建待审批动作的命令，含 tenantId/customerId/conversationId/actionType/requestPayload/approvalReason。

**给模型的结果**（工具 → 模型）：
- `CreateActionResult` — 含 pendingActionId/actionNo/confirmToken/riskLevel/requiresHumanApproval/nextStep。
- `PendingActionSummary` — Agent 响应里的动作摘要（不含 confirmToken）。

**HTTP 请求/响应**：
- `ConfirmActionRequest` / `ApproveActionRequest` / `RejectActionRequest` / `CancelActionRequest`
- `PendingActionResponse`（列表项）/ `PendingActionDetailResponse`（详情，含 payload 和审计）
- `ExecuteActionResult`（确认/审批接口的返回值）

读 DTO 时注意：
- `ConfirmActionRequest` 有 `confirmToken` 字段，`ApproveActionRequest` 没有 —— 因为审批人身份由 supervisorId 保证，不需要 token。
- `PendingActionDetailResponse` 的 `requestPayload` 在 Service 里会主动剔除 `_confirmToken` 字段（见 `BusinessActionService.getDetail`），安全。

### 3.3 状态机核心：`BusinessActionService`

文件位置：`src/main/java/com/example/aiagent/customer/approval/service/BusinessActionService.java`

这个类是 pending_action 链路的「大脑」。按方法读：

**`createPendingAction(CreateActionCommand)`** —— 模型 propose 入口：

```java
@Transactional
public CreateActionResult createPendingAction(CreateActionCommand command) {
    // 第 1 步：风险判定（金额阈值 + 投诉风险覆盖）
    RiskAssessment risk = assessRisk(command.actionType(), command.requestPayload());
    // 第 2 步：写 cs_business_action（DRAFT→PENDING_APPROVAL）
    // 第 3 步：写 cs_pending_action（PENDING + confirmToken + expiresAt）
    // 第 4 步：把 confirmToken 写回 request_payload（这样确认时能比对）
    // 第 5 步：追加两条审计（CREATED + APPROVAL_REQUESTED）
    // 第 6 步：返回给工具层
}
```

关键设计：`confirmToken` 是用 `UUID.randomUUID()` 现场生成，写入 `request_payload._confirmToken`。
为什么不单独建一张 token 表？因为 token 只需要在「创建」和「确认」两个时刻被读到，
存在 payload 里够用，且和动作快照一起落库，审计更完整。

**`assessRisk(actionType, payload)`** —— 风险判定规则：

```java
private RiskAssessment assessRisk(String actionType, Map<String, Object> payload) {
    // 第 1 步：如果工具层传了显式 riskLevel（投诉场景强制 HIGH），直接采用
    String explicitRisk = readString(payload, "riskLevel");
    if (StringUtils.hasText(explicitRisk)) { ... }
    // 第 2 步：按金额判定（≥500 → HIGH，必须人工审批）
    BigDecimal amount = readAmountForRisk(actionType, payload);
    if (amount != null && amount.compareTo(HIGH_RISK_AMOUNT_THRESHOLD) >= 0) {
        return new RiskAssessment(RISK_HIGH, true);
    }
    // 第 3 步：未知动作类型保守判 CRITICAL
    return new RiskAssessment(RISK_LOW, false);
}
```

**`confirmByUser(pendingActionId, tenantId, confirmToken, operatorId)`** —— 用户自助确认：

注意这个方法**没有 `@Transactional`**！它只做读校验，校验通过后委托给 `BusinessActionExecutor.approveAndExecute`。

```java
public ExecuteActionResult confirmByUser(...) {
    // 第 1 步：加载并校验审批单（租户隔离）
    // 第 2 步：状态必须是 PENDING
    // 第 3 步：未过期检查（过期则 markExpiredAndThrow）
    // 第 4 步：高风险阻断（requiresApproval=true → 抛异常）
    // 第 5 步：校验 confirmToken（不匹配 → 抛异常）
    // 第 6 步：委托给 executor.approveAndExecute（REQUIRES_NEW）
}
```

为什么 `confirmByUser` 不加事务：因为它要调用 `executor.approveAndExecute`（REQUIRES_NEW），
如果 `confirmByUser` 自己也是事务，外层事务会持有 business_action 行锁，
内层 REQUIRES_NEW 想更新同一行会等待锁，甚至死锁（实际踩过这个坑）。
让 `confirmByUser` 非事务，锁的问题就消失了。

**`reject` / `cancel` / `expireOverdue`** —— 都是直接落库的简单方法，带 `@Transactional`。

### 3.4 三事务执行器：`BusinessActionExecutor`（本阶段最难文件）

文件位置：`src/main/java/com/example/aiagent/customer/approval/service/BusinessActionExecutor.java`

**先读类注释**（很长，但必须读完），它把「为什么拆三个事务」的来龙去脉讲清楚了。
核心理解：

```text
approveAndExecute（非事务编排器）
  ├─ advanceToApproved（REQUIRES_NEW）   提交：APPROVED + EXECUTING + 审计
  ├─ executeBusiness（非事务）→ executeBusinessInTx（REQUIRES_NEW）
  │      业务调用；成功 commit 业务结果，失败时本事务被标记 rollback-only
  │      外层 executeBusiness 用 catch 兜住 commit 时抛的 UnexpectedRollbackException
  └─ recordSucceeded / recordFailed（REQUIRES_NEW） 又一个独立事务写最终状态
```

**`approveAndExecute`（非事务编排器）**：

```java
public ExecuteActionResult approveAndExecute(Long pendingId, Long operatorId, String operatorType, String operatorComment) {
    // 第 1 步：advanceToApproved —— 独立事务提交 APPROVED + EXECUTING
    CsBusinessActionEntity action = advanceToApproved(pendingId, operatorId, operatorType, operatorComment);
    // 第 2 步：executeBusiness —— 独立事务执行业务，返回 DispatchOutcome（success/failure）
    DispatchOutcome outcome = executeBusiness(action.getId(), action.getActionType(),
            action.getTenantId(), action.getRequestPayload());
    // 第 3 步：根据成败，又一个独立事务写 SUCCEEDED 或 FAILED
    if (outcome.success()) {
        return recordSucceeded(action.getId(), operatorId, operatorType, outcome.result());
    } else {
        return recordFailed(action.getId(), operatorId, operatorType, outcome.errorMessage());
    }
}
```

**`executeBusiness` + `executeBusinessInTx`（业务执行的双层包装）**：

这是最绕的地方，为什么要两层？

```java
// 内层：真正执行业务，REQUIRES_NEW
@Transactional(propagation = Propagation.REQUIRES_NEW)
public DispatchOutcome executeBusinessInTx(...) {
    try {
        Map<String, Object> result = dispatchByType(...);
        return DispatchOutcome.success(result);
    } catch (RuntimeException exception) {
        // 业务异常被 catch，但本事务已被 Spring 标记 rollback-only
        // 方法返回时 commit 会抛 UnexpectedRollbackException
        return DispatchOutcome.failure(safeMessage(exception));
    }
}

// 外层：catch-all 包装，非事务
public DispatchOutcome executeBusiness(...) {
    try {
        return executeBusinessInTx(...);
    } catch (UnexpectedRollbackException exception) {
        // 业务失败时 executeBusinessInTx 的事务回滚，commit 抛本异常
        // 这里兜住，转成 failure 返回，不污染外层编排器
        return DispatchOutcome.failure("业务执行事务回滚（通常是业务规则不满足）...");
    }
}
```

为什么要两层：因为 `executeBusinessInTx` 在业务失败时 commit 会抛 `UnexpectedRollbackException`，
这个异常会从 `executeBusinessInTx` 抛出来。如果不兜住，编排器 `approveAndExecute` 会拿到异常，
虽然编排器非事务不会因此被标记 rollback-only，但语义上不干净。用 `executeBusiness` 兜住后，
编排器永远拿到 `DispatchOutcome`，逻辑更清晰。

**`dispatchByType`（按动作类型 dispatch）**：

```java
private Map<String, Object> dispatchByType(String actionType, Long tenantId, Map<String, Object> payload) {
    return switch (actionType) {
        case ACTION_CREATE_AFTER_SALES -> executeCreateAfterSales(tenantId, payload);
        case ACTION_ISSUE_COUPON -> executeIssueCoupon(tenantId, payload);
        case ACTION_CREATE_INVOICE -> executeCreateInvoice(tenantId, payload);
        default -> throw new IllegalStateException("不支持的动作类型：" + actionType);
    };
}
```

新增动作类型只需要在这里加一个 case + 一个 private executeXxx 方法，状态机和审计写入逻辑不用动。

### 3.5 动作请求工具：`CustomerAgentActionTools`

文件位置：`src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentActionTools.java`

这个类和阶段 5.5 的 `CustomerAgentTools` 平行，但有本质区别：方法名都是 `propose` 前缀。

**`proposeCreateAfterSales`（典型 propose 工具）**：

```java
@Tool(name = "proposeCreateAfterSales", description = "提议创建售后单...")
public String proposeCreateAfterSales(String orderNo, String caseType, String reasonCode, String reasonText, Double requestedAmount) {
    CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
    // 第 1 步：校验订单号白名单（复用 5.5 的逻辑，防止模型幻觉订单号）
    OrderNoCheck check = checkOrderNo(orderNo, context);
    if (!check.allowed()) { return check.payload(); }
    // 第 2 步：校验必填字段（caseType/reasonCode/reasonText）
    // 第 3 步：构造动作请求快照（customerId 由上下文注入）
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("orderNo", check.orderNo());
    payload.put("customerId", context.customerId());  // 不允许模型传
    if (StringUtils.hasText(context.riskLevel())) {
        payload.put("riskLevel", context.riskLevel());  // 投诉风险覆盖
    }
    // 第 4 步：调用 BusinessActionService.createPendingAction —— 只生成 pending_action，不执行
    CreateActionResult result = businessActionService.createPendingAction(new CreateActionCommand(...));
    // 第 5 步：收集到本轮 ACTION_RESULTS_HOLDER（给响应用）
    recordActionSummary(result, "为订单 " + check.orderNo() + " 申请 " + caseType);
    // 第 6 步：返回给模型 JSON（含 replyHint 提示模型不要说成「已退款」）
    return toJson(toModelPayload(result, "..."));
}
```

关键安全契约：
1. `customerId` 来自 `CustomerAgentToolContext`，不允许模型传 —— 防止模型伪造客户身份给他人订单申请退款。
2. `orderNo` 必须在 `allowedOrderNos` 白名单内 —— 防止模型幻觉订单号。
3. 工具返回 JSON 里有 `replyHint` 字段，引导模型回复「已生成待确认申请，确认后才会执行」，
   而不是说成「已经退款」。

**`checkOrderNo`（订单号白名单校验）**：

这段逻辑和 `CustomerAgentTools.checkOrderNo` 完全一致，复制而不是抽公共方法，
是为了不改动阶段 5.5 已验收的类结构（双轨并存，只增不删原则）。

### 3.6 工具上下文扩展：`CustomerAgentToolContext`（只增不删）

文件位置：`src/main/java/com/example/aiagent/customer/agent/tool/CustomerAgentToolContext.java`

阶段 5.6 给 `Context` record 加了两个字段：

```java
public record Context(
        Long tenantId, Long customerId, Long conversationId, Long knowledgeSpaceId,
        Integer topK, Double minSimilarity, List<String> allowedOrderNos,
        String riskLevel,      // ← 阶段 5.6 新增：来自意图识别，用于动作风险覆盖
        String customerName    // ← 阶段 5.6 新增：发券等动作摘要展示用
) {}
```

为了不破坏 5.5 已验收代码，提供了 `forReadOnly(...)` 兼容工厂：

```java
public static Context forReadOnly(Long tenantId, Long customerId, Long conversationId, Long knowledgeSpaceId,
                                  Integer topK, Double minSimilarity, List<String> allowedOrderNos) {
    return new Context(tenantId, customerId, conversationId, knowledgeSpaceId,
            topK, minSimilarity, allowedOrderNos, null, null);
}
```

5.5 的 `CustomerAgentToolCallingService` 改成调用 `forReadOnly(...)`，
5.6 的 `CustomerAgentActionChatService` 直接用全参构造（多传 riskLevel/customerName）。

### 3.7 Agent 编排：`CustomerAgentActionChatService#chat`

文件位置：`src/main/java/com/example/aiagent/customer/agent/CustomerAgentActionChatService.java`

这个 Service 和 5.5 的 `CustomerAgentToolCallingService` 结构几乎一致，
关键差异在两处：

**差异 1：同时挂载两类工具**

```java
answer = buildChatClient()
        .prompt()
        .messages(loadRecentMessages(conversation.getId()))
        .user(buildUserPrompt(...))
        .tools(customerAgentTools, customerAgentActionTools)  // ← 只读 + 动作请求
        .call()
        .content();
```

**差异 2：系统提示明确约束「propose 工具只提议不执行」**

```java
.defaultSystem("""
        你是一个生产级智能客服 Agent。
        你可以自主调用两类工具：
        1. 只读查询工具：查询知识库、订单、物流、退款资格、工单分流结果。
        2. 动作请求工具：proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice。

        必须遵守：
        ...
        2. ★ 动作请求工具只生成「待确认动作」，不会真的执行退款、发券、开票、创建售后单。
           ...你的回复必须如实告诉用户：「已生成待确认申请，编号 XX，确认后才会执行」，
           不能说成「已经退款」「已经发券」「已经开票」。
        ...
        """)
```

**差异 3：响应多出 pendingActions 字段**

```java
return new CustomerAgentActionChatResponse(
        answer, conversation.getId(), userMessage.getId(), aiMessage.getId(),
        intent, MODE, intent.shouldEscalate(),
        toolResults,           // 含只读工具结果 + 动作提议摘要
        pendingActions,        // ← 阶段 5.6 新增：本轮生成的待确认动作列表
        trace
);
```

### 3.8 HTTP 入口：`PendingActionController`

文件位置：`src/main/java/com/example/aiagent/customer/approval/controller/PendingActionController.java`

注意类上的注解：

```java
@RestController("csPendingActionController")  // ← 显式 bean 名，避免和学习代码 PendingActionController 冲突
@RequestMapping(value = "/api/v1/cs/pending-actions", ...)
```

为什么加 `("csPendingActionController")`：因为项目里已有一个学习阶段的 `com.example.aiagent.controller.PendingActionController`，
两者类名相同会导致 Spring 默认 bean 名冲突（启动报 `ConflictingBeanDefinitionException`）。
显式命名 bean 后两者可以共存（双轨并存）。

7 个接口都在 Controller 里有完整的接口 URL + body 示例注释（见第 4 节）。

---

## 4. Apifox 调试示例

所有接口都在 `http://localhost:18081`（测试端口）。生产端口是 8081。

### 4.1 场景 1：低风险用户自助确认（核心 happy path）

**步骤 1：模型提议动作**

接口：http://localhost:18081/api/v1/cs/agent/chat-with-actions

body：

```json
{
  "tenantId": 1,
  "customerId": 1,
  "channelType": "WEB",
  "messageText": "我要退掉订单 RO-000001，商品有质量问题",
  "orderNo": "RO-000001",
  "knowledgeSpaceId": 12,
  "topK": 5,
  "minSimilarity": 0.1
}
```

返回里关注 `pendingActions[0]`：

```json
{
  "pendingActionId": 121,
  "businessActionId": 2006,
  "actionNo": "ACT-1-20260702191435444",
  "actionType": "CREATE_AFTER_SALES",
  "riskLevel": "NONE",
  "requiresHumanApproval": false
}
```

**步骤 2：从数据库取 confirmToken**

```sql
SELECT request_payload->'_confirmToken' FROM cs_business_action WHERE id=2006;
-- 返回："657bf1913897474ca7eb26cb7926956d"
```

**步骤 3：用户确认**

接口：http://localhost:18081/api/v1/cs/pending-actions/121/confirm

body：

```json
{
  "tenantId": 1,
  "confirmToken": "657bf1913897474ca7eb26cb7926956d",
  "operatorId": 1
}
```

返回：

```json
{
  "actionStatus": "SUCCEEDED",
  "result": {
    "afterSalesNo": "AS-API-1-20260702191459223",
    "caseType": "RETURN_REFUND",
    "caseStatus": "REQUESTED",
    "requestedAmount": 81.00
  }
}
```

### 4.2 场景 2：高风险用户确认被阻断 + 主管审批

需要先有一条 `requires_approval=true` 的动作。可以通过投诉意图触发前置风控（不让 AI 提议），
或手动插入一条 high-risk 动作测试。

**用户确认被阻断**：

接口：http://localhost:18081/api/v1/cs/pending-actions/120/confirm

body：

```json
{ "tenantId": 1, "confirmToken": "testtoken123", "operatorId": 2101 }
```

返回（HTTP 400）：

```json
{ "status": 400, "message": "该动作标记为需要人工审批（riskLevel=HIGH），用户不能自助确认，请联系主管审批" }
```

**主管审批**：

接口：http://localhost:18081/api/v1/cs/pending-actions/120/approve

body：

```json
{ "tenantId": 1, "supervisorId": 1001, "comment": "金额符合退款政策，主管同意" }
```

返回（业务失败但状态正确落 FAILED，HTTP 200）：

```json
{
  "actionStatus": "FAILED",
  "errorMessage": "400 BAD_REQUEST \"当前订单不满足售后申请条件：订单已超过 7 天售后窗口\""
}
```

### 4.3 场景 3：拒绝

接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/reject

body：

```json
{ "tenantId": 1, "operatorId": 1001, "reason": "用户订单已超出售后期，主管驳回" }
```

返回：

```json
{ "actionStatus": "REJECTED", "result": { "rejected": true, "reason": "..." } }
```

### 4.4 场景 4：过期扫描 + 对过期单确认被拒

**触发扫描**：

接口：http://localhost:18081/api/v1/cs/pending-actions/expire-overdue?tenantId=1

body：无

返回：

```json
{ "expiredCount": 24 }
```

**对过期单确认（应被拒）**：

接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/confirm

body：

```json
{ "tenantId": 1, "confirmToken": "...", "operatorId": 1 }
```

返回（HTTP 400）：

```json
{ "status": 400, "message": "当前审批单状态不是 PENDING，无法确认（当前状态=EXPIRED）" }
```

### 4.5 详情接口（看审计流水）

接口：http://localhost:18081/api/v1/cs/pending-actions/121?tenantId=1

body：无

返回关键字段：

```json
{
  "actionStatus": "SUCCEEDED",
  "approvalStatus": "APPROVED",
  "requestPayload": {
    "orderNo": "RO-000001",
    "caseType": "RETURN_REFUND"
    // 注意：_confirmToken 被主动剔除
  },
  "responsePayload": {
    "afterSalesNo": "AS-API-1-..."
  },
  "audits": [
    { "auditType": "CREATED", "operatorType": "AI" },
    { "auditType": "APPROVAL_REQUESTED", "operatorType": "AI" },
    { "auditType": "APPROVED", "operatorType": "AGENT" },
    { "auditType": "EXECUTED", "operatorType": "AGENT" }
  ]
}
```

---

## 5. 推荐 Debug 顺序和断点

### 5.1 推荐 Debug 顺序

```text
1. 先跑场景 1（低风险自助确认），把整条链路走通。
2. 在场景 1 步骤 3（用户确认）时，重点看 BusinessActionExecutor 的三事务。
3. 跑场景 2（高风险阻断 + 主管审批 + 业务失败），验证 FAILED 落库。
4. 跑场景 4（过期扫描），验证 EXPIRED 状态机。
5. 最后看详情接口，确认审计流水完整。
```

### 5.2 断点和观察变量

**断点 1：`CustomerAgentActionTools.proposeCreateAfterSales` 入口**

观察变量：
- `context.tenantId` / `context.customerId` / `context.conversationId` —— 必须来自后端，不能是模型传的。
- `context.riskLevel` —— 投诉场景应该是 HIGH，正常场景是 NONE。
- `check.allowed()` / `check.orderNo()` —— 订单号白名单校验结果。
- `result.pendingActionId` / `result.confirmToken` —— 创建后的 pending_action ID 和 token。

正常值：`context.riskLevel=NONE`（低风险），`check.allowed=true`，`result.requiresHumanApproval=false`。

**断点 2：`BusinessActionService.confirmByUser` 第 4 步（高风险阻断）**

观察变量：
- `action.getRequiresApproval()` —— 高风险动作应该是 true。
- `action.getRiskLevel()` —— 应该是 HIGH/CRITICAL/MEDIUM。

正常值：低风险动作这里 `requiresApproval=false`，继续往下；高风险动作这里抛异常。

**断点 3：`BusinessActionExecutor.approveAndExecute`（三事务编排器）**

这是最关键的断点。观察方法调用顺序：
1. `advanceToApproved` 返回后，数据库里 business_action 应该是 EXECUTING，pending_action 应该是 APPROVED。
2. `executeBusiness` 返回 `DispatchOutcome`，观察 `outcome.success()`：
   - 业务成功（订单符合售后条件）→ `success=true`，`result` 含 afterSalesNo。
   - 业务失败（订单超 7 天）→ `success=false`，`errorMessage` 含原因。
3. `recordSucceeded` 或 `recordFailed` 返回后，数据库里 business_action 应该是 SUCCEEDED 或 FAILED。

**断点 4：`BusinessActionExecutor.executeBusinessInTx` catch 块**

业务失败时会进这里。观察变量：
- `exception.getMessage()` —— 业务失败原因（例如「订单已超过 7 天售后窗口」）。
- 此时本事务已被 Spring 标记 rollback-only，方法返回后 commit 会抛 `UnexpectedRollbackException`。

**断点 5：`BusinessActionExecutor.executeBusiness` catch 块**

`executeBusinessInTx` 抛 `UnexpectedRollbackException` 时进这里。
观察：返回 `DispatchOutcome.failure(...)`，编排器拿到 failure 后会调 `recordFailed`。

### 5.3 预期响应字段

| 字段 | 含义 | 对应核心概念 |
|---|---|---|
| `actionStatus` | 业务动作状态 | 状态机核心 |
| `approvalStatus` | 审批单状态 | 审批生命周期 |
| `riskLevel` | 风险等级 | 决定是否需要人工审批 |
| `requiresHumanApproval` | 是否必须主管审批 | 安全底线 |
| `confirmToken` | 单次确认令牌 | 防重放/防越权 |
| `pendingActions` | 本轮生成的待确认动作 | Agent 响应展示 |
| `audits` | 审计流水 | 不可篡改的可回放记录 |

---

## 6. 阶段总流程图

```text
用户：「我要退掉 RO-000001，质量问题」
   │
   ▼
POST /api/v1/cs/agent/chat-with-actions
   │
   ▼
CustomerAgentActionChatService.chat
   ├─ 租户/客户/会话校验
   ├─ 前置意图识别（IntentAnalysisService）
   ├─ 高风险投诉 → 前置建工单 + 分流（TicketRoutingService）
   ├─ 写 ToolContext（含 riskLevel、allowedOrderNos）
   ├─ ChatClient.tools(customerAgentTools, customerAgentActionTools).call()
   │    │
   │    ▼ 模型自主选择工具
   │    ├─ searchCustomerKnowledge（只读，RAG 政策答案）
   │    └─ proposeCreateAfterSales（动作请求）
   │         │
   │         ▼
   │    CustomerAgentActionTools.proposeCreateAfterSales
   │         ├─ checkOrderNo（白名单校验）
   │         ├─ BusinessActionService.createPendingAction
   │         │    ├─ assessRisk（风险判定）
   │         │    ├─ INSERT cs_business_action（PENDING_APPROVAL）
   │         │    ├─ INSERT cs_pending_action（PENDING + confirmToken）
   │         │    └─ INSERT cs_action_audit × 2（CREATED + APPROVAL_REQUESTED）
   │         └─ 返回 JSON 给模型（含 pendingActionId、confirmToken、replyHint）
   │
   ▼ 模型生成最终回答（含动作编号）
返回 CustomerAgentActionChatResponse（含 pendingActions）
   │
   ▼ 用户拿到 pendingActionId + confirmToken
   │
   ▼
POST /api/v1/cs/pending-actions/{id}/confirm
   │
   ▼
BusinessActionService.confirmByUser（非事务，只读校验）
   ├─ 租户隔离校验
   ├─ 状态校验（必须 PENDING）
   ├─ 过期校验
   ├─ 高风险阻断（requiresApproval=true → 抛异常）
   └─ confirmToken 比对
   │
   ▼ 校验通过
BusinessActionExecutor.approveAndExecute（非事务编排器）
   │
   ├─ ① advanceToApproved（REQUIRES_NEW）
   │    ├─ UPDATE pending_action → APPROVED
   │    ├─ UPDATE business_action → APPROVED → EXECUTING
   │    └─ INSERT audit（APPROVED）
   │
   ├─ ② executeBusiness → executeBusinessInTx（REQUIRES_NEW）
   │    ├─ dispatchByType → RetailAfterSalesService.createAfterSales
   │    │    ├─ 资格判断（evaluateReturnEligibility）
   │    │    ├─ INSERT cs_retail_after_sales_case
   │    │    ├─ INSERT cs_retail_refund（退款类）
   │    │    └─ UPDATE cs_retail_order → AFTER_SALES
   │    └─ 业务失败 → catch → 本事务 rollback-only → 返回 failure
   │
   └─ ③ recordSucceeded / recordFailed（REQUIRES_NEW）
        ├─ UPDATE business_action → SUCCEEDED / FAILED
        └─ INSERT audit（EXECUTED / FAILED）
   │
   ▼
返回 ExecuteActionResult（SUCCEEDED + afterSalesNo / FAILED + errorMessage）
```

---

## 7. 阅读完成自测题（带答案）

### 题 1：为什么模型不能直接执行退款，必须走 propose 工具？

**答**：模型输出永远不能作为权限边界。如果模型能直接调 `RetailAfterSalesService.createAfterSales`，
就没有审批留痕、没有风险阻断、没有用户确认。
propose 工具的设计是让模型「明确知道自己只提议」，工具内部只生成 pending_action，
真正执行要等用户确认或主管审批通过后由后端触发。

### 题 2：`confirmByUser` 为什么不加 `@Transactional`？

**答**：因为它要调用 `BusinessActionExecutor.approveAndExecute`（REQUIRES_NEW）。
如果 `confirmByUser` 自己也是事务，外层事务会持有 `cs_business_action` 行锁，
内层 REQUIRES_NEW 想更新同一行会等待锁，甚至死锁。
让 `confirmByUser` 非事务（只做读校验），锁的问题就消失了，事务边界完全交给 executor。

### 题 3：`BusinessActionExecutor` 为什么拆三个独立事务？

**答**：因为 Spring 的事务陷阱：业务 Service（`RetailAfterSalesService.createAfterSales`）自带 `@Transactional(REQUIRED)`，
抛 RuntimeException 时会把当前事务标记 rollback-only。如果审批推进 + 业务执行 + 落 FAILED 放在一个事务里，
业务失败时 FAILED 也被回滚，审计链路断裂。
拆三个 REQUIRES_NEW 事务后：advanceToApproved 先提交 APPROVED，
executeBusinessInTx 隔离业务异常（失败时本事务回滚），recordSucceeded/recordFailed 在新事务写最终状态，
互不污染。

### 题 4：`executeBusiness` 和 `executeBusinessInTx` 为什么是两个方法？

**答**：`executeBusinessInTx` 是 `@Transactional(REQUIRES_NEW)`，业务失败时它的事务被标记 rollback-only，
方法返回时 commit 会抛 `UnexpectedRollbackException`。
`executeBusiness` 是非事务的 catch-all 包装，兜住这个异常并转成 `DispatchOutcome.failure` 返回，
让编排器 `approveAndExecute` 永远拿到 `DispatchOutcome`，不拿到异常。

### 题 5：`confirmToken` 存在哪里？为什么详情接口不返回它？

**答**：存在 `cs_business_action.request_payload._confirmToken`（JSONB 字段）。
创建动作时一次性写入，确认时从同一字段读出比对。
详情接口（`getDetail`）在返回前主动 `requestPayload.remove("_confirmToken")`，
避免 token 通过查询接口泄露。token 是单次防重放/防越权的令牌，只在创建和确认两个时刻被用到。

### 题 6：高风险动作（`requires_approval=true`）的判定规则是什么？

**答**：`BusinessActionService.assessRisk` 的规则：
1. 如果工具层传了显式 `riskLevel`（投诉场景强制 HIGH），直接采用。
2. 否则按金额判定：CREATE_AFTER_SALES 的 `requestedAmount ≥ 500` 或 ISSUE_COUPON 的 `couponAmount ≥ 500` → HIGH。
3. CREATE_INVOICE 保守按 LOW（金额来自订单实付，propose 阶段无法精确判断）。
4. 未知动作类型保守判 CRITICAL。
HIGH/CRITICAL/MEDIUM 都会设 `requiresHumanApproval=true`，用户自助确认会被阻断，必须主管审批。

### 题 7：为什么 `CustomerAgentToolContext` 加字段时不破坏 5.5 代码？

**答**：因为提供了 `forReadOnly(...)` 兼容工厂方法。
5.5 的 `CustomerAgentToolCallingService` 原来用 `new Context(7 个参数)`，
改造后改成 `forReadOnly(7 个参数)`，内部构造一个 riskLevel/customerName 都为 null 的 Context。
5.6 的 `CustomerAgentActionChatService` 用全参构造（9 个参数）。
这样 5.5 已验收代码改动最小，5.6 新代码能拿到完整上下文。

### 题 8：`PendingActionController` 为什么要加 `("csPendingActionController")` bean 名？

**答**：因为项目里已有一个学习阶段的 `com.example.aiagent.controller.PendingActionController`，
两者类名相同，Spring 默认 bean 名（类名首字母小写）冲突，启动报 `ConflictingBeanDefinitionException`。
显式命名 bean 后两者可以共存（双轨并存原则）。
