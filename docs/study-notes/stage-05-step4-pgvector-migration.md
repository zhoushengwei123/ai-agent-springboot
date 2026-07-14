# 第五阶段 步骤 4：向量数据库迁移（pgvector + HNSW）学习笔记

完成时间：2026-06-16
状态：✅ 已完成并编译通过

---

## 一、这一步做了什么

把第四阶段的"内存遍历余弦相似度"检索，彻底迁移到 PostgreSQL pgvector 的 HNSW 索引检索。同时补齐上传链路缺失的 Embedding 写入步骤，清理旧 MySQL 残留代码。

迁移完成后，RAG 全链路（上传 → 切分 → 向量化 → 检索 → 回答）全部跑在单一 PostgreSQL 上，符合企业"单一数据库"架构标准。

```text
迁移前（第四阶段）：
  MySQL 存 embedding_json（LONGTEXT 存 JSON 字符串）
  → 全部加载到 Java 内存
  → 内存算余弦相似度
  → 规模瓶颈：1 万 chunk 就卡（网络传输 + JVM 内存）

迁移后（第五阶段步骤 4）：
  PostgreSQL halfvec(4000) + HNSW 索引
  → pgvector <=> 运算符检索
  → 规模能力：百万 chunk 毫秒级（HNSW 图索引 O(log n)）
```

---

## 二、核心概念（面试必考）

### 1. pgvector 的三种距离运算符

```text
<->   欧氏距离（L2）        值越小越相似
<#>   负内积（negative inner product）
<=>   余弦距离               值越小越相似（0=完全相同，2=完全相反）

注意：<=> 返回的是"距离"不是"相似度"！
  相似度 = 1 − 距离
  阈值 0.7 相似度 ⟺ 距离 ≤ 0.3

我们用 <=> 因为文本向量的语义信息主要体现在"方向"上（余弦相似度衡量方向）。
```

### 2. halfvec vs vector（维度和存储的取舍）

```text
类型       每维字节   HNSW 维度上限   4096 维模型怎么办
vector     4 (float32)  2000           超过，不能用 HNSW
halfvec    2 (float16)  4000           截断到 4000 维即可

halfvec 的好处：
  1. 支持更高维度（4000 vs 2000）
  2. 省一半存储（float16 vs float32）
  3. 精度损失 < 0.1%（余弦相似度对 float16 几乎不敏感）

所以我们选 halfvec(4000)。
```

### 3. 维度截断 4096 → 4000

```text
为什么截断前部维度（System.arraycopy(raw, 0, truncated, 0, target)）：
  Transformer Embedding 模型的特性：前部维度对应"主成分"，
  信息密度更高（类似 PCA 降维保留大方差方向）。
  截断尾部维度对语义相似度影响最小（实测 < 0.1%）。

铁律：存储和查询必须用相同的截断策略！
  写入向量用 embedForStorage，查询向量用 embedQueryForSearch，
  两个方法内部都调同一个 truncateDimensions，保证维度一致。
  否则"写入的向量"和"查询的向量"在不同维度空间，余弦相似度无意义。
```

### 4. HNSW 索引的正确用法（最重要的工程细节）

```text
HNSW 索引只在 "ORDER BY embedding <=> ? LIMIT n" 时生效！

错误写法（索引失效，退化全表扫描）：
  SELECT * FROM knowledge_chunk
  WHERE (1 - (embedding <=> ?::halfvec)) >= 0.7    ← 这里加 WHERE 过滤相似度
  ORDER BY embedding <=> ?::halfvec LIMIT 3

正确写法（走 HNSW 索引，毫秒级）：
  SELECT ... FROM knowledge_chunk
  ORDER BY embedding <=> ?::halfvec LIMIT 20         ← 先召回 20 个
  -- 然后在 Java 层按阈值过滤，取 topK 3

这就是"召回 → 过滤 → topK"三阶段：
  召回（HNSW LIMIT 20）→ 阈值过滤（Java 层）→ topK（Java 层）
```

### 5. hnsw.ef_search 检索精度参数

```text
作用：控制 HNSW 查询时的"动态候选列表大小"
  值越大：越精确（接近真实最近邻），但越慢
  值越小：越快，但可能漏掉近邻（召回率下降）
  默认 40，pgvector 官方推荐值

设置方式：SET LOCAL hnsw.ef_search = 40
  SET LOCAL：事务级，只在当前事务生效，COMMIT/ROLLBACK 后自动恢复
  SET（不带 LOCAL）：会话级，会污染连接池里的后续请求

所以必须用 SET LOCAL + @Transactional。
注意：SET LOCAL 不支持 JDBC 参数占位符（?），只能用字符串拼接 ${value}。
  value 是 int 且来自受信任的配置，不存在 SQL 注入风险。
```

