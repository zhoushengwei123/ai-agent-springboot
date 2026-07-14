# 阶段 6 总结：客服 Copilot

> 阶段编号：stage-20（产品化主线第 20 篇）
> 主题：为人工客服提供 6 项 AI 辅助能力（摘要/推荐回复/知识引用/动作建议/相似工单/反馈闭环）
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-02

---

## 1. 本阶段做了什么（执行顺序 + 文件清单）

按执行顺序：

```text
1. 在 customer/copilot 子包下落地 4 张已有表的 Java 实体 + Mapper：
   cs_copilot_suggestion / cs_copilot_feedback / cs_similar_ticket_match / cs_conversation_summary。
2. 新建 5 个请求 DTO + 6 个响应 DTO（Java records）。
3. 新建 CopilotService（6 个 public 方法对应 6 项能力）。
4. 新建 CopilotController（6 个 HTTP 端点，URL 前缀 /api/v1/cs/copilot）。
5. 给 AiAgentApplication 的 @MapperScan 加 customer.copilot.mapper。
6. mvn clean compile + 启动应用 + 跑 6 项验收场景，全部通过。
7. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做（解决什么真实问题）

前面阶段（4.5/5.5/5.6/5.7）服务**终端用户**——AI 直接回复客户。
但真实客服中心还有**人工客服**这个角色，他们需要：

```text
快速理解用户问题 → 会话摘要
少打字 → 推荐回复
少查资料 → 知识引用
少犯错 → 下一步动作建议
参考历史经验 → 相似工单
反馈优化 AI → 反馈闭环
```

不做的代价：

```text
1. 人工客服每天重复回答相似问题，效率低。
2. 新客服不熟悉政策，容易答错。
3. AI 生成的建议没有反馈闭环，无法知道质量好坏、无法持续优化。
4. 简历上写"智能客服平台"但缺了 Copilot 这一环，不算完整产品。
```

---

## 3. 这么做的原因（设计取舍）

### 3.1 为什么 Copilot 用多次独立 LLM 调用而非一次综合调用

| 方案 | 优点 | 缺点 |
|---|---|---|
| A. 多次独立（每能力一次 LLM） | 失败互不影响；prompt 各自专注更稳 | token 消耗略多 |
| B. 单次综合（一次 LLM 出摘要+回复+动作） | 省 token | 一个能力失败全部失败；prompt 臃肿；输出解析复杂 |

选 A 的理由：**Copilot 的 6 项能力是独立的**——客服可能只要摘要、只要推荐回复、只要动作建议。
多次独立调用让每个能力可以单独触发、单独失败、单独降级。

### 3.2 为什么知识引用复用 RAG 而不新建检索

```text
CustomerKnowledgeRagService.chat(conversationId=null) 已经是完整的混合检索+RRF+rerank+grounded answer 管线。
Copilot 的知识引用本质就是"给客服看 RAG 结果"，不需要重新造轮子。
conversationId=null 保证不污染会话消息历史。
```

### 3.3 为什么相似工单用规则匹配而非 RAG 语义匹配

```text
1. 种子数据（cs_similar_ticket_match）本身就是规则匹配（ticketType + riskLevel）。
2. 语义匹配需要额外 embedding 调用，且本地小模型 embedding 不稳定。
3. 客服场景的"相似"主要是"同类问题"，ticketType 已经能覆盖 80% 场景。
4. 后续可以升级为语义匹配，但规则匹配是可靠的基线。
```

### 3.4 为什么建议落库而非只返回

```text
1. 反馈闭环必须基于已落库的建议（客服对 suggestionId 反馈）。
2. 后续质检分析需要统计建议采纳率、编辑率、拒绝率。
3. EDITED 的 editedText 是优化 prompt 的金标准数据。
4. 只返回不落库=一次性消费，无法持续改进。
```

### 3.5 为什么反馈闭环要分 ACCEPTED/EDITED/REJECTED 三态

```text
ACCEPTED：建议直接可用，说明 prompt 质量高。
EDITED：建议方向对但措辞需调整，editedText 是优化 prompt 的金标准。
REJECTED：建议方向错，reason 帮助识别 Copilot 的系统性弱点。
三态合在一起就是 Copilot 的"质量评分卡"。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/copilot/entity/CsCopilotSuggestionEntity.java` | 新增 | Copilot 建议实体 |
| `customer/copilot/entity/CsCopilotFeedbackEntity.java` | 新增 | 反馈实体 |
| `customer/copilot/entity/CsSimilarTicketMatchEntity.java` | 新增 | 相似工单匹配实体 |
| `customer/copilot/entity/CsConversationSummaryEntity.java` | 新增 | 会话摘要实体 |
| `customer/copilot/mapper/`（4 个 Mapper） | 新增 | 4 张表的 BaseMapper |
| `customer/copilot/dto/`（5 请求 + 6 响应） | 新增 | 11 个 record DTO |
| `customer/copilot/service/CopilotService.java` | 新增 | 6 项能力的核心服务 |
| `customer/copilot/controller/CopilotController.java` | 新增 | 6 个 HTTP 端点 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 copilot.mapper |

数据库表无新增——4 张表在产品化建表阶段已落地。

---

## 5. 验收结果（真实命令 + 真实输出）

### 5.1 编译 + 启动

```text
mvn -q -DskipTests compile → BUILD SUCCESS
java -jar ... --server.port=18081 → Started AiAgentApplication in 9.196 seconds
```

### 5.2 场景 1：会话摘要 ✓

接口：http://localhost:18081/api/v1/cs/copilot/summaries

body：`{"tenantId":1,"conversationId":3566,"agentId":1,"messageLimit":20}`

返回：

```text
suggestionId=3002
keyIntents=UNKNOWN
summaryText=用户诉求：因质量问题申请退货订单 RO-000001。
已处理情况：已生成待确认的售后申请（退货退款），原因编码为 QUALITY_ISSUE，需用户确认或主管审批。
待解决问题：用户尚未确认申请信息，正式售后单未创建。
```

### 5.3 场景 2：推荐回复 ✓

接口：http://localhost:18081/api/v1/cs/copilot/replies

body：`{"tenantId":1,"conversationId":3566,"agentId":1,"knowledgeSpaceId":12}`

返回：

```text
suggestionId=3003
confidence=0.8
replyDraft=您好，已为您生成待确认的售后申请（退货退款），原因编码为 QUALITY_ISSUE。
根据系统规则，该操作仅生成待确认动作，不会立即执行退款...
```

### 5.4 场景 3：知识引用 ✓

接口：http://localhost:18081/api/v1/cs/copilot/knowledge

body：`{"tenantId":1,"knowledgeSpaceId":12,"question":"over 7 days quality issue can I return"}`

返回：

```text
suggestionId=3004
hitStatus=HIT
citationsCount=5
```

### 5.5 场景 4：相似工单 ✓

接口：http://localhost:18081/api/v1/cs/copilot/similar-tickets/3000?tenantId=1&topK=3

返回：

```text
sourceTicketId=3000
matchesCount=3
  matchedTicketId=2950 ticketNo=TK-RETAIL_MALL-00590 score=0.85 reason=同类型工单(ORDER_AFTERSALE)，同风险等级(NONE)，时间接近
  matchedTicketId=2900 ticketNo=TK-RETAIL_MALL-00580 score=0.8  reason=同类型工单(ORDER_AFTERSALE)，同风险等级(NONE)
  matchedTicketId=2850 ticketNo=TK-RETAIL_MALL-00570 score=0.8  reason=同类型工单(ORDER_AFTERSALE)，同风险等级(NONE)
