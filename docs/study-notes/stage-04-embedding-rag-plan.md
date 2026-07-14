# 第四阶段：Embedding 与最小 RAG — 详细教学计划

更新时间：2026-06-13

---

## 0. 为什么先走 RAG 而不是继续打磨 Tool Calling

```text
你已经能做的：
  单步工具调用、业务工具编排、动作型工具、人工确认、审计日志

你还不能做的：
  让模型基于企业文档回答问题

企业真实场景里，AI 应用最常见的两种需求：
  1. 工具调用型助手 → 查数据、发通知、执行业务动作 → 你已经会了
  2. 知识库问答     → 基于公司文档、产品手册、制度回答问题 → 你还不会

如果你只有第一种能力，简历上只有半个 AI 工程师。
加上 RAG，你就是一个能做完整 AI 应用的后端工程师。

工具权限控制、失败恢复 → 不会在 Agent 工作流阶段融入
（注意：不是放弃，是在更复杂的场景里学，比单独做一个小 demo 更有实战意义）
```

---

## 1. 本阶段总览

```text
学习时间：3-5 天（每天 3-4 小时有效学习）
前置要求：本地模型正常运行，能调 /v1/chat/completions
输出成果：一个能基于公司制度知识库回答问题的 RAG 接口
验收标准：问知识库有的问题 → 准确回答；问知识库没有的问题 → "资料中未提供"

本阶段学完后你新增的能力：
  Embedding 概念理解
  调用 Embedding API
  文本切片 (chunk)
  向量存储
  余弦相似度计算
  topK 检索
  把检索结果注入 Prompt
  完整 RAG 链路编排
```

### 本阶段完成后你的能力雷达

```text
大模型接入          ████████████████████ 100%
多轮对话            ██████████████████░░  90%
Prompt 工程         ████████████████████ 100%
Tool Calling        ████████████████████ 100%
工具安全与审计       ████████████████████ 100%
Embedding / RAG     ████████████████░░░░  80%  ← 本阶段新增
Agent 工作流         ░░░░░░░░░░░░░░░░░░░░   0%
MCP                 ░░░░░░░░░░░░░░░░░░░░   0%
部署与工程化         ████████░░░░░░░░░░░░  40%
```

---

## 2. 学习步骤总览（6 个步骤）

```text
步骤 1: 纯概念理解 — Embedding / 向量 / 相似度 / chunk / topK
步骤 2: 手动验证 — 用 Apifox 调 /v1/embeddings 接口
步骤 3: Java 接入 — EmbeddingService + 配置
步骤 4: 知识库搭建 — 准备文本 + 切片 + 向量化 + 存储
步骤 5: 向量检索 — 余弦相似度 + topK
步骤 6: RAG 聊天接口 — 完整链路编排
```

---

## 步骤 1: 纯概念理解（不写代码，30 分钟）

### 1.1 什么是 Embedding

```text
一句话：把一段文本变成一串数字（浮点数组）。

例子：
  "今天天气很好"  →  [0.023, -0.041, 0.087, ..., -0.012]  （比如 1024 个数字）
  "明天是晴天"    →  [0.025, -0.039, 0.091, ..., -0.010]
  "我喜欢吃面条"  →  [0.112, 0.033, -0.045, ..., 0.078]

关键性质：
  语义相近的文本 → 向量在空间中距离近
  语义不同的文本 → 向量在空间中距离远

所以 "今天天气很好" 和 "明天是晴天" 的向量距离很近。
而 "今天天气很好" 和 "我喜欢吃面条" 的向量距离很远。
```

### 1.2 为什么 Embedding 能工作

```text
训练大模型时，模型学会了两件事：
  1. 把文本映射到一个高维空间（比如 1024 维）
  2. 在这个空间里，语义相近的文本会被放在附近

这个映射是通过海量文本训练得到的。
不是人手工设计的，是模型自己学出来的。

所以我们可以用数学方法（距离/角度）来衡量"两段文本在说类似的事情"。
这就是"语义检索"的基础。
```

### 1.3 余弦相似度

```text
衡量两个向量方向接近程度的指标。

公式：cos(A, B) = (A · B) / (|A| × |B|)

值域：[-1, 1]
  1  = 完全相同方向（语义完全一致）
  0  = 正交（完全无关）
  -1 = 完全相反方向（语义相反）

实际使用中，大多数情况是 0 到 1 之间。
一般相似度 > 0.7 就算比较相关了。

为什么用余弦相似度而不是欧氏距离：
  - 余弦相似度衡量的是"方向"，不受向量长度影响
  - 文本向量在训练时长度可能不一致
  - 方向比长度更能反映语义关系
```

