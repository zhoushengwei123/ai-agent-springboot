# 第五阶段：企业级 RAG 系统 — 详细教学计划

创建时间：2026-06-14
预估时长：7-10 天（每天 3-4 小时有效学习）
技术栈：Spring Boot 3 + PostgreSQL/pgvector + Apache Tika + Apache Lucene + BGE Reranker

---

## 0. 为什么这个阶段决定你能不能拿到 offer

```text
第四阶段你做的 RAG 是 "能跑通的 demo"：
  - 14 段硬编码文本
  - MySQL 存 JSON 向量
  - 纯向量检索
  - 固定阈值

第五阶段要把它升级成 "能写进简历的生产系统"：
  - 用户能上传 PDF/Word/Markdown
  - pgvector 专用向量数据库 + ANN 索引
  - 混合检索（向量 + BM25 关键词）
  - Rerank 模型精排
  - 知识库 CRUD + 权限隔离
  - 检索质量评测

面试官问 "你做过 RAG 吗" 的区别：
  demo 回答："做过，用 LangChain4j 调了个 API"        → 秒拒
  企业级回答："做过完整链路，包括文档解析、混合检索、  → 加分
              Rerank、效果评测，知道每个环节的权衡"
```

---

## 1. 技术选型（已调研确认）

| 组件 | 选型 | 选择理由 |
|------|------|---------|
| 向量数据库 | **PostgreSQL + pgvector** | 和业务数据同库、支持事务、SQL 友好、ANN 索引（HNSW/IVFFlat）、中小规模最优 |
| 文档解析 | **Apache Tika** | 一个 API 解析 PDF/Word/Excel/PPT/HTML，底层封装了 PDFBox + POI，RAG 入门首选 |
| BM25 关键词检索 | **PostgreSQL 全文检索**（tsvector + ts_rank） | 不引入 Elasticsearch，复用 pg 数据库，降低部署复杂度 |
| 向量检索 | **pgvector 的 HNSW 索引** | ANN 近似最近邻，毫秒级检索 |
| 结果融合 | **RRF（Reciprocal Rank Fusion）** | 业界标准融合算法，无需训练权重 |
| Rerank 模型 | **BGE-reranker-v2-m3**（HTTP 服务化） | 开源 SOTA、中英文都支持、Cross-Encoder 架构精度高 |
| Embedding | **继续用本地 qwen3.5-9b** | 不换，保持一致 |

### 为什么不用 Elasticsearch 做 BM25

```text
本来 ES 是 BM25 的最佳选择（ES 的默认排序就是 BM25）。
但引入 ES 意味着：
  - 部署多一个重量级组件（JVM，吃内存）
  - 数据双写（pg 存向量 + ES 存文本）
  - 运维复杂度翻倍

学习阶段用 PostgreSQL 自带的全文检索（tsvector + ts_rank）就够了，
效果接近 BM25，且零额外部署。
后续企业实战如果检索量大了，再迁移到 ES。
```

---

## 2. 学习步骤总览（7 个步骤）

```text
步骤 1: 环境搭建 —— 安装 PostgreSQL + pgvector 扩展
步骤 2: 文档解析 —— Apache Tika 实现 PDF/Word/Markdown 上传解析
步骤 3: 智能切分 —— RecursiveCharacterTextSplitter + chunk_overlap
步骤 4: 向量数据库 —— pgvector + HNSW 索引替换 MySQL JSON
步骤 5: 混合检索 —— 向量检索 + BM25 关键词检索 + RRF 融合
步骤 6: Rerank 精排 —— BGE-reranker HTTP 服务化 + 重排序
步骤 7: 知识库管理 + 效果评测 —— CRUD + 召回率/准确率指标
```

---

## 步骤 1: 环境搭建 —— PostgreSQL + pgvector（1 天）

### 1.1 学习目标

```text
理解 pgvector 是什么、为什么用它替代 MySQL 存向量
在自己的机器上跑起来一个带 pgvector 的 PostgreSQL
会用 pgvector 的基本 SQL（建表、插入、相似度查询）
```

### 1.2 关键概念（必须理解透彻）

#### pgvector 是什么

```text
pgvector 是 PostgreSQL 的一个扩展，让 PG 原生支持向量类型 vector。
安装后，你可以像操作 int/varchar 一样操作 vector 类型。

-- 建表
CREATE TABLE items (id bigserial, embedding vector(4096));

-- 插入
INSERT INTO items (embedding) VALUES ('[0.1, 0.2, ...]');

-- 相似度查询（cosine 距离）
SELECT * FROM items ORDER BY embedding <=> '[0.3, 0.4, ...]' LIMIT 10;
                                       ↑
                              这个运算符是 pgvector 定义的"余弦距离"
```

