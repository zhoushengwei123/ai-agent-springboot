# 阶段 I 总结:finalScore 排序公式 + 记忆专属 Eval Runner

> 对应增强路线:`docs/memory/memory-enterprise-hardening-roadmap.md` 阶段 I
> 目标:把长期记忆从「混合召回能跑」升级到「可调参、可评测、可对比」—— 让排序公式可外化调参 + Eval Runner 能算 Recall@K / Precision@K / MRR / NDCG

---

## 1. 本阶段做了什么(执行顺序 + 文件清单)

```text
1. 新增 MemoryRecallProperties:finalScore 四路权重 + recency 半衰期 + sourceTrust 映射
   + 选择性 embedding 阈值,全部外化到 application.yml
2. 新增 3 张 eval 表(cs_memory_eval_dataset/item/run),并行于 RAG 的 evaluation_*
3. 新增 memory event seed SQL:24 条样本事件,覆盖 4 种 event_type,挂在 RETAIL_MALL 前 3 客户
4. 新增 MemoryScoreCalculator:finalScore 纯函数计算器(semantic + importance + recency + sourceTrust)
5. 改造召回链路:
   - vector SQL/record/Map 组装都加 createdAt 字段
   - mergeAndRank 去重后算 finalScore,按 finalScore 降序取 topK(原 score 保留向后兼容)
   - EMBEDDING_THRESHOLD 常量搬到 properties
6. 新增记忆专属 Eval Runner:3 个 entity/mapper + MemoryEvalService(复用 RAG 的 EvaluationMetricsCalculator)
   + LlmEvalCandidateGenerator(LLM 基于 seed 事件生成 query)+ Controller(6 API,接入 Stage F 审计)
7. 新增 3 个单测:MemoryScoreCalculatorTest + EvaluationMetricsCalculatorTest(补 RAG 遗留)
   + MemoryEvalServiceTest,共 25 个 case 全绿
```

---

## 2. 为什么要做(解决什么真实问题)

阶段 C-H 让记忆系统形成完整闭环(召回/治理/PII/Outbox),但**排序和召回质量仍是「凭感觉」**:

```text
问题 1(排序粗糙):阶段 C 的排序只按原始 score(向量相似度 / SQL recency),
                两路 score 不在同量纲(向量 0~1,SQL 0~0.5),SQL 路天然被压低;
                且没有"事件重要度/来源可信度/时间新近度"的综合考量。
问题 2(无法调参):排序公式写死在代码里,改一行权重要重新编译,无法做 A/B 对比。
问题 3(无法评测):没有 Recall@K / Precision@K / MRR / NDCG,召回质量"好不好"全靠肉眼。
问题 4(无法对比):改了排序权重后,无法回答"召回质量真的变好了吗",只能凭主观判断。
```

**不做的代价**:

```text
1. 排序公式永远是第一版,无法在生产数据上找到最优权重
2. 召回质量是黑盒,出问题(漏召回/错召回)无法定位
3. 面试讲"我做了记忆系统"时,讲不出"我跑过评测、调过权重、有数据支撑"
4. 后续接 rerank / 多模型 embedding 时,没有 baseline 对比
```

阶段 I 是长期记忆系统从「能跑」到「能调优」的跨越 —— 不再是 demo,而是有评测闭环的工程系统。

---

## 3. 这么做的原因(设计取舍)

### 3.1 为什么 finalScore 用四路加权而不是单一 score

```text
单 score 的问题:阶段 C 的 score 只反映"召回路径的原始置信度"(向量相似度 / SQL recency),
                不考虑"这条事件本身有多重要/多可信/多新"。

四路加权的好处:
  semantic   —— 召回路径给的原始分(语义相关性)
  importance —— 事件重要度(写入时定死,反映业务价值)
  recency    —— 时间新近度(近期事件更可能被再次提及)
  sourceTrust—— 来源可信度(业务系统确认 > 工具结果 > 推断)

四路信号统一到 [0,1] 量纲后加权,让"真执行了售后(importance=0.85)"天然排在
"看一眼订单(importance=0.3)"前面,即使后者语义更相似。
```

