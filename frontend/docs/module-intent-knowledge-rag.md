# 意图识别 / 知识库 / RAG 调试台模块设计

> 本文档说明阶段 2、阶段 3 后端能力对应的三个前端调试页面：
> 意图识别调试台、知识库管理页、RAG 调试台。
>
> 这三个页面让阶段 2 的规则意图识别、阶段 3 的知识库版本化与 RAG 检索问答
> 都能在前端**完整可视化验证**，而不是停在"开发中"占位。

---

## 1. 三个页面对应的后端能力

| 前端页面 | 路由 | 对应后端接口 | 后端阶段 |
|---|---|---|---|
| 意图识别调试台 | `/intent` | `POST /api/v1/cs/intent/analyze-text` | 阶段 2 |
| 知识库管理 | `/knowledge` | `POST /api/v1/cs/rag/spaces` + `POST /documents/import-text` | 阶段 3 |
| RAG 调试台 | `/rag` | `POST /api/v1/cs/rag/chat` | 阶段 3 |

---

## 2. 意图识别调试台 (`views/intent/IntentDebugView.vue`)

### 2.1 用途

阶段 2 的 `RuleBasedIntentRouter` 是纯关键词规则引擎。这个页面把它做成可视化调试器：

- 输入一段客户消息文本
- 实时展示分类结果：`intentCode` / `riskLevel` / `sentiment` / `routeTarget` / `matchedKeywords` / `confidence`
- 提供 6 个预设示例（物流/退款/投诉/政策/技术/未识别），一键填充并分析

### 2.2 核心展示设计

**命中关键词区**是这个页面的灵魂——它是阶段 2"规则可解释性"的直观体现：

```text
输入："你们再不处理我就投诉到12315和消协"
  ↓ analyzeText()
命中关键词：[投诉] [12315] [消协]
意图：投诉举报 (danger)    风险：高风险 (danger)
路由：升级主管 (ESCALATION_QUEUE)   情绪：愤怒
置信度：95%   是否升级主管：是
解释：命中投诉关键词；风险升级
```

这能直接回答"为什么这句话被判高风险"——因为有具体的关键词证据，而不是黑盒。

### 2.3 预设示例覆盖的分支

| 示例 | 期望命中 | 验证点 |
|---|---|---|
| 物流查询 | LOGISTICS | SELF_SERVICE 路由 |
| 退款 | REFUND | HUMAN_QUEUE 路由 |
| 投诉升级 | COMPLAINT + HIGH | shouldEscalate=true，强制 ESCALATION_QUEUE |
| 政策咨询 | POLICY_CONSULT | 政务业务类型 |
| 技术故障 | TECH_SUPPORT | SaaS/IT 业务类型 |
| 今天天气真好 | UNKNOWN | 兜底分支，confidence=0.35，无命中关键词 |

### 2.4 接口说明

`analyzeText` **不落库**，只做"文本 -> 分类"。因此可以反复调试同一段文本而不污染会话数据。这是后端把"分析"和"写回"拆成两个接口（`analyze-text` vs `analyze-message`）的设计意图。

---

## 3. 知识库管理页 (`views/knowledge/KnowledgeManageView.vue`)

### 3.1 用途

- **创建知识空间**（`POST /spaces`）：按租户 + 类型建立知识库边界。
- **导入文本文档**（`POST /documents/import-text`）：粘贴正文 -> 自动切片 -> 向量化 -> 写 pgvector，可选立即激活版本。

### 3.2 ⚠️ 重要设计约束：空间列表来自本地缓存

**后端阶段 3 没有提供 `GET /spaces`（列出知识空间）接口**，只有创建。但知识库管理页和 RAG 调试台都需要"选择一个已存在的空间"才能工作。

**前端解决方案**（`store/knowledge.ts`）：
- 用 Pinia + `pinia-plugin-persistedstate` 在 `localStorage` 维护已创建空间的列表。
- 每次创建空间成功后 `addSpace()` 写入缓存。
- 列表只展示**当前租户**下的空间（`filterByTenant`），保证多租户隔离。

**局限性（必须知晓）**：
- 这是前端侧的妥协。多浏览器、多设备之间不同步。
- 如果在浏览器 A 创建了空间，浏览器 B 的列表里看不到。
- **生产环境的正确做法**：后端补一个 `GET /api/v1/cs/rag/spaces?tenantId=` 接口，前端把本地缓存换成真实接口调用即可。`store/knowledge.ts` 已经把这个抽象隔离好了，替换时只改 store 内部实现，页面不用动。

