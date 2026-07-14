# Stage 20 客服 Copilot 代码阅读指南

> 配套总结文档：`docs/study-notes/stage-20-copilot-summary.md`
> 本指南假设你已读过 stage-18（Human Approval）和 stage-19（AgentGraph），熟悉 ChatClient 多次独立调用和 RAG 复用模式。

---

## 1. 阅读前整体认知

阶段 6 Copilot 和前面阶段有本质区别：**服务人工客服，不是终端用户**。

```text
前面阶段（Agent）：
  用户消息 → AI 自主编排 → AI 直接回复用户
  用户看到的是 AI 的回答

阶段 6（Copilot）：
  客服在工作台操作 → Copilot 生成建议（摘要/回复/动作/引用/相似工单）
  → 客服采纳/编辑/拒绝 → 客服发给用户
  用户看到的是客服确认后的内容
```

6 项能力的入口都在 `CopilotController`，核心逻辑都在 `CopilotService`。

---

## 2. 基础知识

### 2.1 什么是客服 Copilot

Copilot 是给人工客服用的 AI 助手，核心场景：
- 客服打开一个工单/会话 → Copilot 自动生成摘要、推荐回复、知识引用
- 客服参考建议，决定是否采纳 → 反馈给系统
- 系统收集反馈，持续优化建议质量

### 2.2 为什么 Copilot 的建议要落库

```text
1. 反馈闭环：客服对 suggestionId 反馈（采纳/编辑/拒绝）。
2. 质检分析：统计建议采纳率、编辑率、拒绝率。
3. 数据飞轮：EDITED 的 editedText 是优化 prompt 的金标准。
```

---

## 3. 按执行顺序逐文件精读

### 3.1 数据层：4 实体 + 4 Mapper

文件位置：`customer/copilot/entity/` 和 `customer/copilot/mapper/`

4 张表的 DDL 在产品化建表阶段已落地，Java 实体只是映射：

| 实体 | 表 | 用途 |
|---|---|---|
| CsCopilotSuggestionEntity | cs_copilot_suggestion | 所有建议的统一落地点（REPLY/SUMMARY/NEXT_ACTION/KNOWLEDGE_REFERENCE） |
| CsCopilotFeedbackEntity | cs_copilot_feedback | 客服反馈（ACCEPTED/EDITED/REJECTED） |
| CsSimilarTicketMatchEntity | cs_similar_ticket_match | 相似工单匹配结果 |
| CsConversationSummaryEntity | cs_conversation_summary | 会话摘要 |

读实体时注意：
- `cs_copilot_suggestion.citation_json` 和 `cs_conversation_summary.key_intents` 是 JSONB，用 `@TableField(typeHandler = JsonbTypeHandler.class)`。
- `suggestion_type` 和 `suggestion_status` 是状态枚举字段（DDL 注释里有完整枚举值）。

### 3.2 DTO 层

文件位置：`customer/copilot/dto/`

**请求 DTO**（5 个）：
- `CopilotSummaryRequest` — tenantId/conversationId/agentId/messageLimit?
- `CopilotReplyRequest` — tenantId/conversationId/agentId/customerQuestion?/knowledgeSpaceId?
- `CopilotKnowledgeRequest` — tenantId/knowledgeSpaceId?/question
- `CopilotActionRequest` — tenantId/conversationId?/ticketId?/agentId
- `CopilotFeedbackRequest` — suggestionId/tenantId/agentId/feedbackType/editedText?/reason?

**响应 DTO**（6 个）：
- `CopilotSummaryResponse` — suggestionId/summaryText/keyIntents/riskSummary
- `CopilotReplyResponse` — suggestionId/replyDraft/confidence/citations（含嵌套 Citation record）
- `CopilotKnowledgeResponse` — suggestionId/hitStatus/answer/citations
- `CopilotActionResponse` — suggestionId/nextAction/reason/alternatives
- `CopilotSimilarTicketResponse` — sourceTicketId/matches（含嵌套 SimilarTicketMatch record）
- `CopilotFeedbackResponse` — feedbackId/suggestionId/suggestionStatus/message

注意：CopilotReplyResponse.Citation 和 CopilotKnowledgeResponse.Citation 是**两个不同的嵌套 record**（字段相同但类型不兼容），Service 里有对应的两个转换方法。