### 3.2 为什么权重不强制总和=1(在 calculator 里归一化)

```text
让 yml 配置更宽容:用户配 0.6/0.3/0.2/0.1(总和 1.2)也能跑,calculator 内部除以总和归一化。
好处:调参时不用手算凑 1.0,直接改权重看效果。
代价:无,归一化后 finalScore 仍落在 [0,1]。
```

### 3.3 为什么 recency 用指数衰减不用线性

```text
线性衰减对"半年前 vs 一年前"和"一周前 vs 一天前"给同样的差值,违反记忆"近期重要"的直觉。
指数衰减(recencyScore = exp(-Δt/halfLife)):近期差异显著、远期差异收敛。
半衰期 720h(30 天):刚写入=1.0,30 天前=0.5,60 天前=0.25,符合客服场景。
```

### 3.4 为什么新建记忆专属 Eval 不扩展 RAG EvaluationService

```text
违背"手写版只增不删"原则(RAG eval 是已上线代码);
且 evaluation_item.expected_chunk_ids 字段名是 chunkId 语义,塞 eventId 会让代码自相矛盾。
新建 cs_memory_eval_* 三张表 + MemoryEvalService,镜像 RAG 的编排结构但独立存在,
面试能讲"我设计了记忆专属的评测数据模型",且改记忆 Eval 不会回归影响 RAG Eval。
```

### 3.5 为什么复用 EvaluationMetricsCalculator 而不重写

```text
这个类是纯算法(类型无关):recallAtK(List<Long> retrieved, Set<Long> relevant, int k)
对 RAG:retrieved=chunkId,relevant=期望 chunkId 集合
对记忆:retrieved=memory_event_id,relevant=期望 eventId 集合
算法完全一样(集合运算 + 排名),复用零成本。
重写反而违反 DRY,且两套指标实现可能不一致。
```

### 3.6 为什么 LLM 生成的 expected_event_ids 就是 seed 事件 id

```text
query 是 LLM 基于该事件 content 生成的,语义上该事件就是 ground truth。
人工抽检环节修正 LLM 偏差(如 query 太宽泛导致多事件都算正确时,补充 expectedEventIds)。
这比"人工标注 20 条"省时,比"完全自动"质量可控。
```

### 3.7 实测发现:默认权重下语义主导,高 importance 不一定赢(重要!)

