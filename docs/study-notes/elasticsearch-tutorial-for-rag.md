# Elasticsearch 教学文档（从零基础到本项目 RAG 实战）

> 写给作者：5 年 Java、ES 5 年没碰、几乎忘光的人。
> 目标：读完这一份，能看懂本项目 stage-13 的 ES 代码，能独立改 ES 查询和 mapping，能在面试里把 ES + 向量混合检索讲明白。
> 配套代码：`src/main/java/com/example/aiagent/customer/rag/` 下的 ES 相关类。
> 配套阶段文档：`stage-13-customer-knowledge-rag-summary.md`、`stage-13-customer-knowledge-rag-code-reading-guide.md`。

---

## 0. 先建立整体认知（一分钟看完）

本项目 RAG 用了**双路召回 + 融合 + 精排**：

```text
用户问题
  -> pgvector 向量召回（语义相似）
  -> Elasticsearch 关键词召回（字面命中，IK 中文分词）  ← 本文重点
  -> Weighted RRF 融合两路结果
  -> Rerank 精排（TEI / LLM-judge）
  -> Spring AI ChatClient 生成 grounded answer
```

**ES 在这里只负责一件事：关键词召回。** 它不存 embedding 向量（向量在 pgvector 里），不负责最终排序（RRF 和 Rerank 负责），不存业务真相（PG 才是唯一数据源，ES 是可重建的搜索副本）。

记住这一句：**ES 是"中文关键词召回专用索引"，PG 才是"业务真相库"。** ES 挂了、数据丢了，跑一遍 `rebuild` 接口就能从 PG 完整重建。这个定位决定了后面所有的设计取舍。

---

## 1. ES 是什么（最朴素的话）

### 1.1 一句话定义

Elasticsearch 是一个**分布式、近实时的全文搜索引擎**，底层基于 Apache Lucene。

把这三个词拆开：

| 词 | 含义 | 在本项目里的体现 |
|---|---|---|
| 分布式 | 数据可以分散在多个节点（分片 shard / 副本 replica） | 本项目单节点 Docker，没用到分布式能力 |
| 近实时（Near Real-Time）| 写入到可搜索之间有约 1 秒延迟（refresh interval） | 所以本项目 `rebuild` 后要手动 `_refresh`，见 `CustomerKnowledgeElasticsearchClient#refresh` |
| 全文搜索 | 不是 SQL 的 `LIKE '%关键词%'`，而是先分词再倒排索引匹配，能按相关性打分 | IK 中文分词 + BM25 打分，这是 ES 在 RAG 里的核心价值 |

### 1.2 ES vs 关系数据库的类比（帮助 5 年 Java 的人快速上手）

很多 ES 教程都这么类比，确实好记：

| 关系数据库 (MySQL/PG) | Elasticsearch | 本项目对应 |
|---|---|---|
| Database | Index（索引） | `cs_knowledge_chunk_v1` |
| Table | （6.x 以前有 type，7.x 起废除） | —— |
| Row（一行） | Document（一个 JSON 文档） | 一个 chunk 对应一个 `_doc` |
| Column（一列） | Field（JSON 里的一个字段） | `contentText`、`tenantId`... |
| Schema（表结构）| Mapping（字段类型定义） | `buildIndexMappingJson` 方法 |
| SQL | Query DSL（JSON 形式的查询）| `buildSearchJson` 方法 |
| `INSERT` | `PUT /index/_doc/{id}` 或 `POST /index/_doc` | `indexDocument` 方法 |
| `SELECT` | `POST /index/_search` | `search` 方法 |
| Index（B+ 树索引）| Inverted Index（倒排索引）| 见 1.3 |

**最大的区别**：关系数据库是"行存 + B+ 树"，按主键找行很快，但全文搜索要 `LIKE` 全表扫；ES 是"倒排索引"，专为"给一个词，找出所有包含这个词的文档并打分"而生。

### 1.3 倒排索引（Inverted Index）—— ES 为什么快

这是 ES（其实是 Lucene）的核心数据结构，**必须理解**，否则后面 BM25 打分、filter 缓存都看不懂。

**正向索引**（传统数据库思路）：
```text
文档1 -> [七天, 无理由, 退货, 政策]
文档2 -> [退款, 时效, 七天]
```
查"七天"要遍历每个文档的词列表。慢。

**倒排索引**（ES 思路）：
```text
七天      -> [文档1, 文档2]
无理由    -> [文档1]
退货      -> [文档1]
政策      -> [文档1]
退款      -> [文档2]
时效      -> [文档2]
```
查"七天"直接拿到 `[文档1, 文档2]`，O(1) 命中。

实际上倒排索引还存了每个词在哪个文档出现了几次（term frequency）、在哪个位置（position，用于短语匹配）、词在多少个文档出现过（document frequency，用于 BM25）。

**所以 ES 查询的本质**：把查询文本分词成 term → 每个 term 查倒排索引拿到候选文档列表 → 合并候选 → 按相关性（BM25）打分排序 → 返回 top N。

---

## 2. 中文搜索的核心：分词器（Analyzer）

这是中文 ES 的命门，也是本项目用 IK 插件的原因。不搞懂分词，BM25 和查询都讲不清。

### 2.1 什么是 Analyzer

Analyzer = **Character Filter + Tokenizer + Token Filter** 三段流水线。

```text
原始文本 "中华人民共和国国歌"
  -> Character Filter（如去 HTML 标签，本项目没用）
  -> Tokenizer（切成词元，IK 在这一步）
  -> Token Filter（小写、停用词、同义词等，本项目用默认）
  -> 最终词元流 [词元1, 词元2, ...]
```

ES 内置的 `standard` analyzer 对中文是**逐字切分**：

```text
"七天无理由退货" -> ["七","天","无","理","由","退","货"]
```

这等于把"七天"拆成"七"和"天",搜"七天"时,所有含"七"或"天"的文档都会命中,精度极差。这就是中文必须上 IK 的原因。

### 2.2 IK 分词器（本项目用的）

IK 是中文社区最常用的 ES 中文分词插件。两个核心模式：

| 模式 | 切分策略 | 本项目用途 |
|---|---|---|
| `ik_smart` | 粗粒度，尽量切长词，不重复 | **查询时**用（`cs_ik_search`） |
| `ik_max_word` | 细粒度，把能切的都切出来，召回更全 | **建索引时**用（`cs_ik_index`） |

举例（IK 官方例子）：

```text
文本：中华人民共和国国歌

ik_smart：
  -> [中华人民共和国, 国歌]

ik_max_word：
  -> [中华人民共和国, 中华人民, 中华, 华人, 人民共和国, 人民, 共和国, 共和, 国歌, 国]
```

**为什么"索引细、查询粗"是中文 ES 的标配？**

