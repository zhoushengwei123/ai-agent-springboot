# 第五阶段 步骤 4：Debug 实操手册（边跑边跟每一行代码）

> 这份文档带你用断点 + 单步执行的方式，把步骤 4 的两条核心链路从头跟到尾。
> 跟完之后，你对 HNSW 检索、维度截断、召回→过滤→topK 会有"亲手摸过"的体感。

---

## 〇、写在前面：Debug 是什么、为什么重要

### Debug 和"看代码"的区别
- **看代码**：眼睛扫过去，觉得"好像看懂了"，但其实没真正理解数据怎么流动的。
- **Debug**：让程序在你设的断点处**停下来**，你能看到每一行执行时**变量真实的值**，能确认"我以为的"和"实际的"是不是一致。

### 一个比喻
看代码 = 看菜谱。Debug = 亲自下厨，你能尝到每一步的味道对不对。

企业开发里，**排查 bug 90% 靠 debug**。日志只能告诉你"出错了"，但"为什么错"必须靠断点一步步看变量。现在养成 debug 习惯，以后收益巨大。

---

## 一、环境准备（5 分钟，别跳过）

Debug 之前必须确认环境就绪，否则断点根本停不住，或者停在错误的地方。

### 1.1 确认 PostgreSQL 容器在跑

打开 PowerShell（不是 cmd），执行：

```powershell
docker ps --filter "name=ai-pgvector" --format "{{.Names}} {{.Status}}"
```

**期望看到**：
```
ai-pgvector Up X minutes (healthy)
```

- 如果看到空的（没输出）→ 容器没起，执行 `docker start ai-pgvector`
- 如果容器根本不存在 → 回去看 `stage-05-step1-pgvector-setup.md` 重新建容器

### 1.2 确认表结构和索引都在

```powershell
docker exec -i ai-pgvector psql -U aiagent -d ai_agent -c "\d knowledge_chunk"
```

**重点检查两点**（对照 `postgresql-schema.sql`）：
1. `embedding` 列的类型必须是 `halfvec(4000)`（不是 vector，不是 text）
2. 索引列表里必须有 `idx_chunk_embedding_hnsw`，类型是 `hnsw`

**如果 embedding 列不是 halfvec**：说明 schema 没执行过或执行错了，重新跑：
```powershell
docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs\sql\postgresql-schema.sql
```

### 1.3 确认 llama.cpp Embedding 服务在跑

llama.cpp 一个进程同时提供 chat 和 embedding 两个接口（都是 8080 端口）。
测试一下 embedding 接口能不能通：

```powershell
curl -X POST http://127.0.0.1:8080/v1/embeddings -H "Content-Type: application/json" -d "{\"model\":\"qwen3.5-9b-q8\",\"input\":\"测试\"}"
```

**期望**：返回一段 JSON，里面有 `data[0].embedding` 是一个很长的数字数组。
- 如果返回 `501 Not Implemented` → llama.cpp 启动时没加 `--embeddings` 参数
- 如果连接失败 → llama.cpp 没启动

### 1.4 在 IDE 里用 Debug 模式启动项目

⚠️ **重点：必须用 Debug 启动，不能用 Run。**

- **IntelliJ IDEA**：右上角下拉选 `Debug 'AiAgentApplication'`（虫子图标），不是绿色三角
- **VS Code**：按 `F5`（不是 `Ctrl+F5`），或者侧边栏"运行和调试" → 选 Debug 配置
- **Cursor**：和 VS Code 一样，按 `F5`

启动成功标志：控制台看到 `Started AiAgentApplication in X seconds`，端口 8081。

---

## 二、断点设置（核心，照着这张表设）

下面这张表是你这次 debug 要设的**全部断点**。每一条都对应一个"值得看"的瞬间。

> **怎么设断点**：在 IDE 里打开对应文件，**点击代码行号左边的空白处**，会出现一个红点（🔴）。再点一次取消。
> 条件断点（后面会用到）：右键红点 → 输入条件表达式。

| # | 文件 | 行号 | 看什么 | 用于哪条链路 |
|---|---|---|---|---|
| B1 | `EmbeddingService.java` | **46** (`embed` 方法) | 看模型原始返回 4096 维 | 两条都要 |
| B2 | `EmbeddingService.java` | **181** (`truncateDimensions`) | 看截断前后的数组长度 | 两条都要 |
| B3 | `EmbeddingService.java` | **187** (`System.arraycopy`) | 截断瞬间的两个数组 | 两条都要 |
| B4 | `PgKnowledgeChunkMapper.java` | **73** (`updateEmbedding` 方法) | 看写入的 halfvec 字符串 | 写入侧 |
| B5 | `PgKnowledgeChunkMapper.java` | **99** (`searchByVector` 方法) | 看查询向量字符串 | 检索侧 |
| B6 | `VectorSearchService.java` | **98** (embedCost 后) | 看截断后的查询向量 | 检索侧 |
| B7 | `VectorSearchService.java` | **116** (searchCost 后) | 看 HNSW 召回了几个 | 检索侧 |
| B8 | `VectorSearchService.java` | **137** (`similarity = 1.0 - distance`) | 看 distance→similarity 换算 | 检索侧 |
| B9 | `VectorSearchService.java` | **150** 附近 (`subList` topK) | 看最终 topK 结果 | 检索侧 |