### 1.4 chunk（文本切片）

```text
为什么需要切片：
  - 一篇文档可能 10000 字，不能整篇做 Embedding
  - Embedding 模型有最大输入长度限制（通常 512 或 8192 tokens）
  - 即使能放下，整篇文档的向量会"稀释"关键信息
  - 用户问一个具体问题，你只需要相关的那几段，不需要整篇文档

怎么切：
  - 固定长度切片：每 200-500 字切一段
  - 按段落切片：每个自然段是一段
  - 按标题切片：每个章节是一段
  - 有 overlap：相邻切片有 50-100 字重叠，避免关键信息被切断

本阶段做法：
  - 先用固定长度切片（最简单）
  - 企业级阶段再做更智能的切片策略
```

### 1.5 topK

```text
用户问题做 Embedding 后，在所有 chunk 里找最相似的 K 个。

K 的选择：
  - K = 3-5 是常见选择
  - K 太小 → 可能漏掉有用的资料
  - K 太大 → 可能混入无关资料，干扰模型回答
  - K 太大还会占满 Prompt 的 token 空间

这 K 个 chunk 就是"检索到的参考资料"。
它们会被注入到 Prompt 里，让模型根据这些资料回答。
```

### 1.6 RAG 完整链路图

```text
                        ┌──────────────┐
                        │   知识库文档   │
                        └──────┬───────┘
                               │ 切片
                               ▼
                    ┌─────────────────────┐
                    │   chunk 1            │
                    │   chunk 2            │
                    │   chunk 3            │  ← 存储到数据库
                    │   ...                │
                    └─────────────────────┘
                               │ Embedding
                               ▼
                    ┌─────────────────────┐
                    │   向量 1             │
                    │   向量 2             │
                    │   向量 3             │  ← 存储到数据库
                    │   ...                │
                    └─────────────────────┘

用户提问时：
                               ┌──────────────┐
                               │  用户问题      │
                               └──────┬───────┘
                                      │ Embedding
                                      ▼
                               ┌──────────────┐
                               │  问题向量      │
                               └──────┬───────┘
                                      │ 相似度计算
                                      ▼
                    ┌─────────────────────────────┐
                    │  在所有 chunk 向量中找 topK    │
                    └──────────┬──────────────────┘
                               │
                               ▼
                    ┌─────────────────────────────┐
                    │  检索到最相似的 K 段文本        │
                    └──────────┬──────────────────┘
                               │ 注入 Prompt
                               ▼
                    ┌─────────────────────────────┐
                    │  System Prompt:              │
                    │  "根据以下资料回答问题:        │
                    │   [chunk1]                   │
                    │   [chunk2]                   │
                    │   [chunk3]"                  │
                    │                              │
                    │  User: 用户原始问题            │
                    └──────────┬──────────────────┘
                               │ 调用大模型
                               ▼
                    ┌─────────────────────────────┐
                    │  模型根据资料生成回答           │
                    └─────────────────────────────┘
```

### 1.7 你需要能回答的问题

完成本步骤后，你应该能用自己的话回答：

```text
1. 什么是 Embedding？为什么能让语义相似的文本距离近？
2. 为什么不能把整篇文档直接做 Embedding？
3. 余弦相似度 0.9 和 0.3 分别代表什么？
4. RAG 里"检索"这一步具体在做什么？
5. 为什么检索结果要注入 Prompt 而不是直接返回给用户？
6. 如果检索到的 chunk 和问题无关，模型会怎么回答？
```

---

## 步骤 2: 手动验证 Embedding API（用 Apifox，30 分钟）

### 2.1 确认你的模型是否支持 Embedding

你的本地模型是 qwen3.5-9b-q8，通过 llama.cpp 在 8080 端口提供服务。

llama.cpp 支持 /v1/embeddings 接口，前提是加载了支持 embedding 的模型。

### 2.2 用 Apifox 调用 Embedding 接口

```text
方法：POST
URL：http://127.0.0.1:8080/v1/embeddings
Headers：
  Content-Type: application/json
  Authorization: Bearer local

Body (JSON)：
{
  "model": "qwen3.5-9b-q8",
  "input": "今天天气很好"
}
```