```text
建索引用 ik_max_word（细）：
  把所有可能的词切出来都存进倒排索引。
  查询时无论用户怎么表达，命中的概率更高（召回率高）。

查询用 ik_smart（粗）：
  用户问题切得粗一点，避免把一个完整词切碎导致漏匹配。
  例如查询 "七天无理由"，ik_smart 切成 [七天无理由]，
  如果用 ik_max_word 可能切成 [七天, 无理由]，
  虽然都能命中，但粗切更符合用户意图。
```

### 2.3 本项目的对应代码

索引 mapping（`CustomerKnowledgeElasticsearchIndexService#buildIndexMappingJson`）：

```json
"settings": {
  "analysis": {
    "analyzer": {
      "cs_ik_index":  { "type": "custom", "tokenizer": "ik_max_word" },
      "cs_ik_search": { "type": "custom", "tokenizer": "ik_smart" }
    }
  }
}
```

字段绑定（同方法内）：

```json
"contentText": {
  "type": "text",
  "analyzer": "cs_ik_index",          // 建索引时用 ik_max_word
  "search_analyzer": "cs_ik_search"   // 查询时用 ik_smart
}
```

### 2.4 ★ 一个新手最常踩的坑：analyzer 在 mapping 里写，不在查询里写

很多教程会让你在查询 JSON 里加 `"analyzer": "ik_smart"`，本项目**没有这么做**。

本项目 `buildSearchJson` 里看不到任何 `analyzer` 字段，因为：

```text
当一个 text 字段在 mapping 里声明了 search_analyzer，
ES 查询时（match / multi_match / match_phrase）会自动用这个 search_analyzer 分词。
不需要在查询里重复指定。
```

只有当查询字段和 mapping 字段不一致，或者要用别的分词器时，才在查询里显式写 `analyzer`。本项目字段一致，所以省略。

### 2.5 怎么验证分词效果（开发必会）

用 `_analyze` API 直接看分词结果，是调试 ES 的第一手段：

```powershell
# 验证 ik_smart 可用
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:9200/_analyze' `
  -ContentType 'application/json' `
  -Body '{"analyzer":"ik_smart","text":"七天无理由退货政策"}'

# 验证 ik_max_word 可用
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:9200/_analyze' `
  -ContentType 'application/json' `
  -Body '{"analyzer":"ik_max_word","text":"七天无理由退货政策"}'
```

本项目 stage-13 阅读指南的"调试顺序"第 3 步就是这个。如果这个接口返回 `analyzer [ik_smart] not found`，说明 IK 插件没装好或版本不匹配（见 7.2）。

### 2.6 IK 的词典与扩展（进阶，了解即可）

IK 默认带一份词典，但企业都有自己的专有名词（产品名、内部黑话）。IK 支持：

- **自定义词典**：配置 `IKAnalyzer.cfg.xml` 加载外部词典文件（远程或本地）。
- **热更新**：远程词典定期拉取，不重启 ES 生效。

本项目当前没配自定义词典。如果未来客服知识库有大量品牌专有名词（如"京东自营""PLUS会员"）被切碎，就该上自定义词典。这是面试加分点。

---

## 3. Mapping（字段类型定义）

Mapping 相当于数据库的表结构。**建索引前必须想清楚 mapping**，因为：

> ⚠️ ES 的字段类型一旦建立就**不能修改**（只能 reindex 到新索引或加新字段）。这是和数据库很不一样的地方，新手常踩。

### 3.1 常用字段类型

| 类型 | 用途 | 本项目例子 |
|---|---|---|
| `text` | 全文搜索字段，会被分词 | `contentText`、`documentTitle`、`sectionTitle`、`sectionPath` |
| `keyword` | 精确匹配、排序、聚合，不分词 | `chunkType`、`chunkStatus`、`stableChunkKey` |
| `long` / `integer` | 数值 | `tenantId`、`chunkId` |
| `date` | 日期 | `updatedAt` |
| `boolean` | 布尔 | （本项目没用） |
| `float` / `double` | 浮点 | （向量不用 ES 存，本项目在 pgvector） |

### 3.2 ★ text vs keyword（新手最容易混淆）

这两个是 ES 字段类型的核心分水岭：

| 维度 | `text` | `keyword` |
|---|---|---|
| 是否分词 | 是，存进倒排索引 | 否，整个值当一个 term |
| 用途 | 全文搜索（`match`、`multi_match`）| 精确匹配（`term`）、排序、聚合 |
| 能不能模糊匹配 | 能，按词匹配 | 能，但只能 `prefix`/`wildcard`，性能差 |
| 例子 | "七天无理由退货政策" → 切词 | `chunkType="policy_clause"` 整串匹配 |

**本项目的处理**：需要搜索的文本（contentText 等）用 `text` + IK；需要精确过滤的（tenantId、status、chunkType）用 `long`/`keyword`。这正是 `buildIndexMappingJson` 里的设计。

### 3.3 keyword 子字段（multi-field）

`documentTitle` 和 `sectionTitle` 在本项目里同时需要"全文搜索"和"精确匹配/聚合"，所以用 multi-field：

```json
"documentTitle": {
  "type": "text",
  "analyzer": "cs_ik_index",
  "search_analyzer": "cs_ik_search",
  "fields": {
    "keyword": { "type": "keyword", "ignore_above": 256 }
  }
}
```

这样：
- `documentTitle` 走全文搜索（分词）。
- `documentTitle.keyword` 走精确匹配（不分词），且超过 256 字符的不索引（`ignore_above`，防止超长字符串浪费内存）。

### 3.4 本项目完整 mapping 一览

来自 `CustomerKnowledgeElasticsearchIndexService#buildIndexMappingJson`，简化版：

```text
tenantId / knowledgeSpaceId / chunkId / documentId / documentVersionId -> long
versionNo / pageStart / pageEnd                                       -> integer
documentKey / stableChunkKey / chunkType / chunkStatus
  / versionStatus / documentStatus / contentHash                       -> keyword
updatedAt                                                             -> date
documentTitle / sectionTitle                                          -> text(IK) + .keyword
sectionPath / contentText                                             -> text(IK)
```

设计思路：**filter 要用的字段全部用精确类型（long/keyword），should 打分要用的字段全部用 text(IK)**。这种"过滤字段 vs 打分字段"的类型分离，是后面查询 DSL 能干净拆分 filter/should 的前提。

### 3.5 dynamic mapping（避坑）

ES 默认 `dynamic: true`，往索引塞 mapping 里没有的字段，ES 会自动猜类型并加进 mapping。生产环境通常关掉（`dynamic: false` 或 `strict`），避免脏字段污染。本项目当前依赖 `PUT /index` 时带完整 mapping，新字段不会自动加进来，所以问题不大，但面试可以提一句。

---

## 4. 增删改：把数据写进 ES

### 4.1 本项目的写入方式

来自 `CustomerKnowledgeElasticsearchClient#indexDocument`：

```text
PUT /cs_knowledge_chunk_v1/_doc/{tenantId}_{chunkId}
Content-Type: application/json

{ "tenantId": 1, "chunkId": 961, "contentText": "...", ... }
```

