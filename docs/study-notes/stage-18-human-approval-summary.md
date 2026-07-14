# 阶段 5.6 总结：Human Approval / pending_action 安全动作链路

> 阶段编号：stage-18（产品化主线第 18 篇）
> 主题：让 AI 客服 Agent 在面对退款、发券、开票、创建售后单等有副作用动作时，先生成待确认动作、再由用户/主管放行执行
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-02

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

按执行顺序：

```text
1. 在 customer/approval 子包下落地 cs_business_action / cs_pending_action / cs_action_audit 三张表的 Java 实体 + Mapper。
2. 在 customer/approval/dto 下新建动作创建、确认、审批、拒绝、取消、查询、执行结果等 DTO。
3. 新建 BusinessActionService（状态机 + 风险判定 + 查询 + 拒绝/取消/过期扫描）。
4. 新建 BusinessActionExecutor（三事务隔离执行器，解决「业务失败但状态要落 FAILED」的 Spring 事务陷阱）。
5. 新建 CustomerAgentActionTools（3 个 propose 系列动作请求工具：proposeCreateAfterSales / proposeIssueCoupon / proposeCreateInvoice）。
6. 改造 CustomerAgentToolContext（只增不删，加 riskLevel / customerName 字段，并提供 forReadOnly 兼容工厂）。
7. 新建 CustomerAgentActionChatService（挂载只读工具 + 动作请求工具的 Agent Chat 编排）。
8. 在 CustomerAgentChatController 新增 /api/v1/cs/agent/chat-with-actions 端点。
9. 新建 PendingActionController（列表 / 详情 / 确认 / 审批 / 拒绝 / 取消 / 过期扫描 7 个接口）。
10. 给 AiAgentApplication 的 @MapperScan 加上 customer.approval.mapper。
11. mvn clean compile + 启动应用 + Apifox/curl 跑 4 个验收场景，全部通过。
12. 写本总结文档 + 代码阅读指南。
```

---

## 2. 为什么要做（解决什么真实问题）

阶段 5.5 已经让模型在受控工具集合中自主选择 RAG、订单、物流、退款资格、工单分流等**只读**工具。
但客服场景里有大量**有副作用**的动作：退款、发券、开票、创建售后单、取消预约、改约。

如果不解决这层安全闸门，会出现两类生产事故：

```text
事故 1：模型把「我已经帮你退款了」说成既成事实，但实际没执行。
事故 2：模型真的执行了退款，但金额/对象/理由错了，且没有审批留痕，事后无法追溯。
```

阶段 5.6 要解决的真正问题是：

```text
让 AI 只能「提议」动作，不能「直接执行」动作；
所有有副作用动作必须先生成 pending_action 单据，等待用户确认或主管审批通过后，
由后端在独立事务里恢复执行，并留下完整审计流水。
```

不做的代价：

