# Stage 21 投诉与舆情升级代码阅读指南

> 配套总结文档：`docs/study-notes/stage-21-complaint-risk-summary.md`
> 本指南假设你已读过 stage-19（AgentGraph）和 stage-18（Human Approval）。

---

## 1. 阅读前整体认知

阶段 7 给已有的"规则检测→工单升级"管道补上**持久化风险管理子系统 + LLM 语义补充判断 + 主管工作流**。

三条主线：

```text
主线 A（风险判断）：RiskAssessmentService.assessRisk
  → 规则检测（IntentAnalysisService）→ 规则未命中时 LLM 补充 → 落 risk_event

主线 B（自动处置）：assessRisk 内部，HIGH/CRITICAL 时
  → 创建 complaint_case(OPEN) + risk_escalation(OPEN, SUPERVISOR/MANAGER)

主线 C（主管闭环）：RiskController → RiskEscalationService.processAction
  → ACCEPT → RESOLVE/CANCEL，联动 complaint_case 状态
```

---

## 2. 基础知识

### 2.1 规则+LLM 两层风险判断

```text
第 1 层：规则（RuleBasedIntentRouter + cs_risk_rule 表）
  - 快、稳、省，覆盖显式关键词
  - 命中 → riskSource=RULE

第 2 层：LLM（LlmRiskAssessor）
  - 语义补充，覆盖变体表达
  - 仅在规则未检出 HIGH/CRITICAL 时才调
  - 命中 → riskSource=LLM
```

### 2.2 为什么接入点选 AgentGraph 的 TicketEscalation 节点

```text
TicketEscalation 是"已确认要转人工"的节点——此时风险判断的语义最清晰：
图已经走过 IntentRisk（shouldEscalate=true），已经建了工单，
此时落 risk_event + 创建 complaint/escalation 是水到渠成的。
风险判断用 try/catch 包住，失败不阻塞工单分流主流程。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 数据层：4 实体 + 4 Mapper

| 实体 | 表 | 关键字段 |
|---|---|---|
| CsRiskEventEntity | cs_risk_event | riskSource(RULE/LLM/MANUAL), riskType, handledStatus |
| CsComplaintCaseEntity | cs_complaint_case | complaintStatus(OPEN→CLOSED), complaintType |
| CsRiskRuleEntity | cs_risk_rule | matchPattern(关键词管道分隔), ruleStatus(ACTIVE) |
| CsRiskEscalationEntity | cs_risk_escalation | escalationStatus(OPEN→RESOLVED), escalationLevel(SUPERVISOR/MANAGER) |

### 3.2 LlmRiskAssessor（LLM 语义风险判断）

文件：`customer/risk/service/LlmRiskAssessor.java`

核心方法 `assess(messageText)`：

```java
public LlmRiskResult assess(String messageText) {
    try {
        String content = chatClientBuilder.build()
            .prompt()
            .system("你是客服风险判断助手...")
            .user("用户消息：" + messageText)
            .call()
            .content();
        return parseResult(content);  // 解析 JSON，只接受 HIGH/CRITICAL
    } catch (Exception exception) {
        return LlmRiskResult.none();  // 失败降级
    }
}
```

关键设计：
- **只接受 HIGH/CRITICAL**：MEDIUM 及以下不作为 LLM 层的升级信号（避免过度标记正常用户）。
- **JSON 容错解析**：`extractJson` 方法从可能含 markdown 代码块的输出里提取 JSON。
- **失败降级**：返回 `LlmRiskResult.none()`，不阻塞主流程。

### 3.3 RiskAssessmentService（两层判断核心）

文件：`customer/risk/service/RiskAssessmentService.java`

核心方法 `assessRisk(request)`：

```java
public RiskAssessmentResponse assessRisk(RiskAssessRequest request) {
    // 第 1 层：规则检测
    IntentAnalysisResponse ruleResult = intentAnalysisService.analyzeText(...);
    List<String> extraKeywords = matchDbRiskRules(tenantId, messageText);  // cs_risk_rule 表补充
    boolean ruleHitHigh = "HIGH".equals(ruleResult.riskLevel()) || "CRITICAL".equals(...);

    // 第 2 层：LLM 补充（仅当规则未命中时）
    LlmRiskResult llmResult = LlmRiskResult.none();
    if (!ruleHitHigh) {
        llmResult = llmRiskAssessor.assess(messageText);
    }

    // 综合两层结果
    String finalRiskLevel = ruleHitHigh ? ruleResult.riskLevel() :
                             llmResult.hasRisk() ? llmResult.riskLevel() : "NONE";

    // 落 risk_event
    CsRiskEventEntity riskEvent = recordRiskEvent(...);

    // 高风险 → 创建 complaint_case + risk_escalation
    if (shouldEscalate) {
        complaintCaseService.openComplaintCase(...);
        riskEscalationService.createEscalation(...);
    }
}
```

关键方法 `matchDbRiskRules`：加载 cs_risk_rule 表的 ACTIVE 规则，按 matchPattern（管道分隔关键词）补充匹配。

### 3.4 RiskEscalationService（主管工作流）

核心方法 `processAction(request)`：

```java
public RiskEscalationActionResponse processAction(RiskEscalationActionRequest request) {
    // ACCEPT → escalationStatus=ACCEPTED + complaintCaseStatus=ESCALATED
    // RESOLVE → escalationStatus=RESOLVED + complaintCaseStatus=RESOLVED + resolutionSummary
    // CANCEL → escalationStatus=CANCELLED（complaint 不联动）
}
```

关键设计：**RESOLVE 联动 complaint_case**——主管解决升级时，自动把投诉案件推进到 RESOLVED 并记录 resolutionSummary。

### 3.5 AgentGraph 接入（TicketEscalation 节点）

文件：`CustomerServiceAgentGraphService.executeTicketEscalation`

新增代码（在建单后）：

```java
try {
    RiskAssessmentResponse riskResponse = riskAssessmentService.assessRisk(
        new RiskAssessRequest(tenantId, userMessage, conversationId, ticket.getId()));
    riskEventId = riskResponse.riskEventId();
    complaintCaseId = riskResponse.complaintCaseId();
    escalationId = riskResponse.escalationId();
} catch (Exception exception) {
    log.warn("风险判断失败（不阻塞工单分流）", exception);
}
```

用 `@Lazy` 注入 `RiskAssessmentService`，避免循环依赖。

---

## 4. Apifox 调试示例

### 4.1 风险判断（规则命中）

接口：http://localhost:18081/api/v1/cs/risk/assess

body：`{"tenantId":1,"messageText":"I will complain to 12315","conversationId":3566}`

### 4.2 风险判断（LLM 补充命中）

body：`{"tenantId":1,"messageText":"I will make sure everyone knows how you scammed me"}`

### 4.3 主管处理升级

接口：http://localhost:18081/api/v1/cs/risk/escalations/{id}/action

body：`{"escalationId":281,"tenantId":1,"supervisorId":1,"action":"RESOLVE","comment":"done"}`

### 4.4 AgentGraph 集成

接口：http://localhost:18081/api/v1/cs/agent/chat-graph

body：`{"tenantId":1,"customerId":1,"messageText":"I will complain to 12315 if you dont refund"}`

---

## 5. 阶段总流程图

```text
用户消息进入 AgentGraph
        │
        ▼
  IntentRisk 节点（规则检测）
        │
        ├─ shouldEscalate=true ──→ TicketEscalation 节点
        │                              ├─ 建工单 + 分流到 RISK_ESCALATION
        │                              ├─ RiskAssessmentService.assessRisk
        │                              │    ├─ 第 1 层：规则（IntentAnalysisService + cs_risk_rule）
        │                              │    ├─ 第 2 层：LLM（规则未命中时）
        │                              │    ├─ 落 cs_risk_event（risk_source=RULE/LLM）
        │                              │    └─ HIGH/CRITICAL → 创建 complaint_case + risk_escalation
        │                              └─ FinalAnswer（告知用户已转人工）
        │
        └─ shouldEscalate=false → 正常工具执行流程
                                   └─ 高风险动作 → 5.6 pending_action 强制审批