几个关键点：

1. **文档 `_id` 用 `{tenantId}_{chunkId}`**（见 `toElasticsearchDocument`）。这是为了让写入**幂等**：同一个 chunk 重复 `rebuild`，会覆盖而不是新增。如果让 ES 自动生成 `_id`，每次 rebuild 都会多一份重复文档。
2. 用 `PUT` 而不是 `POST /_doc`（不带 id）：`PUT /_doc/{id}` 是"指定 id 的 upsert"，存在就覆盖。`POST /_doc` 是"让 ES 生成 id 新增"。
3. 本项目数据来源是 PG（`CsKnowledgeChunkMapper#selectActiveChunksForIndex`），ES 只是搜索副本。

### 4.2 refresh 机制（近实时的根源）

```text
写入文档
  -> 先进 ES 内存 buffer（不可搜）
  -> 每 1 秒（默认 refresh_interval）refresh 一次
  -> 进 segment（可搜）
```

所以写入后约 1 秒才能搜到。本项目 `rebuild` 后调 `_refresh` 强制立即可见（`CustomerKnowledgeElasticsearchClient#refresh`），否则接口返回了但搜不到，测试会困惑。

> ⚠️ 生产环境**不要每次写完都 `_refresh`**，会严重影响写入吞吐。批量导入场景应该 bulk 写完再 refresh 一次。本项目 rebuild 是低频管理操作，所以手动 refresh 可以接受。

### 4.3 删除

- 删单个文档：`DELETE /index/_doc/{id}`
- 删整个索引：`DELETE /index`（小心，不可恢复）
- 按查询删：`POST /index/_delete_by_query`

本项目没有"删除单个 chunk"的 ES 操作，因为 chunk 在 PG 里状态变了（DISABLED），下次 rebuild 时 ES 也会重建。如果要做实时同步，需要监听 PG 变更主动删 ES 文档。

### 4.4 更新（部分更新 vs 全量覆盖）

- 全量覆盖：`PUT /index/_doc/{id}` 带完整文档（本项目用的）。
- 部分更新：`POST /index/_doc/{id}/_update` 只传变化的字段。底层其实也是读出来合并再覆盖（Lucene segment 不可变），所以性能上没本质区别。

---

## 5. ★ 查询 DSL（Query DSL）—— 本项目最核心的章节

ES 查询用 JSON 表达，叫 Query DSL。本项目的查询在 `CustomerKnowledgeElasticKeywordSearchService#buildSearchJson`。这一节把这个 JSON 拆开讲透。

### 5.1 查询的两大类：Query context vs Filter context

这是 ES 查询最重要的概念，**没有之一**。

| 维度 | Query context（查询上下文）| Filter context（过滤上下文）|
|---|---|---|
| 是否打分 | **是**，算 `_score`（相关性）| **否**，只判断匹配/不匹配 |
| 是否走缓存 | 不走 | **走缓存**（filter cache），更快 |
| 典型场景 | "和查询词有多相关" | "是不是这个租户的、是不是 ACTIVE 的" |
| DSL 写法 | `must`、`should`、`must_not` 里的内容（bool query 的评分部分）| `filter` 里的内容 |

**本项目的体现**（`buildSearchJson` 第 102-144 行）：

```json
"query": {
  "bool": {
    "filter": [
      { "term": { "tenantId": 1 } },
      { "term": { "knowledgeSpaceId": 1 } },
      { "term": { "chunkStatus": "ACTIVE" } },
      { "term": { "versionStatus": "ACTIVE" } },
      { "term": { "documentStatus": "ACTIVE" } }
    ],
    "should": [
      { "multi_match": { ... } },
      { "match_phrase": { ... } }
    ],
    "minimum_should_match": 1
  }
}
```

设计意图：**"哪些文档属于这个租户/空间/状态"这种 yes/no 问题放 filter（快、可缓存、不打分）；"和查询词有多相关"放 should（打分）**。这是 ES 查询优化的第一原则。

### 5.2 term vs match（新手必看）

| 查询 | 含义 | 是否分词 | 用在 |
|---|---|---|---|
| `term` | 精确匹配整个值 | **否** | keyword 字段、数值、布尔 |
| `match` | 全文匹配，会分词 | **是** | text 字段 |

```text
// 正确：keyword 字段用 term
{ "term": { "chunkStatus": "ACTIVE" } }   ✅

// 错误：text 字段用 term（除非整个值刚好不分词就是目标，否则匹配不到）
{ "term": { "contentText": "七天无理由" } }   ❌ 几乎匹配不到

// 正确：text 字段用 match
{ "match": { "contentText": "七天无理由" } }   ✅ 会先分词再匹配
```

**新手大坑**：用 `term` 查 text 字段。因为 text 字段建索引时被分词了，存的是切出来的词，`term` 不分词直接匹配，大概率匹配不到。本项目所有 filter 字段都是 long/keyword，所以用 `term` 没问题。

### 5.3 match / multi_match / match_phrase

这是 should 部分用的三种全文查询：

**`match`**：单字段全文匹配。查询词会被分词，文档包含其中任意一个词就命中（默认 `operator: or`），多个词都命中分数更高。

**`multi_match`**：跨多个字段做 match。本项目用的：

```json
{
  "multi_match": {
    "query": "七天无理由退货条件",
    "type": "best_fields",
    "fields": ["contentText^3.0", "sectionTitle^2.0", "documentTitle^1.5", "sectionPath^1.2"]
  }
}
```

- `type: best_fields`（默认）：多个字段都算分，取**最高分**那个字段作为该文档得分。适合"同一个意思在哪个字段出现都算"。
- 其他 type：`most_fields`（分数相加，字段越多分越高）、`cross_fields`（把多字段当一个字段）、`phrase`（按短语匹配）。
- `^数字`：字段加权。`contentText^3.0` 表示 contentText 的得分乘 3。本项目正文权重最高，符合"正文命中比标题命中更说明相关"的直觉……但其实标题命中通常更精准，**这是个可调的取舍**（见 9.2 调优）。

**`match_phrase`**：要求词序连续，用于"完整短语"匹配。本项目对 contentText 和 sectionTitle 都加了 phrase 查询并 boost：

```json
{ "match_phrase": { "contentText": { "query": "...", "boost": 2.0 } } }
```

`match` 是"包含这些词就行"，`match_phrase` 是"这些词得按顺序连在一起"。后者更严格、更精准、分数更高。

> 注意：`match_phrase` 依赖分词后的 position 信息，IK 分词的粒度会影响 phrase 效果。`ik_smart` 粗切更适合 phrase。

### 5.4 bool query（组合查询）

本项目的查询核心是一个 `bool` query。bool query 有四种子句：

| 子句 | 含义 | 是否打分 |
|---|---|---|
| `must` | 必须匹配（AND） | 是 |
| `should` | 应该匹配（OR） | 是（至少满足 minimum_should_match 个）|
| `must_not` | 必须不匹配（NOT） | 否 |
| `filter` | 必须匹配（AND） | **否**（走缓存）|