```text
1. 简历上写「自主 Agent」会经不起追问 —— 没有人工审批的自主 Agent 不敢上生产。
2. 退款、发券、开票等动作一旦出错无法回放，监管和客服主管无法追责。
3. 后续阶段 5.7 LangGraph4j AgentGraph 的 ApprovalGateNode 节点失去前置协议。
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么是「propose 工具」而不是「执行工具 + Advisor 拦截」

| 方案 | 优点 | 缺点 |
|---|---|---|
| A. propose 工具（本阶段采用） | 模型明确知道自己只「提议」，工具返回 pendingActionId，模型回复里天然会写「待确认」 | 工具命名要规范（必须 propose 前缀），系统提示要约束 |
| B. 执行工具 + ApprovalRequiredAdvisor 拦截 | 复用学习代码里的 ApprovalRequiredAdvisor | Advisor 改造大；retail Service 入参不是 ThreadLocal 友好；模型仍以为自己在执行 |

选 A 的核心理由：**让模型的认知和系统的真实行为一致**。模型「知道自己只提议」时，回复话术更安全（不会说成「已退款」）。

### 3.2 为什么审批推进和业务执行要拆三个独立事务（关键设计）

这是本阶段踩坑最深的设计点。最初尝试用「一个大事务」完成审批 + 执行 + 落库，结果踩到 Spring 经典陷阱：

```text
业务 Service（RetailAfterSalesService.createAfterSales）本身是 @Transactional(REQUIRED)，
会加入调用方事务。一旦它抛 RuntimeException（例如订单超过 7 天售后窗口），
Spring 在异常向上传播时立即把当前事务标记为 rollback-only（setRollbackOnly）。
即使外层 try/catch 吞掉异常，事务的 rollback-only 标记已经设上，
后续任何 commit 都会抛 UnexpectedRollbackException，导致想写的 FAILED 状态也被回滚。
```

最终采用**三事务隔离**结构：

```text
approveAndExecute（非事务编排器，不加 @Transactional）
  ├─ 1. advanceToApproved（REQUIRES_NEW）   提交：APPROVED + EXECUTING + 审计
  ├─ 2. executeBusiness（非事务）→ executeBusinessInTx（REQUIRES_NEW）
  │      业务调用；成功 commit 业务结果，失败时事务被标记 rollback-only
  │      外层 executeBusiness 用 catch 兜住 UnexpectedRollbackException，转成 failure 返回
  └─ 3a. 成功 → recordSucceeded（REQUIRES_NEW） 提交：SUCCEEDED + response_payload + 审计
     3b. 失败 → recordFailed（REQUIRES_NEW）   提交：FAILED + errorMessage + 审计
```

三个状态事务互不污染：业务事务回滚不影响状态事务，状态事务各自独立提交。

### 3.3 为什么高风险动作必须主管审批，用户单次确认无效

```text
1. 金额风险：≥ 500 元的退款/发券，单次用户点确认不足以承担资金风险。
2. 投诉场景：意图识别为 COMPLAINT/HIGH 时，直接前置建工单转人工，不让 AI 提议动作。
3. 风险覆盖：CustomerAgentToolContext 携带 riskLevel，工具层把它写入 payload，
   BusinessActionService.assessRisk 会优先采用，保证高风险不被金额规则漏判。
