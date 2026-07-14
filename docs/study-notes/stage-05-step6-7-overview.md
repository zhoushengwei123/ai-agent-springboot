# 第五阶段 步骤 6-7 总览：Rerank 精排 + RAG 评测

完成时间：2026-06-17
状态：✅ 第五阶段全部 7 步完成

---

## 一、步骤 6-7 在第五阶段的位置

```text
第五阶段：企业级 RAG（全部完成 ✅）

  ✅ 步骤 1：PostgreSQL + pgvector 环境搭建
  ✅ 步骤 2：Apache Tika 文档解析
  ✅ 步骤 3：智能切分（RecursiveCharacterTextSplitter）
  ✅ 步骤 4：向量数据库迁移（pgvector + HNSW）
  ✅ 步骤 5：混合检索（向量 + BM25 + RRF）
  ✅ 步骤 6：Rerank 精排（Cross-Encoder）       ← 本次完成
  ✅ 步骤 7：知识库管理 + 效果评测                ← 本次完成
```

---

## 二、完整 RAG 检索链路（7 步全打通）

```text
用户问题
  ↓
① 问题向量化（EmbeddingService，4096→4000 维截断）
  ↓
② 向量召回（VectorSearchService，pgvector HNSW，召回 top20）
  ↓
③ 关键词召回（KeywordSearchService，PostgreSQL ts_rank_cd，召回 top20）
  ↓
④ RRF 融合（HybridSearchService，按排名融合两路，取前 20）
  ↓
⑤ Rerank 精排（RerankService，Cross-Encoder 重排）★ 步骤6
     ├─ 主：TeiRerankProvider（BGE-reranker-v2-m3）
     └─ 降级：LlmJudgeRerankProvider（qwen 打分）
  ↓
⑥ 阈值过滤 + 取 topK(3)
  ↓
⑦ 注入 Prompt → 大模型回答
  ↓
（可选）⑧ 评测（EvaluationService，算 Recall/MRR/NDCG）★ 步骤7
```

---

## 三、算法速查表

| 算法 | 用在 | 公式 | 一句话 |
|---|---|---|---|
| 余弦相似度 | 向量召回 | cos(A,B)=A·B/(|A|·|B|) | 比较向量方向像不像 |
| HNSW | 向量索引 | 多层图 O(log n) | 毫秒级 ANN 检索 |
| BM25/ts_rank | 关键词召回 | 词频×逆文档频率 | 精确词命中打分 |
| RRF | 混合检索融合 | 1/(k+rank) | 按排名公平融合两路 |
| Cross-Encoder | Rerank 精排 | q+doc 拼接过 Transformer | 精确判断相关性 |
| LLM-as-judge | Rerank 降级 | LLM 输出 0-10 分 | 零基建兜底方案 |
| Recall@K | 评测 | 命中数/应命中数 | 该找的找到没 |
| Precision@K | 评测 | 命中数/K | 找回的掺水没 |
| MRR | 评测 | 1/第一个命中排名 | RAG 最重要指标 |
| NDCG@K | 评测 | DCG/IDCG | 考虑位置的相关性 |

---

## 四、本次新增的代码地图（共 22 个文件）

### 后端代码（17 个）

```text
配置：
  config/RerankProperties.java              Rerank 策略配置
  config/PgLongArrayTypeHandler.java        PG BIGINT[] 类型处理器

DTO：
  dto/RerankCandidate.java                  重排候选
  dto/EvaluationRequest.java                评测请求
  dto/EvaluationReport.java                 评测报告
  dto/MetricsResult.java                    单条评测结果

Service：
  service/rerank/RerankProvider.java        策略接口
  service/rerank/TeiRerankProvider.java     Cross-Encoder 实现
  service/rerank/LlmJudgeRerankProvider.java LLM 降级实现
  service/rerank/RerankService.java         精排门面
  service/evaluation/EvaluationMetricsCalculator.java  指标算法
  service/evaluation/EvaluationService.java 评测编排
  service/KnowledgeManagementService.java   知识库管理

Controller：
  controller/RerankController.java          精排调试接口
  controller/EvaluationController.java      评测接口
  controller/KnowledgeManagementController.java 知识库管理接口

Mapper + 实体（评测3张表）：
  pgmapper/EvaluationDatasetMapper.java + entity/EvaluationDatasetEntity.java
  pgmapper/EvaluationItemMapper.java + entity/EvaluationItemEntity.java
  pgmapper/EvaluationRunMapper.java + entity/EvaluationRunEntity.java
```

### 修改的代码（3 个）

```text
service/HybridSearchService.java   接入 Rerank + 支持 override
dto/RagTrace.java                  新增 rerank 相关字段
resources/application.yml          新增 llm.rag.rerank 配置
```

### 前端 + 文档（5 个）

```text
static/rerank.html                 精排可视化教学页
static/evaluation.html             评测报表教学页
docs/sql/postgresql-evaluation-schema.sql  评测表 schema
docs/study-notes/stage-05-step6-rerank.md   步骤6 详细指南
docs/study-notes/stage-05-step7-evaluation.md 步骤7 详细指南
docs/study-notes/stage-05-step6-7-overview.md 本文档
```

---

## 五、快速验证清单（按顺序执行）

```bash
# 1. 建评测表（如果还没建）
docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/postgresql-evaluation-schema.sql

# 2. 启动 Spring Boot
mvn spring-boot:run

# 3. 初始化知识库（如果还没初始化）
# POST http://127.0.0.1:8081/api/knowledge/init

# 4. 验证步骤6 精排
curl -X POST http://127.0.0.1:8081/api/knowledge/rerank/debug \
  -H "Content-Type: application/json" \
  -d '{"query":"年假当年没休完怎么办","topK":3}'
# 看 trace.rerankScores 的名次变化

# 5. 初始化评测种子集
curl -X POST http://127.0.0.1:8081/api/evaluation/datasets/seed/init

# 6. 跑评测（含 Rerank 对比）
curl -X POST http://127.0.0.1:8081/api/evaluation/run \
  -H "Content-Type: application/json" \
  -d '{"dimensions":{"retrieval":true,"rerank":true},"topK":3,"runName":"对比"}'
# 看 comparison.rerank-off.mrr vs rerank-on.mrr

# 7. 教学页面
# 浏览器打开 http://127.0.0.1:8081/rerank.html
# 浏览器打开 http://127.0.0.1:8081/evaluation.html
```

---

## 六、下一步：第六阶段 Agent 工作流

第五阶段（企业级 RAG）全部完成。下一步进入：

```text
第六阶段：Agent 工作流
  - ReAct 模式（Reasoning + Acting）
  - 多步骤工具编排（结合 Tool Calling + RAG）
  - 状态管理和失败恢复

第七阶段：MCP（Model Context Protocol）
  - MCP Server 实现
  - 与 AI 客户端联调
```

---

## 七、你现在掌握的完整能力（面试可讲）

```text
大模型应用后端
→ 多轮对话
→ Tool Calling（含业务工具编排、动作型工具、人工确认、审计日志）
→ Embedding 与 RAG（含向量检索、Prompt 注入、短路返回、阈值调优、链路追踪）
→ 企业级 RAG 完整链路：
    pgvector HNSW 向量检索
    + Tika 文档解析
    + 递归字符切分
    + 维度截断
    + 召回→过滤→topK
    + 混合检索（向量 + BM25 + RRF）
    + Rerank 精排（Cross-Encoder，策略模式 + 降级）
    + 知识库管理（CRUD + 统计 + 重建）
    + RAG 评测（Recall/Precision/MRR/NDCG + Rerank 对比）
```