#### 距离 vs 相似度（重要！容易混淆）

```text
pgvector 提供三个运算符：

  <=>  余弦距离（cosine distance）   值越小越相似   范围 [0, 2]
  <#>  负内积（negative inner product）
  <->  欧氏距离（L2 distance）       值越小越相似

注意：pgvector 返回的是"距离"，不是"相似度"！
  距离 = 0   表示完全相同
  相似度 = 1 表示完全相同

转换关系：相似度 = 1 - 余弦距离

为什么要强调这个：
  第四阶段你用的余弦相似度是越大越好
  pgvector 的 <=> 是越小越好
  代码里如果不转换，排序方向反了，结果完全错误！
```

#### HNSW 索引（ANN 算法，性能核心）

```text
没有索引：
  SELECT * FROM chunks ORDER BY embedding <=> query_vec LIMIT 10;
  → 全表扫描，逐行算距离，10 万行要几秒

有 HNSW 索引：
  CREATE INDEX ON chunks USING hnsw (embedding vector_cosine_ops);
  → 查询变成毫秒级

HNSW（Hierarchical Navigable Small World）原理（面试必问）：
  把向量构建成多层"图"结构
  查询时从顶层（稀疏）开始粗略定位
  逐层下降到细节层（密集）精确定位
  类似于"跳表"的思想

  优点：查询快（O(log n)），精度高
  缺点：构建慢，内存占用大
  参数：
    m = 16        每个节点的连接数（越大越准越慢）
    ef_construction = 64   构建时候选队列大小
    ef_search = 40         查询时候选队列大小
```

### 1.3 实操任务

```text
任务 1: 安装 PostgreSQL 15+ 和 pgvector 扩展
        - Windows: 用 Docker（最简单）
        - 或者用 pgvector 官方 docker 镜像：pgvector/pgvector:pg16

任务 2: 创建数据库 + 启用扩展
        CREATE DATABASE ai_agent;
        \c ai_agent
        CREATE EXTENSION vector;

任务 3: 验证 pgvector 工作
        CREATE TABLE test (id serial, v vector(3));
        INSERT INTO test (v) VALUES ('[1,2,3]'), ('[4,5,6]');
        SELECT * FROM test ORDER BY v <=> '[1,2,3]';

任务 4: Spring Boot 连接 PostgreSQL
        - 改 application.yml 的 datasource
        - MySQL 保留（存 chat_session 等业务数据）
        - PG 专门存向量数据（多数据源）
```

### 1.4 企业实战要点

```text
1. 多数据源问题
   你现在用 MySQL 存 chat_session / chat_message / tool_call_log 等。
   引入 PG 后，要不要把所有数据迁过去？

   企业标准做法：业务数据放 MySQL/PG（一个就够），向量数据用 pgvector。
   学习阶段我们保留 MySQL 存业务数据，新增 PG 专门存向量。
   这就涉及"多数据源"配置，面试常考。

2. 索引参数调优
   HNSW 的 m / ef_construction / ef_search 需要根据数据量调：
   - 数据量 < 10 万：默认参数就够
   - 数据量 10-100 万：m 调到 32
   - 数据量 > 100 万：考虑 IVFFlat 索引

3. 向量维度选择
   pgvector 对 4096 维支持很好，但超过 2000 维时建议用 halfvec（半精度）
   halfvec：每个维度用 2 字节（float 是 4 字节），省一半空间
```

---

## 步骤 2: 文档解析 —— Apache Tika（1-2 天）

### 2.1 学习目标

```text
理解企业 RAG 的文档来源（不是硬编码，是用户上传）
用 Apache Tika 解析多种格式文档
处理解析后的"脏文本"（去乱码、去页眉页脚、保留结构）
```

### 2.2 关键概念

#### 为什么需要文档解析

```text
企业 RAG 的典型流程：
  用户上传 "员工手册.pdf"（500KB，100 页）
      ↓
  解析成纯文本（PDF 里的文字提取出来）
      ↓
  切分成 chunk（步骤 3）
      ↓
  每个 chunk 做 Embedding（步骤 4）
      ↓
  存入向量数据库

解析阶段的挑战：
  - PDF 有表格、图片、公式 → 提取后格式丢失
  - Word 有样式、目录 → 需要保留标题层级
  - 扫描件 PDF → 文字是图片，需要 OCR
  - 编码问题 → GBK/UTF-8 混乱
```