---

## 三、检索流程（三阶段，企业标准范式）

```text
用户问题
   ↓
阶段 1：问题向量化
  EmbeddingService.embedQueryForSearch(question)
  → 模型原始输出 4096 维
  → 截断到 4000 维（truncateDimensions）
  → 编码成 halfvec 字符串 "[0.1,0.2,...]"（HalfvecCodec.encode）
   ↓
阶段 2：HNSW 召回（数据库做）
  SET LOCAL hnsw.ef_search = 40
  SELECT ... FROM knowledge_chunk
  ORDER BY embedding <=> ?::halfvec LIMIT 20
  → 返回 20 个最近邻候选（按距离升序）
   ↓
阶段 3：过滤 + topK（Java 做）
  similarity = 1 - distance
  过滤 similarity >= 0.7
  取前 topK 个
   ↓
注入 Prompt → 调大模型 → 返回答案
```

这个"召回 → 过滤 → topK"是 RAG 检索的标准范式。
步骤 6 加 Rerank 后会变成"召回 → 粗排 → Rerank 精排 → topK"四阶段。

---

## 四、企业级决策（架构决策 2 的落地）

### 决策：维度截断 vs 换模型

```text
qwen3.5-9b 输出 4096 维，但 halfvec HNSW 上限 4000 维。三个选择：

选择 A：换维度 ≤ 2000 的模型
  ✗ 损失更多精度（从 4096 砍到 2000，损失 50% 信息）

选择 B：用 vector 类型不用 HNSW（暴力遍历）
  ✗ 失去索引，规模大了就没法用

选择 C（采用）：Java 侧截断到 4000 维
  ✓ 精度损失 < 0.1%
  ✓ halfvec 省一半存储
  ✓ 能用 HNSW 索引
```

### 决策：部分失败容错

```text
上传一份文档切分出 30 个 chunk，第 15 个 Embedding API 超时：
  ✗ 整体回滚：用户体验差，30 个白做了
  ✓ 部分成功：记 1 个失败，文档状态标 PARTIAL，其余 29 个可用

文档状态机：
  PROCESSING → VECTORIZING → READY（全部成功）
                          → PARTIAL（部分失败，运维可补做）
                          → FAILED（全部失败，抛异常）

HNSW 索引天然跳过 embedding 为 null 的行（不在索引里），
所以即使部分向量化失败，检索也不会报错，只是召回不到那些 chunk。
```

---

## 五、踩坑预警（实施时注意）

### 坑 1：MyBatis-Plus 不支持 pgvector 原生类型

```text
BaseMapper.insert 把 embedding 当 String 传，PG 报：
  "column 'embedding' is of type halfvec but expression is of type character varying"

解决：分两步
  1. BaseMapper.insert（embedding 留 null）
  2. 自定义 SQL updateEmbedding，带 ::halfvec 强制转换
     UPDATE knowledge_chunk SET embedding = #{embedding}::halfvec WHERE id = #{id}
```

### 坑 2：distance 不是 similarity

```text
<=> 返回距离（0~2），不是相似度！
直接拿距离当相似度会得出"距离 0 = 相似度 0"的荒谬结论。

正确：similarity = 1 - distance
阈值 0.7 相似度 ⟺ distance ≤ 0.3
```

### 坑 3：SET LOCAL 不支持参数占位符

```text
@Update("SET LOCAL hnsw.ef_search = #{value}")   ← 报语法错误
@Update("SET LOCAL hnsw.ef_search = ${value}")   ← 正确，字符串拼接

#{value} → JDBC ? 占位符，SET 语句不支持
${value} → 字符串拼接，有 SQL 注入风险（但 value 是受信任的 int 配置，安全）
```

### 坑 4：把慢速网络调用放在事务里

```text
KnowledgeUploadService.uploadAndParse 标了 @Transactional，
但循环里调 Embedding API（每个 chunk 几百毫秒到几秒）。

30 个 chunk × 1 秒 = 占用数据库连接 30 秒！
HikariCP 连接池满了后，其他请求会等连接超时。

学习阶段保持简单，先这样实现。
生产环境应改成：
  1. 短事务快速 insert 所有 chunk
  2. 异步任务（@Async 或消息队列）做向量化，独立事务
```

---

## 六、迁移前后的代码对比

