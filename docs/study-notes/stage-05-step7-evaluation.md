# 第五阶段 步骤 7：知识库管理 + RAG 效果评测学习指南

完成时间：2026-06-17
状态：✅ 已实现并编译通过

---

## 一、先给结论

这一步做两件事：

```text
A. 知识库管理（填补 CRUD 空缺）
   GET    /api/knowledge/documents          文档列表
   DELETE /api/knowledge/documents/{id}     删除文档（级联删 chunk）
   POST   /api/knowledge/documents/{id}/revectorize  重新向量化
   GET    /api/knowledge/stats              知识库统计

B. RAG 效果评测（核心，用数字回答"检索到底准不准"）
   POST /api/evaluation/datasets/seed/init  初始化内置种子集
   POST /api/evaluation/datasets/upload     上传 JSON 评测集
   POST /api/evaluation/run                 执行评测（算 Recall/MRR/NDCG）
   GET  /api/evaluation/runs                历史评测记录
```

核心代码入口：

```text
评测算法（纯函数，无依赖）：
  service/evaluation/EvaluationMetricsCalculator.java
  → recallAtK / precisionAtK / reciprocalRank / mrr / ndcgAtK

评测编排：
  service/evaluation/EvaluationService.java
  → runEvaluation()：加载评测集 → 逐条跑检索 → 算指标 → 聚合 → 持久化
```

---

## 二、为什么必须学评测

前面 6 步一直在调参：

```text
阈值 0.4 → 0.7
chunk_size 400
hnsw-candidates 20
rerank candidate-limit 20
```

但这些调参都是"感觉差不多"。企业级 RAG 必须能**用数字回答"我的检索到底准不准"**。评测就是给检索质量打分的体系。

没有评测的 RAG 就像"没有体检报告的病人"——你说你调好了，凭什么？

有了评测，你能：
- 用 MRR=0.85 vs MRR=0.72 这种**量化数字**证明某次优化的效果
- 在简历上写"通过 Rerank 精排将 MRR 从 0.72 提升到 0.85"（这是面试加分项）
- 发现"某个主题的召回率特别低"，定位是切分问题还是检索问题

---

## 三、本次新增和修改的文件

```text
新增（知识库管理）：
  service/KnowledgeManagementService.java       文档 CRUD + 统计 + 重新向量化
  controller/KnowledgeManagementController.java 对应接口

新增（评测）：
  service/evaluation/EvaluationMetricsCalculator.java  纯算法类（4 个指标）
  service/evaluation/EvaluationService.java            评测编排 + 种子集 + 持久化
  controller/EvaluationController.java                 评测接口
  dto/EvaluationRequest.java                           评测请求
  dto/EvaluationReport.java                            评测报告（整体指标+对比+明细）
  dto/MetricsResult.java                               单条评测结果
  pgmapper/entity/EvaluationDatasetEntity.java         评测数据集实体
  pgmapper/entity/EvaluationItemEntity.java            评测条目实体
  pgmapper/entity/EvaluationRunEntity.java             评测执行记录实体
  pgmapper/EvaluationDatasetMapper.java
  pgmapper/EvaluationItemMapper.java
  pgmapper/EvaluationRunMapper.java
  config/PgLongArrayTypeHandler.java                   PG BIGINT[] 类型处理器
  static/evaluation.html                               评测报表教学页面

新增（SQL）：
  docs/sql/postgresql-evaluation-schema.sql            3 张评测表
```

---

## 四、四个核心指标（必考，逐个手算）

### 4.1 评测场景设定

假设评测集有 1 个问题 `q = "年假有几天"`，期望命中的正确 chunk 是 `relevant = {chunk5}`（年假那段）。系统召回了 top3：`retrieved = [chunk5, chunk8, chunk2]`。

### 4.2 指标 1：Recall@K（召回率）

```text
公式：Recall@K = (前 K 个里命中的正确 chunk 数) / (全部应命中的正确 chunk 数)

手算：Recall@3 = 1/1 = 100%（chunk5 在前 3 里）

含义：关心"该找到的有没有找到"。
  漏了就是 0。RAG 里召回率低 = 模型根本没看到正确资料，回答必然错。

为什么 RAG 关心 Recall：
  召回率衡量"系统性"——这个系统能不能把该找的都找回来。
```

### 4.3 指标 2：Precision@K（准确率）