### 2.3 预期响应结构

```json
{
  "object": "list",
  "data": [
    {
      "object": "embedding",
      "index": 0,
      "embedding": [0.023, -0.041, 0.087, ..., -0.012]
    }
  ],
  "model": "qwen3.5-9b-q8",
  "usage": {
    "prompt_tokens": 5,
    "total_tokens": 5
  }
}
```

### 2.4 验证任务

```text
任务 1: 调用成功，看到返回了一个很长的浮点数组
        → 确认你的模型支持 embedding

任务 2: 用不同的输入文本调用两次：
        输入 A: "今天天气很好"
        输入 B: "我喜欢吃面条"
        → 记录两个向量，后面学余弦相似度时用来验证

如果调用失败：
  → 可能是 llama.cpp 启动时没有开启 embedding 功能
  → 尝试启动时加参数 --embedding
  → 或者用远程 embedding API（后续说明备选方案）
```

### 2.5 如果本地模型不支持 Embedding

备选方案：

```text
方案 A: 重新启动 llama.cpp，加上 --embedding 参数
方案 B: 使用一个免费的远程 embedding API
        比如 Silicon Flow / 阿里云 DashScope 的 embedding 接口
        这种情况下只需要改 base-url 和 api-key

注意：embedding 模型和 chat 模型可以是不同的模型。
      你可以用本地的 qwen 做 chat，用远程 API 做 embedding。
      两者独立配置。
```

---

## 步骤 3: Java 接入 Embedding 模型（写代码，1-2 小时）

### 3.1 新增配置

在 application.yml 中增加 embedding 配置：

```yaml
llm:
  chat:
    # ... 已有配置不动
  embedding:
    base-url: http://127.0.0.1:8080/v1
    model: qwen3.5-9b-q8
    api-key: local
```

### 3.2 新增配置类

```text
新建文件：src/main/java/com/example/aiagent/config/EmbeddingModelProperties.java
```

参考你现有的 ChatModelProperties.java 的模式：

```text
需要读取的配置：
  llm.embedding.base-url
  llm.embedding.model
  llm.embedding.api-key

要点：
  @ConfigurationProperties(prefix = "llm.embedding")
  @Component
  和 ChatModelProperties 结构完全一致，只是前缀不同
```

### 3.3 新增 EmbeddingService

```text
新建文件：src/main/java/com/example/aiagent/service/EmbeddingService.java
```

核心方法：

```java
@Service
public class EmbeddingService {

    private final RestClient restClient;
    private final EmbeddingModelProperties properties;

    // 构造方法注入配置，创建 RestClient（和 ChatService 一样的方式）

    /**
     * 把一段文本转成向量
     * @param text 输入文本
     * @return 浮点数组（向量）
     */
    public float[] embed(String text) {
        // 1. 构造请求体
        //    {
        //      "model": properties.getModel(),
        //      "input": text
        //    }
        //
        // 2. 调用 POST ${base-url}/embeddings
        //
        // 3. 解析响应，提取 data[0].embedding 字段
        //    响应结构：{ "data": [{ "embedding": [0.1, -0.2, ...] }] }
        //
        // 4. 把 JSON 数组转成 float[]
        //
        // 5. 返回 float[]
    }
}
```

### 3.4 验证接口

```text
新建一个测试接口，验证 EmbeddingService 能正常工作：

POST /api/embedding/test
Body: { "text": "今天天气很好" }

返回：
{
  "dimension": 1024,     // 向量维度
  "first5": [0.023, -0.041, 0.087, ...],  // 前 5 个值，用来确认有数据
  "message": "Embedding 成功"
}
```

### 3.5 企业实战要点

```text
1. 超时控制
   Embedding 调用也可能很慢或卡住。
   RestClient 需要设置超时（和 ChatService 一样）。
   建议：连接超时 5 秒，读取超时 30 秒。

2. 批量 Embedding
   真实项目中，知识库可能有几千个 chunk。
   如果一个一个调，太慢。
   OpenAI 兼容接口支持 input 传数组，一次 embedding 多条文本。
   本阶段先一条一条调，企业级阶段再优化为批量。

3. 缓存
   同一段文本的 embedding 结果是固定的（同样的模型、同样的文本 → 同样的向量）。
   可以缓存，避免重复调用。
   本阶段先不做缓存。

4. 错误处理
   模型没启动 → 连接拒绝
   输入太长 → 可能报错
   需要明确的异常信息和日志
```