**行号可能因为 IDE 显示略有偏差**，找到对应的方法名/代码内容即可，断点设在方法的第一行最稳妥。

---

## 三、第一条链路：写入侧（上传/初始化 → 向量化入库）

这条链路验证：**文本怎么变成 4000 维向量并写入 halfvec 字段**。

### 3.1 只保留写入侧的断点

为了不混乱，**先关掉 B5/B6/B7/B8/B9**（检索侧的），只保留 **B1/B2/B3/B4**。

### 3.2 触发：调用初始化接口

用 Apifox（推荐）或 curl 发请求：

```
POST http://127.0.0.1:8081/api/knowledge/init
```
不需要 Body。

> 为什么用 `/init` 而不是 `/upload`：`/init` 用硬编码的 14 段公司制度文本，不依赖上传文件，最能聚焦"向量化"这一步。`/upload` 链路更长（解析、清洗、切分），会分散注意力。等这条链路懂了，再去看 `/upload`。

### 3.3 跟着断点走（每一步都看 Variables 面板）

#### 🔴 第一次停在 B1（`embed` 方法）
- **看 `text` 变量**：应该是一段公司制度文本，比如考勤制度那段
- **按 F8（Step Over）一行行往下走**，直到 `return vector;`
- **看 `vector` 变量**：展开它，**length 应该是 4096**。这就是模型原始输出
- 💡 **此刻的理解点**：Embedding 就是把文本变成一串数字，这里 4096 个

#### 🔴 然后跳进 B2（`truncateDimensions`）
- 因为 `embedForStorage` 调了 `embed` 又调了 `truncateDimensions`，会自动跳过来
- **看 `raw.length`**：4096
- **看 `target`**：4000（从配置读的 `llm.embedding.max-dimension`）

#### 🔴 停在 B3（`System.arraycopy`）
- 这行还没执行。**按 F8 执行它**
- **看 `truncated` 变量**：现在 length 应该变成 **4000** 了
- 💡 **此刻的理解点**：截断就是从 4096 维数组里拷贝前 4000 个，扔掉后面 96 个

#### 🔴 继续走，回到调用方，停到 B4（`updateEmbedding`）
- **看 `embedding` 参数**：这是一个超长字符串，格式 `[0.023,-0.041,...]`
- **展开看前几个数字**，确认确实是浮点数
- 💡 **此刻的理解点**：这就是要塞进 halfvec 字段的字符串，pgvector 需要 `::halfvec` 转换才能识别

#### 🔴 按 F8 执行 B4（执行 SQL UPDATE）
- **返回值**（受影响行数）应该是 1
- 这一刻数据库里这一行的 `embedding` 字段就被填上了

### 3.4 循环会重复 14 次

`/init` 有 14 段文本，所以 B1→B2→B3→B4 这个循环会走 **14 遍**。
- 前 2-3 遍认真跟，看每段不同的文本
- 觉得懂了之后，**直接按 F9（Resume）让它跑完**，或者在 B4 上右键取消断点

### 3.5 看最终结果

请求返回后，响应应该是：
```json
{
  "totalChunks": 14,
  "successCount": 14,
  "dimension": 4000,          ← 关键！看到 4000 说明截断生效
  "storage": "pgvector halfvec(4000)"
}
```

### 3.6 ✅ 写入侧 Debug 验收标准

走完这条链路，你应该能回答：
1. [ ] 4096 是从哪来的？→ 模型原始输出
2. [ ] 4000 是从哪来的？→ `llm.embedding.max-dimension` 配置
3. [ ] 截断是怎么做的？→ `System.arraycopy` 拷贝前 4000 维
4. [ ] halfvec 字符串长什么样？→ `[0.023,-0.041,...]`，4000 个数字逗号分隔
5. [ ] 为什么需要 `::halfvec`？→ JDBC 传的是 String，PG 要转成 halfvec 类型

**验证数据库里真的写进去了**：
```powershell
docker exec -i ai-pgvector psql -U aiagent -d ai_agent -c "SELECT id, char_count, (embedding IS NOT NULL) AS has_vec FROM knowledge_chunk ORDER BY id LIMIT 5;"
```
应该看到所有行的 `has_vec` 都是 `t`（true）。

---

## 四、第二条链路：检索侧（查询 → HNSW 召回 → topK）

