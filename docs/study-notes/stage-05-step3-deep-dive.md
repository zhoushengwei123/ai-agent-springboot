# 手把手吃透智能切分（Step-by-Step 深度解析）

阅读时间：60-90 分钟
阅读方式：打开 IDEA 对照代码，按本文档的顺序逐段理解
目标：读完能在面试中讲清楚"递归字符切分的每一步在做什么、为什么这么做"

---

## 第 0 步：先理解"为什么必须切分"

RAG 的本质是"给模型看它不知道的资料"。但资料不能整篇丢给模型，必须先切分。

### 不切分会怎样（3 个致命问题）

```text
问题 1：Embedding 模型有输入长度限制
  ┌─────────────────────────────────────────┐
  │ qwen3.5-9b 单次 Embedding 上限           │
  │   = 8192 tokens ≈ 6000 中文字            │
  │                                          │
  │ 一份 100 页 PDF 解析出来                  │
  │   = 5 万字                                │
  │                                          │
  │ 5 万 > 6000 → 模型拒绝处理                │
  └─────────────────────────────────────────┘

问题 2：长文本做 Embedding 会"稀释"语义
  假设一篇文档讲三个主题：
    "公司有年假 5 天/10 天/15 天"
    "病假工资按最低工资 80% 发放"
    "出差住宿报销标准 300/500 元"

  整篇做 Embedding 后，向量是三个主题的"混合体"
  用户问"年假几天" → 向量检索算相似度
    问题向量 = "年假"方向
    文档向量 = "年假+病假+报销"混合方向
    相似度被稀释 → 排不到前面 → 检索失败

  这就是"语义稀释"——文档越长，单个主题的语义越弱

问题 3：检索精度丧失
  RAG 的核心是"找最相关的那几段"喂给模型
  不切分 → 要么整篇返回（token 爆炸）
           要么没法选择返回哪部分
```

**结论**：必须把长文本切成小段，每段聚焦一个主题，独立 Embedding。

---

## 第 1 步：切分的核心矛盾

切分要平衡两个互相冲突的目标：

```text
       chunk 要小                        chunk 要大
       (提高检索精度)                     (保留上下文)
           ←─────────────────────────────→
                ↑
              平衡点
          300-500 字（中文）
```

### 为什么不能太小（< 100 字）

```text
chunk = "工作满"
用户问"年假几天" → 检索到这个 chunk → 模型看到"工作满"三个字
模型："工作满什么？满几年？几天假？" → 答不出来

原因：上下文丢失。chunk 太短，模型看不到完整信息
```

### 为什么不能太大（> 1000 字）

```text
chunk = "年假5天...病假80%...报销300元...培训...社保...公积金..."（1000字）
用户问"年假几天" → 这个 chunk 里有年假，但也有 9 个其他主题
Embedding 后向量被 9 个主题稀释 → 相似度不高 → 可能排不进 topK

原因：语义稀释。chunk 太长，单个主题的语义被冲淡
```

### 平衡点：300-500 字

```text
一个完整的知识点（规则 + 例外 + 申请方式）通常 300-500 字
比如"年假制度"：
  "正式员工入职满一年后可享受带薪年假。
   工龄 1-5 年：5 天
   工龄 5-10 年：10 天
   工龄 10 年以上：15 天
   年假当年有效，不跨年累积。
   申请方式：在 OA 系统提交，直属领导审批。"
   → 约 100 字，刚好一个完整知识点

chunk_size = 400 字，能容纳 1-3 个相关知识点
```

---

## 第 2 步：递归字符切分算法（核心！）

这是 LangChain 的经典算法，**企业 RAG 的标准切分方式**。

### 算法核心思想

```text
准备一组"分隔符"，按优先级使用：
  separators = ["\n\n", "\n", "。", "！", "？", "；", "，", " ", ""]

优先级从高到低：
  \n\n  段落分隔符（最希望在这里切）
  \n    换行符
  。    中文句号
  ！    感叹号
  ？    问号
  ；    分号
  ，    逗号
  ' '   空格
  ''    空字符串（兜底，按字符硬切）
```

### 算法流程（用真实例子讲）

假设有一段文本（chunk_size=400）：

```text
"第一章 年假\n\n年假天数根据工龄确定：工作满1年不满5年5天，满5年不满10年10天，10年以上15天。申请方式：OA系统提交。\n\n第二章 病假\n\n病假工资按最低工资80%发放，需提供三甲医院证明。"
```