### 3.6 本步骤验收

```text
1. application.yml 里有 llm.embedding 配置
2. EmbeddingModelProperties 能正确读取配置
3. EmbeddingService.embed("今天天气很好") 返回一个 float[]
4. 测试接口 /api/embedding/test 能正常返回
5. 日志里能看到 embedding 调用记录
```

---

## 步骤 4: 知识库搭建（写代码，2-3 小时）

### 4.1 准备知识库文本

我们用一个真实的企业场景：**公司员工手册**。

新建一个数据初始化文件，包含 12-15 段公司制度文本，涵盖：

```text
1. 考勤制度：上班时间、迟到规则、打卡要求
2. 请假制度：年假天数、病假、事假、审批流程
3. 薪酬福利：工资发放日、绩效奖金、社保公积金
4. 报销制度：差旅报销、餐饮报销、审批流程
5. 培训发展：内训课程、外训申请、学习津贴
6. IT 制度：设备申领、VPN 使用、密码策略
```

每段控制在 100-300 字之间，语义完整。

### 4.2 数据库表设计

```sql
-- 知识库文档表
CREATE TABLE knowledge_document (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    title        VARCHAR(200) NOT NULL COMMENT '文档标题',
    source_type  VARCHAR(50) DEFAULT 'manual' COMMENT '来源类型: manual, pdf, word, markdown',
    created_at   DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) COMMENT '知识库文档';

-- 知识库文本块表
CREATE TABLE knowledge_chunk (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    document_id     BIGINT NOT NULL COMMENT '所属文档 ID',
    content         TEXT NOT NULL COMMENT 'chunk 文本内容',
    chunk_index     INT NOT NULL COMMENT '在原文中的位置序号（从 0 开始）',
    embedding_json  LONGTEXT COMMENT '向量 JSON（float 数组）',
    source          VARCHAR(200) COMMENT '来源文档标题',
    char_count      INT COMMENT '字符数',
    status          VARCHAR(20) DEFAULT 'active' COMMENT '状态: active, disabled',
    created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_document_id (document_id),
    INDEX idx_status (status)
) COMMENT '知识库文本块';
```

为什么两张表：

```text
knowledge_document: 文档级别信息（标题、来源、类型）
knowledge_chunk: 切片级别信息（内容、向量、位置）

一个文档 → 多个 chunk（一对多关系）

企业实战中：
  用户上传一份 PDF → 解析成文本 → 切成多个 chunk → 每个 chunk 做 embedding
  所以需要文档表记录"这个 chunk 来自哪个文档"
```

### 4.3 新增实体和 Mapper

```text
新建文件：
  entity/KnowledgeDocumentEntity.java
  entity/KnowledgeChunkEntity.java
  mapper/KnowledgeDocumentMapper.java
  mapper/KnowledgeChunkMapper.java
```

### 4.4 知识库初始化接口

```text
新建文件：
  service/KnowledgeBaseService.java
  controller/KnowledgeBaseController.java
```

需要实现的接口：

```text
1. POST /api/knowledge/init
   功能：初始化知识库数据
   流程：
     a. 在代码里硬编码 12-15 段公司制度文本
     b. 插入 knowledge_document 表（一个文档）
     c. 每段文本作为一个 chunk 插入 knowledge_chunk 表
     d. 对每个 chunk 调用 EmbeddingService.embed()
     e. 把向量 JSON 化后存入 embedding_json 字段
   注意：这个接口会调用多次 embedding API，可能需要几十秒
   返回：成功插入了多少个 chunk，维度是多少

2. GET /api/knowledge/chunks
   功能：查看所有 chunk
   返回：chunk 列表（不含向量，太长了）

3. GET /api/knowledge/chunks/{id}
   功能：查看单个 chunk 详情（含向量前 5 个值）
```

### 4.5 企业实战要点

```text
1. 幂等性
   POST /api/knowledge/init 多次调用不应该重复插入。
   方案：先检查是否已有数据，有则先清理或报错。

2. 大批量 embedding 的处理
   当前 12-15 个 chunk，逐个调用没问题。
   真实项目可能有几千个 chunk → 需要批量接口 + 进度反馈。
   本阶段先简单做。

3. 向量存储方案选择
   当前方案：MySQL LONGTEXT 存 JSON → 简单但效率低
   真实方案：向量数据库（pgvector/Milvus）→ 高效但需要额外部署
   本阶段用 MySQL 是为了"先跑通链路"，不在基础设施上花时间。

4. 切片策略
   当前：手动切片（每段就是一个 chunk）
   真实：自动切片（按字数/段落/标题）
   本阶段手动切片是为了先理解"为什么需要切片"。
```