### 3.3 核心服务：`CopilotService`

文件位置：`customer/copilot/service/CopilotService.java`

这个类是阶段 6 的核心。6 个 public 方法对应 6 项能力。每个方法的执行模式一致：

```text
1. 校验租户/会话归属
2. 加载上下文（消息历史 / 工单信息 / RAG 引用）
3. 构造专属 system prompt + user prompt
4. ChatClient 调用（try/catch + 降级文案）
5. 落库（suggestion/summary/feedback/match）
6. 返回响应 DTO
```

**generateSummary（会话摘要）**：

```java
public CopilotSummaryResponse generateSummary(CopilotSummaryRequest request) {
    // 第 1 步：校验会话归属
    // 第 2 步：加载最近 N 条消息
    List<CsMessageEntity> messages = loadMessages(tenantId, conversationId, limit);
    // 第 3 步：构造对话文本
    String dialogueText = formatMessagesForLlm(messages);
    // 第 4 步：调 LLM 生成摘要（失败有降级文案）
    String summaryText = chatClientBuilder.build().prompt()
        .system("你是客服会话摘要助手...")
        .user("会话记录：\n" + dialogueText)
        .call().content();
    // 第 5 步：落 cs_conversation_summary + cs_copilot_suggestion
    // 第 6 步：返回响应
}
```

**recommendReply（推荐回复）**：

```java
public CopilotReplyResponse recommendReply(CopilotReplyRequest request) {
    // 第 1 步：校验会话归属
    // 第 2 步：确定客户问题（入参或会话最后一条客户消息）
    // 第 3 步：调 RAG 拿知识引用（conversationId=null，不污染会话）
    CustomerRagChatResponse ragResponse = ragService.chat(new CustomerRagChatRequest(
        tenantId, spaceId, null, customerQuestion, 3, null, List.of()));
    // 第 4 步：基于引用 + 会话上下文生成回复草稿（失败有降级）
    String replyDraft = chatClientBuilder.build().prompt()
        .system("你是客服回复助手...")
        .user("会话上下文：\n" + dialogueText + "\n\n知识库引用：\n" + citationContext)
        .call().content();
    // 第 5 步：落 cs_copilot_suggestion（REPLY，citation_json 存引用）
}
```

关键设计：推荐回复**先调 RAG 再调 LLM**——RAG 提供事实依据，LLM 基于依据生成回复。这样回复不会脱离知识库编造。

**retrieveKnowledge（知识引用）**：

```java
public CopilotKnowledgeResponse retrieveKnowledge(CopilotKnowledgeRequest request) {
    // 纯 RAG 检索，不额外调 LLM 生成
    CustomerRagChatResponse ragResponse = ragService.chat(new CustomerRagChatRequest(
        tenantId, spaceId, null, question, 5, null, List.of()));
    // 落 cs_copilot_suggestion（KNOWLEDGE_REFERENCE）
}
```

**suggestNextAction（下一步动作）**：

```java
public CopilotActionResponse suggestNextAction(CopilotActionRequest request) {
    // 第 1 步：加载上下文（会话消息 + 意图/风险 + 工单状态）
    // 第 2 步：调 LLM 生成动作建议（失败有降级）
    // 输出格式：建议：... \n 原因：... \n 备选：1. ... 2. ...
    // 第 3 步：用 extractLine/extractAlternatives 解析 LLM 输出
    // 第 4 步：落库
}
```

关键设计：LLM 输出是**半结构化文本**（"建议：... 原因：... 备选：..."），
Service 用 `extractLine` 和 `extractAlternatives` 解析。这比要求 LLM 输出 JSON 更可靠（小模型 JSON 输出不稳定）。

**findSimilarTickets（相似工单）**：

```java
public CopilotSimilarTicketResponse findSimilarTickets(Long tenantId, Long ticketId, Integer topK) {
    // 第 1 步：读源工单的 ticketType + riskLevel
    // 第 2 步：查同租户 + 同 ticketType + RESOLVED/CLOSED 的历史工单
    // 第 3 步：打分（基础 0.6 + riskLevel 匹配 +0.2 + 时间接近 +0.05）
    // 第 4 步：按分数降序取 topK
    // 第 5 步：落 cs_similar_ticket_match
}
```