**第 1 轮：用 `\n\n`（段落分隔符）切**

切出 4 段：
```
段A: "第一章 年假"                          (6 字)  ✅ <= 400
段B: "年假天数根据工龄确定...OA系统提交。"      (60 字) ✅ <= 400
段C: "第二章 病假"                          (6 字)  ✅ <= 400
段D: "病假工资按最低工资80%发放...医院证明。"   (40 字) ✅ <= 400
```

每段都 <= 400，切分完成！但这些都是小段，需要合并成接近 400 的 chunk。

**合并 + 加 overlap**（下一步讲）

### 如果某段太长怎么办（递归降级）

假设段B 是 600 字（超过 400）：

```text
第 1 轮：\n\n 切出段B（600字）→ 超过 400
第 2 轮：对段B 用 \n 切 → 还是太长
第 3 轮：对段B 用 。 切 → 切成多个句子
         句子1: "年假天数根据工龄确定..." (50字) ✅
         句子2: "工作满1年不满5年5天..." (40字) ✅
         句子3: "满5年不满10年10天..." (35字) ✅
         ...
         每个句子都 <= 400 → 完成

这就是"递归降级"：段落太长就退到句子，句子太长退到词，最后退到字符
```

---

## 第 3 步：逐行解析 recursiveSplit 方法

打开 `RecursiveCharacterTextSplitter.java`，找到 `recursiveSplit` 方法：

```java
private List<String> recursiveSplit(String text, int chunkSize,
                                     String[] separators, int sepIndex) {
    List<String> result = new ArrayList<>();
```

**讲解**：方法的 4 个参数
- `text`：要切的文本
- `chunkSize`：目标最大长度（400）
- `separators`：分隔符数组
- `sepIndex`：当前用第几个分隔符（从 0 开始，递归时 +1）

### 代码块 1：终止条件 1——文本够小

```java
    // 文本已经 <= chunkSize，直接返回
    if (text.length() <= chunkSize) {
        result.add(text);
        return result;
    }
```

**讲解**：这是递归的"出口"。如果文本已经够小（比如 50 字），不用切，直接返回。

举例：`"第一章 年假"` 只有 6 字，<= 400，直接收。

### 代码块 2：终止条件 2——所有分隔符用完

```java
    // 所有分隔符都用完了，按字符硬切（兜底）
    if (sepIndex >= separators.length) {
        result.addAll(hardSplit(text, chunkSize));
        return result;
    }
```

**讲解**：如果 9 个分隔符都切不动（极少见，比如一串无标点的乱码），用 `hardSplit` 按字符数硬切。

`hardSplit` 的实现：
```java
private List<String> hardSplit(String text, int chunkSize) {
    List<String> result = new ArrayList<>();
    for (int i = 0; i < text.length(); i += chunkSize) {
        result.add(text.substring(i, Math.min(i + chunkSize, text.length())));
    }
    return result;
}
```

就是按 chunkSize 步长切片。这是**最后的保底**——保证一定能切到 <= chunkSize。

### 代码块 3：用当前分隔符切

```java
    String separator = separators[sepIndex];

    // 用当前分隔符切
    String[] parts;
    if (separator.isEmpty()) {
        // 空字符串分隔符 = 按字符切
        parts = splitByChars(text, chunkSize);
    } else {
        parts = text.split(java.util.regex.Pattern.quote(separator), -1);
    }
```

**讲解**：
- `separators[sepIndex]`：取当前的分隔符（比如第一个是 `"\n\n"`）
- `Pattern.quote(separator)`：把分隔符转义。`\n\n` 不是正则特殊字符，但 `.` 是。用 `Pattern.quote` 保证按字面量切分
- `-1` 参数：`split` 的 limit 参数，`-1` 表示保留尾部空字符串。不加的话 `"a\n\n".split("\n\n")` 会丢掉尾部空串

### 代码块 4：遍历切出来的每一段

```java
    // 遍历切出来的每一段
    for (String part : parts) {
        if (part.isEmpty()) continue;

        if (part.length() <= chunkSize) {
            // 这段够小，直接收
            result.add(separator.isEmpty() ? part : separator + part);
        } else {
            // 这段还是太大，用下一个分隔符继续切（递归降级）
            result.addAll(recursiveSplit(part, chunkSize, separators, sepIndex + 1));
        }
    }
    return result;
```