本项目把租户/空间/状态这些**硬条件**放 `filter`（不打分、走缓存），把全文匹配放 `should`（打分）。**没用 `must`**，因为全文匹配如果放 must 会强制要求每个查询词都命中，召回率会暴跌；放 should + `minimum_should_match: 1` 是"至少命中一个就算"，召回更全。

### 5.5 minimum_should_match

```json
"minimum_should_match": 1
```

> ⚠️ **本项目这个字段绝对不能省**。

如果省了，当 `bool` 里同时有 `filter` 和 `should` 时，`should` 变成"可选加分项"——只满足 filter 的文档（即所有 ACTIVE chunk）都会返回，should 只是用来给这些文档排序。结果就是：返回一堆和查询词完全无关的 chunk，只是按相关性排序了。这等于"全表扫描 + 排序"，完全失去关键词检索意义。

加了 `minimum_should_match: 1`，强制 should 至少命中一个，才进入结果集。这是关键词召回的正确语义。

### 5.6 _source（只返回需要的字段）

```json
"_source": ["chunkId", "documentId", "contentText", ...]
```

ES 默认返回文档全部字段。本项目只取 RAG 需要的 11 个字段，**降低网络传输和反序列化开销**。生产环境大字段（如长正文）尤其要注意。

### 5.7 size / from（分页）

```json
"size": 80
```

- `size`：返回多少条（默认 10）。本项目 size = `keywordCandidates`（默认 80），是关键词召回的候选池大小，**不是最终 topK**。
- `from`：跳过多少条，用于深分页。

> ⚠️ **深分页陷阱**：`from + size` 不能超过 `index.max_result_window`（默认 10000）。`from=10000, size=10` 会报错。深分页要用 `search_after` 或 scroll API。本项目 size=80 不分页，没问题。

### 5.8 本项目查询 JSON 全貌（带注释）

把 `buildSearchJson` 的输出整理出来，每一行加注释：

```json
{
  "size": 80,                                  // 关键词召回池大小,不是最终topK
  "_source": [                                 // 只取需要的字段,省带宽
    "chunkId", "documentId", "documentVersionId",
    "documentTitle", "stableChunkKey", "chunkType",
    "sectionTitle", "sectionPath", "pageStart", "pageEnd",
    "contentText"
  ],
  "query": {
    "bool": {
      "filter": [                              // 硬过滤,不打分,走缓存
        { "term": { "tenantId": 1 } },         // 租户隔离
        { "term": { "knowledgeSpaceId": 1 } }, // 知识空间隔离
        { "term": { "chunkStatus": "ACTIVE" } },
        { "term": { "versionStatus": "ACTIVE" } },
        { "term": { "documentStatus": "ACTIVE" } }
        // chunkTypes 非空时还会加:
        // { "terms": { "chunkType": ["policy_clause","faq"] } }
      ],
      "should": [                              // 打分部分
        {
          "multi_match": {                     // 多字段全文匹配
            "query": "用户的问题",
            "type": "best_fields",
            "fields": [
              "contentText^3.0",               // 正文权重最高
              "sectionTitle^2.0",
              "documentTitle^1.5",
              "sectionPath^1.2"
            ]
          }
        },
        {
          "match_phrase": {                    // 正文短语匹配,精度更高
            "contentText": { "query": "用户的问题", "boost": 2.0 }
          }
        },
        {
          "match_phrase": {                    // 标题短语匹配
            "sectionTitle": { "query": "用户的问题", "boost": 1.5 }
          }
        }
      ],
      "minimum_should_match": 1                // ★ 必须至少命中一个should
    }
  }
}
```

读懂这个 JSON，本项目 ES 查询部分就过关了。

---

## 6. 相关性打分：BM25（理解为什么不能直接和向量相似度相加）

### 6.1 ES 的 _score 是什么

ES 每个命中的文档都会有一个 `_score`，表示和查询的相关性。默认打分算法是 **BM25**（Best Match 25，Lucene 6 起默认，之前是 TF-IDF）。

BM25 公式（简化版，单 term）：

```text
score = IDF(term) * ( tf * (k1 + 1) ) / ( tf + k1 * (1 - b + b * |D| / avgdl) )
```

- `tf`：term 在文档里出现次数（出现越多分越高，但有上限，不会无限涨）。
- `|D|`：文档长度。
- `avgdl`：所有文档平均长度。
- `IDF(term)`：term 的逆文档频率（越稀有分越高，"的"这种常用词 IDF 低）。
- `k1`、`b`：可调参数（默认 k1=1.2, b=0.75）。b 控制文档长度归一化强度。

直觉理解：
- 文档里出现稀有词 → 高分。
- 文档里反复出现某词 → 高分（但饱和）。
- 文档越短，同样的命中越值钱（避免长文档靠堆字数刷分）。

### 6.2 ★ 为什么 BM25 分数不能直接和向量相似度相加

这是本项目设计 Weighted RRF 的根本原因，也是面试必问点。

```text
向量相似度（cosine）：
  范围 0 ~ 1（本项目用 max(0, 1 - distance)）。
  0.85 已经是很高的相似度。

BM25 分数：
  范围不固定，0.x 到几十都有可能，取决于文档集合、查询词稀有度。
  一个稀有词命中可能给 8 分，一个常用词命中给 0.5 分。

如果直接相加：
  BM25 的 8 分会完全淹没向量的 0.85。
  结果变成"基本只看关键词召回"，向量召回白做了。
```

所以本项目用 **RRF（Reciprocal Rank Fusion，倒数排名融合）**：不看分数，只看排名。

### 6.3 RRF 公式（本项目用的是 Weighted 版）

来自 `CustomerKnowledgeHybridRetrievalService#fuseByWeightedRrf`：

```text
score = vectorWeight / (rrfK + vectorRank) + keywordWeight / (rrfK + keywordRank)

本项目默认:
  vectorWeight  = 1.0
  keywordWeight = 1.15   // 中文编号/专名场景,关键词略加权
  rrfK          = 60     // 平滑常数,常见取值 60
```

要点：
1. **只看 rank（排名），不看原始分数**。两路都各自排好序，第 1 名贡献 `weight/(60+1)`，第 2 名贡献 `weight/(60+2)`……
2. **rrfK=60 是经验值**，作用是让前几名和后面的差距不要过大（"反过来的"指数衰减）。
3. **同一个 chunk 两路都命中，分数相加**。所以"语义相关 + 字面命中"的 chunk 排名最靠前，这正是混合检索的价值。
4. **加权**：`keywordWeight=1.15` 略高于向量，因为客服场景里业务编号、产品名、专有名词的字面匹配特别重要（"PLUS-887" 这种向量不一定能学到位）。

> 对比朴素 RRF：朴素 RRF 两路权重都是 1。Weighted RRF 允许按场景调权，本项目调高关键词权重是针对中文客服场景的优化。