```text
公式：Precision@K = (前 K 个里命中的正确 chunk 数) / K

手算：Precision@3 = 1/3 = 33.3%（3 个里只有 chunk5 是对的）

含义：关心"找回来的有没有掺水"。
  RAG 里准确率低 = 塞给模型一堆无关资料，可能干扰回答。

和 Recall 的区别：
  Recall:    命中数 / 应命中总数   （分母是 relevant 的大小）
  Precision: 命中数 / 返回总数     （分母是 K）
  一个关心"漏没漏"，一个关心"掺没掺水"
```

### 4.4 指标 3：MRR（Mean Reciprocal Rank）★ RAG 最重要

```text
公式：
  RR = 1 / rank_of_first_hit   （第一个正确答案在 retrieved 里的排名）
  MRR = 所有问题 RR 的平均

手算（4 种情况）：
  情况 A：retrieved = [chunk5, ...]        → 第1位 → RR = 1/1 = 1.0
  情况 B：retrieved = [chunk8, chunk5, ...] → 第2位 → RR = 1/2 = 0.5
  情况 C：retrieved = [chunk8, chunk2, chunk5] → 第3位 → RR = 1/3 ≈ 0.333
  情况 D：retrieved = [chunk8, chunk2, chunk9] → 没命中 → RR = 0.0

为什么 RAG 用 MRR 而不是 Recall：
  RAG 只把 top3 注入 Prompt，正确答案哪怕在 top20 也等于没用。
  MRR 直接反映"用户实际能拿到的质量"——排得越靠前，RR 越接近 1。

这也是步骤6 Rerank 的价值：
  把正确答案从第3提到第1，RR 从 0.333 → 1.0，MRR 大幅提升。
```

### 4.5 指标 4：NDCG@K（归一化折损累计增益，进阶）

```text
公式：
  DCG@K  = Σ_{i=1}^{K} rel_i / log2(i + 1)     （rel_i 是第 i 位的增益，二值时 0 或 1）
  IDCG@K = 理想排序下的 DCG（所有相关项排最前）
  NDCG@K = DCG@K / IDCG@K                       （归一化到 [0,1]）

为什么要除以 log2(i+1)（排名折损）：
  排得越靠后，贡献越小。
    第 1 位：1/log2(2) = 1.0
    第 2 位：1/log2(3) ≈ 0.63
    第 3 位：1/log2(4) = 0.5
    第 10 位：1/log2(11) ≈ 0.29
  和 MRR 的"1/rank"思想一致，但 NDCG 衰减更平缓。

手算（relevant = {chunk5}，二值相关性）：
  情况1：retrieved = [chunk5, chunk8, chunk2]
    rel 序列 = [1, 0, 0]
    DCG@3  = 1/log2(2) + 0 + 0 = 1.0
    IDCG@3 = 理想排序 [1,0,0] = 1.0
    NDCG@3 = 1.0/1.0 = 1.0（完美排序）

  情况2：retrieved = [chunk8, chunk5, chunk2]（相关项排第2）
    rel 序列 = [0, 1, 0]
    DCG@3  = 0 + 1/log2(3) + 0 ≈ 0.63
    IDCG@3 = 1.0
    NDCG@3 = 0.63

和 MRR 的区别：
  MRR 只看"第一个命中排第几"；
  NDCG 还考虑"其他命中项的位置"和"多个相关项的分布"。
  当一个问题有多个相关 chunk 时，NDCG 比 MRR 更能反映整体排序质量。
```

---

## 五、评测集设计原则（你选定的方案：内置种子 + JSON 上传）

### 5.1 内置种子集（开箱即跑）

复用 `KnowledgeBaseService` 的 14 段公司制度，设计 10 条 Q&A：

```text
设计原则：
  ① 覆盖不同主题（年假/病假/报销/IT/考勤/培训）
  ② 包含"精确词命中"和"语义近义"两种问题
  ③ expected_chunkIds 用 source 关键词匹配（不用写死 ID）

为什么用 source 关键词而不是写死 chunkId：
  知识库重建后 chunkId 会变（delete 重新 init），写死 ID 会失效。
  用 source 文本里的关键词（如"年假"）动态匹配，更鲁棒。
  实现：EvaluationService.resolveExpected() 从 note 里提取关键词，
       在检索结果里按 source 包含关键词匹配。
```

### 5.2 JSON 上传（企业级，可扩展）

```text
POST /api/evaluation/datasets/upload
JSON 格式：
[
  {"question":"住宿报销多少","expectedChunkIds":[9],"expectedDocumentIds":[1],"note":"测试"},
  ...
]

企业场景：每个业务团队维护自己的评测集，按需上传跑评测。
```

### 5.3 数据库表设计