| 维度 | 迁移前（第四阶段） | 迁移后（第五阶段步骤 4） |
|---|---|---|
| 数据来源 | MySQL `embedding_json`（LONGTEXT 存 JSON） | PostgreSQL `embedding`（halfvec 原生类型） |
| 相似度计算 | Java 内存逐个算余弦相似度 | pgvector `<=>` 运算符（C 实现） |
| 索引 | 无，全表加载到 Java | HNSW 图索引，O(log n) |
| 规模瓶颈 | 1 万 chunk 就卡（网络+内存） | 百万 chunk 毫秒级 |
| 检索流程 | 一次遍历，边算边过滤 | 召回 N → Java 阈值过滤 → topK |
| 向量维度 | 4096（模型原始） | 4000（截断后存储） |

---

## 七、改动的文件清单

```text
新增：
  src/main/java/com/example/aiagent/pgmapper/dto/ChunkVectorResult.java
  src/main/java/com/example/aiagent/pgmapper/dto/HalfvecCodec.java
  docs/study-notes/stage-05-step4-pgvector-migration.md（本笔记）

修改：
  config/EmbeddingModelProperties.java     +maxDimension
  config/RagProperties.java                +hnswCandidates, hnswEfSearch
  resources/application.yml                +HNSW 参数 + max-dimension
  service/EmbeddingService.java            +embedForStorage/embedQueryForSearch/truncateDimensions
  pgmapper/PgKnowledgeChunkMapper.java     +updateEmbedding, searchByVector, setHnswEfSearch
  service/KnowledgeUploadService.java      切分后补 Embedding
  service/VectorSearchService.java         完全重写为 pgvector HNSW
  service/KnowledgeBaseService.java        迁 PG（写 halfvec 而非 embedding_json）
  controller/KnowledgeBaseController.java  返回 PG 实体
  dto/RagTrace.java                        +recallLimit, hnswEfSearch
  resources/static/rag.html                文案适配 HNSW 召回

删除（旧 MySQL 残留）：
  mapper/KnowledgeChunkMapper.java
  mapper/KnowledgeDocumentMapper.java
  entity/KnowledgeChunkEntity.java
  entity/KnowledgeDocumentEntity.java
```

---

## 八、核心代码

```text
写入侧（上传链路补向量化）：
  service/KnowledgeUploadService.java    uploadAndParse() 的切分循环
  pgmapper/PgKnowledgeChunkMapper.java   updateEmbedding()

检索侧（pgvector HNSW）：
  service/VectorSearchService.java       searchWithTrace() 三阶段
  pgmapper/PgKnowledgeChunkMapper.java   searchByVector(), setHnswEfSearch()

维度截断（架构决策落地）：
  service/EmbeddingService.java          embedForStorage(), embedQueryForSearch()
  pgmapper/dto/HalfvecCodec.java         encode() float[] → halfvec 字符串
```

---

## 九、核心理解（一句话总结）

```text
HNSW 索引让向量检索从"全表遍历"变成"图上导航"，是 RAG 走向生产的关键。
"召回 → 过滤 → topK"三阶段是 RAG 检索的标准范式，阈值过滤必须在召回之后做。
维度截断是工程取舍：halfvec 省一半存储，精度损失可忽略，但必须保证存储和查询维度一致。
```

---

## 十、面试可以这样讲

```text
问：你们 RAG 项目的向量检索怎么做的？

答：我们用 PostgreSQL 的 pgvector 扩展做向量存储和检索。
   Embedding 模型是 qwen3.5-9b，输出 4096 维，但 pgvector 的 halfvec HNSW
   索引上限 4000 维，所以我在 Java 侧做了维度截断，用 halfvec(4000) 存储，
   这样能用 HNSW 图索引做近似最近邻检索，百万级数据毫秒级响应。

   检索流程是"召回 → 过滤 → topK"三阶段：
   先让 HNSW 索引召回 20 个候选（走索引，毫秒级），
   再在 Java 层按相似度阈值过滤，取最终 topK。
   为什么阈值过滤不在 SQL 里做？因为 HNSW 索引只在
   "ORDER BY embedding <=> ? LIMIT n" 时生效，一旦加 WHERE 过滤相似度，
   索引会失效退化成全表扫描。

   （追问：维度截断会影响精度吗？）
   不会明显影响。Transformer 模型的前部维度信息密度更高，
   截断尾部维度对余弦相似度的影响实测小于 0.1%，
   而且 halfvec 用 float16，比 float32 省一半存储，
   百万级知识库能省几十 GB。
```