---

## 7. 部署与运维：本项目的 Docker + IK

### 7.1 Dockerfile

来自 `docker/elasticsearch-ik/Dockerfile`：

```dockerfile
FROM docker.elastic.co/elasticsearch/elasticsearch:8.11.3

# IK 插件版本必须和 Elasticsearch 版本完全一致，否则容器启动时会拒绝加载插件。
RUN elasticsearch-plugin install --batch \
    https://get.infini.cloud/elasticsearch/analysis-ik/8.11.3
```

构建命令（stage-13 summary 里的真实验收）：

```powershell
docker build -t ai-elasticsearch-ik:8.11.3 docker/elasticsearch-ik
```

### 7.2 ★ IK 版本必须和 ES 版本严格一致

这是 IK 最常见的坑。ES 启动时会校验插件的 `elasticsearch.version`，不一致直接拒绝加载插件：

```text
ERROR: plugin [analysis-ik] is incompatible with version [8.11.3]; was designed for version [8.x.x]
```

而且 IK 的版本号发布有时比 ES 官方晚几天，新 ES 出来不一定有对应 IK。**所以选 ES 版本时先确认 IK 有没有对应版本**。本项目选 8.11.3 就是因为这个版本 IK 支持稳定。

### 7.3 ES 8.x 的安全配置（本项目绕过了）

ES 8.x 默认开启安全（TLS + authentication），首次启动会生成 elastic 账号密码。本项目是本地开发，**通过设置环境变量关掉了安全**：

```text
xpack.security.enabled=false
xpack.security.transport.ssl.enabled=false
xpack.security.http.ssl.enabled=false
```

（实际通过 `docker run -e` 传入，或者 docker-compose 配置。本项目用 docker run。）

> 生产环境**绝对不能**关 security。面试如果被问"ES 8 和 7 有什么区别"，第一个答安全默认开启。

### 7.4 内存与 JVM

ES 是 JVM 应用，默认堆内存 1G。生产建议：
- 堆内存 = 物理内存的 50%（剩下给 Lucene 的 mmap 文件缓存）。
- 堆内存和物理内存都不超过 32G（压缩指针上限）。
- `-Xms` 和 `-Xmx` 设成一样，避免动态调整。

本项目本地开发 1G 堆够用。面试可提。

### 7.5 启动后验证

```powershell
# 1. ES 是否起来
Invoke-RestMethod -Uri 'http://127.0.0.1:9200'
# 返回 version.number 应为 8.11.3

# 2. IK 是否装好
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:9200/_analyze' `
  -ContentType 'application/json' `
  -Body '{"analyzer":"ik_smart","text":"测试"}'
```

这两步是 stage-13 阅读指南"调试顺序"的前两步，ES 排障第一步永远是确认服务+插件可用。

---

## 8. 本项目 ES 代码逐文件导读

现在把项目里 ES 相关的类串一遍，按调用顺序。

### 8.1 调用链总览

```text
[建索引侧]
CustomerKnowledgeRagController#rebuildElasticsearch
  -> CustomerKnowledgeElasticsearchIndexService#rebuildKnowledgeSpace
     -> requireElasticsearchEnabled          // enabled=false 直接报错
     -> ensureIndex                          // 索引不存在则建
        -> CustomerKnowledgeElasticsearchClient#indexExists
        -> CustomerKnowledgeElasticsearchClient#createIndex  // 带 mapping
     -> CsKnowledgeChunkMapper#selectActiveChunksForIndex    // 从 PG 拉数据
     -> indexRecords                         // 逐条 PUT 进 ES
        -> toElasticsearchDocument           // 文档 _id = {tenantId}_{chunkId}
        -> CustomerKnowledgeElasticsearchClient#indexDocument
     -> CustomerKnowledgeElasticsearchClient#refresh         // 强制立即可搜

[查询侧]
CustomerKnowledgeHybridRetrievalService#retrieve
  -> keywordSearchService.search
     -> CustomerKnowledgeElasticKeywordSearchService#search
        -> buildSearchJson                   // 构造 bool query
        -> CustomerKnowledgeElasticsearchClient#search       // POST /_search
        -> parseHits                         // _score 存 keywordScore, i+1 当 keywordRank
```

### 8.2 CustomerKnowledgeElasticsearchProperties（配置类）

`customer/rag/config/CustomerRagElasticsearchProperties.java`，绑定 `application.yml` 的 `customer.rag.elasticsearch.*`：

```yaml
customer:
  rag:
    elasticsearch:
      enabled: true
      base-url: http://127.0.0.1:9200
      index-name: cs_knowledge_chunk_v1
      keyword-candidates: 80
      timeout-ms: 3000
```

设计点：
- `index-name: cs_knowledge_chunk_v1` 带 `_v1` 后缀，方便日后 mapping 改了用 `_v2` + alias 平滑切换（这是 ES mapping 不可变逼出来的最佳实践）。
- `timeout-ms: 3000` 是关键词召回的超时。ES 慢或挂时，3 秒后失败被 catch，降级为纯向量召回，不会拖垮整个 RAG 请求。

### 8.3 CustomerKnowledgeElasticsearchClient（HTTP 封装）

最底层，用 Spring 的 `RestClient`（不是 ES Java Client）直接打 HTTP。提供 5 个方法：

| 方法 | ES API | 作用 |
|---|---|---|
| `indexExists` | `HEAD /{index}` | 索引是否存在 |
| `createIndex` | `PUT /{index}` | 建索引（带 settings + mappings）|
| `indexDocument` | `PUT /{index}/_doc/{id}` | 写文档（幂等覆盖）|
| `refresh` | `POST /{index}/_refresh` | 强制 refresh，立即可搜 |
| `search` | `POST /{index}/_search` | 查询，返回 JsonNode |

**为什么不用 ES 官方 Java Client？** 类注释说得很直白：用原生 HTTP API 更贴近 ES 官方文档，便于学习和排查；不用引入额外重型依赖；JSON 用 Jackson 手工构造，控制力强。

> 这个选择有取舍：好处是学习友好、依赖少、能完整看到每个 HTTP 请求；坏处是没有官方 client 的类型安全、连接池、自动重试。生产高并发场景建议用官方 `ElasticsearchClient`（8.x 的 Java Client，基于 RestClient）。本项目是学习项目，手写 HTTP 合理。

### 8.4 CustomerKnowledgeElasticsearchIndexService（索引生命周期）

- `rebuildKnowledgeSpace`：从 PG 全量重建 ES（管理接口）。
- `ensureIndex`：建索引 + mapping。
- `buildIndexMappingJson`：定义 IK analyzer + 字段类型（见 3.4）。
- `toElasticsearchDocument`：chunk → ES 文档 JSON，`_id = {tenantId}_{chunkId}`。

### 8.5 CustomerKnowledgeElasticKeywordSearchService（关键词召回）