#### Apache Tika vs PDFBox vs Unstructured

```text
Apache PDFBox：
  - 只能解析 PDF
  - 底层 API，灵活但繁琐
  - 适合需要精细控制 PDF 解析的场景

Apache Tika（推荐）：
  - 一个 API 解析 1000+ 种格式（PDF/Word/Excel/PPT/HTML/RTF...）
  - 底层封装了 PDFBox + POI + 其他解析器
  - 代码简单：Tika tika = new Tika(); String text = tika.parseToString(stream);
  - 缺点：不理解文档结构（标题/段落/表格混在一起）

Unstructured（Python 生态）：
  - 最强，能保留表格结构、标题层级
  - 但需要 Python 环境，Java 项目集成麻烦
  - 后续可以用 "Unstructured API 服务" 的方式调用

我们的选择：Apache Tika
  - Java 原生，一个依赖搞定
  - 解析质量够用（学习阶段）
  - 真正生产想保留结构可以加 PDFBox 的 PDFTextStripper 自定义
```

### 2.3 实操任务

```text
任务 1: 添加 Tika 依赖
        <dependency>
            <groupId>org.apache.tika</groupId>
            <artifactId>tika-core</artifactId>
            <version>2.9.2</version>
        </dependency>
        <dependency>
            <groupId>org.apache.tika</groupId>
            <artifactId>tika-parsers-standard-package</artifactId>
            <version>2.9.2</version>
        </dependency>

任务 2: 实现 DocumentParser 服务
        - 输入：MultipartFile（上传的文件）
        - 输出：解析后的纯文本 + 元数据（标题、作者、页数）
        - 支持 PDF / Word / Markdown / TXT / HTML

任务 3: 实现文档上传接口
        POST /api/knowledge/upload
        - 接收 MultipartFile
        - 调 DocumentParser 解析
        - 存原始文件到本地（或对象存储）
        - 存文档元数据到 knowledge_document 表
        - 返回 documentId

任务 4: 文本清洗
        - 去除多余空行
        - 去除页眉页脚（用正则识别重复出现的行）
        - 统一编码为 UTF-8
        - 保留 Markdown 标题结构（如果原文是 md）
```

### 2.4 企业实战要点

```text
1. 文件存储
   学习阶段：存本地磁盘（/data/uploads/）
   生产环境：对象存储（MinIO / OSS / S3），因为：
     - 多机器共享（本地磁盘无法跨机器）
     - CDN 加速下载
     - 版本管理

2. 大文件处理
   100MB 的 PDF 解析要几十秒，必须异步处理：
     - 上传接口立即返回 documentId + status=PROCESSING
     - 后台线程池异步解析 + 切分 + Embedding
     - 前端轮询状态，或用 WebSocket 推送进度
   这是企业系统的标配，同步处理会被 HTTP 超时杀掉。

3. 文档去重
   同一份文档上传两次，不应该入库两次：
     - 算文件 MD5/SHA256
     - 上传前先查 knowledge_document 表的 hash 字段
     - 已存在就拒绝或更新

4. 增量更新
   文档改了怎么办？
     - 删除该文档的所有 chunk
     - 重新解析 + 切分 + Embedding
     - 这就是为什么 chunk 表要有 document_id 外键
```

---

## 步骤 3: 智能切分 —— RecursiveCharacterTextSplitter（1-2 天）

### 3.1 学习目标

```text
理解为什么要智能切分（不能简单按字数硬切）
实现递归字符切分（LangChain 的经典算法）
理解 chunk_overlap 的作用
能根据文档类型选择切分策略
```

### 3.2 关键概念

#### 递归字符切分算法（必须能手写）

```text
原理：
  按优先级使用一组分隔符，尽量在"语义边界"切分

  separators = ["\n\n", "\n", "。", "！", "？", "，", " ", ""]

  切分流程：
    1. 先用 "\n\n"（段落分隔符）切
    2. 如果某段 > chunk_size，用 "\n"（换行符）再切
    3. 如果还 > chunk_size，用 "。"（句号）再切
    4. 一直递归，直到每段 <= chunk_size
    5. 然后把相邻的小段合并成 chunk（带 overlap）

为什么这样设计：
  - 优先保持段落完整（段落是一个完整语义单元）
  - 段落太长才退到句子级别
  - 句子太长才退到字符级别
  - 保证 chunk 语义尽可能完整
```

