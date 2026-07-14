# 第五阶段 步骤 5：混合检索（向量 + BM25 + RRF）学习指南

完成时间：2026-06-16
状态：✅ 已实现并编译通过

---

## 一、先给结论

这一步已经把 RAG 检索从“单路向量检索”升级成“企业级混合检索”：

```text
用户问题
  ↓
向量检索：pgvector HNSW，解决语义相似
  ↓
关键词检索：PostgreSQL tsvector + ts_rank_cd，解决精确词命中
  ↓
RRF 融合：按排名合并两路结果，解决分数量纲不同
  ↓
最终 topK chunk 注入 Prompt
```

核心代码入口：

```text
src/main/java/com/example/aiagent/service/RagChatService.java
  → HybridSearchService.searchWithTrace()
  → VectorSearchService.searchWithTrace()
  → KeywordSearchService.searchWithTrace()
  → RRF 融合
```

---

## 二、为什么必须学混合检索

单纯向量检索的问题：

```text
优点：
  能理解语义，比如“休年假”≈“带薪年休假”

缺点：
  容易假阳性，比如“当兵有什么好处”也可能和“员工福利”相似度偏高
  对精确关键词不敏感，比如“BGE-reranker-v2-m3”这种专有词
```

单纯关键词检索的问题：

```text
优点：
  精确词命中强，比如“试用期”“病假工资”“报销比例”

缺点：
  不理解同义表达，比如“休息年限假”可能搜不到“带薪年休假”
```

混合检索的价值：

```text
向量检索负责“语义召回”
关键词检索负责“字面召回”
RRF 负责“公平融合”
```

---

## 三、本次新增和修改的文件

```text
新增：
  src/main/java/com/example/aiagent/pgmapper/dto/ChunkKeywordResult.java
  src/main/java/com/example/aiagent/service/KeywordSearchService.java
  src/main/java/com/example/aiagent/service/HybridSearchService.java
  docs/study-notes/stage-05-step5-hybrid-search.md

修改：
  src/main/java/com/example/aiagent/pgmapper/PgKnowledgeChunkMapper.java
  src/main/java/com/example/aiagent/config/RagProperties.java
  src/main/resources/application.yml
  src/main/java/com/example/aiagent/dto/RagTrace.java
  src/main/java/com/example/aiagent/service/VectorSearchService.java
  src/main/java/com/example/aiagent/service/RagChatService.java
  src/main/java/com/example/aiagent/controller/KnowledgeBaseController.java
```

---

## 四、第一遍阅读顺序

按这个顺序读，不要反过来：

```text
1. application.yml
   看 keyword-candidates 和 rrf-k 配置

2. RagProperties.java
   看配置如何绑定到 Java 对象

3. PgKnowledgeChunkMapper.java
   看 searchByKeyword SQL

4. KeywordSearchService.java
   看 PostgreSQL 全文检索结果如何转成 SearchResult

5. HybridSearchService.java
   看向量结果、关键词结果如何用 RRF 融合

6. RagTrace.java
   看 vectorScores / keywordScores / hybridScores 三类调试数据

7. RagChatService.java
   看 RAG 主流程如何从 VectorSearchService 切到 HybridSearchService

8. KnowledgeBaseController.java
   看 /api/knowledge/search/debug 如何返回混合检索 trace
```

---

## 五、断点学习路线

### 断点 1：RagChatService.chat

文件：

```text
src/main/java/com/example/aiagent/service/RagChatService.java
```

断点位置：

```text
hybridSearchService.searchWithTrace(question, request.getTopK())
```

观察：

```text
question 是用户原始问题
topK 默认是 3
这一步还没有调用大模型，只是在检索资料
```

### 断点 2：HybridSearchService.searchWithTrace

文件：

```text
src/main/java/com/example/aiagent/service/HybridSearchService.java
```

重点看这两行：

```java
VectorSearchService.SearchWithTrace vector = vectorSearchService.searchWithTrace(query, topK);
KeywordSearchService.SearchWithTrace keyword = keywordSearchService.searchWithTrace(query, topK);
```

观察：

```text
vectorResults：向量检索结果
keywordResults：关键词检索结果
两路结果可能有重复 chunkId，也可能完全不同
```

### 断点 3：KeywordSearchService.searchWithTrace

文件：

```text
src/main/java/com/example/aiagent/service/KeywordSearchService.java
```

重点看：

```java
List<ChunkKeywordResult> candidates = chunkMapper.searchByKeyword(query, candidateLimit);
```

观察：

```text
candidateLimit 来自 llm.rag.keyword-candidates
candidates 是 PostgreSQL 全文检索返回的候选
keywordScore 是 ts_rank_cd 算出来的分数
```

### 断点 4：PgKnowledgeChunkMapper.searchByKeyword

文件：

```text
src/main/java/com/example/aiagent/pgmapper/PgKnowledgeChunkMapper.java
```

SQL 核心：

```sql
websearch_to_tsquery('simple', #{query})
tsv @@ query.q
ts_rank_cd(tsv, query.q) AS keyword_score
```

观察：

```text
tsv @@ query.q 表示 chunk 的全文索引命中了查询词
ts_rank_cd 表示关键词相关性分数
ORDER BY keyword_score DESC 表示关键词相关性越高越靠前
```

提醒：

```text
当前 simple 配置对中文分词不强，这是学习混合检索架构用的；生产中文检索可换 zhparser 或 Elasticsearch。
```

### 断点 5：RRF 融合

文件：

```text
src/main/java/com/example/aiagent/service/HybridSearchService.java
```

重点看：

