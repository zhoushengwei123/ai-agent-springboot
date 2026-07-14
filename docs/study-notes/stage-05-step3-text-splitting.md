# 第五阶段 步骤 3：智能切分（学习笔记）

完成时间：2026-06-15
状态：✅ 已完成并验证

---

## 一、这一步做了什么

把步骤 2 解析出的长纯文本，切成多个语义完整的 chunk。
从这一步开始，知识库的存储单位从"整篇文档"变成"小段文本"。

## 二、核心概念（面试必考）

### 1. 为什么必须切分（3 个原因）

```text
原因 1：Embedding 模型有输入长度限制
  qwen3.5-9b 单次 Embedding 上限 8192 tokens（约 6000 字）
  100 页 PDF 解析出来 5 万字，一次塞不下

原因 2：长文本做 Embedding 会"稀释"语义
  一篇文档同时讲"年假""病假""报销"
  整篇 Embedding → 三个主题语义混在一起
  用户问"年假几天" → 检索不到（被其他主题稀释）

原因 3：检索精度
  RAG 的核心是"找到最相关的那几段"喂给模型
  不切分就无从选择返回哪部分
```

### 2. 切分的核心矛盾

```text
chunk 要小（提高检索精度）  ⟷  chunk 要大（保留上下文完整）

业界经验值（背下来）：
  chunk_size = 300-500 字   平衡点
  chunk_overlap = 50-80 字  约 10%-20% 重叠
```

### 3. 递归字符切分算法（标准答案）

```text
separators = ["\n\n", "\n", "。", "！", "？", "；", "，", " ", ""]

流程（递归降级）：
  1. 用 "\n\n"（段落）切 → 每段 <= chunk_size 就完成
  2. 某段太长 → 用 "\n"（换行）再切
  3. 还太长 → 用 "。"（句号）切
  4. 一直降级到 ""（按字符硬切）

设计思想：
  优先在语义边界切（段落 > 句子 > 词 > 字符）
  保证 chunk 语义尽可能完整
```

### 4. chunk_overlap（面试必问）

```text
没有 overlap：
  chunk1: "...年假天数根据工龄确定：工作满"
  chunk2: "1 年不满 5 年，年假 5 天..."
  → 关键信息被切断！

有 overlap（60 字）：
  chunk1: "...年假天数根据工龄确定：工作满 1 年不满 5 年，年假 5 天"
  chunk2: "工作满 1 年不满 5 年，年假 5 天；工作满 5 年..."
  → 关键信息在两个 chunk 中都出现

overlap 的本质：用空间换准确性，防止边界信息丢失
```

## 三、实测结果

上传 `福利制度.md`（1947 字节）：

```text
切分成 3 个 chunk：
  chunk 0：388 字（第一章交通补贴 + 第二章通讯补贴）
  chunk 1：312 字（第三章健康体检 + 第四章节日福利）
  chunk 2：235 字（第五章补充医疗保险）

长度分布：min=235, max=388, avg=312
全部在 400 字目标范围内 ✅

关键验证：
  ✅ chunk_overlap 生效（相邻 chunk 有重叠文本）
  ✅ 切分边界自然（都在章节边界附近）
  ✅ 没有切断关键信息
  ✅ YAML front matter 被正确剥离（步骤 2 清洗的功劳）
```

## 四、企业实战要点

### 1. chunk_size 不是越小越好

```text
太小（< 100 字）：上下文丢失，检索到的 chunk 答非所问
太大（> 1000 字）：语义稀释，Embedding 精度下降
最佳：300-500 字（中文场景）

调优方法：
  看 /api/knowledge/documents/{id}/chunks 接口的统计
  如果 maxLen 远超 chunk_size → 增大 chunk_size 或检查分隔符
  如果大量 chunk 只有几十字 → 减小 chunk_size
```

### 2. 不同文档类型的切分策略

```text
Markdown：RecursiveCharacterTextSplitter（当前用的）
          或 MarkdownHeaderTextSplitter（按标题切，带元数据）

PDF/Word：RecursiveCharacterTextSplitter（通用）
         复杂版式用 Unstructured 保留表格

代码文档：CodeTextSplitter（按函数/类切，不切断代码块）

HTML：HtmlSectionSplitter（按标签切）
```

### 3. 切分质量直接影响 RAG 成败

```text
RAG 的瓶颈在检索，检索的瓶颈在切分：
  切得好 → 检索精准 → 模型回答准确
  切得差 → 检索到无关 chunk → 模型胡说

这就是为什么步骤 3 比其他步骤更关键
```

### 4. 企业里的扩展

```text
当前实现：纯字符切分（RecursiveCharacterTextSplitter）
企业级扩展：
  - 按语义切分（SemanticChunker）：用 Embedding 算相邻句子相似度，
    在相似度突降处切（更智能但慢）
  - 按文档结构切分：保留标题层级作为元数据
  - 表格/代码整体保留：检测到表格就不切
```

## 五、本步骤产出

```text
代码：
├── config/SplitProperties.java（切分配置：chunk_size/overlap/separators）
├── dto/TextChunk.java（切分结果 DTO）
├── service/RecursiveCharacterTextSplitter.java（核心切分算法）
├── pgmapper/PgKnowledgeChunkMapper.java（chunk 表 Mapper）
├── pgmapper/entity/PgKnowledgeChunkEntity.java（chunk 实体）
├── controller/KnowledgeChunkController.java（切分结果查询接口）
└── service/KnowledgeUploadService.java（改造：上传后自动切分入库）

配置：
└── application.yml 加 knowledge.split 节点

数据库：
  knowledge_chunk 表新增了 3 条记录（documentId=3 的 chunk）
```

## 六、面试问答

### Q：你们怎么切分文档？

> "用 RecursiveCharacterTextSplitter，LangChain 的标准算法。准备一组分隔符按优先级递归使用——先按段落切，段落太长按句子，句子太长按词，最后按字符硬切。保证 chunk 在语义边界切分，尽可能完整。
>
> 参数是 chunk_size=400 字，overlap=60 字。overlap 防止关键信息被切断在边界。"

### Q：chunk_overlap 是什么？为什么需要？

> "切分时相邻 chunk 保留一段重叠文本。比如 chunk_size=400，overlap=60，chunk2 的前 60 字会和 chunk1 的后 60 字重复。
>
> 这样关键信息即使被切断在边界，也会在两个 chunk 中都出现，检索时不会丢失。本质是用存储空间换检索准确性。"

### Q：chunk_size 怎么定？

> "中文场景 300-500 字是经验值。太小上下文丢失，太大语义稀释。具体值要根据实际效果调——看切分结果的长度分布，如果 maxLen 远超目标值说明分隔符不够，如果大量 chunk 只有几十字说明 chunk_size 太大。"

### Q：切分对 RAG 有多重要？

> "切分是 RAG 检索质量的基础。切得好检索精准，切得差检索到无关内容，模型再强也没用。RAG 的瓶颈在检索，检索的瓶颈在切分。"

## 七、下一步

**步骤 4：向量数据库迁移（pgvector + HNSW 索引）**

当前 chunk 的 embedding 字段都是 null（pendingEmbedding=3）。
下一步会给每个 chunk 做 Embedding，存入 pgvector 的 halfvec(4000) 字段，
然后用 HNSW 索引实现毫秒级向量检索。