#### chunk_overlap 的作用（面试必问）

```text
没有 overlap 的切分：
  chunk1: "年假天数根据工龄确定：工作满"
  chunk2: "1 年不满 5 年，年假 5 天..."
  → 关键信息被切断了！检索到 chunk1 不知道具体天数

有 overlap（50 字）的切分：
  chunk1: "年假天数根据工龄确定：工作满 1 年不满 5 年，年假 5 天"
  chunk2: "工作满 1 年不满 5 年，年假 5 天；工作满 5 年..."
  → 关键信息在两个 chunk 中都出现，不会丢失

参数选择经验：
  chunk_size = 500 字     适中，能放下一个完整知识点
  chunk_overlap = 50 字   约 10% 的重叠率
 太小：上下文丢失
 太大：存储浪费 + 检索时重复
```

### 3.3 实操任务

```text
任务 1: 实现 TextSplitter 接口
        public interface TextSplitter {
            List<TextChunk> split(String text, SplitConfig config);
        }

任务 2: 实现 RecursiveCharacterTextSplitter
        - 核心算法：递归用 separators 切分
        - 实现 overlap 逻辑（相邻 chunk 共享部分文本）
        - 处理边界情况（文本太短、单个句子超长）

任务 3: 实现 MarkdownHeaderTextSplitter（按标题切分）
        - 识别 # / ## / ### 标题
        - 每个 chunk 带上父标题作为元数据
        - 例如 chunk 的 metadata: {"chapter": "请假制度", "section": "年假"}

任务 4: 切分策略选择
        根据文档类型选不同 splitter：
        - PDF/Word → RecursiveCharacterTextSplitter
        - Markdown → MarkdownHeaderTextSplitter
        - 纯文本 → RecursiveCharacterTextSplitter
```

### 3.4 企业实战要点

```text
1. chunk_size 不是越小越好
   太小（< 100 字）：上下文丢失，检索到的 chunk 答非所问
   太大（> 1000 字）：Embedding 信息被稀释，检索精度下降
   最佳实践：300-500 字，根据实际效果调

2. 元数据保留
   切分时要保留"这段话来自哪个章节"的信息
   检索时可以用元数据过滤（"只在第三章里搜"）
   这就是为什么 chunk 表要有 source / metadata 字段

3. 表格和代码的特殊处理
   表格被切开就废了 → 检测到表格就整体作为一个 chunk
   代码被切开就报错 → 检测到代码块就整体作为一个 chunk
   这需要更智能的切分器（Unstructured 或自定义）
```

---

## 步骤 4: 向量数据库 —— pgvector + HNSW 索引（1-2 天）

### 4.1 学习目标

```text
用 pgvector 替代 MySQL JSON 存储向量
理解 HNSW 索引原理
实现毫秒级的向量检索
掌握多数据源配置（MySQL + PostgreSQL 共存）
```

### 4.2 关键改造

#### 数据库表迁移

```sql
-- 在 PostgreSQL 中创建新的 chunk 表
CREATE TABLE knowledge_chunk (
    id BIGSERIAL PRIMARY KEY,
    document_id BIGINT NOT NULL,
    content TEXT NOT NULL,
    chunk_index INT NOT NULL,
    embedding vector(4096),           -- ← pgvector 原生类型，不再是 JSON
    source VARCHAR(500),
    metadata JSONB,                   -- ← 新增元数据字段
    char_count INT,
    status VARCHAR(20) DEFAULT 'active',
    created_at TIMESTAMP DEFAULT NOW()
);

-- 创建 HNSW 索引（这是性能的关键！）
CREATE INDEX idx_chunk_embedding
    ON knowledge_chunk
    USING hnsw (embedding vector_cosine_ops)    -- 余弦距离的 ops
    WITH (m = 16, ef_construction = 64);
```

#### 检索 SQL 的变化

```sql
-- 旧（MySQL + JSON，全量遍历）
SELECT * FROM knowledge_chunk WHERE status = 'active';
-- 然后在 Java 里逐个算相似度

-- 新（pgvector，用索引）
SELECT id, content, source,
       1 - (embedding <=> :queryVector) AS similarity   -- 距离转相似度
FROM knowledge_chunk
WHERE status = 'active'
ORDER BY embedding <=> :queryVector        -- ← 按距离排序，用 HNSW 索引
LIMIT 10;                                   -- 取 topK
-- 整个查询在数据库层面完成，毫秒级
```

