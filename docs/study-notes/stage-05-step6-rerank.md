# 第五阶段 步骤 6：Rerank 精排（Cross-Encoder）学习指南

完成时间：2026-06-17
状态：✅ 已实现并编译通过

---

## 一、先给结论

这一步把 RAG 检索从"召回 → RRF → topK"三阶段，升级成"召回 → RRF 粗排 → **Rerank 精排** → topK"四阶段：

```text
用户问题
  ↓
第一阶段【召回】（Bi-Encoder，快但粗）
  向量检索(top20) + 关键词检索(top20) → RRF 融合 → 取前 20
  ↓
第二阶段【精排】（Cross-Encoder，慢但准）★ 本步骤新增
  对这 20 个候选逐一打相关性分 → 重排 → 取 topK(3)
  ↓
注入 Prompt
```

核心代码入口：

```text
src/main/java/com/example/aiagent/service/HybridSearchService.java
  → RRF 融合后取前 candidateLimit 个
  → RerankService.rerank()
     → 按 provider 配置选 TeiRerankProvider / LlmJudgeRerankProvider
     → 打分、排序、阈值过滤、降级
```

---

## 二、为什么必须学 Rerank 精排

混合检索（步骤 5）解决了"语义召回 + 关键词召回"两路融合，但它有个根本局限：**RRF 只按排名融合，没有真正判断"这个 chunk 和问题到底有多相关"**。

向量召回和关键词召回用的都是 Bi-Encoder（双塔模型）：

```text
Bi-Encoder 的致命弱点：
  问题 → [Encoder] → 向量A
  文档 → [Encoder] → 向量B
  相关性 = cos(A, B)

  问题和文档在编码时彼此看不到对方 → 只能比较"方向像不像"
  无法做细粒度的词级交互（哪个词对应哪个词）
```

举例：用户问"年假当年没休完怎么办"。Bi-Encoder 可能把这两段排得很接近：

- "年假当年未休自动作废"（正确，直接回答）
- "年假可分次使用，每次最少休 0.5 天"（错误，只是话题相近）

因为两段都涉及"年假"，向量方向很像。RRF 无法区分，最终 top3 可能两个都进、挤掉真正相关的。

**Cross-Encoder 能解决这个**：把问题和文档拼在一起过同一个 Transformer，做 self-attention，让问题里的"没休完"和文档里的"未休自动作废"产生直接的注意力关联，精确打分。

---

## 三、本次新增和修改的文件

```text
新增：
  config/RerankProperties.java              策略配置（provider/tei/llm-judge/min-score）
  config/PgLongArrayTypeHandler.java        PG BIGINT[] 类型处理器（步骤7评测用）
  dto/RerankCandidate.java                  重排候选（chunkId/原始分/rerank分/名次变化）
  service/rerank/RerankProvider.java        策略接口
  service/rerank/TeiRerankProvider.java     TEI + BGE-reranker Cross-Encoder 实现
  service/rerank/LlmJudgeRerankProvider.java LLM-as-judge 降级实现
  service/rerank/RerankService.java         门面（选 provider/打分/排序/过滤/降级/trace）
  controller/RerankController.java          /api/knowledge/rerank/debug 调试接口
  static/rerank.html                        精排可视化教学页面

修改：
  service/HybridSearchService.java          RRF 后接 Rerank（保持对外接口兼容）
  dto/RagTrace.java                         新增 rerankScores/rerankProvider/rerankCostMs 等
  resources/application.yml                 新增 llm.rag.rerank 配置节点
```

---

## 四、Cross-Encoder vs Bi-Encoder（必考，手算对比）

### 4.1 架构对比

```text
Bi-Encoder（双塔，Embedding 检索用）：
  问题 → [Encoder] → 向量A（如 4000 维）
  文档 → [Encoder] → 向量B（如 4000 维）
  相关性 = cos(A, B)

  特点：文档向量可预先算好存库，查询时只算 1 次问题向量 + N 次余弦（极快）
  缺点：问题和文档独立编码，无法交互

Cross-Encoder（交叉编码器，Rerank 用）：
  [Encoder(问题 + [SEP] + 文档)] → 直接输出一个相关性分数（0~1）

  特点：问题和文档从一开始就在同一个 Transformer 里，做 self-attention
  优点：能精确判断"到底相不相关"
  缺点：N 个候选就要过 N 次前向传播，没法预计算，慢且贵
```

### 4.2 手算对比（理解本质的关键）

```text
用户问题 q = "年假当年没休完怎么办"
候选文档 d1 = "年假当年未休自动作废"      （真相关）
候选文档 d2 = "年假可分次使用最少休0.5天"  （话题相近但不直接回答）

Bi-Encoder 打分（余弦相似度）：
  sim(q, d1) = 0.82
  sim(q, d2) = 0.79        ← 两者很接近，难分高下（因为都涉及年假）

Cross-Encoder 打分（模型直接读 q+SEP+d，输出 0~1）：
  score(q, d1) = 0.94      ← 模型看到"未休完"和"未休自动作废"的因果对应
  score(q, d2) = 0.31      ← 模型看到 d2 讲的是"如何分次休"，和"没休完怎么办"不对应
```