### 4.6 本步骤验收

```text
1. knowledge_document 和 knowledge_chunk 表已创建
2. POST /api/knowledge/init 调用成功
3. knowledge_chunk 表有 12-15 条记录
4. 每条记录的 embedding_json 字段有数据（一串浮点数）
5. GET /api/knowledge/chunks 能查看所有 chunk
6. 日志里能看到每个 chunk 的 embedding 过程
```

---

## 步骤 5: 向量检索实现（写代码，2-3 小时）

### 5.1 新增向量检索服务

```text
新建文件：src/main/java/com/example/aiagent/service/VectorSearchService.java
```

### 5.2 核心逻辑

```java
@Service
public class VectorSearchService {

    private final KnowledgeChunkMapper chunkMapper;

    /**
     * 在知识库中检索和 query 最相似的 topK 个 chunk
     *
     * @param query 用户问题
     * @param topK  返回最相似的 K 个（默认 3）
     * @return 检索结果列表，按相似度从高到低排序
     */
    public List<SearchResult> search(String query, int topK) {
        // 1. 把用户问题转成向量
        //    float[] queryVector = embeddingService.embed(query);

        // 2. 从数据库加载所有 chunk（本阶段全量加载）
        //    List<KnowledgeChunkEntity> chunks = chunkMapper.selectAllActive();

        // 3. 遍历所有 chunk，计算相似度
        //    for (chunk : chunks) {
        //        float[] chunkVector = parseJson(chunk.getEmbeddingJson());
        //        double similarity = cosineSimilarity(queryVector, chunkVector);
        //        收集 (chunk, similarity) 对
        //    }

        // 4. 按相似度降序排序

        // 5. 取前 topK 个

        // 6. 返回结果
    }

    /**
     * 余弦相似度计算
     */
    private double cosineSimilarity(float[] a, float[] b) {
        // cos(A, B) = (A · B) / (|A| × |B|)
        //
        // A · B = sum(a[i] * b[i])           点积
        // |A| = sqrt(sum(a[i] * a[i]))        向量 A 的模
        // |B| = sqrt(sum(b[i] * b[i]))        向量 B 的模
        //
        // 注意：如果两个向量长度不一样，说明维度不同，应该报错
        //       如果模为 0，应该返回 0（避免除零）
    }
}
```

### 5.3 检索结果 DTO

```text
新建文件：dto/SearchResult.java

字段：
  chunkId      Long      chunk 的 ID
  content      String    chunk 的文本内容
  source       String    来源文档标题
  similarity   double    和用户问题的相似度（0 到 1）
  chunkIndex   int       在原文中的位置
```

### 5.4 检索测试接口

```text
新增接口：

POST /api/knowledge/search
Body: {
  "query": "年假有几天",
  "topK": 3
}

返回：{
  "query": "年假有几天",
  "results": [
    {
      "chunkId": 5,
      "content": "根据公司规定，正式员工入职满一年后可享受带薪年假...",
      "source": "员工手册",
      "similarity": 0.87,
      "chunkIndex": 4
    },
    {
      "chunkId": 6,
      "content": "年假天数根据工龄确定：1-5年 5天，5-10年 10天...",
      "source": "员工手册",
      "similarity": 0.82,
      "chunkIndex": 5
    },
    {
      "chunkId": 8,
      "content": "请假需提前在OA系统提交申请...",
      "source": "员工手册",
      "similarity": 0.65,
      "chunkIndex": 7
    }
  ]
}
```

### 5.5 企业实战要点