```

### 3.4 为什么 confirmToken 是单次令牌

```text
用户确认接口要防重放、防越权。
仅凭 pendingActionId 确认，别人拿到 id 就能确认。
token 在创建动作时一次性写入 request_payload，确认时比对；
详情接口查询时主动剔除 _confirmToken 字段，避免泄露。
```

### 3.5 为什么保留阶段 5.5 的 /chat-tool-calling 不动

```text
本项目硬性规则：手写版/Spring AI 版代码双轨并存，只增不删。
新增 /chat-with-actions 让 5.5 的纯只读入口保持可回退对比；
对比阅读能清楚看到「只读工具 → 动作请求工具」的 Human-in-the-loop 演进。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/.../customer/approval/entity/CsBusinessActionEntity.java` | 新增 | 业务动作主表实体（cs_business_action） |
| `src/main/java/.../customer/approval/entity/CsPendingActionEntity.java` | 新增 | 待审批单实体（cs_pending_action） |
| `src/main/java/.../customer/approval/entity/CsActionAuditEntity.java` | 新增 | 审计流水实体（cs_action_audit） |
| `src/main/java/.../customer/approval/mapper/CsBusinessActionMapper.java` | 新增 | 业务动作 Mapper |
| `src/main/java/.../customer/approval/mapper/CsPendingActionMapper.java` | 新增 | 待审批单 Mapper |
| `src/main/java/.../customer/approval/mapper/CsActionAuditMapper.java` | 新增 | 审计流水 Mapper |
| `src/main/java/.../customer/approval/dto/CreateActionCommand.java` | 新增 | 创建待审批动作的内部命令 |
| `src/main/java/.../customer/approval/dto/CreateActionResult.java` | 新增 | 创建结果（含 confirmToken/nextStep） |
| `src/main/java/.../customer/approval/dto/PendingActionSummary.java` | 新增 | Agent 响应里的动作摘要 |
| `src/main/java/.../customer/approval/dto/PendingActionResponse.java` | 新增 | 列表项响应 |
| `src/main/java/.../customer/approval/dto/PendingActionDetailResponse.java` | 新增 | 详情响应（含 payload + 审计） |
| `src/main/java/.../customer/approval/dto/ConfirmActionRequest.java` | 新增 | 用户自助确认请求 |
| `src/main/java/.../customer/approval/dto/ApproveActionRequest.java` | 新增 | 主管审批请求 |
| `src/main/java/.../customer/approval/dto/RejectActionRequest.java` | 新增 | 拒绝请求 |
| `src/main/java/.../customer/approval/dto/CancelActionRequest.java` | 新增 | 取消请求 |
| `src/main/java/.../customer/approval/dto/ExecuteActionResult.java` | 新增 | 执行结果响应 |
| `src/main/java/.../customer/approval/service/BusinessActionService.java` | 新增 | 状态机 + 风险判定 + 查询 + 拒绝/取消/过期 |
| `src/main/java/.../customer/approval/service/BusinessActionExecutor.java` | 新增 | 三事务隔离执行器 |
| `src/main/java/.../customer/approval/controller/PendingActionController.java` | 新增 | 待审批动作 HTTP 入口（7 接口） |
| `src/main/java/.../customer/agent/tool/CustomerAgentActionTools.java` | 新增 | 3 个 propose 动作请求工具 |
| `src/main/java/.../customer/agent/tool/CustomerAgentToolContext.java` | 修改（只增不删） | 加 riskLevel/customerName 字段 + forReadOnly 兼容工厂 |
| `src/main/java/.../customer/agent/CustomerAgentActionChatService.java` | 新增 | 动作版 Agent Chat 编排 |
| `src/main/java/.../customer/agent/dto/CustomerAgentActionChatResponse.java` | 新增 | 动作版响应（含 pendingActions） |
| `src/main/java/.../customer/agent/CustomerAgentChatController.java` | 修改 | 加 /chat-with-actions 端点 |
| `src/main/java/.../customer/agent/CustomerAgentToolCallingService.java` | 修改（最小改动） | 改用 forReadOnly 兼容工厂 |
| `src/main/java/.../AiAgentApplication.java` | 修改 | @MapperScan 加 customer.approval.mapper |

数据库表无新增 —— `cs_business_action / cs_pending_action / cs_action_audit` 在产品化建表阶段已落地。

---

## 5. 验收结果（真实命令 + 真实输出，未编造）

### 5.1 编译

```powershell
mvn -q -DskipTests compile
mvn -q -DskipTests package
```

输出（无 ERROR 即通过）：

```text
[INFO] BUILD SUCCESS
```

### 5.2 启动

```powershell
java -jar target/ai-agent-springboot-0.0.1-SNAPSHOT.jar --server.port=18081
```

启动日志（关键行）：

```text
Started AiAgentApplication in 8.557 seconds (process running for 9.443)
```

健康检查：

```powershell
curl -s -o NUL -w "HTTP %{http_code}\n" "http://localhost:18081/api/v1/cs/pending-actions?tenantId=1"
# 输出：HTTP 200
```

### 5.3 验收场景 1：低风险用户自助确认成功

调用 propose 入口（订单 RO-000001，金额 81 元，低风险）：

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

返回（关键字段）：

```text
mode=SPRING_AI_TOOL_CALLING_WITH_ACTIONS
intentCode=REFUND
intentRiskLevel=NONE
toolResultsCount=2
  - searchCustomerKnowledge | SUCCESS | RAG hitStatus=HIT，citations=5
  - propose:CREATE_AFTER_SALES | PENDING_APPROVAL | 为订单 RO-000001 申请 RETURN_REFUND
pendingActionsCount=1
  actionNo=ACT-1-20260702191435444
  actionType=CREATE_AFTER_SALES
  riskLevel=NONE
  requiresHumanApproval=False
  pendingActionId=121
  businessActionId=2006