- `search`：入口。
- `buildSearchJson`：构造查询 JSON（见 5.8）。
- `parseHits`：解析 ES 响应。`keywordRank = i+1`（因为 ES 已按 `_score` 降序），`keywordScore = hit._score`（BM25 分，**只用于调试展示，不参与 RRF 融合**）。

---

## 9. ES 的优劣势（面试 / 选型必背）

### 9.1 优势

| 优势 | 说明 | 本项目体现 |
|---|---|---|
| **全文检索强** | 倒排索引 + BM25，关键词搜索远超 SQL `LIKE` | IK 中文分词 + 字段加权 + phrase |
| **近实时** | 写入 1 秒可搜 | rebuild 后手动 refresh |
| **查询灵活** | Query DSL 支持极其复杂的组合查询 | bool + filter + should + multi_match |
| **聚合能力强** | facets/aggregations，可做统计分析 | 本项目没用到（只做检索） |
| **分布式扩展** | 分片 + 副本，水平扩展 | 本项目单节点，没用 |
| **生态成熟** | Kibana 可视化、Logstash 数据管道、Beats 采集 | 本项目没用，但生态是选型加分点 |
| **filter 可缓存** | filter context 结果缓存，重复查询极快 | tenant/space/status 过滤走 filter |

### 9.2 劣势 / 不适合的场景

| 劣势 | 说明 | 本项目的应对 |
|---|---|---|
| **不擅长向量语义检索** | ES 8.x 有 kNN（dense_vector），但效果和性能不如专用向量库 | 向量放 pgvector，ES 只管关键词 |
| **强一致性弱** | 近实时，写入有延迟；最终一致 | PG 是数据真相，ES 可重建 |
| **资源消耗大** | JVM 堆 + Lucene 文件缓存，吃内存 | 本地开发 1G 堆 |
| **mapping 不可变** | 字段类型改不了，要 reindex | index-name 带 `_v1`，未来 `_v2` + alias 切换 |
| **事务支持差** | 没有 ACID 事务 | 业务数据在 PG，ES 不参与事务 |
| **学习曲线陡** | DSL 复杂、分词、分片、副本概念多 | 本文就是为降低这个曲线写的 |
| **运维复杂** | 集群管理、版本升级、插件兼容（IK） | 本项目单节点，简化 |

### 9.3 ES vs 向量库（pgvector / Milvus / Qdrant）对比

这是 RAG 选型的高频面试题：

| 维度 | Elasticsearch | pgvector | Milvus / Qdrant 等专用向量库 |
|---|---|---|---|
| 关键词搜索 | ★★★★★ 强 | 弱（要 trigram 等扩展） | 弱 |
| 向量搜索 | ★★★ 中（dense_vector + kNN）| ★★★★ 强 | ★★★★★ 最强 |
| 混合检索 | 支持（自身 RRF）| 要自己写融合 | 部分支持 |
| 事务 | 无 | 有（PG ACID）| 无 |
| 运维复杂度 | 高 | 低（就是 PG）| 中 |
| 适合规模 | 千万级文档 | 百万级向量 | 亿级向量 |

**本项目选择 pgvector（向量）+ ES（关键词）+ RRF（融合）**：
- pgvector 让向量数据和业务数据在同一个 PG 库，事务一致、运维简单。
- ES 专门做中文关键词召回，发挥 IK 优势。
- RRF 在 Java 层融合，灵活可控。

为什么不直接用 ES 的 kNN 一站式？因为：(1) pgvector 的 HNSW 索引性能稳定；(2) 向量和业务数据同库便于 active version 过滤；(3) 学习项目要展示混合检索原理，而不是黑盒。

---

## 10. 生产环境注意事项（避坑清单）

### 10.1 mapping 设计

1. **建索引前想清楚 mapping**，类型不可改。
2. **filter 字段用 keyword/数值，全文字段用 text + 分词器**，分开。
3. **关 dynamic 或用 strict**，防止脏字段。
4. **index-name 带版本号**（`_v1`），未来好切换。
5. **keyword 字段加 `ignore_above`**，防超长字符串。

### 10.2 查询性能

1. **能放 filter 就别放 must/query**，filter 走缓存不打分。
2. **避免 `wildcard` 前缀通配**（`*关键词`），会全表扫。本项目没用。
3. **深分页用 search_after**，别用 `from + size`。
4. **size 别设太大**，本项目 80 是召回池，最终 topK 在 Java 层截。
5. **`_source` 只取需要的字段**，本项目就是这么做的。
6. **超时设置**：本项目 3000ms，避免 ES 慢拖垮调用方。

### 10.3 中文分词

1. **IK 版本严格匹配 ES 版本**。
2. **索引用 ik_max_word，查询用 ik_smart**（本项目做法）。
3. **专有名词上自定义词典**（本项目没做，是未来优化点）。
4. **用 `_analyze` API 调试分词效果**，别瞎猜。

### 10.4 数据一致性

1. **PG 是真相，ES 是副本**，本项目正是这么定位的。
2. **rebuild 是全量重建**，适合低频管理操作；实时同步要监听 PG 变更（CDC 或应用层双写）。
3. **写入后 refresh 才能搜到**，批量导入场景用 bulk + 一次 refresh，别每条 refresh。

### 10.5 容错与降级

本项目做得很好，值得学习：

```text
ES 不可用时：
  -> keywordSearchService.search 抛异常
  -> HybridRetrievalService catch 住
  -> keywordAvailable=false, 记录 keywordFallbackReason 到 trace
  -> 继续用向量召回 + RRF（只有一路）+ Rerank
  -> 整个 RAG 请求不失败, 只是少了关键词路
```

这是把 ES 当"可降级组件"而不是"强依赖"。生产 RAG 必须这么设计，否则 ES 抖一下整个客服就瘫了。

### 10.6 安全

1. **生产必须开 security**（TLS + 认证 + RBAC）。
2. **不要把 9200 暴露到公网**。
3. **用专用账号，最小权限**。

### 10.7 监控

生产必备指标：
- 查询延迟（`_search` 耗时分布）。
- 写入速率。
- JVM 堆使用率、GC。
- segment 数量、刷新时长。
- IK 分词异常率。

---

## 11. ★ 面试八股文（高频题 + 标准答 + 项目体现 + 追问）

### 题 1：为什么 RAG 要用混合检索（向量 + 关键词），不能只用向量？

**标准答案**：

```text
1. 向量检索擅长语义相似:"退货政策" 和 "退款规则" 语义相近,向量能召回。
2. 向量检索弱在精确字面匹配:业务编号 "PLUS-887"、产品名 "iPhone15"、人名,
   这些词向量模型不一定学到位,可能召不回。
3. 关键词检索(BM25)擅长字面精确匹配:编号、专名、缩写,字面命中即可。
4. 关键词检索弱在语义:同义词、近义词、换种说法就召不回。
5. 混合检索取两者之长:语义相关 + 字面精确,用 RRF 融合。
6. 实践中纯向量召回率比混合检索低 10-30%(看场景),混合检索是生产 RAG 标配。
```