这就是为什么企业要做两阶段：**召回率交给 Bi-Encoder（快，先粗筛），准确率交给 Cross-Encoder（慢，再精排）**。

---

## 五、BGE-reranker-v2-m3 模型介绍

智源研究院开源的中文 SOTA 重排模型，本项目选定的 Rerank 模型：

```text
架构：XLM-RoBERTa（Cross-Encoder）
输入：query + 文档（拼在一起过模型）
输出：单一相关性分数（logit，sigmoid 后映射到 0~1）
语言：中英文都强（专门做过多语言训练）
长度：最大 8192 token（长文档友好）
部署：推荐 HuggingFace 的 TEI（Text Embeddings Inference）服务化
```

---

## 六、TEI 服务部署（provider=tei 时需要）

TEI（Text Embeddings Inference）是 HuggingFace 的高性能推理服务，专门跑 Embedding 和 Reranker 模型。

### 6.1 Docker 部署 BGE-reranker-v2-m3

```bash
# 拉起 TEI 容器，加载 BGE-reranker-v2-m3（需要 GPU，CPU 会很慢）
docker run --gpus all -p 8082:80 \
  -v $PWD/data/tei:/data \
  ghcr.io/huggingface/text-embeddings-inference:latest \
  --model-id BAAI/bge-reranker-v2-m3 \
  --port 80

# 验证服务
curl http://127.0.0.1:8082/rerank \
  -H "Content-Type: application/json" \
  -d '{"query":"年假有几天","texts":["年假5天","病假工资"],"raw_scores":false}'
# 返回 [{"index":0,"score":0.95},{"index":1,"score":0.12}]
```

### 6.2 配置切换

```yaml
llm:
  rag:
    rerank:
      provider: tei          # 从 llm-judge 切到 tei
      tei:
        base-url: http://127.0.0.1:8082
```

---

## 七、LLM-as-judge 降级方案（默认，零基建）

当没有 GPU 跑 TEI 时，用现有 qwen 模型当裁判：

### 7.1 算法

```text
Prompt 设计：
  "判断以下文档和问题的相关性，只输出 0 到 10 的整数分数。"
  "10=直接完整回答，0=完全无关。"
  问题：{query}
  文档：{chunk}

关键约束：
  temperature=0          ← 必须确定，否则分数不稳定
  max_tokens=5           ← 只要数字，省 token
  要求"只输出数字"        ← 解析简单

解析：正则提取第一个数字，除以 10 归一化到 0~1
```

### 7.2 两种 Provider 取舍

```text
                LLM-as-judge        Cross-Encoder(TEI)
精度            中等(够用)          高(SOTA)
速度            慢(20条×1秒=20秒)   快(批量并行，几百毫秒)
成本            高(按token计费)     低(GPU一次性)
基建            无(复用现有LLM)     要GPU服务
可解释性        强(能让模型说理由)   弱(黑盒分数)
分数稳定性      中(温度0下较好)     高
```

### 7.3 企业为什么两个都要

- 线上主力用 TEI（精度高、便宜）
- TEI 挂了自动降级到 LLM-as-judge（保证 RAG 不中断）
- 评测对比时能同时跑两种看差异

本项目代码已实现自动降级：`RerankService` 在主 Provider 异常时自动切到 `LlmJudgeRerankProvider`，并在 trace 里标记 `provider=llm-judge(fallback)`。

---

## 八、断点学习路线

### 断点 1：HybridSearchService.searchWithTrace

文件：`service/HybridSearchService.java`

重点看 RRF 融合后这段：

```java
int rerankLimit = Math.min(rerankProperties.getCandidateLimit(), fusedCandidates.size());
List<RerankCandidate> rerankCandidates = ...;
RerankService.RerankResult rerankResult = rerankService.rerank(query, rerankCandidates, topK, rerankOverride);
```

观察：`fusedCandidates` 是 RRF 排序后的全量候选，取前 `candidateLimit`（默认 20）个进 Rerank。

### 断点 2：RerankService.rerank

文件：`service/rerank/RerankService.java`

重点看：

```java
RerankProvider provider = selectProvider();   // 按配置选 tei/llm-judge
provider.rerank(query, candidates);           // 打分
// catch 降级到 llmJudgeRerankProvider
rankAndFilterAndTopK(candidates, topK);       // 排序+过滤+截topK
```

观察：打分失败时的降级路径，以及 `rankAfter` 的回填。

### 断点 3：TeiRerankProvider.rerank

文件：`service/rerank/TeiRerankProvider.java`

重点看 TEI 的请求体和响应解析：

```java
requestBody = {query, texts, raw_scores:false}
// 响应 [{index, score}]，按 index 回填 rerankScore
```

观察：批量请求（一次发所有 texts），按 index 映射回原顺序。

