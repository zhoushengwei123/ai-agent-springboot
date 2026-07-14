# 第四阶段学习总结：Embedding 与 RAG 完整链路

完成时间：2026-06-13

---

## 一、学到了什么

### 1. 核心概念

| 概念 | 一句话解释 |
|------|-----------|
| Embedding | 把文本变成一串浮点数（向量），语义相近的文本向量距离近 |
| 余弦相似度 | `cos(A,B) = (A·B) / (|A|×|B|)`，衡量两个向量方向接近程度，值域 [-1, 1] |
| Chunk | 把长文档切成小段（100-300 字），每段独立做 Embedding |
| topK | 检索最相似的 K 个 chunk（默认 K=3） |
| RAG | Retrieval-Augmented Generation，先检索相关资料，再让模型基于资料回答 |

### 2. 技术架构

```
完整 RAG 链路：

知识库准备（离线）：
  文档 → 切片(chunk) → Embedding → 存入数据库

用户提问时（在线）：
  用户问题 → Embedding → 向量检索 topK → 注入 System Prompt → 大模型回答
```

### 3. 关键代码文件

| 文件 | 职责 |
|------|------|
| `EmbeddingModelProperties` | Embedding 模型配置（base-url, model, api-key） |
| `EmbeddingService` | 调用 /v1/embeddings 接口，文本→向量 |
| `KnowledgeDocumentEntity` | 知识库文档表实体 |
| `KnowledgeChunkEntity` | 知识库文本块表实体（含 embeddingJson 字段） |
| `KnowledgeBaseService` | 知识库初始化：硬编码 14 段公司制度 → 逐段 Embedding → 存 DB |
| `VectorSearchService` | 向量检索：query Embedding → 全量加载 chunk → 余弦相似度 → topK |
| `RagChatService` | RAG 编排：检索 → 拼接 RAG Prompt → 调大模型 → 返回回答+引用 |

---

## 二、踩过的坑

### 坑 1: llama.cpp 不支持 Embedding（501 错误）

```
错误：POST /v1/embeddings 返回 501
原因：llama.cpp 默认不开启 Embedding 功能
解决：启动时加 --embeddings 参数
```

### 坑 2: Pooling type 'none' 不兼容 OpenAI API（400 错误）

```
错误：Pooling type 'none' is not OAI compatible
原因：llama.cpp 的 pooling 模式默认是 none，不兼容 OpenAI 的 Embedding API 格式
解决：启动时加 --pooling mean 参数
最终启动命令：llama-server -m qwen3.5-9b-q8.gguf --port 8080 --embeddings --pooling mean
```

### 坑 3: selectAllActive SQL 漏掉了 embedding_json 列

```
错误：所有 chunk 的 embeddingJson 为 null，导致向量检索时解析失败
原因：KnowledgeChunkMapper 的自定义 SQL 只 SELECT 了部分列，漏掉了 embedding_json
解决：在 SELECT 列表中加上 embedding_json
```

### 坑 4: 不存在的 conversationId 导致 400 错误

```
错误：ConversationService.resolveConversationId 抛 IllegalStateException("会话不存在")
原因：测试时传了一个数据库中不存在的 conversationId "rag-003"
解决：RagChatService 中增加 try-catch，不存在的会话自动创建新会话
```

---

## 三、测试验证结果

### 测试 1: 知识库有的问题

```
问: "年假有几天"
答: 年假天数根据工龄确定：1-5年 5天，5-10年 10天，10年以上 15天
引用: 请假制度-年假 (sim: 0.7346) + 请假制度-病假与事假 (sim: 0.7282) + 考勤制度 (sim: 0.6926)
结果: ✅ 通过
```

### 测试 2: 多轮对话

```
第一轮: "年假有几天" → 正确回答
第二轮: "那病假呢？工资怎么算" → 正确回答"病假工资按当地最低工资标准的 80% 发放"
结果: ✅ 通过，conversationId 关联正常
```

### 测试 3: 知识库没有的问题（越界问题）

```
问: "公司附近有什么好吃的餐厅推荐"
答: "根据现有资料，未找到与您问题相关的信息"
结果: ✅ 通过，模型没有编造信息，System Prompt 约束生效
```

### 测试 4: 不存在的 conversationId

```
传: conversationId = "rag-003-nonexistent"
结果: ✅ 自动创建新会话，正常返回出差报销标准的答案
```

---

## 四、企业实战思考

### 当前方案 vs 企业方案

| 维度 | 当前（学习版） | 企业级 |
|------|-------------|--------|
| 向量存储 | MySQL LONGTEXT 存 JSON | pgvector / Milvus 专用向量数据库 |
| 检索方式 | 全量加载到内存遍历 | ANN 近似最近邻索引，毫秒级检索 |
| 切片策略 | 手动硬编码 | 自动切片（recursive / 按标题 / overlap） |
| 文档管理 | 代码硬编码 14 段 | PDF/Word/TXT/Markdown 自动解析 |
| 检索增强 | 单纯向量检索 | 混合检索（向量 + 关键词 BM25）+ Reranking |
| 相似度阈值 | 固定 0.4 | 动态调整 + A/B 测试 |
| 缓存 | 无 | chunk 向量内存缓存，避免重复解析 JSON |

### 核心经验

```
1. RAG 的瓶颈在检索，不在模型
   - 检索不到正确的 chunk，模型再强也没用
   - 切片质量和相似度阈值是关键调优点

2. Prompt 设计决定回答风格
   - "只根据资料回答" → 防止模型编造
   - "引用来源" → 可追溯
   - "先结论后详情" → 用户友好

3. 向量维度影响精度
   - qwen3.5-9b 输出 4096 维向量
   - 维度越高，语义表达越精细，但计算成本越高

4. 余弦相似度的阈值选择
   - 0.4 是比较宽松的阈值，能召回更多结果
   - 0.7 以上是比较严格的相关性
   - 企业场景需要根据实际数据调优
```

---

## 五、面试能讲的东西

```
Q: 什么是 RAG？
A: 检索增强生成。大模型不知道企业内部信息，RAG 先从知识库检索相关资料，
   注入到 Prompt 中，让模型基于这些资料回答。本质是"给模型看它不知道的文档"。

Q: RAG 的完整链路？
A: 离线：文档 → 切片 → Embedding → 存入向量数据库
   在线：用户问题 → Embedding → 向量检索 topK → 注入 System Prompt → 模型生成回答

Q: 为什么需要切片？
A: 文档太长超出 token 限制；整篇文档的向量会稀释关键信息；
   切片后可以精确匹配用户问题相关的段落。

Q: 向量检索的原理？
A: 文本经过 Embedding 模型变成高维向量，语义相近的文本向量距离近。
   用余弦相似度衡量距离，取 topK 个最近的 chunk。

Q: 你实际做过什么？
A: 用 Spring Boot 实现了完整的 RAG 链路：
   - EmbeddingService 调用本地 qwen 模型的 /v1/embeddings 接口
   - KnowledgeBaseService 初始化知识库，14 段公司制度，每段做 Embedding 存 MySQL
   - VectorSearchService 实现余弦相似度计算和 topK 检索
   - RagChatService 编排完整链路：检索 → Prompt 注入 → 大模型回答
   - 支持多轮对话和引用来源追溯
```

---

## 六、下一步

第五阶段：企业级 RAG 增强
- 文档自动上传与解析（PDF/Word/Markdown）
- 智能切片策略（recursive / overlap）
- 向量数据库替换 MySQL
- 混合检索（向量 + BM25）+ Reranking
- 知识库管理 CRUD + 权限隔离