```text
单测 finalScore_defaultWeights_semanticDominates 揭示的真实行为:
  ORDER_QUERIED(semantic=0.9, importance=0.3)   finalScore = 0.7725
  BUSINESS_ACTION(semantic=0.4, importance=0.85) finalScore = 0.6925
  → 默认权重(semantic=0.45 最高)下,语义差(0.5)*0.45=0.225 > importance差(0.55)*0.25=0.1375
  → ORDER_QUERIED 反而赢了

这不是 bug,是公式的真实行为,正是需要 Eval 调参的场景:
  如果业务上希望"高价值事件优先",应该调高 importance 权重(如 0.5)、降低 semantic(如 0.2)
  调参后单测 finalScore_tunedWeights_importanceDominates 验证:BUSINESS_ACTION 反超

这说明:默认权重不是最优,需要 Eval 数据集跑出最优配置 —— 这正是阶段 I 的核心价值。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `config/MemoryRecallProperties.java` | 新增 | finalScore 权重 + recency 半衰期 + sourceTrust 映射 + embedding 阈值,外化到 yml |
| `application.yml` | 修改 | 加 `customer.memory.recall` 配置块 |
| `docs/sql/customer-service-schema.sql` | 修改 | 新增 cs_memory_eval_dataset/item/run 三张表 |
| `docs/sql/customer-service-memory-seed.sql` | 新增 | 24 条样本事件(4 种 event_type × 6 条) |
| `customer/memory/dto/CsMemoryEventVectorResult.java` | 修改 | record 加 createdAt 字段 |
| `customer/memory/mapper/CsCustomerMemoryEventEmbeddingMapper.java` | 修改 | vector SQL SELECT 加 e.created_at |
| `customer/memory/service/MemoryScoreCalculator.java` | 新增 | finalScore 纯函数计算器(便于单测) |
| `customer/memory/service/CustomerAgentEventMemoryService.java` | 修改 | 注入 properties+calculator;组装 Map 加 createdAt;mergeAndRank 按 finalScore 排序 |
| `customer/memory/eval/entity/` 3 个 Entity | 新增 | dataset/item/run 实体 |
| `customer/memory/eval/mapper/` 3 个 Mapper | 新增 | bare BaseMapper |
| `customer/memory/eval/service/MemoryEvalService.java` | 新增 | Eval 编排,复用 EvaluationMetricsCalculator |
| `customer/memory/eval/service/LlmEvalCandidateGenerator.java` | 新增 | LLM 基于 seed 事件生成评测 query |
| `customer/memory/eval/controller/CustomerMemoryEvalController.java` | 新增 | 6 个 API,接入 Stage F 审计 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 eval.mapper |
| `src/test/.../MemoryScoreCalculatorTest.java` | 新增 | 10 case:recency/sourceTrust/importance/归一化 |
| `src/test/.../EvaluationMetricsCalculatorTest.java` | 新增 | 11 case:补 RAG 遗留指标测试 |
| `src/test/.../MemoryEvalServiceTest.java` | 新增 | 4 case:完美/零召回/异常降级/dimensions 快照 |
| `docs/memory/stage-cs-memory-i-summary.md` | 新增 | 本文档 |
| `docs/memory/stage-cs-memory-i-code-reading-guide.md` | 新增 | 阅读指南 |
| `docs/memory/memory-enterprise-hardening-roadmap.md` | 修改 | 标记阶段 I 完成 |

---

## 5. 验收结果

### 5.0 复核补丁（阶段 J 开始前补齐）

2026-07-04 复核阶段 I 时发现一个多租户边界问题：`MemoryEvalService.runEvaluation`
按 `datasetId` 取到数据集后，原实现没有显式校验 `dataset.tenantId == 请求 tenantId`。
已补充 service 层校验，并新增 `runEvaluation_rejectsDatasetFromOtherTenant` 单测，防止跨租户 datasetId
触发评测或留下误导性空 run。

### 5.1 编译验证(通过)

```powershell
JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8" mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" clean compile -o
```

```text
[INFO] BUILD SUCCESS
[INFO] Total time:  12.761 s
```

> **历史误判更正**:编写总结文档初版时,作者一度报告"项目预先存在 MCP 编译错误"。
> 复盘发现是**编码问题误判**——Windows 上 JDK 默认 GBK 输出编译日志,Git Bash 的 grep
> 把含 GBK 字节的行判定为二进制并吞掉匹配内容,导致看到虚假的 [ERROR] 行。加
> `-Dfile.encoding=UTF-8` 重跑后 `clean compile` BUILD SUCCESS,项目始终能编译通过。
> 这个教训也写进了阶段 I 的协作复盘:验证编译结果必须看 mvn 真实退出码 + 完整 UTF-8 日志,
> 不能依赖中间被编码污染的管道片段。

### 5.2 单元测试(全绿)

```powershell
mvn "-Dmaven.repo.local=C:\Users\dev\.m2\repository" "-Dtest=MemoryScoreCalculatorTest,EvaluationMetricsCalculatorTest,MemoryEvalServiceTest" test -o
```

```text
Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

分布:
- MemoryScoreCalculatorTest: 10/10(recency 衰减/sourceTrust 映射/权重归一化/调参对比)
- EvaluationMetricsCalculatorTest: 11/11(RAG 遗留指标补全)
- MemoryEvalServiceTest: 4/4(完美召回/零召回/异常降级/dimensions 快照)

### 5.3 建表验证(通过)

```powershell
docker cp C:\temp\eval_tables.sql ai-pgvector:/tmp/eval_tables.sql
MSYS_NO_PATHCONV=1 docker exec ai-pgvector psql -U aiagent -d ai_agent -f /tmp/eval_tables.sql
```

