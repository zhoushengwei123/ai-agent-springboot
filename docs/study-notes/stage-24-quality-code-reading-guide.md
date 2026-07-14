# Stage 24 质检与客服绩效分析代码阅读指南

> 配套总结：`docs/study-notes/stage-24-quality-summary.md`
> 这是产品化主线的最终篇。

---

## 1. 阅读前整体认知

阶段 13 的核心是**让平台具备运营分析能力**。4 个能力：

```text
质检扫描（runQualityCheck）→ 扫描会话 → 应用规则 → 生成质检明细 + 评分
客服绩效（getPerformance） → 查询绩效日统计
知识缺口（getKnowledgeGaps）→ 查询知识库未答上的问题
主管日报（generateDailyReport）→ 汇总当天关键指标
```

---

## 2. 核心服务 QualityService

### runQualityCheck（质检扫描）

```java
public QualityCheckResponse runQualityCheck(QualityCheckRequest request) {
    // 1. 创建质检任务（RUNNING）
    // 2. 加载 ACTIVE 规则
    // 3. 扫描时间窗口内的会话（LIMIT 200）
    // 4. 对每个会话调 evaluateConversation：
    //    - HIGH/CRITICAL 风险 → score=72, issueType=HIGH_RISK_NOT_ESCALATED
    //    - NEGATIVE/ANGRY 情绪 → score=82, issueType=NEGATIVE_SENTIMENT
    //    - 正常 → score=94
    //    - 规则 score_penalty 进一步扣分
    // 5. 写 cs_quality_check_item + 更新 run 统计 → DONE
}
```

关键设计：**规则匹配和种子数据一致**——风险/情绪两个维度 + 规则扣分。

### generateDailyReport（主管日报）

```java
public DailyReportResponse generateDailyReport(Long tenantId) {
    // 统计今天：会话数、工单数、解决数
    // 计算比率：AI 解决率、转人工率
    // 查最近一次质检的平均分
    // 查知识缺口数
    // 生成文本摘要
}
```

---

## 3. Apifox 调试示例

### 质检扫描

接口：`POST http://localhost:18081/api/v1/cs/quality/check`

body：`{"tenantId":1,"runType":"FULL","days":30}`

### 客服绩效

接口：`GET http://localhost:18081/api/v1/cs/quality/performance?tenantId=1&date=2026-06-30`

### 知识缺口

接口：`GET http://localhost:18081/api/v1/cs/quality/knowledge-gaps?tenantId=1`

### 主管日报

接口：`GET http://localhost:18081/api/v1/cs/quality/daily-report?tenantId=1`

---

## 4. 阅读完成自测题

### 题 1：自动质检和人工质检的区别？
**答**：人工抽样覆盖率<5%、成本高、滞后；自动质检全量扫描、实时、低成本。系统用规则+LLM 判断违规话术/无引用/未解决/高风险未升级。

### 题 2：质检扫描怎么评分？
**答**：基础分 94。HIGH/CRITICAL 风险降到 72（issueType=HIGH_RISK_NOT_ESCALATED），NEGATIVE/ANGRY 情绪降到 82。命中的规则进一步扣 score_penalty。

### 题 3：知识缺口是什么？
**答**：RAG 无答案/低置信度/答案错误的问题，记录在 cs_knowledge_gap。每个缺口有 gapType（NO_HIT/LOW_CONFIDENCE/WRONG_ANSWER/NO_CITATION）和 gapStatus（OPEN→ASSIGNED→RESOLVED）。

### 题 4：主管日报汇总哪些指标？
**答**：会话数、工单数、解决率、平均质检分、AI 解决率、转人工率、知识缺口数、风险事件数。生成文本摘要。

### 题 5：质检规则存在哪里？怎么维护？
**答**：cs_quality_rule 表，每个租户可自定义规则（condition_json + score_penalty）。rule_type：WRONG_ANSWER/NO_CITATION/BAD_ATTITUDE/UNRESOLVED/POLICY_VIOLATION。主管可在管理后台新增/修改。

### 题 6：evaluateConversation 的规则匹配逻辑是什么？
**答**：两个维度——风险等级（HIGH/CRITICAL→HIGH_RISK_NOT_ESCALATED）和情绪（NEGATIVE/ANGRY→NEGATIVE_SENTIMENT）。匹配到 cs_quality_rule 的 RISK/RESOLUTION 类型时额外扣分。

### 题 7：绩效数据从哪里来？
**答**：cs_agent_performance_daily 表（当前用种子数据）。真实系统应该由定时任务每天从 cs_ticket + cs_message + cs_quality_check_item 聚合写入。

### 题 8：这个阶段在整个产品化主线中的定位？
**答**：最终篇。让平台从「能跑」升级到「能运营」——质检保证服务质量，绩效衡量客服表现，知识缺口指导知识库优化，日报支撑管理决策。