**讲解**：核心的递归逻辑。

对每一段判断：
- 够小（<= 400）→ 直接收
- 还是太大（> 400）→ **递归**：用 `sepIndex + 1`（下一个分隔符）再切

**为什么 `separator + part`**：因为 `split` 会去掉分隔符。比如 `"A\n\nB".split("\n\n")` 得到 `["A", "B"]`，`\n\n` 丢了。加回来保持段落边界。

**递归的执行轨迹**（用之前的例子）：

```text
recursiveSplit(整篇文本, sepIndex=0)
  separator = "\n\n"
  切出 [段A(6字), 段B(600字), 段C(6字), 段D(40字)]
  
  段A: 6 <= 400 → 收
  段B: 600 > 400 → 递归
    recursiveSplit(段B, sepIndex=1)
      separator = "\n"
      切出 [段B1, 段B2, ...]
      段B1 还是 > 400 → 递归
        recursiveSplit(段B1, sepIndex=2)
          separator = "。"
          切出 [句1, 句2, ...]
          每个 <= 400 → 收 ✅
  段C: 6 <= 400 → 收
  段D: 40 <= 400 → 收
```

这就是"递归降级"——不断换更细的分隔符，直到每段 <= chunkSize。

---

## 第 4 步：逐行解析 mergeSegments 方法（overlap 的实现）

切分后每段可能只有几十字，需要合并成接近 chunkSize 的 chunk。

### 为什么需要合并

```text
recursiveSplit 后的结果可能是：
  [段A(6字), 段B(60字), 段C(6字), 段D(40字)]

直接做 chunk 的话，每个 chunk 只有几十字，太小了。
需要合并相邻的段，凑成接近 400 字：
  chunk0 = 段A + 段B + 段C = 72 字（还不到 400，继续加）
  chunk0 += 段D = 112 字（继续加...）
  ...
```

### overlap 的实现

打开 `mergeSegments` 方法：

```java
private List<String> mergeSegments(List<String> segments, int chunkSize, int chunkOverlap) {
    List<String> result = new ArrayList<>();
    if (segments.isEmpty()) return result;

    StringBuilder current = new StringBuilder();
    String overlapTail = "";  // 上一个 chunk 的尾部，作为下一个 chunk 的头部
```

**讲解**：
- `current`：当前正在拼接的 chunk
- `overlapTail`：上一个 chunk 的最后 N 个字符，会作为下一个 chunk 的开头

### 核心循环

```java
    for (String segment : segments) {
        // 如果加上这段会超过 chunkSize，且当前 chunk 不为空 → 结算当前 chunk
        if (current.length() + segment.length() > chunkSize && current.length() > 0) {
            // 结算：保存当前 chunk
            String chunk = current.toString();
            result.add(chunk);

            // 保存尾部作为下一个 chunk 的 overlap
            overlapTail = chunk.length() > chunkOverlap ?
                    chunk.substring(chunk.length() - chunkOverlap) : chunk;

            // 开始新 chunk：头部加上 overlap
            current = new StringBuilder(overlapTail);
        }

        // 累加当前段
        current.append(segment);
    }
```

**逐行讲解**：

1. `current.length() + segment.length() > chunkSize`：判断"加上这段会不会超长"
2. `current.length() > 0`：确保不是第一个段（第一个段即使超长也要先加）
3. `result.add(chunk)`：结算——把当前拼接的文本作为一个 chunk 存起来
4. `overlapTail = chunk.substring(chunk.length() - chunkOverlap)`：取当前 chunk 的**最后 60 字**（chunkOverlap=60）
5. `current = new StringBuilder(overlapTail)`：开始新 chunk，**头部先加上 overlap**

### overlap 的效果（图解）