关键设计：**不调 LLM**。规则匹配（ticketType + riskLevel）是可靠的基线，和种子数据一致。

**recordFeedback（反馈闭环）**：

```java
public CopilotFeedbackResponse recordFeedback(CopilotFeedbackRequest request) {
    // 第 1 步：校验建议归属
    // 第 2 步：写 cs_copilot_feedback（含 editedText）
    // 第 3 步：更新 cs_copilot_suggestion.suggestion_status
    //         ACCEPTED → ACCEPTED, EDITED → EDITED, REJECTED → REJECTED
}
```

### 3.4 Controller：`CopilotController`

文件位置：`customer/copilot/controller/CopilotController.java`

6 个端点，URL 前缀 `/api/v1/cs/copilot`：

| 方法 | 路径 | 能力 |
|---|---|---|
| summarize | POST /summaries | 会话摘要 |
| recommendReply | POST /replies | 推荐回复 |
| retrieveKnowledge | POST /knowledge | 知识引用 |
| suggestAction | POST /actions | 下一步动作 |
| similarTickets | GET /similar-tickets/{ticketId} | 相似工单 |
| feedback | POST /feedback | 反馈闭环 |

Controller 都是薄委托，不写业务逻辑。

---

## 4. Apifox 调试示例

### 4.1 会话摘要

接口：http://localhost:18081/api/v1/cs/copilot/summaries

body：

```json
{"tenantId":1,"conversationId":3566,"agentId":1,"messageLimit":20}
```

### 4.2 推荐回复

接口：http://localhost:18081/api/v1/cs/copilot/replies

body：

```json
{"tenantId":1,"conversationId":3566,"agentId":1,"knowledgeSpaceId":12}
```

### 4.3 知识引用

接口：http://localhost:18081/api/v1/cs/copilot/knowledge

body：

```json
{"tenantId":1,"knowledgeSpaceId":12,"question":"over 7 days quality issue can I return"}
```

### 4.4 相似工单

接口：http://localhost:18081/api/v1/cs/copilot/similar-tickets/3000?tenantId=1&topK=3

body：无

### 4.5 反馈闭环

接口：http://localhost:18081/api/v1/cs/copilot/feedback

body：

```json
{"suggestionId":3003,"tenantId":1,"agentId":1,"feedbackType":"EDITED","editedText":"亲爱的客户...","reason":"adjusted tone"}
```

---

## 5. 推荐 Debug 顺序和断点

### 5.1 推荐 Debug 顺序

```text
1. 先跑知识引用（/knowledge），确认 RAG 复用正常（最快，不依赖会话）。
2. 跑会话摘要（/summaries），看 LLM 摘要效果。
3. 跑推荐回复（/replies），看 RAG + LLM 组合。
4. 跑相似工单（/similar-tickets），看规则匹配（不调 LLM，最快）。
5. 跑下一步动作（/actions），看 LLM 动作建议。
6. 跑反馈（/feedback），看建议状态流转。
```

### 5.2 断点和观察变量

**断点 1：`generateSummary` 第 4 步（LLM 调用后）**

观察变量：
- `dialogueText`：格式化后的对话文本（应该是"客户：... AI客服：..."格式）。
- `summaryText`：LLM 生成的摘要（应该是三段式）。
- `keyIntents`：从消息 intentCode 提取的意图列表。

**断点 2：`recommendReply` 第 3 步（RAG 调用后）**

观察变量：
- `customerQuestion`：用于 RAG 检索的问题。
- `ragResponse.hitStatus`：HIT/LOW_CONFIDENCE/NO_HIT。
- `ragCitations`：RAG 返回的引用列表。

**断点 3：`findSimilarTickets` 打分循环**

观察变量：
- `source.getTicketType()` / `source.getRiskLevel()`：源工单属性。
- `candidates`：候选工单列表。
- `score`：每个候选的匹配分数（0.6-0.85 范围）。

**断点 4：`recordFeedback` 第 3 步（状态更新）**

观察变量：
- `feedbackType`：ACCEPTED/EDITED/REJECTED。
- `newStatus`：建议更新后的状态。
- `suggestion.getSuggestionStatus()`：更新后的值。

---

## 6. 阶段总流程图