```

### 5.6 场景 5：下一步动作建议 ✓

接口：http://localhost:18081/api/v1/cs/copilot/actions

body：`{"tenantId":1,"conversationId":3566,"ticketId":3000,"agentId":1}`

返回：

```text
suggestionId=3005
nextAction=建议立即向用户发送包含订单号、售后类型及原因编码的确认信息，并提示用户进行最终确认或等待主管审批。
reason=当前工单状态虽标记为 RESOLVED，但根据系统规则，AI 仅生成了"待确认"的售后申请，尚未真正执行退款...
```

### 5.7 场景 6：反馈闭环 ✓

接口：http://localhost:18081/api/v1/cs/copilot/feedback

body：`{"suggestionId":3003,"tenantId":1,"agentId":1,"feedbackType":"EDITED","editedText":"亲爱的客户...","reason":"adjusted greeting"}`

返回：

```text
feedbackId=3001
suggestionId=3003
suggestionStatus=EDITED
message=建议已编辑
```

DB 验证：cs_copilot_suggestion(id=3003, status=EDITED) + cs_copilot_feedback(id=3001, editedText 已落库)。

---

## 6. ★ 一道面试常问八股文题目

### 题目

> 在客服系统里，Copilot（辅助人工客服）和 Agent（直接服务用户）有什么本质区别？
> 为什么 Copilot 的建议要落库并支持反馈闭环，而 Agent 的回答不需要？
> 这个反馈闭环的数据有什么长期价值？

### 标准答案（分点）

1. **服务对象不同**：
   - Agent 直接回复终端用户，用户看到的是 AI 的回答。
   - Copilot 生成建议给**人工客服**看，客服决定是否采纳、编辑或拒绝，最终发给用户的是客服确认后的内容。

2. **信任模型不同**：
   - Agent 的回答是"系统产出"，用户默认信任（或投诉）。
   - Copilot 的建议是"AI 草稿"，客服是**审核者**，AI 是**助手**。多了一层人工把关。

3. **为什么 Copilot 落库 + 反馈闭环**：
   - Agent 的回答是一次性消费（用户看完就过了），不需要追踪"用户是否采纳了 AI 的回答"。
   - Copilot 的建议必须追踪"客服是否采纳/编辑/拒绝"，因为：
     - **采纳率**是 Copilot 质量的核心指标。
     - **EDITED 的 editedText** 是优化 prompt 的金标准数据（客服改了什么=AI 差在哪）。
     - **REJECTED 的 reason** 帮助识别系统性弱点。

4. **反馈闭环的长期价值**：
   - 形成数据飞轮：建议→反馈→分析→优化 prompt→更好的建议。
   - EDITED 数据可以用于后续 DPO/RLHF 微调（用客服的修改作为偏好数据）。
   - 采纳率/拒绝率可以作为客服 KPI 的一部分（"AI 辅助解决率"）。

### 本项目如何体现

```text
Copilot 的 6 项能力每条都落 cs_copilot_suggestion 并返回 suggestionId。
客服通过 /copilot/feedback 接口反馈（ACCEPTED/EDITED/REJECTED）。
feedbackType=EDITED 时 editedText 落 cs_copilot_feedback.edited_text。
后续阶段（质检/绩效分析）可以统计每个客服的采纳率、编辑率，识别 Copilot 的弱点。
```

### 加分点 / 深挖追问

**追问：Agent 和 Copilot 能共用一套 LLM 调用吗？**

```text
可以共用 LLM 基础设施（ChatClient + model），但 system prompt 必须分开：
- Agent 的 prompt 强调"直接回复用户，语气面向客户"。
- Copilot 的 prompt 强调"生成给客服看的草稿，包含引用来源，标注置信度"。
两者输出格式不同：Agent 输出纯文本，Copilot 输出结构化建议（含 citation/confidence）。
本项目 CopilotService 每个能力用独立 ChatClient + 专属 system prompt，和 Agent 完全隔离。
```

**追问：Copilot 会不会取代人工客服？**

```text
短期不会。Copilot 解决的是"效率"问题（少打字、少查资料），不是"替代"问题。
真正需要判断力、同理心、复杂决策的场景（投诉处理、情绪安抚、例外审批）仍然需要人工。
Copilot 的价值是让客服从重复劳动中解放，专注于高价值判断。
反馈闭环的数据（哪些被采纳、哪些被拒绝）正好量化了"AI 能做到哪、做不到哪"。
```

---

## 7. 阶段边界

已做：

```text
1. 6 项能力全部实现并通过验收（摘要/回复/知识/动作/相似工单/反馈）。
2. 4 张表的 Java 实体 + Mapper + Service + Controller 完整链路。
3. 复用 RAG（知识引用）、规则匹配（相似工单）、多 LLM 独立调用（摘要/回复/动作）。
4. 反馈闭环（ACCEPTED/EDITED/REJECTED 三态 + editedText 落库）。
```

未做（留给后续阶段）：

```text
1. 回复改写（REWRITE 类型，已有表字段但未实现独立接口）。
2. 相似工单的语义匹配升级（当前是规则匹配）。
3. Copilot 建议质量分析报表（采纳率/编辑率/拒绝率统计）。
4. 基于反馈数据的 prompt 自动优化（DPO/RLHF）。
5. 实时推送（当前是请求-响应模式，未做 WebSocket 推送）。
```