```text
假设 chunk_size=100, chunk_overlap=20

原始文本（连续的段）：
  [段1][段2][段3][段4][段5][段6][段7]...

切分过程：
  chunk0 = 段1 + 段2 + 段3（凑到接近 100 字）
           ────────────────
           结算，保存
  
  取 chunk0 的最后 20 字作为 overlap：
           ────────────[尾20字]
  
  chunk1 = [尾20字] + 段4 + 段5（凑到接近 100 字）
           ↑ 这 20 字和 chunk0 的尾部重叠！
           ────────────────
           结算，保存
  
  取 chunk1 的最后 20 字作为 overlap：
           ────────────[尾20字]
  
  chunk2 = [尾20字] + 段6 + 段7
           ↑ 和 chunk1 重叠
           ...

最终结果：
  chunk0: 段1段2段3
  chunk1: [段3尾]段4段5     ← 段3的尾部在两个chunk都有
  chunk2: [段5尾]段6段7     ← 段5的尾部在两个chunk都有

效果：如果"年假5天"这句话在段3的尾部，
      它会同时出现在 chunk0 和 chunk1 → 检索不会丢失
```

### 为什么 overlap 能防止信息丢失

```text
没有 overlap 的危险场景：
  段3 = "年假天数根据工龄确定：工作满"
  段4 = "1 年不满 5 年，年假 5 天"

  chunk0 = 段1段2段3 → "...工作满"（缺天数）
  chunk1 = 段4段5段6 → "1 年不满 5 年..."（缺前提）

  用户问"年假几天"：
    检索到 chunk0 → "工作满" → 答不出
    检索到 chunk1 → "1年5天" → 不知道在说什么
    两个都不完整！

有 overlap（20 字）：
  chunk0 = 段1段2段3 → "...工作满"
  chunk1 = "工作满" + 段4段5 → "工作满1年不满5年年假5天"  ← 完整！

  用户问"年假几天"：
    检索到 chunk1 → 完整答案 ✅
```

---

## 第 5 步：理解配置参数（SplitProperties）

打开 `SplitProperties.java`，看 3 个参数：

### 参数 1：chunk-size

```java
@Positive
@Max(value = 5000, message = "chunk-size 不能超过 5000")
private int chunkSize = 400;
```

```yaml
knowledge:
  split:
    chunk-size: 400
```

**调优指南**：
- 默认 400 字（中文最佳）
- 如果检索结果经常"答非所问" → 减小到 300
- 如果检索结果"信息不全" → 增大到 500
- 不要超过 1000（语义稀释）

### 参数 2：chunk-overlap

```java
@Positive
@Max(value = 1000, message = "chunk-overlap 不能超过 1000")
private int chunkOverlap = 60;
```

**调优指南**：
- 默认 60 字（400 的 15%）
- 经验值：chunk_size 的 10%-20%
- 太小（< 20）：防不住边界切断
- 太大（> 200）：存储浪费 + 检索重复

### 参数 3：separators

```java
private String[] separators = {"\n\n", "\n", "。", "！", "？", "；", "，", " ", ""};
```

**这个顺序是 LangChain 的标准做法**，企业项目直接用。

为什么是这个顺序：
- `\n\n` 最优先（段落是完整语义单元）
- `\n` 次之（换行）
- `。！？；` 标点（句子边界）
- `，` 逗号（更细的句子切分）
- ` ` 空格（英文/代码）
- `""` 兜底（按字符硬切）

---

## 第 6 步：理解 split 主方法

```java
public List<TextChunk> split(String text) {
    int chunkSize = splitProperties.getChunkSize();
    int chunkOverlap = splitProperties.getChunkOverlap();
    String[] separators = splitProperties.getSeparators();

    // 第 1 步：递归切分成小段（每段 <= chunkSize）
    List<String> segments = recursiveSplit(text, chunkSize, separators, 0);

    // 第 2 步：合并相邻小段 + 加 overlap
    List<String> merged = mergeSegments(segments, chunkSize, chunkOverlap);

    // 第 3 步：包装成 TextChunk，加 index
    List<TextChunk> chunks = new ArrayList<>();
    for (int i = 0; i < merged.size(); i++) {
        String content = merged.get(i).trim();
        if (!content.isEmpty()) {
            chunks.add(new TextChunk(content, chunks.size()));
        }
    }
    return chunks;
}
```

**3 步流程**：

```text
输入：长文本
  ↓
第 1 步 recursiveSplit：切成很多小段（每段 <= 400）
  ↓
第 2 步 mergeSegments：合并相邻小段（凑成接近 400）+ 加 overlap
  ↓
第 3 步 包装：转成 TextChunk 对象，加 index
  ↓
输出：List<TextChunk>
```

---

## 第 7 步：理解切分结果如何入库

打开 `KnowledgeUploadService.java` 第 142-167 行：