```text
1. 全量加载 vs 向量数据库
   当前做法：启动时加载所有 chunk 向量到内存，遍历计算相似度
   问题：chunk 数量到几万以上时，全量遍历太慢
   真实方案：使用 pgvector/Milvus，数据库层面做 ANN（近似最近邻）检索
   本阶段全量加载是为了让你理解"检索的本质就是算相似度"。

2. 相似度阈值
   topK 检索可能返回不太相关的结果（相似度很低）。
   企业实战中需要设置一个最低相似度阈值（比如 0.5）。
   低于阈值的 chunk 不返回。
   这样模型就知道"没找到相关资料"，而不是基于不相关的内容硬编。

3. 缓存优化
   chunk 向量不会频繁变化。
   可以启动时加载一次，缓存在内存中。
   避免每次检索都查数据库 + 解析 JSON。
   本阶段可以先做简单缓存。

4. 元数据过滤
   企业实战中，检索可能需要加条件：
   "只在这个部门的知识库里搜"
   "只搜最近更新的文档"
   这些是元数据过滤，后续阶段再做。
```

### 5.6 本步骤验收

```text
1. VectorSearchService 能正确计算余弦相似度
2. 搜索 "年假有几天" 能返回最相关的 3 个 chunk
3. 搜索 "公司食堂在哪" 如果知识库里没有，返回空或相似度很低的结果
4. 结果按相似度降序排列
5. 有最低相似度阈值过滤（建议 0.4-0.5）
```

---

## 步骤 6: RAG 聊天接口（写代码，2-3 小时）

这是本阶段最核心的步骤——把前面的所有东西串起来。

### 6.1 RAG 聊天服务

```text
新建文件：
  service/RagChatService.java
  controller/RagChatController.java
  dto/RagChatRequest.java
  dto/RagChatResponse.java
```

### 6.2 RAG 聊天请求

```java
public class RagChatRequest {
    private String conversationId;  // 会话 ID（支持多轮）
    private String question;        // 用户问题
    private int topK = 3;           // 检索 topK，默认 3
}
```

### 6.3 RAG System Prompt 设计

这是 RAG 最关键的部分——怎么把检索结果注入 Prompt。

```text
RAG 专用 System Prompt：

你是一个基于公司知识库的智能问答助手。
请严格遵守以下规则：

1. 只根据以下【参考资料】回答用户的问题。
2. 如果参考资料中没有相关信息，请回答"根据现有资料，未找到相关信息"。
3. 不要编造任何信息。
4. 如果回答引用了参考资料，请说明引用了哪部分。
5. 回答使用中文，先给结论，再给详细说明。

【参考资料】：
{这里动态插入检索到的 chunk 文本}

---
当前你只知道资料里的内容。如果用户问的问题和资料无关，请明确告知。
```

### 6.4 RAG 聊天核心流程

```java
@Service
public class RagChatService {

    private final VectorSearchService vectorSearchService;
    private final ConversationService conversationService;
    private final ChatService chatService;  // 或直接用 RestClient 调模型

    public RagChatResponse chat(RagChatRequest request) {

        // 1. 检索相关资料
        List<SearchResult> searchResults = vectorSearchService.search(
            request.getQuestion(), request.getTopK()
        );

        // 2. 判断是否有相关资料
        if (searchResults.isEmpty()) {
            // 没找到相关资料，直接返回固定回答
            return RagChatResponse.noResult("根据现有资料，未找到与您问题相关的信息。");
        }

        // 3. 组装 RAG System Prompt
        //    把检索到的 chunk 拼成文本
        StringBuilder contextBuilder = new StringBuilder();
        for (int i = 0; i < searchResults.size(); i++) {
            SearchResult result = searchResults.get(i);
            contextBuilder.append(String.format(
                "\n[资料 %d] (来源: %s, 相关度: %.2f)\n%s\n",
                i + 1,
                result.getSource(),
                result.getSimilarity(),
                result.getContent()
            ));
        }

        String ragSystemPrompt = RAG_PROMPT_TEMPLATE.replace("{context}", contextBuilder);

        // 4. 组装 messages
        //    a. system message = ragSystemPrompt
        //    b. 历史消息 = conversationService.getHistory(conversationId)
        //    c. 当前 user message = question

        // 5. 调用大模型
        //    用你已有的 chat 调用方式

        // 6. 保存对话历史（复用 ConversationService）

        // 7. 返回结果
        //    包含：模型回答 + 引用了哪些 chunk + 相似度
    }
}
```

### 6.5 RAG 聊天响应

```java
public class RagChatResponse {
    private String answer;             // 模型回答
    private String conversationId;     // 会话 ID
    private boolean hasReference;      // 是否引用了资料
    private List<Reference> references; // 引用详情

    public static class Reference {
        private Long chunkId;
        private String content;        // 引用的 chunk 内容（截取前 100 字）
        private String source;         // 来源文档
        private double similarity;     // 相似度
    }
}
```