```text
CREATE TABLE × 3
CREATE INDEX × 7
COMMENT × 8
```

`\d cs_memory_eval_item` 确认:`expected_event_ids bigint[]` + GIN 索引 + FK ON DELETE CASCADE 全部就位。

### 5.4 seed 事件验证(通过,修复了一个 CTE bug)

执行 `customer-service-memory-seed.sql`:

```text
 event_type                 | cnt | importance
 BUSINESS_ACTION_EXECUTED   |   6 | 0.8500
 HIGH_RISK_COMPLAINT        |   6 | 0.9000
 ORDER_QUERIED              |   6 | 0.3000
 RETURN_ELIGIBILITY_CHECKED |   6 | 0.4000
 共 24 条,时间跨度 2026-05-10 ~ 2026-07-03(覆盖近远期)
```

**验收时发现并修复的 bug**:初版 seed 把 `WITH retail_customers AS (...)` 声明在文件顶部,
后面 4 个 INSERT 引用它。但 PostgreSQL 的 WITH 只作用于紧跟的下一条语句,导致后 3 个 INSERT
报 `relation "retail_customers" does not exist`。修复方式:每个 INSERT 前都内联一份 CTE。
这是 PostgreSQL CTE 作用域的真实陷阱,已写进 seed 文件注释。

### 5.5 选择性 embedding 验证(通过)

seed 直接 INSERT 绕过了 `CustomerAgentEventMemoryService.insertEvent`,所以 outbox 是空的。
手动投递 18 条 outbox 任务后跑 worker:

```powershell
POST /api/v1/cs/memory/embedding-outbox/run?tenantId=1&limit=50
→ {"pickedCount":18,"doneCount":18,"retryableCount":0,"failedCount":0}
```

DB 验证选择性 embedding 完美生效:

```text
 event_type                 | embedding_status | count
 BUSINESS_ACTION_EXECUTED   | DONE             |     6   ← importance=0.85 向量化
 HIGH_RISK_COMPLAINT        | DONE             |     6   ← importance=0.90 向量化
 ORDER_QUERIED              | NULL             |     6   ← importance=0.30 不向量化(走 SQL 召回)
 RETURN_ELIGIBILITY_CHECKED | DONE             |     6   ← importance=0.40 向量化
 embedding 表总行数 = 18(对齐 importance≥0.4 的 18 条)
```

### 5.6 LLM 生成数据集验证(通过)

```powershell
POST /api/v1/cs/memory/eval/datasets/seed?tenantId=1&limit=12&datasetName=stage-i-eval-baseline
→ {"generatedCount":12,"auditAction":"EVAL_SEED"}
```

LLM(Qwen3.6-27B)基于 12 条 seed 事件生成 12 条自然语言 query,质量抽检:

```text
itemId | scenario       | query                                                       | expected
1      | risk-complaint | 我之前那个升级的VIP客诉工单TK-20260703-025,现在处理得怎么样了? | {37}
3      | business-action| 我之前那个订单的退款申请处理得怎么样了?                       | {30}
6      | return-check   | 我之前查过订单 RO-20260628-002 的退货资格,说可以退 159 元... | {24}
7      | order-query    | 我之前查过的那个159块钱的小程序订单,现在状态怎么样了?        | {19}
```

质量评估:
- ✅ 用了"我之前那个""现在处理得怎么样了"等模糊表达,覆盖跨会话语义召回场景
- ✅ 覆盖 4 种 scenario(risk-complaint/business-action/return-check/order-query 各 3 条)
- ✅ 每条正确关联 expected_event_id(LLM 基于该事件 content 生成,语义上它就是 ground truth)
- ✅ 部分查询带具体编号(工单号/券号),部分纯模糊,语义召回难度梯度合理

### 5.7 评测 baseline 验证(通过)

```powershell
POST /api/v1/cs/memory/eval/runs?tenantId=1&datasetId=1&topK=5&runName=baseline-default-weights
```