```java
candidate.vectorRrfScore = candidate.vectorRank == null ? 0.0 : rrfScore(rrfK, candidate.vectorRank);
candidate.keywordRrfScore = candidate.keywordRank == null ? 0.0 : rrfScore(rrfK, candidate.keywordRank);
candidate.finalScore = candidate.vectorRrfScore + candidate.keywordRrfScore;
```

观察：

```text
vectorRank：该 chunk 在向量检索里的名次
keywordRank：该 chunk 在关键词检索里的名次
finalScore：两路 RRF 分数相加
```

---

## 六、RRF 必须手算一遍

公式：

```text
RRF(chunk) = Σ 1 / (k + rank_i)
```

本项目默认：

```text
k = 60
rank 从 1 开始
```

示例：

```text
chunk A：
  向量排名第 1
  关键词排名第 3

chunk B：
  向量排名第 2
  关键词没命中

chunk C：
  向量没命中
  关键词排名第 1
```

计算：

```text
chunk A = 1/(60+1) + 1/(60+3)
        = 0.01639 + 0.01587
        = 0.03226

chunk B = 1/(60+2)
        = 0.01613

chunk C = 1/(60+1)
        = 0.01639
```

结论：

```text
chunk A 同时被两路检索命中，所以排第一。
chunk C 虽然只被关键词命中，但关键词第一名比向量第二名略高。
```

这就是 RRF 的核心：**不比较原始分数，只比较排名。**

---

## 七、为什么 RRF 不直接加 similarity + keywordScore

不能这样做：

```text
final = vectorSimilarity + keywordScore
```

原因：

```text
vectorSimilarity 通常是 0.6 ~ 0.9
keywordScore 可能是 0.01、0.1、2.5
两者量纲完全不同，直接相加没有数学意义
```

RRF 的好处：

```text
只关心排名，不关心原始分数
向量检索和关键词检索可以公平融合
不需要训练权重
实现简单，工程稳定
```

---

## 八、接口验证方式

### 1. 混合检索 debug

```http
POST http://127.0.0.1:8081/api/knowledge/search/debug
Content-Type: application/json

{
  "query": "年假有几天",
  "topK": 3
}
```

重点看返回：

```text
trace.vectorScores     向量召回明细
trace.keywordScores    关键词召回明细
trace.hybridScores     RRF 融合明细
topResults             最终注入 Prompt 的 topK
```

### 2. 纯向量检索 debug

```http
POST http://127.0.0.1:8081/api/knowledge/search/vector-debug
Content-Type: application/json

{
  "query": "年假有几天",
  "topK": 3
}
```

用途：

```text
对比纯向量检索和混合检索的排序差异。
```

### 3. RAG 聊天接口

```http
POST http://127.0.0.1:8081/api/chat/rag
Content-Type: application/json

{
  "question": "年假有几天",
  "topK": 3
}
```

重点看：

```text
answer
references
trace.hybridScores
trace.injectedContext
```

---

## 九、企业级设计点

### 1. 职责拆分

```text
VectorSearchService：
  只负责向量召回

KeywordSearchService：
  只负责关键词召回

HybridSearchService：
  只负责融合排序

RagChatService：
  只负责 RAG 总流程编排
```

这样做的好处：

```text
以后替换关键词检索后端时，只改 KeywordSearchService
以后加 Rerank 时，只改 HybridSearchService 后半段
RagChatService 不需要知道底层检索细节
```

### 2. 配置外置

```yaml
llm:
  rag:
    hnsw-candidates: 20
    hnsw-ef-search: 40
    keyword-candidates: 20
    rrf-k: 60
```

好处：

```text
调召回数量不用改代码
调 RRF 平滑常量不用重新编译
生产环境可以按数据量调参
```

### 3. trace 可观测性

新增字段：

```text
vectorScores：看向量检索召回了什么
keywordScores：看关键词检索召回了什么
hybridScores：看 RRF 为什么这样排序
```

企业 RAG 不能只返回答案，必须能解释：

```text
为什么召回这些资料
为什么这些资料排前面
为什么模型引用了这些资料
```

---

## 十、当前实现的边界

```text
1. PostgreSQL simple 全文检索对中文分词能力有限
2. ts_rank_cd 不是严格 Lucene BM25，但承担关键词检索召回角色
3. SearchResult.similarity 在混合检索结果里表示 RRF finalScore，不再是纯向量相似度
4. 步骤 6 加 Rerank 后，HybridSearchService 会变成“召回 20 → RRF 粗排 → Rerank 精排 → topK”
```

风险提醒：

```text
如果你发现 keywordScores 经常为空，优先怀疑 simple 中文分词能力不足，不代表混合检索架构错了。
```

---

## 十一、面试可以这样讲

```text
问：你们 RAG 为什么要做混合检索？

答：单纯向量检索能解决语义相似，但容易有假阳性；
   单纯关键词检索能解决精确词命中，但不理解同义表达。
   所以我做了混合检索：向量检索用 pgvector HNSW 召回语义候选，
   关键词检索用 PostgreSQL tsvector + ts_rank_cd 召回字面候选，
   最后用 RRF 按排名融合两路结果。

问：为什么用 RRF，不直接把两个分数加起来？

答：因为向量相似度和关键词分数不是同一个量纲，直接相加没有意义。
   RRF 只依赖排名，不依赖原始分数，公式是 1/(k+rank)，
   同时被两路检索命中的 chunk 会获得两份分数，所以排序更稳。

问：这套架构以后怎么接 Rerank？

答：HybridSearchService 先召回并融合 top20，然后把 top20 交给
   BGE-reranker-v2-m3 这种 Cross-Encoder 精排，最后取 top3 注入 Prompt。
```

---

## 十二、你应该掌握的一句话

```text
混合检索不是把两个分数硬加起来，而是让向量检索和关键词检索各自召回候选，再用 RRF 按排名公平融合。
```