```text
客服在工作台操作
        │
        ├─ 点「生成摘要」 ──→ POST /copilot/summaries
        │                      ├─ loadMessages（最近 N 条）
        │                      ├─ LLM 生成三段式摘要
        │                      ├─ 落 cs_conversation_summary
        │                      └─ 落 cs_copilot_suggestion(SUMMARY)
        │
        ├─ 点「推荐回复」 ──→ POST /copilot/replies
        │                      ├─ RAG 检索知识引用（conversationId=null）
        │                      ├─ LLM 基于引用+上下文生成回复草稿
        │                      └─ 落 cs_copilot_suggestion(REPLY, citation_json)
        │
        ├─ 点「查知识」   ──→ POST /copilot/knowledge
        │                      ├─ RAG 检索（conversationId=null）
        │                      └─ 落 cs_copilot_suggestion(KNOWLEDGE_REFERENCE)
        │
        ├─ 点「下一步建议」→ POST /copilot/actions
        │                      ├─ 加载会话+工单上下文
        │                      ├─ LLM 生成动作建议
        │                      └─ 落 cs_copilot_suggestion(NEXT_ACTION)
        │
        ├─ 点「相似工单」 ──→ GET /copilot/similar-tickets/{id}
        │                      ├─ 规则匹配（ticketType+riskLevel）
        │                      ├─ 打分排序取 topK
        │                      └─ 落 cs_similar_ticket_match
        │
        └─ 点「采纳/编辑/拒绝」→ POST /copilot/feedback
                                   ├─ 落 cs_copilot_feedback（含 editedText）
                                   └─ 更新 cs_copilot_suggestion.suggestion_status
```

---

## 7. 阅读完成自测题（带答案）

### 题 1：Copilot 和 Agent 的本质区别是什么？

**答**：服务对象不同。Agent 直接回复终端用户，用户看到的是 AI 回答；Copilot 生成建议给人工客服看，客服决定是否采纳/编辑/拒绝，最终发给用户的是客服确认后的内容。因此 Copilot 的建议要落库并支持反馈闭环。

### 题 2：为什么推荐回复要先调 RAG 再调 LLM？

**答**：RAG 提供事实依据（政策条款、售后规则），LLM 基于依据生成回复。如果不先调 RAG，LLM 可能凭"常识"编造政策。先调 RAG 保证回复有引用来源、不脱离知识库。

### 题 3：相似工单为什么不调 LLM？

**答**：客服场景的"相似"主要是"同类问题"，ticketType + riskLevel 已经能覆盖 80% 场景。规则匹配是可靠基线（和种子数据一致），且不依赖 LLM 稳定性。语义匹配需要额外 embedding 调用，本地小模型不稳定，留作后续升级。

### 题 4：反馈闭环的 EDITED 状态有什么长期价值？

**答**：EDITED 的 editedText 是优化 prompt 的金标准数据——客服改了什么 = AI 差在哪。积累足够多的 EDITED 数据后，可以用于 DPO/RLHF 微调，让 Copilot 的建议越来越接近客服的修改偏好。

### 题 5：CopilotService 的 6 个方法为什么不用一次 LLM 调用？

**答**：6 项能力是独立的，客服可能只要摘要、只要推荐回复。多次独立调用让每个能力可以单独触发、单独失败、单独降级。单次综合调用会因一个能力失败导致全部失败，且 prompt 臃肿、输出解析复杂。

### 题 6：知识引用为什么传 conversationId=null 给 RAG？

**答**：CustomerKnowledgeRagService.chat(conversationId=null) 会跳过消息写入逻辑，不往 cs_message 表写 user/ai 消息。这样 Copilot 的知识检索不会污染会话历史——客服查知识是"旁路查询"，不应该出现在用户的会话记录里。

### 题 7：LLM 动作建议为什么用半结构化文本而不是 JSON？

**答**：本地小模型的 JSON 输出不稳定（经常格式错误或字段缺失）。半结构化文本（"建议：... 原因：... 备选：..."）对模型更友好，Service 用 extractLine/extractAlternatives 解析也更鲁棒。

### 题 8：suggestion_status 的状态流转是什么？

**答**：GENERATED（创建时）→ ACCEPTED/EDITED/REJECTED（客服反馈时）。没有回退——一旦客服反馈，状态就固定。这是为了简化质检统计（每个建议只有一个最终状态）。