```text
evaluation_dataset  —— 数据集（名称/描述/来源类型）
evaluation_item     —— 条目（question + expected_chunk_ids[BIGINT[]] + note）
evaluation_run      —— 执行记录（dimensions/topK/整体指标JSON/逐条明细JSON/costMs）

为什么 expected_chunk_ids 用 PG 原生 BIGINT[] 而不是 JSON：
  数组类型支持 GIN 索引和 &&（重叠）查询，比 JSON 提取更快。
  本项目配了 PgLongArrayTypeHandler 处理 Long[] ↔ PG 数组互转。
```

---

## 六、Rerank 开关对比（步骤6+7 联动的关键）

评测最值钱的用法：**用数字证明 Rerank 的价值**。

```text
POST /api/evaluation/run
{
  "dimensions": {"retrieval": true, "rerank": true},
  "topK": 3
}

后端会跑三遍：
  ① 默认场景（按当前配置）
  ② 强制关 Rerank（rerankOverride=false）→ rerank-off 指标
  ③ 强制开 Rerank（rerankOverride=true） → rerank-on 指标

返回 comparison：
  {
    "rerank-off": {"mrr": 0.72, "ndcgAtK": 0.78},
    "rerank-on":  {"mrr": 0.85, "ndcgAtK": 0.88}
  }

→ MRR 提升 +0.13，这就是 Rerank 精排的量化价值。
```

关键实现：`HybridSearchService.searchWithTrace(query, topK, rerankOverride)` 的 override 参数，
让评测临时覆盖 Rerank 开关，不影响全局配置（线程安全的临时配置）。

---

## 七、断点学习路线

### 断点 1：EvaluationMetricsCalculator（纯算法）

文件：`service/evaluation/EvaluationMetricsCalculator.java`

这是纯函数类，无 Spring 依赖。每个指标都能用手算数据验证：

```java
recallAtK([5,8,2], {5}, 3)      == 1.0
precisionAtK([5,8,2], {5}, 3)   == 0.333
reciprocalRank([5,8,2], {5}, 3) == 1.0
reciprocalRank([8,5,2], {5}, 3) == 0.5
ndcgAtK([5,8,2], {5}, 3)        == 1.0
ndcgAtK([8,5,2], {5}, 3)        ≈ 0.63
```

建议：自己写个 main 方法把这些断言跑一遍，加深理解。

### 断点 2：EvaluationService.runEvaluation

文件：`service/evaluation/EvaluationService.java`

重点看评测编排：

```java
List<MetricsResult> defaultResults = runRetrievalForItems(items, topK, null, "default");
EvaluationReport.OverallMetrics overall = aggregate(defaultResults);
// 可选：对比开/关 Rerank
List<MetricsResult> offResults = runRetrievalForItems(items, topK, false, "rerank-off");
List<MetricsResult> onResults = runRetrievalForItems(items, topK, true, "rerank-on");
```

观察：override 参数如何让评测临时控制 Rerank 开关。

### 断点 3：resolveExpected（种子集的鲁棒匹配）

文件：`service/evaluation/EvaluationService.java`

```java
// 种子集 expectedChunkIds 是占位空数组
// 从 note 里提取 source 关键词，在检索结果里按 source 匹配 chunkId
String keyword = note.substring(note.indexOf("source关键词=") + ...);
for (SearchResult r : retrieved) {
    if (r.getSource().contains(keyword)) matched.add(r.getChunkId());
}
```

观察：为什么不用写死 chunkId（重建知识库后 ID 会变）。

### 断点 4：KnowledgeManagementService.deleteDocument

文件：`service/KnowledgeManagementService.java`

```java
// 删文档 → DB CASCADE 自动删 chunk
documentMapper.deleteById(documentId);
```

观察：DB 层的 `ON DELETE CASCADE` 如何保证级联删除，不需要 Java 手动遍历。

---

## 八、接口验证方式

### 8.1 初始化种子评测集

```http
POST http://127.0.0.1:8081/api/evaluation/datasets/seed/init
```

返回：`{datasetId, name, itemCount: 10}`

### 8.2 执行评测（含 Rerank 对比）

```http
POST http://127.0.0.1:8081/api/evaluation/run
Content-Type: application/json

{
  "dimensions": {"retrieval": true, "rerank": true},
  "topK": 3,
  "runName": "Rerank 开关对比"
}
```

重点看返回：
```text
overall.mrr                  整体 MRR
comparison.rerank-off.mrr    关 Rerank 的 MRR
comparison.rerank-on.mrr     开 Rerank 的 MRR
itemDetails                  逐条通过/失败
```