### 断点 4：LlmJudgeRerankProvider.scoreOne

文件：`service/rerank/LlmJudgeRerankProvider.java`

重点看 Prompt 和 temperature=0：

```java
"temperature", 0.0, "max_tokens", 5
"只输出 0 到 10 的整数"
// 正则提取数字
```

观察：为什么必须 temperature=0（分数可复现性）。

---

## 九、接口验证方式

### 9.1 精排调试接口

```http
POST http://127.0.0.1:8081/api/knowledge/rerank/debug
Content-Type: application/json

{
  "query": "年假当年没休完怎么办",
  "topK": 3
}
```

重点看返回：

```text
rerankProvider      实际用的 Provider（含 fallback 标记）
rerankCandidateCount 进入精排的候选数
trace.hybridScores   精排前（RRF）的排名
trace.rerankScores   精排后的排名 + 名次变化（rankChange）
topResults           最终注入 Prompt 的 topK
```

### 9.2 教学页面

浏览器打开 `http://127.0.0.1:8081/rerank.html`，左侧提问，中间看名次升降箭头。

### 9.3 RAG 聊天（自动走精排）

```http
POST http://127.0.0.1:8081/api/chat/rag
Content-Type: application/json

{ "question": "年假当年没休完怎么办", "topK": 3 }
```

返回的 `trace.rerankScores` 就是本次精排明细。

---

## 十、企业级设计点

### 10.1 策略模式（开闭原则）

```text
RerankProvider 接口
  ├─ TeiRerankProvider      (Cross-Encoder 主力)
  ├─ LlmJudgeRerankProvider (LLM 降级)
  └─ (未来) JinaRerankProvider / CohereRerankProvider
```

新增一种 Rerank 方式只需实现接口，不改任何调用方代码。

### 10.2 门面模式（关注点分离）

```text
RerankService（门面）负责：选 provider、降级、排序、过滤、topK、trace 收集
Provider 只负责：打分（它的专长）
```

通用逻辑收敛在门面，所有 Provider 共享，避免每个 Provider 都写一遍排序。

### 10.3 配置一键切换 + 向后兼容

```yaml
rerank:
  provider: none  # 关闭 → 退回步骤5行为
```

`provider=none` 时整个精排旁路，开发期可随时对比"开/关 Rerank"的效果。

### 10.4 trace 可观测性

新增字段：`rerankProvider`（含 fallback 标记）、`rerankCostMs`、`rerankScores`（每条候选的名次变化）。运维能看到"这次本来要用 tei 但降级了"。

### 10.5 评测时临时覆盖（不污染全局）

`searchWithTrace(query, topK, rerankOverride)` 的 override 参数让评测能强制开/关 Rerank 跑对比，不影响线上配置。这是"线程安全的临时配置"标准做法。

---

## 十一、当前实现的边界

```text
1. LLM-as-judge 是逐条串行调用（20 条 × 1 秒 = 20 秒），生产应改批量/并行
2. TEI 部署需要 GPU，本地无 GPU 时只能用 llm-judge
3. Rerank 分数阈值 min-score 是经验值（0.3），不同模型可能要调
4. 精排只对"召回阶段拿到的候选"打分，召回漏掉的正确答案精排也救不回来
   （所以召回率仍然是基础，Rerank 只提升准确率）
```

---

## 十二、面试可以这样讲

```text
问：你们 RAG 为什么要做 Rerank？

答：召回阶段用的 Bi-Encoder（双塔），问题和文档独立编码，
   只能比较"方向像不像"，无法做细粒度交互。
   所以我加了一层 Cross-Encoder 精排：召回拿 top20，
   再用 Cross-Encoder 对这 20 个逐一打分重排，取 topK。
   召回率交给 Bi-Encoder，准确率交给 Cross-Encoder，
   这是搜索引擎通用的两阶段范式。

问：Cross-Encoder 和 Bi-Encoder 有什么区别？

答：Bi-Encoder 问题和文档分别编码成向量，最后算余弦，
   优点是文档向量可预计算、查询快，缺点是无法交互。
   Cross-Encoder 把问题和文档拼在一起过同一个 Transformer，
   做 self-attention，能精确判断相关性，但每个 pair 都要一次前向传播，慢且贵。
   所以企业都是两阶段：Bi-Encoder 先召回（快），Cross-Encoder 再精排（准）。

问：TEI 挂了怎么办？

答：我做了降级。RerankService 主 Provider 异常时自动切到 LLM-as-judge，
   用现有大模型给每个候选打 0-10 分，保证 RAG 不中断。
   trace 里会标记 provider=llm-judge(fallback)，
   运维能看到降级发生。
```

---

## 十三、你应该掌握的一句话

```text
Rerank 不是"再检索一遍"，而是用 Cross-Encoder 对召回阶段拿到的候选"重新打分排序"。
召回率交给 Bi-Encoder（快），准确率交给 Cross-Encoder（准），这就是两阶段检索。
```