### 4.3 实操任务

```text
任务 1: 配置多数据源
        - MySQL：存 chat_session / chat_message / tool_call_log
        - PostgreSQL：存 knowledge_document / knowledge_chunk
        - 用 @Primary 注解区分

任务 2: 重写 KnowledgeChunkMapper
        - 用原生 SQL（pgvector 的运算符 JPA 不好映射）
        - 用 @Query + nativeQuery
        - 参数用 PGvector 的 vector 字符串格式

任务 3: 重写 VectorSearchService
        - 改成调 pgvector 的相似度查询
        - 不再全量加载到内存
        - 加上相似度阈值过滤（WHERE similarity >= 0.7）

任务 4: 数据迁移
        - 把 MySQL 里的 14 个 chunk 迁移到 PostgreSQL
        - embedding_json 重新解析成 vector 类型插入
```

### 4.4 企业实战要点

```text
1. 多数据源 vs 单数据库
   学习阶段：MySQL + PG 两个数据库（教学目的）
   生产环境：通常统一用一个 PG（pgvector + 业务表）
   因为多数据源增加了事务管理复杂度（分布式事务）

2. HNSW vs IVFFlat 索引选择
   HNSW：查询快，构建慢，内存大 → 适合中小规模（< 1000 万）
   IVFFlat：查询稍慢，构建快，内存小 → 适合大规模（> 1000 万）

3. 向量维度优化
   qwen 输出 4096 维，存储和检索成本高
   企业实战常用 "降维"：
     - 用 PCA 把 4096 降到 1024
     - 或者直接用输出维度更低的 Embedding 模型（如 bge-large-zh 是 1024 维）
   学习阶段先用 4096 不降维，知道有这个优化方向就行
```

---

## 步骤 5: 混合检索 —— 向量 + BM25 + RRF 融合（2 天）

### 5.1 学习目标

```text
理解为什么纯向量检索不够（第四阶段"当兵"假阳性问题的根源）
实现 BM25 关键词检索（用 PostgreSQL 全文检索）
实现 RRF 融合算法（把两个检索结果合并）
量化对比混合检索 vs 纯向量检索的效果
```

### 5.2 关键概念

#### 为什么需要混合检索（用你第四阶段的真实案例讲）

```text
第四阶段你踩过的坑：纯向量检索的假阳性
  问题："当兵有什么好处"
  向量检索结果：培训课程 69%、考勤 67%、社保 67%...
  → 全是假阳性，因为"福利""待遇"概念重叠

混合检索怎么解决：
  向量检索（语义）：召回 培训课程、考勤、社保（假阳性）
  关键词检索（BM25）：精确匹配 "当兵""好处"
                     → 知识库里没有 "当兵" 这个词
                     → 关键词检索结果为空
  融合后：综合两个分数，发现关键词完全不匹配
         → 可以判断这个问题真的和知识库无关

另一个场景：关键词检索的独特价值
  问题："民法典第 1024 条"
  向量检索：找到"名誉权"相关内容（语义对了）
           但找不到"第 1024 条"这个精确编号
  关键词检索：精确匹配 "1024 条"
           → 召回正确的法条 chunk
  融合后：两个都指向同一个 chunk，分数最高

结论：向量擅长语义，关键词擅长精确，必须混合
```

#### BM25 算法（理解原理即可）

```text
BM25 是搜索引擎的标准排序算法（Elasticsearch / Lucene 默认）

核心思想：
  一个词在当前文档出现次数越多（TF）→ 越重要
  一个词在所有文档都很常见（DF）→ 越不重要
  文档越短，同样的 TF 权重越高（长度归一化）

公式（简化版）：
  score(D, Q) = Σ IDF(qi) × TF(qi, D) × (k1 + 1) / (TF + k1 × (1 - b + b × |D| / avgdl))

  IDF(qi) = log((N - DF + 0.5) / (DF + 0.5))
  含义：词在多少文档出现过，越罕见 IDF 越大

参数：
  k1 = 1.2   控制 TF 饱和速度
  b = 0.75   文档长度归一化强度

不用背公式，理解两点：
  1. 罕见的词权重高（IDF）
  2. 匹配更多关键词的文档排名靠前（TF）
```

#### PostgreSQL 全文检索（不引入 ES 的方案）