**本项目体现**：

```text
1. pgvector 做向量召回(语义),ES+IK 做关键词召回(字面)。
2. Weighted RRF 融合,keywordWeight=1.15 略高,因为客服场景专名/编号多。
3. trace 里能同时看到 vectorCandidates 和 keywordCandidates,可对比两路效果。
```

**追问：RRF 为什么不直接用分数相加？**

见 6.2：BM25 分数量纲和向量相似度不同（BM25 可能几十，向量 0~1），直接加会被 BM25 淹没。RRF 只看 rank 不看分数，量纲无关。

---

### 题 2：ES 的 filter 和 query（must/should）有什么区别？为什么过滤条件要放 filter？

**标准答案**：

```text
1. filter 不打分,只判断 yes/no;query(must/should)会算 _score 相关性。
2. filter 结果会被 ES 缓存(filter cache),重复查询极快;query 不缓存。
3. filter 不参与相关性计算,不影响排序。
4. 所以"租户隔离、状态过滤"这种纯条件判断必须放 filter,既快又不污染分数。
5. 全文匹配放 should/must,需要打分排序。
```

**本项目体现**：

```text
buildSearchJson 里:
  filter: tenantId / knowledgeSpaceId / chunkStatus / versionStatus / documentStatus
  should: multi_match / match_phrase (打分)
两者职责分离,是 ES 查询优化的第一原则。
```

**追问：filter 缓存原理？**

ES 把 filter 命中的文档 ID 用 bitmap 缓存。下次同样 filter 直接用 bitmap 求交集，跳过倒排索引查找。所以重复 filter 查询（如租户隔离）几乎免费。

---

### 题 3：什么是倒排索引？为什么 ES 全文搜索比 SQL LIKE 快？

**标准答案**：

```text
1. 倒排索引:把"文档包含哪些词"反过来建索引,变成"词出现在哪些文档"。
2. 结构:term -> [文档ID列表 + 词频 + 位置]。
3. 查询时,查询词分词成 term,直接 O(1) 查倒排索引拿到候选文档,不用扫全表。
4. SQL LIKE '%关键词%' 是全表扫描,O(n),数据量大慢得无法接受。
5. 倒排索引还能算 BM25(用到词频、文档频率),LIKE 只能 true/false。
```

**本项目体现**：

```text
IK 把 contentText 分词后,每个词建倒排索引。
查询 "七天无理由" 时,IK 切成 [七天, 无理由],各自查倒排索引,
合并候选文档,按 BM25 打分排序返回。
```

**追问：倒排索引怎么处理短语匹配（phrase）？**

倒排索引除了词频，还存 position（词在文档第几个位置）。`match_phrase` 用 position 判断词序是否连续。所以 phrase 查询比 match 慢，但精度高。

---

### 题 4：IK 的 ik_max_word 和 ik_smart 有什么区别？为什么本项目索引用前者、查询用后者？

**标准答案**：

```text
1. ik_max_word:细粒度,把能切的词都切出来,召回率高。
   "中华人民共和国" -> [中华人民共和国, 中华人民, 中华, 华人, ...]
2. ik_smart:粗粒度,尽量切长词,不重复,精度高。
   "中华人民共和国" -> [中华人民共和国]
3. 索引用 ik_max_word:把所有可能的词都存进倒排索引,
   查询时无论用户怎么表达,命中概率高。
4. 查询用 ik_smart:用户问题切粗,符合意图,避免过度切分丢召回。
5. 这是中文 ES 的标配:"索引细、查询粗"。
```

**本项目体现**：

```text
buildIndexMappingJson:
  cs_ik_index  -> ik_max_word (建索引)
  cs_ik_search -> ik_smart    (查询)
contentText 等字段绑定 analyzer=cs_ik_index, search_analyzer=cs_ik_search。
```

**追问：IK 版本和 ES 版本不一致会怎样？**

ES 启动时校验插件版本，不一致直接拒绝加载，插件不生效。所以选 ES 版本前先确认 IK 有对应版本。

---

### 题 5：BM25 和 TF-IDF 有什么区别？BM25 解决了什么问题？

**标准答案**：

```text
1. TF-IDF:词频 * 逆文档频率。词频无限增长,长文档堆词数刷分。
2. BM25 在 TF-IDF 基础上:
   - 词频饱和:tf 经过 (k1+1)/(tf+k1) 调整,不会无限涨。
   - 文档长度归一化:b 参数惩罚长文档。
3. BM25 是 Lucene 6 起的默认打分算法。
4. 参数:k1 控制词频饱和速度(默认1.2),b 控制长度归一化强度(默认0.75)。
```

**追问：本项目为什么不用 BM25 分数直接和向量相似度相加？**

见 6.2，量纲不同。RRF 只看 rank 解决。

---

### 题 6：ES 的 text 和 keyword 类型有什么区别？什么时候用哪个？

**标准答案**：

```text
1. text:会被分词,存进倒排索引,用于全文搜索(match/multi_match)。
2. keyword:不分词,整个值当一个 term,用于精确匹配(term)、排序、聚合。
3. 选择:要全文搜用 text,要精确匹配/聚合用 keyword。
4. multi-field:一个字段同时要全文搜和精确匹配,用 fields 配 keyword 子字段。
5. 大坑:用 term 查 text 字段,几乎匹配不到(因为 text 被分词了)。
```

**本项目体现**：

```text
contentText -> text(IK),全文搜索。
chunkStatus/tenantId -> keyword/long,精确过滤。
documentTitle -> text(IK) + .keyword 子字段,既能搜又能聚合排序。
```

---

### 题 7：你的 RAG 系统里 ES 挂了会怎么样？怎么保证可用性？

**标准答案（本项目答法，强项）**：

```text
1. ES 被设计成"可降级组件",不是强依赖。
2. PG 是唯一数据真相,ES 是可重建的搜索副本。
3. ES 挂了:
   - keywordSearchService.search 抛异常。
   - HybridRetrievalService catch 住,keywordAvailable=false。
   - 继续走向量召回 + RRF(只有一路)+ Rerank。
   - 整个 RAG 请求不失败,只是少了关键词路,精度略降但可用。
4. ES 恢复后,调 rebuild 接口从 PG 全量重建索引。
5. trace_json 记录 keywordAvailable=false 和 keywordFallbackReason,可监控告警。
```

这是生产 RAG 的正确容错设计。

**追问：为什么不直接让 ES 失败导致请求失败？**

客服场景可用性优先。少一路召回精度降一点,但用户还能拿到答案；如果直接 500,用户体验崩塌。降级比报错好。

---

### 题 8：ES 的 refresh 机制是什么？为什么写入后不能立即搜到？

**标准答案**：