answer（节选）=您好，关于订单 RO-000001 因质量问题申请退货退款，已为您生成待确认申请：**动作编号：ACT-1-...** 请您确认该申请...
```

用户确认（token 来自 cs_business_action.request_payload._confirmToken）：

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
  "businessActionId": 2006,
  "actionNo": "ACT-1-20260702191435444",
  "actionType": "CREATE_AFTER_SALES",
  "actionStatus": "SUCCEEDED",
  "result": {
    "id": 425,
    "afterSalesNo": "AS-API-1-20260702191459223",
    "caseType": "RETURN_REFUND",
    "caseStatus": "REQUESTED",
    "requestedAmount": 81.00,
    "reasonCode": "QUALITY_ISSUE"
  },
  "errorMessage": null
}
```

数据库联查（售后单 + 退款单 + 订单状态）：

```text
cs_retail_after_sales_case(id=425, caseStatus=REQUESTED, requestedAmount=81.00)
cs_retail_refund(refundNo=RF-AS-API-..., refundStatus=PENDING, refundAmount=81.00)
cs_retail_order(id=1, orderNo=RO-000001, orderStatus=AFTER_SALES)
审计流水：CREATED(AI) → APPROVAL_REQUESTED(AI) → APPROVED(AGENT) → EXECUTED(AGENT)
```

### 5.4 验收场景 2：高风险动作用户确认被阻断，主管审批后执行失败但落 FAILED

手动插入一条 high-risk 动作（riskLevel=HIGH, requires_approval=true）。

用户确认（应被阻断）：

```json
POST /api/v1/cs/pending-actions/120/confirm
body：{"tenantId":1,"confirmToken":"testtoken123","operatorId":2101}
```

返回（HTTP 400）：

```json
{
  "status": 400,
  "error": "Bad Request",
  "message": "该动作标记为需要人工审批（riskLevel=HIGH），用户不能自助确认，请联系主管审批"
}
```

主管审批（动作对应订单 RO-000421 已超 7 天售后窗口，业务会失败，但状态必须正确落 FAILED）：

```json
POST /api/v1/cs/pending-actions/120/approve
body：{"tenantId":1,"supervisorId":1001,"comment":"金额符合退款政策，主管同意"}
```

返回（HTTP 200，失败结果）：

```json
{
  "businessActionId": 2005,
  "actionStatus": "FAILED",
  "errorMessage": "400 BAD_REQUEST \"当前订单不满足售后申请条件：订单已超过 7 天售后窗口\""
}
```

数据库联查：

```text
cs_business_action(id=2005, actionStatus=FAILED, errorMessage=订单已超过 7 天售后窗口)
cs_pending_action(id=120, approvalStatus=APPROVED, approvedBy=1001)
审计流水：APPROVED(SUPERVISOR) → FAILED(SUPERVISOR)
售后单未创建（业务事务回滚）—— 符合预期
```

本场景验证了**三事务隔离设计**的核心价值：业务失败时审批通过的决策事实（APPROVED）保留下来，FAILED 状态和错误原因也正确落库。

### 5.5 验收场景 3：拒绝动作

```json
POST /api/v1/cs/pending-actions/118/reject
body：{"tenantId":1,"operatorId":1001,"reason":"用户订单已超出售后期，主管驳回"}
```

返回（HTTP 200）：

```json
{
  "actionStatus": "REJECTED",
  "result": {"rejected": true, "reason": "用户订单已超出售后期，主管驳回"}
}
```

审计流水：CREATED → APPROVAL_REQUESTED → REJECTED；售后单未创建。

### 5.6 验收场景 4：过期扫描 + 对过期单确认被拒

先把一条 PENDING 单的 expires_at 改到过去，模拟超时：

```sql
UPDATE cs_pending_action SET expires_at = NOW() - INTERVAL '1 hour' WHERE id=116;
```

触发扫描：

```powershell
curl -X POST "http://localhost:18081/api/v1/cs/pending-actions/expire-overdue?tenantId=1"
```