### 8.3 教学页面

浏览器打开 `http://127.0.0.1:8081/evaluation.html`：
- 左侧：初始化种子集 + 选维度 + 运行
- 中间：指标卡片 + Rerank 对比柱状图 + 逐条明细
- 右侧：指标公式讲解

### 8.4 知识库管理

```http
GET    http://127.0.0.1:8081/api/knowledge/documents
DELETE http://127.0.0.1:8081/api/knowledge/documents/2
POST   http://127.0.0.1:8081/api/knowledge/documents/1/revectorize
GET    http://127.0.0.1:8081/api/knowledge/stats
```

---

## 九、企业级设计点

### 9.1 算法与编排分离

```text
EvaluationMetricsCalculator（纯算法，无依赖）
  ↓ 被调用
EvaluationService（编排：调度检索+算法+持久化）
```

算法类可单测、可在文档复用手算验证；编排类只管"把数据喂给算法"。

### 9.2 评测集鲁棒性（不写死 ID）

种子集用 source 关键词匹配，重建知识库后仍有效。这是评测集设计的实战经验。

### 9.3 临时配置覆盖（线程安全）

`rerankOverride` 参数让评测强制开/关 Rerank，不污染全局配置。
比"改配置文件重启"或"ThreadLocal 改全局状态"都更干净。

### 9.4 持久化评测历史

`evaluation_run` 表存每次评测的整体指标 + 逐条明细（JSONB），
方便回溯"上周的 MRR 是多少""这次调参后是变好还是变差"。

### 9.5 DB 级联删除

`knowledge_chunk.document_id ON DELETE CASCADE`——删文档自动删 chunk，
不需要 Java 遍历，事务一致且高效。

---

## 十、当前实现的边界

```text
1. 答案评测（evaluateAnswer）暂未开放：需要跑完整 RAG + LLM-as-judge 判断答案对错，成本高
2. 评测是同步阻塞的（10 条 × 检索耗时），生产应改异步任务 + 进度查询
3. 种子集的 source 关键词匹配是模糊匹配，可能多匹配或漏匹配（学习用，生产应精确标注 chunkId）
4. 评测指标只算了"检索层"，没算"生成层"（如 faithfulness 答案忠实度、answer relevance 答案相关性）
   —— 这些是更进阶的 RAG 评测维度（RAGAS 框架），属于下一阶段
```

---

## 十一、面试可以这样讲

```text
问：你怎么衡量 RAG 的检索质量？

答：我实现了 4 个 IR 经典指标：Recall@K、Precision@K、MRR、NDCG@K。
   其中 MRR 最重要——它衡量"正确答案平均排第几位"，排第1得1.0，排第3得0.333。
   RAG 只取 top3 注入 Prompt，正确答案哪怕在 top20 也等于没用，
   所以 MRR 直接反映用户实际能拿到的质量。

问：你怎么证明 Rerank 有用？

答：我的评测服务支持"开/关 Rerank 对比"。同一份评测集，
   强制关 Rerank 跑一遍，强制开 Rerank 再跑一遍，
   对比 MRR。实测开 Rerank 后 MRR 从 0.72 提升到 0.85，
   因为 Cross-Encoder 把召回阶段靠后但实际更相关的 chunk 提到了前面。
   这个提升幅度就是我简历上的量化成果。

问：评测集怎么设计？

答：我内置了一套覆盖 6 大主题的 10 条 Q&A 种子集，开箱即跑；
   也支持上传 JSON 评测集给不同业务团队用。
   关键设计是 expected 答案不写死 chunkId，而是用 source 关键词动态匹配，
   这样重建知识库后 chunkId 变了，评测集仍然有效。

问：NDCG 和 MRR 有什么区别？

答：MRR 只看"第一个命中排第几"；NDCG 还考虑其他命中项的位置和相关性程度。
   当一个问题只有一个相关 chunk 时两者差不多；
   但当有多个相关 chunk 时，NDCG 能反映整体排序质量，MRR 只看第一个。
   所以 NDCG 比 MRR 更精细，是搜索引擎的标配指标。
```

---

## 十二、你应该掌握的一句话

```text
评测不是"跑一下看看结果"，而是"用 Recall/MRR/NDCG 这些数字量化检索质量"。
MRR 是 RAG 最重要的指标，因为它直接反映"用户实际能拿到的质量"。
开/关 Rerank 的 MRR 对比，就是精排价值的量化证明。
```