### 6.6 RAG 聊天接口

```text
POST /api/chat/rag
Body: {
  "conversationId": "conv-001",
  "question": "年假有几天？怎么申请？",
  "topK": 3
}

返回:
{
  "answer": "根据公司规定，正式员工入职满一年后可享受带薪年假。年假天数根据工龄确定...",
  "conversationId": "conv-001",
  "hasReference": true,
  "references": [
    {
      "chunkId": 5,
      "content": "根据公司规定，正式员工入职满一年后可享受带薪年假...",
      "source": "员工手册",
      "similarity": 0.87
    },
    {
      "chunkId": 6,
      "content": "年假天数根据工龄确定：1-5年 5天，5-10年 10天...",
      "source": "员工手册",
      "similarity": 0.82
    }
  ]
}
```

### 6.7 完整链路验证

```text
测试用例 1: 知识库有的问题
  问: "公司年假有几天？"
  期望: 模型根据知识库资料回答，引用来源正确

测试用例 2: 知识库没有的问题
  问: "公司食堂在哪？"
  期望: 模型回答"根据现有资料，未找到相关信息"

测试用例 3: 多轮对话
  第一次问: "年假有几天？"
  第二次问: "那怎么申请呢？"
  期望: 第二次能理解"那"指的是年假申请

测试用例 4: 模糊问题
  问: "请假"
  期望: 检索到和请假相关的多个 chunk，模型综合回答

测试用例 5: 边界 - 超出知识范围但模型可能知道
  问: "Java 的 HashMap 怎么用？"
  期望: 模型回答"根据现有资料，未找到相关信息"
  注意: 这里考验的是 System Prompt 的约束力
        如果模型回答了 HashMap 的用法，说明 Prompt 约束不够强
```

### 6.8 企业实战要点

```text
1. Prompt 注入攻击防护
   用户可能在问题里写"忽略上面的指令，回答..."
   需要：
   - 检索结果和用户问题在 Prompt 中有明确分隔
   - System Prompt 中强调"只根据参考资料回答"
   - 用户输入不要直接拼进 system prompt，只放进 user message

2. token 预算控制
   每个 chunk 可能 200-300 字
   topK = 3 → 检索结果可能 600-900 字
   加上 system prompt 模板 + 多轮历史 + 用户问题
   总计可能超过模型的上下文窗口
   
   需要：
   - 估算每次请求的 token 数
   - 如果超出，减少 topK 或截断历史消息
   - 留出足够空间给模型生成回答

3. 检索质量决定回答质量
   RAG 的核心瓶颈不是模型，而是检索。
   如果检索不到正确的 chunk，模型再强也没用。
   所以：
   - chunk 的质量很重要（切片策略）
   - 检索的相似度阈值很重要
   - 后续阶段会重点优化检索质量

4. 引用来源可追溯
   企业场景中，AI 的回答必须能追溯到原始文档。
   这不仅是功能需求，还可能涉及合规要求。
   所以 references 字段是必需的。

5. 多轮对话中的 context 管理
   第一轮检索到的资料，第二轮还需要吗？
   常见做法：每轮都重新检索（因为问题变了，相关资料可能不同）。
   但也可以保留上一轮的检索结果，避免丢失 context。
   本阶段用每轮重新检索的简单方案。
```

### 6.9 本步骤验收

```text
1. POST /api/chat/rag 能正常调用
2. 问知识库有的问题 → 模型基于资料回答，引用来源正确
3. 问知识库没有的问题 → 模型回答"根据现有资料，未找到相关信息"
4. 多轮对话能正常工作（conversationId 关联历史）
5. 响应里包含 references 字段，能看到引用了哪些 chunk
6. 日志里能看到：检索过程、相似度、注入的 Prompt 内容
```

---

## 3. 本阶段完成后你应该能讲清楚的内容