```java
// 8. 智能切分（步骤 3 新增）
List<TextChunk> chunks = textSplitter.split(cleanedText);
for (TextChunk chunk : chunks) {
    PgKnowledgeChunkEntity chunkEntity = new PgKnowledgeChunkEntity();
    chunkEntity.setDocumentId(doc.getId());
    chunkEntity.setContent(chunk.getContent());
    chunkEntity.setChunkIndex(chunk.getIndex());
    chunkEntity.setSource(doc.getTitle());
    chunkEntity.setCharCount(chunk.getCharCount());
    chunkEntity.setStatus("active");
    chunkEntity.setCreatedAt(LocalDateTime.now());
    // embedding 暂时为 null（步骤 4 做 Embedding 时填充）
    chunkMapper.insert(chunkEntity);
}

// 9. 更新文档状态为 READY，记录 chunk 数量
doc.setStatus("READY");
doc.setChunkCount(chunks.size());
doc.setUpdatedAt(LocalDateTime.now());
documentMapper.updateById(doc);
```

**讲解**：
- 切分后遍历每个 chunk，创建 `PgKnowledgeChunkEntity` 插入数据库
- 每个 chunk 是 `knowledge_chunk` 表的一行
- `embedding` 字段暂时为 null（步骤 4 才做向量化）
- 全部插入后，更新文档状态为 `READY`

### 数据库表的状态变化

```text
上传前：
  knowledge_document 表：无记录
  knowledge_chunk 表：无记录

上传 + 切分后：
  knowledge_document 表：
    id=3, title=福利制度, status=READY, chunk_count=3
  
  knowledge_chunk 表：
    id=1, document_id=3, index=0, content="交通补贴...", embedding=null
    id=2, document_id=3, index=1, content="健康体检...", embedding=null
    id=3, document_id=3, index=2, content="补充医疗...", embedding=null
```

---

## 第 8 步：实测数据复盘

上传 `福利制度.md` 的真实切分结果：

### 切分前（清洗后文本，约 1200 字）

```text
# 公司福利制度汇编

本制度由人力资源部制定，适用于全体正式员工。

## 第一章 交通补贴
...（交通补贴规则）

## 第二章 通讯补贴
...（通讯补贴规则）

## 第三章 健康体检
...（体检规则）

## 第四章 节日福利
...（节日福利）

## 第五章 补充医疗保险
...（医疗保险规则）
```

### 切分后（3 个 chunk）

| chunk | 长度 | 内容范围 |
|-------|------|---------|
| 0 | 388 字 | 开头 → 第二章通讯补贴 |
| 1 | 312 字 | 第三章健康体检 → 第四章节日福利 |
| 2 | 235 字 | 第五章补充医疗保险 → 结尾 |

### 关键观察

```text
1. 长度都在 400 字目标范围内（235-388） ✅
   没有 chunk 严重超长或过短

2. 切分边界都在章节附近（## 第N章） ✅
   recursiveSplit 优先用 \n\n 切，章节之间正好是 \n\n

3. overlap 生效 ✅
   chunk1 开头："需申请。"（来自 chunk0 的"申请方式"段尾）
   chunk2 开头："满 3 个月的员工按 50% 发放。"（来自 chunk1 的节日福利段尾）

4. YAML front matter 被剥离 ✅
   切分结果里没有 "---\ntitle: xxx\n---" 这种元数据
   （这是步骤 2 的 TextCleanerService 做的）
```

---

## 第 9 步：企业实战要点（面试加分）

### 要点 1：切分是 RAG 检索质量的基础

```text
RAG 的瓶颈链：
  切分质量 → 检索质量 → 回答质量

切分错了（关键信息被切断），后面 Embedding 和模型再强也救不回来。
这就是为什么步骤 3 比其他步骤更关键。
```

### 要点 2：不同文档类型用不同切分策略

```text
当前实现：RecursiveCharacterTextSplitter（通用）
适用：PDF/Word/纯文本

企业级扩展：
  Markdown → MarkdownHeaderTextSplitter
    按 # / ## / ### 切，每个 chunk 带 {"chapter":"请假制度","section":"年假"} 元数据
    检索时可以按章节过滤

  代码文档 → CodeTextSplitter
    按函数/类边界切，不切断代码块

  HTML → HtmlSectionSplitter
    按标签切（<div>, <section>）
```

