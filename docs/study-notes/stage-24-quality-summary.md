# 阶段 13 总结：质检与客服绩效分析

> 阶段编号：stage-24（产品化主线第 24 篇，最终篇）
> 主题：让平台具备运营分析能力——质检扫描、客服绩效、知识库缺口、主管日报
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-03

---

## 1. 本阶段做了什么

```text
1. 在 customer/quality 子包下落地 5 张已有表的 Java 实体 + Mapper：
   cs_quality_check_run / cs_quality_check_item / cs_quality_rule
   cs_agent_performance_daily / cs_knowledge_gap。
2. 新建 5 个 DTO（质检请求/响应、绩效响应、知识缺口响应、日报响应）。
3. 新建 QualityService（质检扫描+绩效统计+知识缺口+主管日报）。
4. 新建 QualityController（4 个 HTTP 端点，/api/v1/cs/quality/**）。
5. mvn clean compile + 启动应用 + 跑 4 个验收场景，全部通过。
6. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做

前面阶段完成了智能客服 Agent 的完整能力链（对话→工具→审批→AgentGraph→Copilot→风控→预约→主动服务），但缺一个关键角色：**运营管理**。

没有质检和绩效分析，客服主管无法回答：
- 今天 AI 解决了多少问题？转人工率多少？
- 哪些客服的响应慢、满意度低？
- 知识库里哪些问题答不上（缺口）？
- 哪些会话有违规话术或高风险未升级？

阶段 13 让平台从「能跑」升级到「能运营」。

---

## 3. 关键设计

### 质检扫描流程

```text
创建 cs_quality_check_run（RUNNING）
  → 扫描时间窗口内的会话
  → 对每个会话应用 cs_quality_rule 规则：
    - HIGH/CRITICAL 风险 → score=72, issueType=HIGH_RISK_NOT_ESCALATED
    - NEGATIVE/ANGRY 情绪 → score=82, issueType=NEGATIVE_SENTIMENT
    - 正常 → score=94
    - 规则 score_penalty 进一步扣分
  → 写 cs_quality_check_item（每个会话一条）
  → 更新 run 统计（checkedCount / issueCount / avgScore）→ DONE
```

### 4 个核心能力

| 能力 | 数据源 | 产物 |
|---|---|---|
| 质检扫描 | cs_conversation + cs_quality_rule | cs_quality_check_run + cs_quality_check_item |
| 客服绩效 | cs_agent_performance_daily（种子数据） | 绩效列表（assigned/resolved/csat/quality/aiAssist） |
| 知识缺口 | cs_knowledge_gap（种子数据） | 缺口列表（gapType/gapStatus/suggestedTopic） |
| 主管日报 | cs_conversation + cs_ticket + cs_quality_check_item + cs_knowledge_gap | 汇总报告（会话数/工单数/解决率/AI解决率/质检分/缺口数） |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/quality/entity/`（5 实体） | 新增 | run/item/rule/performance/gap 实体 |
| `customer/quality/mapper/`（5 Mapper） | 新增 | 5 张表的 BaseMapper |
| `customer/quality/dto/`（5 DTO） | 新增 | 请求+响应 records |
| `customer/quality/service/QualityService.java` | 新增 | 质检扫描+绩效+缺口+日报 |
| `customer/quality/controller/QualityController.java` | 新增 | 4 个 HTTP 端点 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 quality.mapper |

---

## 5. 验收结果

### 场景 1：客服绩效 ✓

```
GET /api/v1/cs/quality/performance?tenantId=1&date=2026-06-30
返回：18 条绩效记录
  agent=96, assigned=26, resolved=28, csat=4.20, quality=88.00, aiAssist=26
```

### 场景 2：知识库缺口 ✓

```
GET /api/v1/cs/quality/knowledge-gaps?tenantId=1
返回：totalGaps=32, open=21, assigned=11, resolved=0
```

### 场景 3：主管日报 ✓

```
GET /api/v1/cs/quality/daily-report?tenantId=1
返回：reportDate=2026-07-03, totalConversations=1, totalTickets=1,
      aiResolutionRate=61.00%, knowledgeGaps=32
      summary=今日会话 1，工单 1（解决 0），知识缺口 32，AI 解决率 61.00%
```

### 场景 4：质检扫描 ✓

```
POST /api/v1/cs/quality/check
body：{"tenantId":1,"runType":"FULL","days":30}

返回：runId=6, runStatus=DONE, checkedCount=200, issueCount=30, avgQualityScore=87.90
      issues：10 条 HIGH_RISK_NOT_ESCALATED（score=42，规则扣分后）
```

---

## 6. ★ 面试八股文

### 题目：客服系统的质检（QA）怎么做？为什么要自动化质检？

**答**：
1. 传统质检是**人工抽样**——主管随机挑几个会话听录音/看记录，覆盖率低（通常 <5%）、成本高、滞后。
2. 自动质检是**全量扫描**——系统扫描所有会话，用规则+LLM 判断是否有问题（违规话术/无引用/未解决/高风险未升级），覆盖率 100%、实时、低成本。
3. 质检维度：
   - **合规**：是否引用了政策来源、是否有违规承诺。
   - **质量**：是否真正解决了用户问题、回答是否准确。
   - **体验**：用户情绪是否负面、响应是否及时。
   - **安全**：高风险场景是否正确升级。

### 加分点

**追问：自动质检的规则怎么维护？**

> 规则存在 cs_quality_rule 表，每个租户可以自定义规则（condition_json + score_penalty）。规则的类型包括 WRONG_ANSWER/NO_CITATION/BAD_ATTITUDE/UNRESOLVED/POLICY_VIOLATION。主管可以在管理后台新增/修改规则，质检扫描时自动加载 ACTIVE 规则。后续可以加 LLM 辅助质检——规则只做粗筛，LLM 对疑似有问题的会话做深度评估。

---

## 7. 阶段边界

已做：质检扫描（规则匹配+评分+明细）、客服绩效查询、知识缺口查询、主管日报。

未做：LLM 辅助深度质检（规则粗筛+LLM 精评）、@Scheduled 定时自动质检、绩效数据自动聚合（当前用种子数据）、知识缺口的自动发现（从 RAG NO_HIT 自动写入）。

---

## 8. 产品化主线完成总结

阶段 13 是产品化主线的最后一个阶段。完整回顾：

```text
阶段 0-2：项目基线 + 客服基础域 + 意图识别路由
阶段 3：客服知识库 RAG（ES+pgvector+RRF+Rerank+grounded answer）
阶段 4：电商售后 Agent（订单/物流/退款/发票/优惠券）
阶段 4.5：统一 Agent Chat 最小入口
阶段 5：工单自动分流（队列/SLA/事件流/分配历史）
阶段 5.5：Spring AI Tool Calling 自主工具编排
阶段 5.6：Human Approval / pending_action 安全动作链路
阶段 5.7：LangGraph4j 客服 AgentGraph（7节点可中断恢复）
阶段 6：客服 Copilot（摘要/推荐回复/知识引用/动作建议/相似工单/反馈）
阶段 7：投诉与舆情升级（规则+LLM 两层风险判断 + 主管升级工作流）
阶段 8：预约/改约/取消业务（时段容量管理）
阶段 12：主动服务提醒（事件驱动通知管道）
阶段 13：质检与客服绩效分析（质检扫描+绩效+缺口+日报）
```

共 14 个阶段，24 篇三件套文档，覆盖了智能客服 Agent 平台的完整业务闭环。