这条链路验证：**用户问题怎么变成向量、HNSW 怎么召回、怎么过滤出 topK**。
这是 HNSW 的核心，比写入侧更值得细看。

### 4.1 开检索侧断点，关写入侧断点

- **打开** B5/B6/B7/B8/B9
- **关闭** B1/B2/B3/B4（B2/B3 可以留着，因为查询也走截断，但先关掉避免乱）
- **重新打开 B2/B3**（检索侧也要截断查询向量，逻辑和写入一样）

> 其实 B1/B2/B3 检索侧也会走（因为查询也要 embed + 截断）。为了不重复，你可以这次**保留 B2/B3**，**关掉 B1**（embed 你已经看过了）。

### 4.2 触发：调用检索接口

用 Apifox：
```
POST http://127.0.0.1:8081/api/knowledge/search/debug
Body (JSON):
{
  "query": "年假有几天",
  "topK": 3
}
```

### 4.3 跟着断点走

#### 🔴 先经过 B2/B3（查询向量化 + 截断）
和写入侧一样，这次 `text` 是 "年假有几天"，截断后还是 4000 维。
💡 **理解点**：查询和入库必须用同样的截断，否则维度空间对不上。

#### 🔴 停在 B6（`VectorSearchService` 第 98 行附近）
- **看 `queryVector`**：length = 4000
- **看 `queryHalfvec`**（按 F8 走过 encode 那行再看）：超长字符串

#### 🔴 停在 B7（`searchByVector` 之后，第 116 行附近）
这是整个步骤 4 最值得看的一行！
- 先看 `efSearch` 变量：40
- 看 `recallLimit` 变量：20
- 按 F8 执行 `setHnswEfSearch`（设置检索精度）
- 按 F8 执行 `searchByVector`（**HNSW 召回发生在这里！**）
- **看 `candidates` 变量**：展开它
  - **size 应该 ≤ 20**（召回上限 20）
  - 每个元素有 `id`、`content`、`source`、`distance`
  - **看第一个元素的 `distance`**：应该在 0.2~0.4 之间（distance 越小越相似）
  - **看第一个元素的 `content`**：应该就是讲年假的那段
- 💡 **理解点**：HNSW 没有遍历全部 chunk，它通过图索引直接"导航"到了最相似的 20 个。这就是 O(log n) 的威力。

#### 🔴 停在 B8（`similarity = 1.0 - distance`）
这是把 distance 换算成 similarity 的地方。
- **看 `distance`**：比如 0.28
- 按 F8 执行这行
- **看 `similarity`**：应该是 0.72（= 1 - 0.28）
- **看 `passed`**：`similarity >= minSimilarity(0.7)`，所以 true
- 💡 **理解点**：pgvector 返回的是距离（0 最相似），但前端展示和阈值判断用的是相似度，所以要 `1 - distance` 换算。

#### 🔴 继续走循环（candidates 有几个就循环几次）
每个候选都会算一次 similarity，达标的进 `results`，不达标的只进 `allScores`（用于展示）。

#### 🔴 停在 B9（topK 截取）
- **看 `results`**：通过阈值过滤后的结果（比如 3-5 个）
- 按 F8 执行 sort 和 subList
- **看 `topResults`**：最终取了 topK=3 个
- 💡 **理解点**：召回 20 → 过滤到几个 → 取 topK 3。这就是"召回 → 过滤 → topK"三阶段。

### 4.4 ✅ 检索侧 Debug 验收标准

走完这条链路，你应该能回答：
1. [ ] HNSW 召回了几个？为什么是这么多？→ 最多 recallLimit=20 个
2. [ ] distance 和 similarity 的关系？→ similarity = 1 - distance
3. [ ] 为什么不在 SQL 里写 `WHERE similarity >= 0.7`？→ 会让 HNSW 索引失效
4. [ ] 阈值过滤在哪做的？→ Java 层（VectorSearchService），不是 SQL
5. [ ] 召回的 candidates 第一个的 content 是不是讲年假的？→ 应该是

### 4.5 看完整返回

Apifox 里返回的 JSON，重点看 `trace`：
```json
{
  "trace": {
    "queryVectorDimension": 4000,        ← 截断后维度
    "totalChunksCompared": 20,           ← HNSW 召回数（不是全库 14！）
    "recallLimit": 20,
    "hnswEfSearch": 40,
    "minSimilarity": 0.7,
    "allChunkScores": [...]              ← 召回候选的排行
  }
}
```

💡 **对比第四阶段**：以前 `totalChunksCompared` 是 14（全库），现在是 20（召回上限）——因为知识库只有 14 个 chunk，召回 20 会把全部召回。等知识库大了（比如 1000 个），这里还是 20，体现 HNSW 的价值。

---