```sql
-- 1. 给 chunk 表加全文索引列
ALTER TABLE knowledge_chunk ADD COLUMN tsv tsvector
    GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED;

-- 2. 创建 GIN 索引（全文检索专用）
CREATE INDEX idx_chunk_tsv ON knowledge_chunk USING gin(tsv);

-- 3. BM25 风格的查询（ts_rank 近似 BM25）
SELECT id, content, ts_rank(tsv, query) AS score
FROM knowledge_chunk, plainto_tsquery('simple', '年假 几天') query
WHERE tsv @@ query
ORDER BY score DESC
LIMIT 10;

-- 注意：PostgreSQL 的 ts_rank 不是严格 BM25，但效果接近
-- 真正的 BM25 要用 Elasticsearch 或 Lucene
```

#### RRF 融合算法（必须能写出来）

```text
问题：向量检索返回相似度 [0, 1]，BM25 返回分数 [0, ∞]
      两套分数不在一个量纲，怎么合并？

RRF（Reciprocal Rank Fusion）的优雅解法：
  不用分数，只用"排名"

  向量检索 topK 结果：
    chunk_A 排名 1
    chunk_B 排名 2
    chunk_C 排名 3

  关键词检索 topK 结果：
    chunk_B 排名 1   ← 注意 chunk_B 在两个检索都出现了
    chunk_D 排名 2
    chunk_A 排名 3

  RRF 公式：
    rrf_score(chunk) = Σ 1 / (k + rank_i)
    k 通常 = 60

  计算：
    chunk_A: 1/(60+1) + 1/(60+3) = 0.0164 + 0.0161 = 0.0325
    chunk_B: 1/(60+2) + 1/(60+1) = 0.0161 + 0.0164 = 0.0325
    chunk_C: 1/(60+3) = 0.0159
    chunk_D: 1/(60+2) = 0.0161

  关键特性：
    - 一个 chunk 在两个检索都靠前 → 分数高（chunk_A, chunk_B）
    - 只在一个检索靠前 → 分数中等（chunk_C, chunk_D）
    - 不需要分数归一化（只用排名）
    - 简单、鲁棒、无需训练

  这就是企业级 RAG 的标准融合方案！
```

### 5.3 实操任务

```text
任务 1: 实现 KeywordSearchService（BM25 关键词检索）
        - 给 knowledge_chunk 加 tsvector 列和 GIN 索引
        - 实现 search(query, topK) 方法
        - 用 PostgreSQL 的 ts_rank 打分

任务 2: 实现 HybridSearchService（混合检索）
        - 调 VectorSearchService（向量检索）
        - 调 KeywordSearchService（关键词检索）
        - 用 RRF 算法融合两个结果
        - 返回融合后的 topK

任务 3: 改造 RagChatService
        - 把 vectorSearchService.search 改成 hybridSearchService.search
        - 链路追踪记录两种检索的分数对比

任务 4: 效果对比测试
        - 准备 10 个测试问题
        - 对比纯向量 vs 混合检索的召回结果
        - 特别测试"当兵"案例（应该混合检索更好）
```

### 5.4 企业实战要点

```text
1. 中文分词问题
   PostgreSQL 默认的全文检索对中文不友好（按空格分词）
   解决方案：
     - 安装 zhparser 扩展（基于 SCWS 的中文分词）
     - 或者用 jieba 预处理后再入库
   这是 PostgreSQL 做 BM25 的最大短板，生产环境常用 ES

2. 向量和关键词的权重调优
   RRF 是无权重的（向量检索和关键词检索同等重要）
   有些场景需要加权：
     final_score = α × vector_score + (1-α) × keyword_score
   α 通过 A/B 测试确定，通常 0.5-0.7

3. 召回 vs 精排
   混合检索阶段：召回多一些（topK=20）
   然后用 Rerank 精排（步骤 6）：只保留最相关的 topK=3
   "先广撒网，再精筛选"
```

---

## 步骤 6: Rerank 精排 —— BGE-reranker（1-2 天）

### 6.1 学习目标

```text
理解 Bi-Encoder vs Cross-Encoder 的区别
部署 BGE-reranker 模型（HTTP 服务化）
实现"先召回 20 个，再精排取 3 个"的标准流程
```

### 6.2 关键概念

#### Bi-Encoder vs Cross-Encoder（面试必问）