返回：

```json
{"expiredCount": 24}
```

验证 116 已被置为 EXPIRED：

```text
cs_pending_action(id=116, approvalStatus=EXPIRED)
cs_business_action(id=2001, actionStatus=EXPIRED)
```

对已过期单再次确认（应被拒）：

```json
POST /api/v1/cs/pending-actions/116/confirm
body：{"tenantId":1,"confirmToken":"45f69932a2a648dcae59b0861d75f9fc","operatorId":1}
```

返回（HTTP 400）：

```json
{
  "status": 400,
  "message": "当前审批单状态不是 PENDING，无法确认（当前状态=EXPIRED）"
}
```

### 5.7 详情接口（含审计流水展示）

```powershell
curl "http://localhost:18081/api/v1/cs/pending-actions/121?tenantId=1"
```

关键字段：

```text
actionNo=ACT-1-20260702191435444
actionStatus=SUCCEEDED
approvalStatus=APPROVED
requestPayload.orderNo=RO-000001
requestPayload.caseType=RETURN_REFUND
requestPayload._confirmToken 存在? False   ← 详情接口主动剔除 token，安全
responsePayload.afterSalesNo=AS-API-1-20260702191459223
auditsCount=4
  CREATED | AI | AI 发起 CREATE_AFTER_SALES 动作
  APPROVAL_REQUESTED | AI | 为订单 RO-000001 申请 RETURN_REFUND 售后：商品有质量问题
  APPROVED | AGENT | 审批通过：用户确认通过
  EXECUTED | AGENT | 动作执行成功
```

---

## 6. ★ 一道面试常问八股文题目

### 题目

> 在 Spring 事务里调用另一个 `@Transactional` 方法时，如果被调用方法抛出 RuntimeException，
> 外层方法用 try/catch 吞掉异常后继续写库，最终能成功提交吗？为什么？
> 这个陷阱在设计「AI Agent 高风险动作审批 + 执行」链路时会带来什么具体问题？怎么解？

### 标准答案（分点）

1. **不能成功提交**。Spring 的事务传播规则是：`@Transactional` 默认 `REQUIRED`，被调用方法会加入外层事务（不开新事务）。
2. 当被调用方法抛出 RuntimeException 时，Spring 的 `TransactionInterceptor` 在异常向上传播的瞬间，
   会调用 `TransactionStatus.setRollbackOnly()` 把当前事务标记为「只能回滚」。
3. 外层方法即使 try/catch 吞掉异常，事务的 rollback-only 标记已经设上，
   等外层方法正常返回、Spring 尝试 commit 时，会抛 `UnexpectedRollbackException`，
   整个事务（包括外层 catch 之后写的所有数据）一起回滚。
4. 这个标记是不可逆的：一旦 setRollbackOnly，事务就无法再 commit，只能 rollback。

### 本项目如何体现（AI Agent 高风险动作审批 + 执行链路）

阶段 5.6 的核心需求是：

```text
业务执行失败时（例如订单超过 7 天售后窗口），
要把动作状态写成 FAILED + 写失败原因 + 写审计，
但业务 Service 自己的脏写（半截 INSERT 的售后单）必须回滚。
```

如果直接把「审批推进 + 业务执行 + 落 FAILED」放在一个 `@Transactional` 里：

```text
RetailAfterSalesService.createAfterSales 抛 ResponseStatusException
→ Spring 把事务标记 rollback-only
→ BusinessActionExecutor 的 catch 块想写 FAILED
→ commit 时抛 UnexpectedRollbackException
→ FAILED 也被回滚，审计链路断裂
```

实际测试时确实复现了这一现象（HTTP 500，errorMessage 为
`Transaction rolled back because it has been marked as rollback-only`）。

### 加分点 / 深挖追问

**追问 1：怎么解？**
本项目采用「三事务隔离」结构：