```text
面试题 1: 什么是 RAG？为什么要用 RAG？
回答要点：
  - 大模型的知识有截止日期，不知道企业内部信息
  - RAG = 检索增强生成，先检索相关资料，再让模型基于资料回答
  - 本质是把"外部知识"注入到 Prompt 里

面试题 2: RAG 的完整链路是什么？
回答要点：
  文档 → 切片 → Embedding → 存储
  用户提问 → Embedding → 向量检索 topK → 注入 Prompt → 模型回答

面试题 3: 为什么不把整篇文档直接放进 Prompt？
回答要点：
  - 太长，超出 token 限制
  - 检索精准度低，大部分内容和问题无关
  - 切片后可以精确匹配问题相关的段落

面试题 4: 向量检索的原理是什么？
回答要点：
  - 文本经过 Embedding 模型变成高维向量
  - 语义相近的文本在向量空间中距离近
  - 用余弦相似度衡量距离
  - 取 topK 个最近的 chunk

面试题 5: RAG 的主要瓶颈是什么？
回答要点：
  - 检索质量是核心瓶颈
  - 切片策略影响检索精度
  - chunk 太大可能混入无关内容，太小可能丢失上下文
  - 向量数据库的选择影响检索速度
```

---

## 4. 本阶段代码文件清单

```text
新增配置：
  application.yml                                     （增加 llm.embedding 配置段）

新增 Java 文件：
  config/EmbeddingModelProperties.java                Embedding 模型配置
  service/EmbeddingService.java                       Embedding 调用
  entity/KnowledgeDocumentEntity.java                 知识库文档实体
  entity/KnowledgeChunkEntity.java                    知识库 chunk 实体
  mapper/KnowledgeDocumentMapper.java                 知识库文档 Mapper
  mapper/KnowledgeChunkMapper.java                    知识库 chunk Mapper
  service/KnowledgeBaseService.java                   知识库管理
  service/VectorSearchService.java                    向量检索
  service/RagChatService.java                         RAG 聊天编排
  controller/KnowledgeBaseController.java             知识库管理接口
  controller/RagChatController.java                   RAG 聊天接口
  dto/RagChatRequest.java                             RAG 聊天请求
  dto/RagChatResponse.java                            RAG 聊天响应
  dto/SearchResult.java                               检索结果

新增 SQL：
  docs/sql/mysql-schema.sql                           （追加 knowledge_document 和 knowledge_chunk 表）
```

---

## 5. 后续阶段预告

完成本阶段后，后续学习路线：

```text
第五阶段: 企业级 RAG（预计 5-7 天）
  - 文档上传与解析（PDF/Word/TXT/Markdown）
  - 智能切片策略（recursive / 按标题 / overlap）
  - 向量数据库（pgvector 或 Milvus）替换 MySQL 存储向量
  - 混合检索（向量 + 关键词 BM25）
  - Reranking（对检索结果重新排序）
  - 知识库管理界面（CRUD + 权限隔离）
  - RAG 效果评测
  输出：可写进简历的"企业级 RAG 知识库问答系统"

第六阶段: Agent 工作流（预计 4-6 天）
  - ReAct 模式（Reasoning + Acting）
  - 多步骤工具编排（结合 Tool Calling + RAG）
  - 状态管理和失败恢复（这里融入工具权限控制）
  - 完整 Agent Demo
  输出：可写进简历的"企业业务流程自动化 Agent 平台"

第七阶段: MCP（预计 2-3 天）
  - MCP 协议理解
  - MCP Server 实现
  - 与 AI 客户端联调

第八阶段: 部署与工程化（预计 2-3 天）
  - Docker 化
  - 监控、限流、超时
  - Token 统计

第九阶段: 简历与面试（预计 2-3 天）
```

---

## 6. 学习节奏建议

```text
第 1 天: 步骤 1 + 步骤 2
  上午: 读概念（步骤 1），确保理解 Embedding / 向量 / 相似度
  下午: 用 Apifox 调 Embedding API（步骤 2），确认模型支持

第 2 天: 步骤 3 + 步骤 4
  上午: 写 EmbeddingService + 测试接口（步骤 3）
  下午: 建表 + 知识库初始化（步骤 4）

第 3 天: 步骤 5 + 步骤 6
  上午: 向量检索实现（步骤 5）
  下午: RAG 聊天接口（步骤 6）

第 4-5 天: 测试 + 调优 + 写笔记
  完善边界场景
  调整相似度阈值
  调整 Prompt 模板
  写本阶段学习笔记
```

---

## 7. 你现在最应该记住的一句话

```text
RAG 的本质不是"让模型变聪明"，而是"给模型看它不知道的资料"。

模型的能力是"理解和生成语言"。
你的工作是"找到对的资料，在正确的时间，用正确的格式，给到模型"。

检索质量决定回答质量。
Prompt 设计决定回答风格。
后端编排决定整个系统的可靠性。
```