```text
Bi-Encoder（双塔模型，用于召回）：
  问题 → Embedding → [0.1, 0.2, ...]
  文档 → Embedding → [0.3, 0.4, ...]
  相似度 = cosine(问题向量, 文档向量)

  特点：
    - 问题和文档分别编码（独立）
    - 文档可以预先编码存储
    - 检索快（算一次 cosine）
    - 精度中等（问题文档没交互）

Cross-Encoder（交叉编码，用于精排）：
  [问题, 文档] → 一起输入模型 → 相关性分数

  特点：
    - 问题和文档一起输入（深度交互）
    - 不能预先编码（每对都要算一次）
    - 检索慢（每个候选都要跑一次模型）
    - 精度高（模型能看到问题文档的关系）

  类比：
    Bi-Encoder = 看照片相亲（快但不准）
    Cross-Encoder = 见面相亲（准但慢）

标准策略：Bi-Encoder 召回 20 个 → Cross-Encoder 精排 3 个
```

#### BGE-reranker 的部署

```text
BGE-reranker 是 Python 模型（基于 PyTorch）。
Java 项目调用它的方式：

方案 A（推荐学习阶段）：
  用 HuggingFace 的 TEI（Text Embeddings Inference）服务化
  - 下载 BAAI/bge-reranker-v2-m3 模型
  - 用 TEI 启动 HTTP 服务
  - Spring Boot 用 RestClient 调用

方案 B（生产环境）：
  用 Infinity 或 vLLM 部署
  - 支持高并发
  - 支持 batch 推理
  - GPU 加速

方案 C（简化版，跳过模型）：
  用本地 qwen 模型做 Rerank
  - 给 qwen 一个 prompt："以下 20 个资料，请按相关度排序"
  - 优点：不引入新模型
  - 缺点：慢、贵、效果不如专用 Reranker

  我们选方案 A 或 C，根据你机器情况定
```

### 6.3 实操任务

```text
任务 1: 部署 BGE-reranker 服务（或用 qwen 替代）
        - 方案 A：下载模型 + TEI 启动
        - 方案 C：写一个 RerankService 用 qwen 排序

任务 2: 实现 RerankService
        - 输入：query + List<chunk>（20 个候选）
        - 输出：按相关度排序后的 List<chunk>（取前 3 个）
        - 调用 Reranker HTTP API

任务 3: 改造 HybridSearchService
        - 混合检索召回 topK=20
        - 调 RerankService 精排
        - 返回 topK=3

任务 4: 效果对比
        - 对比 "混合检索直接返回" vs "混合检索 + Rerank"
        - 测试边界 case（多个 chunk 相似度接近时，Rerank 的区分能力）
```

### 6.4 企业实战要点

```text
1. Rerank 的延迟问题
   Cross-Encoder 每个 chunk 都要算一次，20 个 chunk 要几百毫秒
   优化：
     - batch 推理（一次输入多个 query-doc 对）
     - GPU 加速
     - 限制 Rerank 候选数（10-20 个，不要太多）

2. Rerank 不是万能的
   如果召回阶段就没找到正确 chunk，Rerank 也救不了
   "Garbage in, garbage out"
   所以检索质量（步骤 5）比 Rerank（步骤 6）更重要

3. 什么时候不需要 Rerank
   - 知识库小（< 100 个 chunk）：直接向量检索就够了
   - 查询简单：Rerank 收益不明显
   - 延迟敏感：Rerank 增加几百毫秒
   企业实战要 A/B 测试决定是否开启
```

---

## 步骤 7: 知识库管理 + 效果评测（1-2 天）

### 7.1 学习目标

```text
实现知识库 CRUD（上传/查询/删除/重建）
设计 RAG 评测体系（召回率、准确率）
建立自动化评测脚本
```

### 7.2 知识库管理 API

```text
POST   /api/knowledge/upload        上传文档（异步解析+切分+入库）
GET    /api/knowledge/documents     文档列表（含处理状态）
GET    /api/knowledge/documents/{id} 文档详情（含 chunk 列表）
DELETE /api/knowledge/documents/{id} 删除文档（级联删除 chunk）
POST   /api/knowledge/documents/{id}/rebuild  重建索引（重新切分+向量化）
POST   /api/knowledge/search/debug  调试检索（展示向量+BM25+融合全流程）
```

### 7.3 RAG 效果评测（企业级必备）