```text
1. ES 写入先进内存 buffer(不可搜)。
2. 每隔 refresh_interval(默认1秒)refresh 一次,buffer 写成 segment,才可搜。
3. 所以写入到可搜有约1秒延迟,这叫"近实时"。
4. 强制立即可搜:手动 POST /index/_refresh。但频繁 refresh 影响写入吞吐。
5. segment 是不可变的,refresh 产生新 segment,旧的定期 merge。
```

**本项目体现**：

```text
rebuildKnowledgeSpace 全量写入后调 _refresh,保证接口返回后立即可搜(便于测试)。
生产实时写入场景不应该每条 refresh,应该批量+bulk。
```

---

### 题 9：如何调试 ES 的分词和查询？

**标准答案**：

```text
1. _analyze API:看分词结果。
   POST /_analyze {"analyzer":"ik_smart","text":"七天无理由"}
2. _search 加 explain:true:看每个命中的打分细节(哪部分贡献了多少分)。
3. Kibana Dev Tools:交互式调试 DSL。
4. 看索引 mapping:GET /index/_mapping。
5. 看索引 settings:GET /index/_settings。
```

本项目调试顺序（stage-13 阅读指南）：

```text
1. docker ps 确认 ES 容器在跑。
2. GET / 确认 ES 可访问。
3. POST /_analyze 确认 ik_smart/ik_max_word 可用。
4. POST /rebuild 确认数据写入。
5. POST /chat 看 trace 里 keywordCandidates。
```

---

### 题 10：为什么本项目不用 ES 官方 Java Client，而是手写 RestClient？

**标准答案（项目取舍）**：

```text
理由(学习项目视角):
1. 手写 HTTP + JSON 更贴近 ES 官方文档,便于学习每个 API 的真实形态。
2. 不引入官方 client 的重型依赖和版本绑定。
3. Jackson 手工构造 JSON,控制力强,DSL 细节看得见。

取舍:
1. 失去官方 client 的类型安全、连接池、自动重试。
2. 生产高并发场景建议用官方 ElasticsearchClient(8.x,基于RestClient)。
3. 本项目是学习导向,手写 HTTP 合理;生产项目该上官方 client。
```

---

## 12. 动手练习（建议跑一遍）

读完上面，建议做这几个练习巩固：

### 练习 1：验证 IK 分词

```powershell
# 启动 ES 后
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:9200/_analyze' `
  -ContentType 'application/json' `
  -Body '{"analyzer":"ik_smart","text":"七天无理由退货政策"}'

Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:9200/_analyze' `
  -ContentType 'application/json' `
  -Body '{"analyzer":"ik_max_word","text":"七天无理由退货政策"}'
```

对比两种切词结果，理解"索引细、查询粗"。

### 练习 2：手动 rebuild 并查询

```powershell
# 1. 重建索引
Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/rag/elasticsearch/rebuild' `
  -ContentType 'application/json' `
  -Body '{"tenantId":1,"knowledgeSpaceId":1}'

# 2. 直接查 ES(绕过 Java 层,看原始结果)
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:9200/cs_knowledge_chunk_v1/_search' `
  -ContentType 'application/json' `
  -Body '{"size":3,"query":{"bool":{"filter":[{"term":{"tenantId":1}}],"should":[{"match":{"contentText":"退货"}}],"minimum_should_match":1}}}'
```

看返回的 `_score`，理解 BM25。

### 练习 3：看 mapping

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:9200/cs_knowledge_chunk_v1/_mapping' | ConvertTo-Json -Depth 10
```

对照本文 3.4，确认每个字段的 analyzer 绑定。

### 练习 4：用 explain 看打分细节

```powershell
$body = @{
  size = 1
  explain = $true
  query = @{
    bool = @{
      filter = @(@{ term = @{ tenantId = 1 } })
      should = @(@{ match = @{ contentText = "七天无理由退货" } })
      minimum_should_match = 1
    }
  }
} | ConvertTo-Json -Depth 10

Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:9200/cs_knowledge_chunk_v1/_search' `
  -ContentType 'application/json' -Body $body | ConvertTo-Json -Depth 10
```

看 `_explanation` 字段，BM25 的每个 term 怎么贡献分数一目了然。

### 练习 5：调 RRF 权重做对比

改 `application.yml`：

```yaml
customer:
  rag:
    retrieval:
      vector-weight: 1.0
      keyword-weight: 1.15   # 试着改成 0.8 或 1.5,看 trace 里 rrfCandidates 顺序变化
```

重启，问同一个问题，对比 `trace_json.rrfCandidates` 的排名变化，直观感受权重对融合的影响。

---

## 13. 一页速查表（贴墙用）

```text
┌─────────────────────────────────────────────────────────────┐
│ ES 核心概念速查                                              │
├─────────────────────────────────────────────────────────────┤
│ Index     = 数据库         本项目: cs_knowledge_chunk_v1    │
│ Document  = 一行(JSON)     本项目: 一个 chunk 一个 _doc      │
│ Mapping   = 表结构         本项目: buildIndexMappingJson    │
│ Query DSL = SQL(JSON形)    本项目: buildSearchJson          │
│                                                              │
│ 倒排索引: term -> [文档列表+词频+位置], O(1)查词            │
│                                                              │
│ 分词器(Analyzer) = CharFilter + Tokenizer + TokenFilter     │
│ 本项目: IK, ik_max_word(索引) + ik_smart(查询)              │
│                                                              │
│ filter: 不打分,走缓存,放租户/状态过滤                       │
│ should: 打分,放全文匹配                                     │
│ minimum_should_match:1: 必须命中至少一个should              │
│                                                              │
│ BM25 = ES默认打分, 词频饱和+文档长度归一化                  │
│   _score 范围不固定, 不能直接和向量相似度相加               │
│                                                              │
│ RRF = 只看rank不看分数, score=weight/(K+rank)               │
│   本项目: vectorWeight=1.0, keywordWeight=1.15, rrfK=60     │
│                                                              │
│ text: 分词,全文搜索; keyword: 不分词,精确匹配               │
│ term: 查keyword/数值; match: 查text                         │
│                                                              │
│ refresh: 写入1秒后可搜, 手动 POST /_refresh 立即可搜        │
│                                                              │
│ 容错: ES可降级, PG是真相, ES挂了走纯向量, rebuild可重建     │
└─────────────────────────────────────────────────────────────┘
```

---

## 14. 下一步学习建议

1. **先把本文第 5、6 节（查询 DSL + BM25/RRF）吃透**，这是本项目 ES 部分的灵魂。
2. **跑一遍第 12 节练习**，特别是 `_analyze` 和 `explain`，亲眼看到分词和打分。
3. **读官方文档**：Elasticsearch Guide 8.11 的 Query DSL、Text analysis、Mapping 三章。
4. **进阶**：dense_vector + kNN（ES 自己的向量检索）、aggregations（聚合分析）、search_after（深分页）。
5. **对比学习**：用同样的查询在 pgvector（trigram + 向量）上跑一遍，理解为什么本项目要双库。

读完这一份 + 跑完练习 + 回头看 stage-13 代码，ES 这块就能在面试里站得住了。