### 要点 3：语义切分（更智能但更慢）

```text
当前：基于分隔符（字符层面）
进阶：基于语义（SemanticChunker）

SemanticChunker 原理：
  1. 把文本按句子切开
  2. 对每个句子做 Embedding
  3. 计算相邻句子的相似度
  4. 在相似度"突降"的地方切（说明话题转换了）

优点：切分更符合语义边界
缺点：要为每个句子做 Embedding，慢且贵
适用：对质量要求极高的场景
```

### 要点 4：chunk 元数据的重要性

```text
当前 chunk 的 metadata 是空的。
企业级会在 metadata 里存：
  {
    "document_id": 3,
    "chapter": "第三章",
    "section": "健康体检",
    "page": 5,
    "author": "人力资源部"
  }

检索时可以过滤："只搜第三章的内容"
这是"知识库权限隔离"的基础
```

---

## 第 10 步：面试自测（10 题）

如果能用自己的话回答这 10 题，说明你吃透了：

```text
1. RAG 为什么必须切分？不切分会怎样？
   → 3 个原因：Embedding 长度限制 / 语义稀释 / 检索精度

2. chunk_size 怎么定？太大太小有什么问题？
   → 300-500 字。太大稀释语义，太小丢上下文

3. chunk_overlap 是什么？为什么需要？
   → 相邻 chunk 重叠的字符数。防止关键信息被切断在边界

4. overlap 设多少合适？
   → chunk_size 的 10%-20%

5. 递归字符切分的分隔符顺序是什么？为什么这样排？
   → 段落 > 句子 > 词 > 字符。优先在语义边界切

6. "递归降级"是什么意思？
   → 段落太长就退到句子，句子太长退到词，最后按字符硬切

7. mergeSegments 做了什么？
   → 把切出来的小段合并成接近 chunk_size 的 chunk，并加 overlap

8. 如果一段文本没有任何标点（比如一串数字），怎么切？
   → 所有分隔符切不动，用 hardSplit 按字符硬切（兜底）

9. Markdown 文档应该用什么切分策略？
   → MarkdownHeaderTextSplitter，按标题切，带章节元数据

10. 切分质量怎么评估？
    → 看切分结果的长度分布（min/max/avg）
    → 用评测集测召回率（步骤 7 会做）
    → 人工抽查 chunk 内容是否语义完整
```

---

## 附录：完整执行流程图

```text
用户上传 福利制度.md（1947 字节）
  ↓
KnowledgeUploadController.upload()
  ↓
KnowledgeUploadService.uploadAndParse()
  │
  ├── 1. 校验文件（大小、文件名）
  ├── 2. SHA-256 哈希
  ├── 3. 去重检查
  ├── 4. Tika 解析 → ParsedDocument（含纯文本）
  ├── 5. 文本清洗 → cleanedText（7 步清洗）
  │
  ├── 6. 智能切分（步骤 3 核心）
  │     └── RecursiveCharacterTextSplitter.split(cleanedText)
  │           │
  │           ├── recursiveSplit：递归降级切成小段
  │           │     \n\n → \n → 。 → ， → 字符
  │           │
  │           ├── mergeSegments：合并 + 加 overlap(60字)
  │           │
  │           └── 返回 3 个 TextChunk
  │
  ├── 7. 文档入库 knowledge_document（status=PROCESSING）
  ├── 8. chunk 入库 knowledge_chunk（embedding=null）
  │     id=1, index=0, content="交通补贴..."（388字）
  │     id=2, index=1, content="健康体检..."（312字）
  │     id=3, index=2, content="补充医疗..."（235字）
  │
  └── 9. 更新文档状态 status=READY, chunk_count=3
  ↓
返回 documentId=3
```

---

## 下一步建议

读完这份文档后，建议你做这件事加深理解：

```text
动手实验：改 chunk_size 看 cut 效果变化

1. 把 application.yml 的 chunk-size 改成 200，重新上传文档
   → 观察 chunk 数量变多（大概 5-6 个），每个更短

2. 改成 800，重新上传
   → 观察 chunk 数量变少（大概 2 个），每个更长

3. 把 chunk-overlap 改成 0，重新上传
   → 观察 chunk 边界是否会出现信息切断

通过对比实验，你会对参数的作用有直观感受。
```

如果读完还有疑问，告诉我具体哪一步不理解，我再展开讲。
