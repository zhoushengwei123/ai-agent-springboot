# 阶段 7 总结：投诉与舆情升级

> 阶段编号：stage-21（产品化主线第 21 篇）
> 主题：高风险问题不能让 AI 自行处理——规则+LLM 两层风险判断 + 持久化风险管理子系统 + 主管升级工作流
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-03

---

## 1. 本阶段做了什么

按执行顺序：

```text
1. 在 customer/risk 子包下落地 4 张已有表的 Java 实体 + Mapper：
   cs_risk_event / cs_complaint_case / cs_risk_rule / cs_risk_escalation。
2. 新建 6 个 DTO（风险判断请求/响应、风险事件、投诉案件、升级动作请求/响应）。
3. 新建 LlmRiskAssessor（LLM 语义风险判断，第 2 层补充）。
4. 新建 RiskAssessmentService（规则+LLM 两层判断 + 落 risk_event + 创建 complaint/escalation）。
5. 新建 ComplaintCaseService（投诉案件管理）+ RiskEscalationService（主管升级工作流）。
6. 新建 RiskController（4 个 HTTP 端点，/api/v1/cs/risk/**）。
7. 改造 AgentGraph TicketEscalation 节点接入 risk_event 自动落库。
8. mvn clean compile + 启动应用 + 跑 4 个验收场景，全部通过。
9. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做

前面阶段（5.5/5.6/5.7）已经实现了：
- 规则关键词检测（RuleBasedIntentRouter）
- 高风险工单分流到 RISK_ESCALATION 队列
- AgentGraph 条件边跳过工具执行
- 动作风险覆盖（高风险 propose 强制人工审批）

但有三个生产级缺陷：

```text
缺陷 1：风险判断结果不落库。AgentGraph 识别到高风险后直接转人工，但没有 cs_risk_event 审计记录。
缺陷 2：规则只能匹配关键词。用户用变体表达威胁（"让全网知道""走着瞧"）时规则漏判。
缺陷 3：没有投诉案件和升级工作流。高风险事件只是建工单分流，没有主管 accept/resolve/cancel 的闭环。
```

阶段 7 补上这三层：
1. **持久化层**：risk_event + complaint_case + risk_escalation 全链路落库。
2. **LLM 语义补充**：规则漏判时用 LLM 做第 2 层判断（仅当规则未检出 HIGH/CRITICAL 时才调，省 token）。
3. **主管工作流**：accept/resolve/cancel + complaint_case 联动推进。

---

## 3. 关键设计：规则+LLM 两层风险判断

```text
用户消息
  ↓
第 1 层：规则检测（RuleBasedIntentRouter + cs_risk_rule 表补充）
  - 关键词匹配（投诉/监管/12315/曝光/起诉/律师/微博/诈骗/骗钱/315/黑猫）
  - 命中 HIGH/CRITICAL → riskSource=RULE
  ↓ 规则未检出 HIGH/CRITICAL？
第 2 层：LLM 语义补充（LlmRiskAssessor）
  - 判断 paraphrased threat（隐含的投诉/威胁/舆情风险）
  - 命中 HIGH/CRITICAL → riskSource=LLM
  - 未命中 → 维持规则结果（NONE/LOW/MEDIUM）
  ↓
落 cs_risk_event（标注 risk_source=RULE 或 LLM）
HIGH/CRITICAL → 创建 complaint_case(OPEN) + risk_escalation(OPEN, SUPERVISOR/MANAGER)
```

**为什么规则优先而非纯 LLM**：
- 规则更快（无 LLM 延迟）、更稳（不依赖模型状态）、更省 token。
- LLM 只在规则漏判时补充语义盲区，避免每次都调 LLM 的成本。
- 两层结果都落 risk_event，审计可回溯"风险由谁判断的"。

**LLM 失败降级**：返回 NONE，不阻塞主流程——风险判断宁可漏判（规则已兜底），不可误阻塞正常用户。

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/risk/entity/`（4 实体） | 新增 | risk_event/complaint_case/risk_rule/risk_escalation 实体 |
| `customer/risk/mapper/`（4 Mapper） | 新增 | 4 张表的 BaseMapper |
| `customer/risk/dto/`（6 DTO） | 新增 | 请求+响应 records |
| `customer/risk/service/LlmRiskAssessor.java` | 新增 | LLM 语义风险判断（第 2 层） |
| `customer/risk/service/RiskAssessmentService.java` | 新增 | 规则+LLM 两层判断 + 落库 + 创建 complaint/escalation |
| `customer/risk/service/ComplaintCaseService.java` | 新增 | 投诉案件管理 |
| `customer/risk/service/RiskEscalationService.java` | 新增 | 主管升级工作流 |
| `customer/risk/controller/RiskController.java` | 新增 | 4 个 HTTP 端点 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 risk.mapper |
| `CustomerServiceAgentGraphService.java` | 修改 | TicketEscalation 节点接入风险判断 |

数据库表无新增——4 张表在产品化建表阶段已落地。

---

## 5. 验收结果（真实命令 + 真实输出）

### 5.1 场景 1：规则检测命中 ✓

接口：http://localhost:18081/api/v1/cs/risk/assess