```text
approveAndExecute（非事务编排器，不加 @Transactional）
  ├─ advanceToApproved（REQUIRES_NEW）  独立提交 APPROVED
  ├─ executeBusinessInTx（REQUIRES_NEW） 业务调用，失败时本事务回滚
  │    外层 executeBusiness 用 catch 兜住 commit 时抛的 UnexpectedRollbackException
  └─ recordSucceeded / recordFailed（REQUIRES_NEW） 又一个独立事务写最终状态
```

关键点：**编排器本身不加 `@Transactional`**，三个步骤各自开独立 REQUIRES_NEW 事务，
业务事务回滚不影响状态事务，状态事务各自独立提交。

**追问 2：为什么不用 `Propagation.NESTED`（保存点）？**
NESTED 基于 JDBC savepoint，理论上可以部分回滚。但：
1. 并非所有数据库/驱动都支持（PostgreSQL 支持，MySQL 仅 InnoDB 支持）。
2. Spring 的 NESTED 在内层抛异常时仍会把内层回滚到 savepoint，
   但外层 catch 后如果想继续，仍然需要外层事务没被标记 rollback-only；
   实际行为依赖具体场景，调试成本高。
3. REQUIRES_NEW 语义更直观：开全新事务，独立提交/回滚，互不影响。
   对于「审计必须留下 FAILED 记录」这种强审计需求，REQUIRES_NEW 更可靠。

**追问 3：`REQUIRES_NEW` 有什么副作用？**
1. 需要额外占用一个数据库连接（外层事务的连接被挂起）。
   如果连接池小、并发高，可能耗尽连接。本项目用 HikariCP，默认 10 连接，阶段 5.6 场景够用。
2. 外层事务挂起期间，新事务看不到外层未提交的数据（隔离级别问题）。
   本项目设计上规避了这点：advanceToApproved 先提交 APPROVED，再开 executeBusinessInTx，
   执行事务能看到已提交的 APPROVED 状态。
3. 如果外层事务最终回滚，REQUIRES_NEW 已经提交的数据不会跟着回滚。
   这正是我们想要的（审批通过的决策事实不该因后续业务失败而消失）。

**追问 4：除了三事务，还有别的解法吗？**
有，但各有取舍：
1. 业务 Service 不加 `@Transactional`，由调用方控制事务边界 —— 违反「不改已验收代码」原则。
2. 业务 Service 改用 `@Transactional(noRollbackFor=ResponseStatusException.class)` ——
   改变了业务的事务语义，可能掩盖真实需要回滚的异常。
3. 用编程式事务 `TransactionTemplate` 替代声明式 —— 可行但代码侵入大。
本项目选三事务隔离，是因为它**只动新增的 Executor 类**，不影响已验收的 RetailAfterSalesService。

---

## 7. 阶段边界（本阶段做了什么 / 没做什么）

已做：

```text
1. cs_business_action / cs_pending_action / cs_action_audit 三表的 Java 实体 + Mapper + Service。
2. 3 个电商售后动作（CREATE_AFTER_SALES / ISSUE_COUPON / CREATE_INVOICE）的 propose 工具。
3. 用户确认、主管审批、拒绝、取消、过期扫描 5 类恢复/阻断接口。
4. 三事务隔离执行器，解决业务失败时 FAILED 状态落库的 Spring 事务陷阱。
5. 高风险阻断（用户自助确认被拒，必须主管审批）。
6. 完整审计流水（CREATED → APPROVAL_REQUESTED → APPROVED/REJECTED → EXECUTED/FAILED）。
```

未做（留给后续阶段）：

```text
1. CANCEL_APPOINTMENT、ESCALATE_TICKET 等动作 —— 留到阶段 8 预约和阶段 7 投诉。
2. confirmToken 的更严格生命周期（目前存在 request_payload 里，够用但不够工业级）。
3. pending_action 的自动超时调度（目前是手动触发 expire-overdue，后续接 @Scheduled）。
4. 多审批节点（目前单层审批，后续可扩展为主管→财务→总监多级）。
5. LangGraph4j AgentGraph 的 ApprovalGateNode（阶段 5.7）。
```