```text
为什么需要评测：
  "我觉得效果还行" 不算工程方法
  必须用数字说话："召回率从 65% 提升到 89%"

评测指标：
  1. 召回率（Recall@K）：
     正确 chunk 出现在 topK 结果里的比例
     Recall@3 = 0.9 表示 90% 的问题能在 top3 找到正确答案

  2. 准确率（Precision@K）：
     topK 结果中相关 chunk 的比例
     Precision@3 = 0.7 表示 top3 里有 70% 是相关的

  3. MRR（Mean Reciprocal Rank）：
     第一个正确结果的平均排名倒数
     MRR = 1.0 表示第一个就是正确答案

评测流程：
  1. 准备评测集：50 个 (问题, 正确 chunk id) 对
  2. 对每个问题跑检索
  3. 看正确 chunk 在不在 topK 结果里
  4. 计算召回率/准确率/MRR

  对比不同配置：
    纯向量检索 (0.4 阈值)    → Recall@3 = ?
    纯向量检索 (0.7 阈值)    → Recall@3 = ?
    混合检索 (向量+BM25+RRF)  → Recall@3 = ?
    混合检索 + Rerank         → Recall@3 = ?

  数字会告诉你哪套方案最好
```

### 7.4 实操任务

```text
任务 1: 实现知识库管理 CRUD
任务 2: 准备评测集（手写 20 个问答对）
任务 3: 实现评测脚本（跑检索 + 算指标）
任务 4: 跑 4 套方案的对比，生成评测报告
```

---

## 3. 本阶段产出清单

```text
代码：
├── config/ 第二数据源配置（PostgreSQL）
├── service/ DocumentParserService（Tika 解析）
├── service/ TextSplitter（递归切分）
├── service/ HybridSearchService（混合检索）
├── service/ RerankService（BGE Reranker）
├── service/ KnowledgeManagementService（CRUD）
├── service/ RagEvaluationService（评测）
├── controller/ KnowledgeUploadController（文档上传）
├── controller/ KnowledgeManageController（CRUD）

数据库：
├── PostgreSQL 新增 knowledge_document / knowledge_chunk 表
├── knowledge_chunk 加 HNSW 索引 + tsvector 全文索引

文档：
├── docs/sql/postgresql-schema.sql
├── docs/study-notes/stage-05-enterprise-rag-plan.md（本文档）
├── docs/study-notes/stage-05-summary.md（完成后写）

前端：
├── resources/static/rag-enterprise.html（升级版教学页面）
```

---

## 4. 完成后你的能力雷达图

```text
大模型接入          ████████████████████ 100%
多轮对话            ████████████████████ 100%
Prompt 工程         ████████████████████ 100%
Tool Calling        ████████████████████ 100%
工具安全与审计       ████████████████████ 100%
Embedding / 基础 RAG ████████████████████ 100%
企业级 RAG          ████████████████████ 100%  ← 本阶段达成
Agent 工作流         ░░░░░░░░░░░░░░░░░░░░   0%
MCP                 ░░░░░░░░░░░░░░░░░░░░   0%
部署与工程化         ████████████░░░░░░░░  60%
```

---

## 5. 学习节奏建议

```text
第 1-2 天：步骤 1 + 步骤 2
  搭建 PostgreSQL + pgvector 环境
  实现 Apache Tika 文档解析

第 3-4 天：步骤 3 + 步骤 4
  实现智能切分
  迁移到 pgvector + HNSW 索引

第 5-6 天：步骤 5
  混合检索（向量 + BM25 + RRF）
  这是本阶段最有价值的内容

第 7-8 天：步骤 6
  Rerank 精排
  部署 BGE-reranker

第 9-10 天：步骤 7
  知识库管理 CRUD
  效果评测 + 评测报告
  写学习笔记 + 更新简历
```

---

## 6. 关键决策点（需要你确认）

```text
决策 1: Reranker 方案
  A. 部署 BGE-reranker-v2-m3（需要下载模型，约 2GB）
  B. 用本地 qwen 做 Rerank（不引入新模型，但慢）
  C. 跳过 Rerank，专注其他环节

决策 2: 数据库架构
  A. MySQL 保留 + 新增 PostgreSQL（多数据源，教学价值高）
  B. 全部迁移到 PostgreSQL（简化架构，但要改现有代码）

决策 3: 学习深度
  A. 7 个步骤全做（10 天，最完整）
  B. 跳过 Rerank 和评测（6 天，核心内容）
  C. 只做核心 4 步（切分 + pgvector + 混合检索）
```

---

**准备好开始的话，告诉我你选哪个 Reranker 方案（决策 1）和数据库架构（决策 2），我就开始写第一步的详细教学。**