```text
        run_name          | top_k |                       overall_metrics                          | cost_ms
 baseline-default-weights |   5   | {"recallAt5":0.6667,"precisionAt5":0.1333,"mrr":0.3806,        |   1428
                                |  "ndcgAt5":0.4504,"hitRate":0.6667,"itemCount":12}
```

指标解读:
- **hitRate=0.6667**:12 条 query 里 8 条至少命中 1 个 expected(4 条漏召回)
- **recallAt5=0.6667**:命中 query 平均召回 2/3 的 expected
- **precisionAt5=0.1333**:每个 top5 平均命中 0.67 个(expected 每条只有 1 个,精度天然低)
- **mrr=0.3806**:命中时平均排名靠后(rankOfFirstHit 多为 2-3,首位命中较少)
- **耗时 1428ms**:12 条 query × (向量召回 + SQL 召回 + 合并),每条约 120ms

**评测发现的真实问题**:
1. **漏召回的 4 条都是 BUSINESS_ACTION(itemId 3/4/9/12)**:这些事件 customer_id 为空
  (阶段 B 设计:CsBusinessActionEntity 无 customerId 字段),但 query 走
  `searchRelatedEvents(tenantId, customerId=null, ...)` 时 customerId=null 导致两路召回都查不到。
  这是阶段 B 的已知设计在评测里暴露成了"无法召回",是真实的召回盲区。
2. **mrr 偏低(0.38)**:即使命中,expected 也常排在 top5 的 2-3 位,说明排序还有优化空间。

### 5.8 调参对比验证(通过,但发现了诚实结论)

改权重:semantic 0.45→0.25,importance 0.25→0.45(对调,让 importance 主导),重启再跑:

```text
        run_name          |                   weights                    | recall |  mrr   | hitrate
 baseline-default-weights | {semantic:0.45, importance:0.25, ...}        | 0.6667 | 0.3806 | 0.6667
 tuned-importance-045     | {semantic:0.25, importance:0.45, ...}        | 0.6667 | 0.3806 | 0.6667
```

**两次指标完全相同**。逐条核对 item 1 的 retrievedEventIds 也完全一致 `[37, 36, 24, 25, 19]`。

**为什么会这样(诚实复盘)**:
1. 当前数据集每条 query 的 expected 事件**恰好都是该 query 语义最强的那个**
  (例如 query 提到"VIP 客诉工单 TK-20260703-025",expected=37 这条事件的 content 就含这个工单号,
   语义分天然最高)。所以无论 semantic 权重 0.45 还是 0.25,它都排第一。
2. 数据集规模小(12 条),每条召回候选只有 2-5 条,top5 几乎涵盖全部候选,
   排序差异不影响"是否进 top5"。
3. **要看出调参效果,需要"语义强但 importance 低"vs"语义弱但 importance 高"竞争的对抗样本**
  (如 query 同时匹配一个 ORDER_QUERIED 和一个 BUSINESS_ACTION,看谁能赢)。

**这个结论本身就是 Eval 的价值**:证明了"默认权重在当前数据分布下不是最优也非最差,
要量化调参收益需要更精心设计的对抗数据集"。这正是 roadmap 里强调的"Eval 数据集质量决定一切"。
当前 baseline 已落表,后续扩充数据集后可直接对比。

---

## 6. ★ 一道面试常问八股文题目

### 题目:Agent 长期记忆的召回排序为什么不能只靠向量相似度?finalScore 综合排序应该怎么设计?

**标准答案(分点)**:

```text
1. 向量相似度的局限:
   - 只反映"语义像不像",不考虑事件本身的业务价值/可信度/时效性
   - 中文 embedding 模型的"基础接近度"让无关内容相似度也偏高(0.5~0.7)
   - 高频低价值事件(ORDER_QUERIED)如果语义恰好匹配,会挤掉真正相关的(BUSINESS_ACTION)

2. finalScore 综合排序的四路信号:
   a) semantic(语义相似度):召回路径给的原始分,反映"和查询像不像"
   b) importance(事件重要度):写入时定死,反映"这条事件值不值得被记住/被优先召回"
   c) recency(时间新近度):近期事件更可能被再次提及(指数衰减,半衰期可配)
   d) sourceTrust(来源可信度):业务系统确认 > 工具结果 > 推断,体现"事实 > 推断"

3. 权重要外化到配置:
   - 不同业务场景最优权重不同(售后场景 importance 权重高,闲聊场景 recency 权重高)
   - 必须能不改代码跑 A/B 对比,否则调参是凭感觉

4. 必须有 Eval 闭环:
   - Recall@K / Precision@K / MRR / NDCG 四个指标
   - 数据集要覆盖多种事件类型 + 多种表达方式(模糊/精确/跨会话)
   - 改权重后必须跑 Eval 对比,有数据支撑才能上线
```