### 3.3 导入文档表单

字段对应后端 `ImportTextDocumentRequest`：

| 字段 | 说明 |
|---|---|
| documentKey | 文档唯一标识（如 `refund-policy-v1`），用于版本管理 |
| title | 标题（citation 里展示） |
| sourceType | 来源类型（TEXT/MANUAL 等） |
| sourceUri | 来源 URI |
| content | 正文（会自动切片+向量化） |
| activate | 是否立即激活（true 则切 ACTIVE 并归档旧版本） |

导入成功后展示：`chunkCount`（切片数）、`embeddingCount`（向量数）、`versionStatus`（ACTIVE/STAGING）、`activated`。这些字段直接反映阶段3"文档版本化 + active chunk"机制是否正常工作。

### 3.4 导入历史

页面右下方有"最近导入记录"表格（本次会话内），方便连续导入多个文档后对比切片数和激活状态。

---

## 4. RAG 调试台 (`views/rag/RagDebugView.vue`)

### 4.1 用途

这是阶段 3 最核心的页面——**验证 RAG 检索问答的完整链路和硬规则**。

流程：选知识空间 → 输入问题 → `POST /rag/chat` → 展示四块结果。

### 4.2 四块结果展示

#### A. 命中状态 + 答案（带颜色区分）

```text
HIT（绿底）          → 答案基于检索片段拼接，未编造
LOW_CONFIDENCE（黄底）→ 检索到但相似度不足，转兜底
NO_HIT（红底）        → 未检索到，返回兜底建议转人工
```

这直接对应阶段 3 的硬规则："HIT 必返 citations；NO_HIT 返兜底不编造"。**答案区的背景色让这条规则在 UI 上一目了然。**

每条答案下方有提示行说明当前命中状态意味着什么。

#### B. 引用来源 Citations（阶段3硬规则的证据）

HIT 时必展示。每条 citation 含：
- `[序号]` + 文档标题
- 章节/页码（如果切片带这些元数据）
- 相关度分数
- 引用正文

这是"RAG 答案可溯源"的核心展示——面试时可强调"每个答案都能追溯到具体文档章节"。

#### C. 召回 Chunk 时间线（retrievedChunks）

按相关度分数排序展示所有召回的 chunk：
- 序号圆点（1, 2, 3...）
- chunkType 标签
- 相关度进度条 + 数值
- 内容预览（2 行截断）

这块用于调试检索质量：如果该命中的没命中、或排序不对，在这里能直观看到。

#### D. queryId

每条问答返回 `queryId`，对应后端 `cs_knowledge_retrieval_log` 的检索日志。这是审计追溯的入口。

### 4.3 多轮问答历史

页面底部记录本次会话的所有问答（前端内存），方便对比不同问题的命中情况。

### 4.4 不传 conversationId 的设计

调试台的 `ragChat` 调用**故意不传 `conversationId`**：
- 传了会把问答写回会话链路（生成 user/ai 消息 + citation）。
- 调试场景不应污染真实会话数据。
- 所以调试台的 `userMessageId` / `aiMessageId` 会是 `null`，这是预期行为。

真实业务场景（会话工作台里调 RAG）才传 conversationId，那是后续阶段的接入点。

---

## 5. 端到端验证场景

### 5.1 意图识别（已用后端真实接口验证）

```text
输入英文 "refund please"  →  UNKNOWN, confidence 0.35, 无命中关键词
（说明规则只匹配中文关键词，英文走兜底，符合 RuleBasedIntentRouter 设计）
```

### 5.2 RAG（已用后端真实接口验证）

```text
POST /rag/chat {"tenantId":1,"knowledgeSpaceId":1,"question":"test","topK":3}
  → hitStatus: "NO_HIT"
  → answer: "根据现有客服知识库资料，未找到足够可靠的来源..."
  → citations: []
  → queryId: "cs-rag-c7b21565-..."
（完美验证 NO_HIT 兜底规则：不编造，建议转人工）
```

### 5.3 完整演示链路（建议操作顺序）

```text
1. /intent 页面：输入"我要投诉到12315" → 看 COMPLAINT + HIGH + 命中关键词
2. /knowledge 页面：新建空间 → 导入一段政策文本（activate=true）
3. /rag 页面：选刚建的空间 → 问导入文本相关的问题 → 看 HIT + citations
4. /conversation 页面：在工作台发"我要退款" → 看会话意图自动变 REFUND
```

这条链路完整覆盖了三阶段的咬合关系。