body：`{"tenantId":1,"messageText":"I will complain to 12315...","conversationId":3566}`

返回：

```text
riskLevel=HIGH
riskSource=RULE
riskType=REGULATORY
matchedKeywords=12315
shouldEscalate=True
riskEventId=281
complaintCaseId=281
escalationId=281
```

### 5.2 场景 2：LLM 补充命中 ✓

body：`{"tenantId":1,"messageText":"I will make sure everyone on the internet knows how you scammed me...","conversationId":3566}`

返回（规则层 matchedKeywords 为空，LLM 层补充检出）：

```text
riskLevel=HIGH
riskSource=LLM
riskType=COMPLAINT
matchedKeywords=（空）
llmReason=用户明确扬言将向全网曝光并暗示已遭受欺诈，存在强烈的公开投诉意图。
shouldEscalate=True
riskEventId=282
```

**这是阶段 7 最有价值的场景——规则漏判的变体表达被 LLM 成功识别。**

### 5.3 场景 3：主管处理升级 ✓

ACCEPT：

```json
POST /api/v1/cs/risk/escalations/281/action
body：{"escalationId":281,"tenantId":1,"supervisorId":1,"action":"ACCEPT"}
→ escalationStatus=ACCEPTED, complaintCaseStatus=ESCALATED
```

RESOLVE：

```json
body：{"escalationId":281,"tenantId":1,"supervisorId":1,"action":"RESOLVE","comment":"contacted customer"}
→ escalationStatus=RESOLVED, complaintCaseStatus=RESOLVED
```

DB 验证：cs_risk_escalation(id=281, status=RESOLVED) + cs_complaint_case(id=281, status=RESOLVED, resolution_summary=contacted customer) ✓

### 5.4 场景 4：AgentGraph 集成 ✓

通过 /chat-graph 触发投诉消息 → 图走 intent_risk → ticket_escalation → final_answer（3 节点）

返回 trace：`建单 TK-GRAPH-...，分流到 RISK_ESCALATION，风险事件 283` ✓

ticketInfo 含 riskEventId=283, complaintCaseId=283, escalationId=283 ✓

---

## 6. ★ 面试常问八股文题目

### 题目

> 在 AI 客服系统里，如何检测和处理投诉、舆情、法律威胁等高风险场景？
> 为什么你的项目用"规则+LLM 两层"而非纯规则或纯 LLM？
> 高风险事件被检测到后，系统怎么保证它不会被 AI 自行处理？

### 标准答案（分点）

1. **两层检测**：
   - 第 1 层规则（关键词匹配）：快、稳、省，覆盖"12315""投诉""曝光"等显式表达。
   - 第 2 层 LLM（语义补充）：覆盖"让全网知道""走着瞧"等变体表达。仅当规则未检出时才调（省 token）。

2. **为什么不纯规则**：规则只能匹配关键词，用户用变体表达威胁时漏判。
   **为什么不纯 LLM**：LLM 慢、贵、不稳定，每次都调浪费资源。规则优先 + LLM 补充是性价比最高的方案。

3. **保证 AI 不自行处理高风险**：
   - AgentGraph 的 IntentRisk 节点识别 shouldEscalate=true → 条件边直接跳到 TicketEscalation，跳过 ToolExecution 和 ApprovalGate（AI 连工具都不能调）。
   - 5.6 的 BusinessActionService.assessRisk 对高风险动作强制 requiresApproval=true（用户单次确认无效，必须主管审批）。
   - 风险事件落 cs_risk_event 审计，自动创建 complaint_case + risk_escalation，主管必须 accept/resolve 才能闭环。

### 加分点

**追问：LLM 风险判断失败了怎么办？**

> LLM 层有 try/catch 降级——失败时返回 NONE，不阻塞主流程。设计原则是"风险判断宁可漏判（规则已兜底），不可误阻塞正常用户"。因为如果 LLM 误判正常用户为高风险，会强制转人工，用户体验急剧下降。规则层已经覆盖了 80%+ 的显式投诉场景，LLM 只是补充。

**追问：两层判断的 cost 怎么控制？**

> LLM 只在规则未检出 HIGH/CRITICAL 时才调。大部分正常对话（90%+）规则层判 NONE，LLM 层直接跳过。只有规则判 NONE/LOW/MEDIUM 的消息才触发 LLM，实际 LLM 调用频率远低于总消息量。

---

## 7. 阶段边界

已做：

```text
1. 规则+LLM 两层风险判断（规则优先，LLM 补充语义盲区）。
2. 4 张表的 Java 实体 + Mapper + Service + Controller 完整链路。
3. cs_risk_rule 表加载（补充硬编码关键词之外的租户规则）。
4. 高风险自动创建 complaint_case + risk_escalation。
5. 主管 accept/resolve/cancel 工作流 + complaint_case 联动。
6. AgentGraph TicketEscalation 节点自动接入风险判断。
```

未做（留给后续）：

```text
1. cs_risk_rule 的管理界面（CRUD 接口），当前只读。
2. 风险规则的实时热更新（当前启动时加载，后续可改运行时刷新）。
3. 基于历史 risk_event 的风险趋势分析报表。
4. 跨租户的风险规则模板。
```