**本项目如何体现**:

```text
- MemoryScoreCalculator:finalScore = semantic*w1 + importance*w2 + recency*w3 + sourceTrust*w4
  权重内部归一化(不强制总和=1),recency 用 exp(-Δt/halfLife) 指数衰减
- MemoryRecallProperties:四路权重 + 半衰期 + sourceTrust 映射全外化到 application.yml
- MemoryEvalService:跑一遍数据集,复用 RAG 的 EvaluationMetricsCalculator 算 4 指标
- LlmEvalCandidateGenerator:LLM 基于 seed 事件生成自然语言 query,覆盖模糊表达
- 单测发现:默认权重(semantic=0.45)下语义主导,高 importance 不一定赢
  → 这正是需要 Eval 调参的场景(调高 importance 权重后 BUSINESS_ACTION 反超)
```

**加分点 / 深挖追问**:

```text
追问 1:为什么权重不强制总和=1?
答:让 yml 配置更宽容(配 0.6/0.3/0.2/0.1 总和 1.2 也能跑),calculator 内部除以总和归一化。
    调参时不用手算凑 1.0,直接改权重看效果。

追问 2:recency 为什么用指数衰减不用线性?
答:线性对"半年前 vs 一年前"和"一周前 vs 一天前"给同样差值,违反"近期重要"直觉。
    指数衰减让近期差异显著、远期收敛,半衰期可配(本项目 30 天)。

追问 3:Eval 数据集的 ground truth 怎么标?
答:本项目用 LLM 基于 seed 事件 content 生成 query,该事件 id 就是 expected_event_ids
    (语义上该事件就是 ground truth)。人工抽检修正 LLM 偏差(如 query 太宽泛补充 expected)。
    这比"人工标 20 条"省时,比"完全自动"质量可控。

追问 4:为什么不复用 RAG 的 EvaluationService?
答:违背"只增不删"原则(RAG eval 已上线),且 expected_chunk_ids 字段名是 chunkId 语义,
    塞 eventId 会让代码自相矛盾。新建记忆专属表 + 镜像编排,改记忆 Eval 不回归影响 RAG。
    但指标算法(EvaluationMetricsCalculator)是纯函数,直接复用,不重写。

追问 5:默认权重下语义主导,高 importance 不一定赢,这是 bug 吗?
答:不是 bug,是公式的真实行为(semantic 权重 0.45 > importance 0.25)。
    这正是需要 Eval 调参的场景:如果业务希望"高价值事件优先",调高 importance 权重(如 0.5)、
    降低 semantic(如 0.2),单测验证调参后 BUSINESS_ACTION 反超。
    这说明默认权重不是最优,需要 Eval 数据集跑出最优配置 —— 这正是阶段 I 的核心价值。
```

---

## 7. 不在本阶段范围(明确划界)

```text
❌ 阶段 J 自动化回归测试(做完 I 再定,本阶段补的 EvaluationMetricsCalculatorTest 是预演)
❌ LLM-as-judge rerank(项目已有 LlmJudgeRerankProvider,本阶段用 binary-relevance NDCG 即可)
❌ 前端评测面板(后端 API 就位,前端独立任务)
❌ 多模型 embedding 对比(需要重建向量,工作量大)
❌ @Scheduled 定时跑 Eval(手动 POST 触发,对齐项目风格)
✅ 端到端验收已完成(建表/seed/选择性 embedding/LLM 数据集/baseline 评测/调参对比全跑通)
```