```

---

## 6. 阅读完成自测题

### 题 1：为什么用规则+LLM 两层而非纯 LLM？

**答**：规则更快更稳更省，覆盖 80%+ 显式关键词场景。LLM 只在规则未检出时补充语义盲区（变体表达），省 token 且不依赖模型稳定性。

### 题 2：LLM 风险判断失败会阻塞主流程吗？

**答**：不会。LlmRiskAssessor.assess 有 try/catch，失败返回 LlmRiskResult.none()（NONE），不阻塞。设计原则：宁可漏判（规则已兜底），不可误阻塞正常用户。

### 题 3：LLM 层为什么只接受 HIGH/CRITICAL？

**答**：MEDIUM 及以下不作为 LLM 层的升级信号，避免过度标记正常用户为高风险导致强制转人工。只有明确的威胁/投诉意图才标 HIGH+。

### 题 4：风险判断结果落哪些表？

**答**：cs_risk_event（审计核心，含 risk_source 标注来源）→ 如果 HIGH/CRITICAL，自动创建 cs_complaint_case（OPEN）+ cs_risk_escalation（OPEN, SUPERVISOR/MANAGER）。

### 题 5：主管 RESOLVE 升级时 complaint_case 怎么联动？

**答**：RESOLVE → escalationStatus=RESOLVED + complaintCaseStatus=RESOLVED + resolutionSummary 落库 + resolvedAt。CANCEL 不联动 complaint（保持原状态）。

### 题 6：AgentGraph 怎么接入风险判断？

**答**：在 TicketEscalation 节点（建工单后）调 RiskAssessmentService.assessRisk，用 try/catch 包住，失败不阻塞工单分流。用 @Lazy 注入避免循环依赖。

### 题 7：cs_risk_rule 表的作用是什么？

**答**：补充 RuleBasedIntentRouter 硬编码关键词之外的租户级规则。matchPattern 是管道分隔的关键词（如"12345|消协|市场监管"），RiskAssessmentService.matchDbRiskRules 加载 ACTIVE 规则补充匹配。

### 题 8：高风险场景 AI 为什么不能自行处理？

**答**：三层拦截——(1) AgentGraph IntentRisk 节点 shouldEscalate=true 时条件边直接跳过 ToolExecution/ApprovalGate；(2) 5.6 BusinessActionService.assessRisk 对高风险动作强制 requiresApproval=true；(3) 风险事件落 cs_risk_event + 创建 complaint/escalation，主管必须闭环。