## 五、进阶：对比测试（体会阈值和召回数的作用）

走通两条链路后，做这两个对比实验，你会真正理解参数的意义。

### 实验 1：调小召回数，看召回不全
临时改 `application.yml`：
```yaml
llm:
  rag:
    hnsw-candidates: 3   # 从 20 改成 3
```
重启，再查"年假有几天"。你会发现：
- candidates 只有 3 个（召回不全）
- 但"年假"那段大概率还在 top3 里（因为它最相似）

💡 **结论**：召回数太小会漏掉次相关的资料。生产环境一般召回数 ≥ topK 的 5-10 倍。

### 实验 2：用无关问题触发"短路"
```
POST /api/knowledge/search/debug
Body: { "query": "Java HashMap 原理", "topK": 3 }
```
跟断点会发现：
- HNSW 召回 20 个候选（即使知识库只有 14 个，也会全召回）
- 每个的 similarity 都很低（比如 0.3-0.5）
- **全部 < 0.7 阈值** → `results` 为空
- 这就是"短路返回"的前置条件

💡 **结论**：阈值 0.7 挡住了无关问题。如果你把阈值改成 0.3，HashMap 问题也会命中——这就是为什么阈值要数据驱动地调。

---

## 六、常见 Debug 坑（遇到这些别慌）

### 坑 1：断点根本不停
- **原因 1**：用 Run 启动而不是 Debug 启动（最常见）
- **原因 2**：代码改了没重新编译。IDEA 里按 `Ctrl+F9` 强制 build
- **原因 3**：断点设在注释行或空行上（红点上有叉号）

### 坑 2：断点停在奇怪的地方（比如 Spring 内部）
- 按 `F9`（Resume）让它继续，直到停到你的代码
- 或者用 `Step Over (F8)` 而不是 `Step Into (F7)`，避免跳进 Spring/JDK 源码

### 坑 3：看不懂 Variables 面板里的变量
- `com.example.aiagent.xxx@1234` 这种是对象，展开它看字段
- `float[4096]` 这种数组，IDE 会折叠，点展开看前几个值
- 不认识的变量（Spring 注入的代理对象等）直接忽略，只看你关心的业务变量

### 坑 4：循环走太多遍（14 次太多）
- 在断点上**右键 → 取消断点**，然后 F9 直接跑完
- 或者用**条件断点**：右键红点 → Condition 输入 `i == 0`（只在第一次停）

---

## 七、快捷键速查（IDEA，最常用的 6 个）

| 快捷键 | 名称 | 作用 |
|---|---|---|
| **F8** | Step Over | 执行当前行，不进方法内部（最常用） |
| **F7** | Step Into | 执行当前行，**进**方法内部看细节 |
| **F9** | Resume | 放行到下一个断点（循环太多时用） |
| **Shift+F8** | Step Out | 从当前方法跳出来，回到调用方 |
| **Ctrl+F8** | Toggle Breakpoint | 在当前行加/取消断点 |
| **Alt+F8** | Evaluate Expression | 临时算个表达式（比如看 `vector.length`） |

VS Code / Cursor 的快捷键略有不同，但功能一样，菜单里都能找到。

---

## 八、Debug 之外：两个数据观察小技巧

### 技巧 1：直接在 PG 里看向量距离
不用通过 Java，直接在数据库里跑相似度查询，体会 HNSW 的速度：

```sql
-- 在 psql 里执行（把 '年假' 换成你想测的词，但要先有查询向量才能测）
-- 这条只是让你看 SQL 长什么样，实际查询向量要 Java 生成
\d+ knowledge_chunk
```

### 技巧 2：用 EXPLAIN 看是否走了 HNSW 索引
等步骤 5 学了 EXPLAIN，你可以验证 HNSW 索引真的被用了。现在先知道有这回事。

---

## 九、完成自测（跟完后回答这 5 个问题）

1. 一段文本（比如"年假 5 天"）从字符变成数据库里的 halfvec，中间经过了哪些步骤？
2. 为什么查询向量和入库向量必须用相同的截断策略？
3. HNSW 索引为什么会比"遍历全部 chunk"快？
4. distance = 0.28 时，相似度是多少？会通过 0.7 的阈值吗？
5. 如果我在 SQL 里加 `WHERE (1-(embedding <=> ?)) >= 0.7`，会发生什么？

能答出 4 个以上，步骤 4 就算吃透了。答不出的回去重看对应断点。

---

## 十、推荐节奏

- **今天**：环境准备（第一节）+ 写入侧 debug（第三节）
- **明天**：检索侧 debug（第四节）+ 对比实验（第五节）
- 不要一口气全做完，debug 很费脑，分段效果更好

---

**准备好了就开始第一节的环境检查。任何一步卡住、断点不停、报错，把现象告诉我，我帮你判断是环境问题还是代码问题。**
