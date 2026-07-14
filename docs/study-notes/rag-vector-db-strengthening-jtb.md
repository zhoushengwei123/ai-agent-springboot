# RAG 与向量数据库补强：以网约车监管接口协议 OCR JSON 为例

> 案例文件：`C:/Users/dev/Downloads/JTB.pdf_by_PaddleOCR-VL-1.6.json`
>
> 文档目标：不是做一个“能切片入库”的 demo，而是把这类 **OCR 版面文档 + 接口协议表格** 做成生产级 RAG 知识库。

---

## 0. 开发硬性要求

这份文档可以作为后续开发文档使用，但实现时必须满足下面硬性要求。

### 0.1 Java 代码注释要求

所有新增 Java 代码必须写教学型注释，尤其是下面这些类：

```text
PaddleOcrJsonReader
LayoutAwareChunkTransformer
InterfaceSpecChunkBuilder
RagChunkEmbeddingWriter
JtbRagDebugController
```

注释标准：

```text
1. 类级注释必须说明：这个类负责什么、不负责什么、输入输出是什么、和哪个组件协作。
2. 方法级注释必须说明：参数含义、返回值含义、什么时候调用、是否有数据库写入或远程调用副作用。
3. 关键流程必须按“第 1 步 / 第 2 步 / 第 3 步”写注释，说明为什么这样做。
4. 表格解析、标题栈维护、接口聚合、embedding 入库、metadata filter 必须重点注释。
5. 禁止只有“解析 JSON”“保存数据”这种空泛注释。
```

示例：

```java
/**
 * 读取 PaddleOCR-VL 导出的 JSON，并转换成本项目内部的页面版面块模型。
 *
 * <p>这个类只负责“读”和“基础字段映射”，不负责切片、不负责 embedding、不负责写数据库。
 * 这样拆分的原因是：OCR JSON 的字段结构可能随 PaddleOCR 版本变化，而切片策略属于业务规则，
 * 二者分开后，后续替换 OCR 引擎时只需要改 Reader，不影响 chunk 生成逻辑。</p>
 */
public class PaddleOcrJsonReader {
}
```

### 0.2 数据库字段注释要求

所有新增表和字段都必须写数据库注释。

原因：

```text
RAG 表里的字段不是普通业务字段，很多字段会影响召回质量。
例如 chunk_type、section_no、table_no、interface_code、embedding_model 如果没有注释，
后续排查“为什么召回错了”时很难判断字段真实语义。
```

执行要求：

```text
1. create table 后必须补 comment on table。
2. 每个字段必须补 comment on column。
3. metadata/jsonb 字段必须说明内部约定。
4. embedding 字段必须说明维度、模型、距离函数假设。
5. content_raw 必须说明保存原始 OCR 表格/JSON，用于溯源，不直接给模型生成。
```

### 0.3 API 示例要求

所有开发完成后的调试接口，文档里必须给出：

```text
1. 请求方法
2. 接口地址
3. Content-Type
4. 可复制 JSON body
5. 预期关键响应字段
```

本阶段默认提供两个 debug API：

```text
POST /api/debug/rag/jtb/import
POST /api/debug/rag/jtb/search
```

---

## 1. 结论先行

这份 JSON 不适合按固定字符数切片。

原因很明确：它不是普通文章，而是“技术要求正文 + 大量接口协议表”。如果按 `800 字 + 100 overlap` 硬切，会把接口标题、业务描述、URL、IPCType、字段表拆散，导致 RAG 回答接口问题时经常漏字段、漏 URL、漏必填约束。

推荐方案：

```text
标题层级切正文
+ 表格原子化
+ 接口级聚合
+ 元数据过滤
+ 混合检索
+ rerank
+ 引用溯源
```

也就是：

```text
PDF OCR JSON
-> 版面块解析
-> 标题树恢复
-> 表题绑定表格
-> 每个接口聚合成 interface_spec chunk
-> 表格另存 table_schema chunk
-> embedding 入 pgvector
-> keyword + vector 混合召回
-> rerank
-> 带页码、表号、章节号回答
```

---

## 2. 这份 OCR JSON 里有哪些数据

通过实际读取 `JTB.pdf_by_PaddleOCR-VL-1.6.json`，结构统计如下：

| 数据类型 | 数量 | 说明 | 是否建议进入主检索 |
|---|---:|---|---|
| 页面 | 89 | JSON 顶层数组，每个元素基本对应一页 | 是，作为 `page_start/page_end` |
| block 总数 | 772 | PaddleOCR-VL 识别出的版面块 | 是，作为解析输入 |
| `doc_title` | 1 | 文档标题 | 是，作为全局 metadata |
| `paragraph_title` | 106 | 章节标题，包括 `6.2.1`、`A.4.1`、`B.9.4` | 是，作为 chunk 边界 |
| `text` | 323 | 正文段落、业务描述、说明文字 | 是 |
| `table` | 140 | 表格 HTML，核心知识集中在这里 | 是，重点处理 |
| `figure_title` | 102 | 表题 / 图题，例如 `表 A.4 xxx请求报文格式` | 是，必须绑定后续 table |
| `image` | 2 | 架构图、技术架构图 | 暂存文字上下文，后续可做多模态 |
| `content` | 2 | 目录页 | 可单独建目录索引，不进主召回 |
| `number/header/vision_footnote` | 96 左右 | 页码、页眉、脚注 | 默认过滤 |

表题进一步统计：

| 表题类型 | 数量 | 例子 | 处理方式 |
|---|---:|---|---|
| 接口定义表 | 63 | `表 A.3 网约车平台公司基本信息接口定义` | 和接口标题、业务描述聚合 |
| 请求报文格式表 | 32 | `表 A.4 网约车平台公司基本信息请求报文格式` | 单独保存字段 schema，并挂到接口 |
| 通用表 | 4 | `表 A.1 通用报文结构`、`表 A.2 返回码定义` | 做 code/reference chunk |
| 架构图标题 | 2 | `图 5-1 总体架构图` | 保存为 image_context chunk |

---

## 3. 为什么不能固定长度切片

普通文本切片常见写法：

```text
每 800 字切一段
相邻 chunk 重叠 100 字
```

这种方式适合博客、说明文、FAQ，但不适合接口协议文档。

问题主要有三个：

| 问题 | 后果 |
|---|---|
| 表格被截断 | 用户问字段长度时，召回不到完整字段行 |
| 接口定义表和请求字段表分离 | 用户问“接口怎么调用”时，只拿到 URL，拿不到请求字段 |
| 标题上下文丢失 | `CompanyId` 这类字段在多个接口里重复出现，不带章节会答错 |

这份文档里有大量重复字段，例如：

```text
CompanyId
Address
UpdateTime
Flag
```

如果 chunk metadata 里没有 `section_no`、`interface_code`、`table_no`，向量召回很容易把不同接口的字段混在一起。

---

## 4. 推荐的 chunk 类型

### 4.1 `section_text`

用于正文说明，例如系统概述、业务架构、功能要求、安全要求。

切片规则：

```text
以 paragraph_title 为边界
同一标题下的 text 合并
超过 1000-1500 中文字再按自然段二次切
保留 section_path
```

示例：

```json
{
  "chunk_type": "section_text",
  "section_no": "6.2.1",
  "section_title": "信息报备与比对",
  "section_path": "6 网约车监管信息交互平台功能要求 > 6.2 网约车运营监管功能 > 6.2.1 信息报备与比对",
  "page_start": 11,
  "page_end": 11
}
```

适合回答：

```text
网约车监管平台有哪些运营监管功能？
车辆定位展示功能是什么？
系统安全要求有哪些？
```

### 4.2 `table_schema`

用于单张表格，尤其是字段表。

切片规则：

```text
figure_title + table 必须绑定
每张表默认作为一个 chunk
如果表格超过 30 行，再按字段组拆分
保留原始 HTML table，同时生成 Markdown / JSON 文本用于 embedding
```

示例：

```json
{
  "chunk_type": "table_schema",
  "table_no": "A.4",
  "table_title": "网约车平台公司基本信息请求报文格式",
  "section_no": "A.4.1",
  "page_start": 21,
  "columns": ["元素名称", "必选", "类型", "长度", "字段名称", "描述"]
}
```

适合回答：

```text
CompanyName 字段是否必填？
Identifier 字段长度是多少？
车辆基本信息接口有哪些字段？
```

### 4.3 `interface_spec`

这是本案例最重要的 chunk 类型。

一个接口一个 `interface_spec`，聚合以下内容：

```text
接口章节标题
+ 业务描述
+ 接口定义表
+ 请求报文格式表
+ 相关说明文字
```

示例：

```json
{
  "chunk_type": "interface_spec",
  "section_no": "A.4.1",
  "section_title": "网约车平台公司基本信息接口",
  "interface_code": "baseInfoCompany",
  "url": "/baseinfo/company",
  "http_method": "POST",
  "request_table_no": "A.4",
  "definition_table_no": "A.3",
  "page_start": 20,
  "page_end": 21
}
```

适合回答：

```text
baseInfoCompany 接口怎么调用？
网约车平台公司基本信息接口 URL 是什么？
这个接口请求体有哪些必填字段？
```

### 4.4 `code_reference`

用于返回码、通用报文结构、枚举表、公共约束。

示例：

```json
{
  "chunk_type": "code_reference",
  "table_no": "A.2",
  "table_title": "返回码定义",
  "page_start": 20
}
```

适合回答：

```text
952 返回码是什么意思？
通用报文结构有哪些字段？
IPCType 在报文里表示什么？
```

### 4.5 `image_context`

用于架构图。

当前 OCR JSON 里有 2 个 `image` block，但没有真正解析图中所有节点。

处理方式：

```text
先保存图题
+ 图前后 1-2 个正文段
+ pageNo
+ image URL / 本地图片引用
```

后续如果要做多模态 RAG，再用视觉模型把图转成结构化描述。

---

## 5. OCR JSON 到 chunk 的解析策略

### 5.1 先恢复阅读顺序

每页的 `parsing_res_list` 已经有 `block_order`，但部分 `figure_title/table` 没有稳定的 `block_order`。

推荐排序：

```text
优先 block_order
没有 block_order 时用 block_bbox 的 y 坐标
同一 y 附近再按 x 坐标
```

伪代码：

```java
blocks.sort(
    Comparator.comparing(block -> block.blockOrderOrLargeNumber())
        .thenComparing(block -> block.bbox().top())
        .thenComparing(block -> block.bbox().left())
);
```

### 5.2 过滤无效 block

默认过滤：

```text
number
header
footer
vision_footnote
content（目录页可单独处理）
```

不要过滤：

```text
figure_title
table
paragraph_title
text
doc_title
image
```

### 5.3 构建标题栈

标题形态包括：

```text
## 6 网约车监管信息交互平台功能要求
### A.4.1.网约车平台公司基本信息接口
#### 5.3.1 与道路运政管理信息系统边界
```

推荐提取字段：

```text
heading_level
section_no
section_title
section_path
```

示例：

```text
### A.4.1.网约车平台公司基本信息接口

section_no = A.4.1
section_title = 网约车平台公司基本信息接口
heading_level = 3
```

### 5.4 表题绑定表格

规则：

```text
遇到 figure_title
-> 暂存为 pendingTableTitle
-> 下一个 table 绑定这个 title
-> 生成 table_schema chunk
```

注意：

```text
figure_title 不一定只有表，也可能是图。
表题一般以 “表” 开头，图题一般以 “图” 开头。
```

### 5.5 接口聚合

规则：

```text
遇到标题匹配 A.x.x 或 B.x.x 且标题包含 “接口”
-> 开启一个 interface_spec 聚合器
-> 收集后续 text、接口定义表、请求报文格式表
-> 直到下一个同级接口标题出现
-> 输出一个 interface_spec chunk
```

接口 chunk 的文本建议这样组织：

```markdown
# A.4.1 网约车平台公司基本信息接口

业务描述：用于网约车平台公司向部级平台发起请求，更新网约车平台公司信息。

## 接口定义

- 业务接口代码 IPCType：baseInfoCompany
- 是否强制要求：是
- URL：/baseinfo/company
- HTTP 方法：POST
- Content-Type：application/json 或 application/x-protobuf
- Accept-Charset：utf-8

## 请求报文字段

| 元素名称 | 必选 | 类型 | 长度 | 字段名称 | 描述 |
|---|---|---|---|---|---|
| CompanyId | 是 | 字符型 | V32 | 公司标识 | 部统一分配 |
| CompanyName | 是 | 字符型 | V256 | 公司名称 | 全称 |
```

这样 embedding 更容易捕捉“接口名、接口代码、URL、字段”的语义关系。

---

## 6. 入库表结构设计

### 6.1 文档表：`rag_document`

```sql
create table rag_document (
    id bigserial primary key,
    doc_key varchar(128) not null unique,
    title varchar(512) not null,
    source_type varchar(64) not null,
    source_path text not null,
    parser_name varchar(128) not null,
    parser_version varchar(64) not null,
    content_hash varchar(128) not null,
    created_at timestamp not null default now(),
    updated_at timestamp not null default now()
);

comment on table rag_document is 'RAG 文档主表：记录一次可入库知识源的文档级信息，例如 OCR JSON 来源、解析器版本和内容哈希。';
comment on column rag_document.id is '文档主键，供 chunk 表关联使用。';
comment on column rag_document.doc_key is '业务唯一文档标识，例如 JTB-technical-requirement；用于重复入库时做幂等判断。';
comment on column rag_document.title is '文档标题，例如“网络预约出租汽车监管信息交互平台 总体技术要求（暂行）”。';
comment on column rag_document.source_type is '文档来源类型，例如 paddleocr_json、pdf、markdown；用于区分不同解析入口。';
comment on column rag_document.source_path is '原始文件路径或对象存储地址，用于问题溯源和重新解析。';
comment on column rag_document.parser_name is '解析器名称，例如 PaddleOCR-VL；用于评估不同解析器效果。';
comment on column rag_document.parser_version is '解析器版本，例如 1.6；解析器升级后可以重新入库并对比召回效果。';
comment on column rag_document.content_hash is '文档内容哈希，用于判断源文件是否变化，避免重复 embedding。';
comment on column rag_document.created_at is '记录创建时间。';
comment on column rag_document.updated_at is '记录最后更新时间。';
```

核心点：

```text
doc_key：业务唯一标识，例如 JTB-technical-requirement
content_hash：用于判断文档是否变更
parser_version：OCR/parser 升级后可以重新入库并对比效果
```

### 6.2 chunk 表：`rag_chunk`

```sql
create table rag_chunk (
    id bigserial primary key,
    doc_id bigint not null references rag_document(id),
    chunk_key varchar(256) not null unique,
    chunk_type varchar(64) not null,
    section_no varchar(64),
    section_title varchar(512),
    section_path text,
    table_no varchar(64),
    table_title varchar(512),
    interface_code varchar(128),
    url text,
    http_method varchar(16),
    page_start int,
    page_end int,
    content_text text not null,
    content_raw jsonb,
    metadata jsonb not null default '{}'::jsonb,
    content_hash varchar(128) not null,
    created_at timestamp not null default now(),
    updated_at timestamp not null default now()
);

comment on table rag_chunk is 'RAG chunk 主表：保存结构化切片文本、章节信息、表格信息、接口信息和溯源元数据。';
comment on column rag_chunk.id is 'chunk 主键，供 embedding 表和召回日志引用。';
comment on column rag_chunk.doc_id is '所属文档 ID，关联 rag_document.id。';
comment on column rag_chunk.chunk_key is 'chunk 业务唯一键，建议由 doc_key、chunk_type、section_no、table_no、hash 组成，用于幂等更新。';
comment on column rag_chunk.chunk_type is 'chunk 类型，例如 section_text、interface_spec、table_schema、code_reference、image_context；直接影响检索过滤策略。';
comment on column rag_chunk.section_no is '章节编号，例如 6.2.1、A.4.1、B.9.4；用于精确定位文档结构。';
comment on column rag_chunk.section_title is '章节标题，例如“网约车平台公司基本信息接口”。';
comment on column rag_chunk.section_path is '完整章节路径，例如“附录 A > A.4 > A.4.1”，用于回答时补充上下文。';
comment on column rag_chunk.table_no is '表号，例如 A.4、B.33；表格类 chunk 必填。';
comment on column rag_chunk.table_title is '表题，例如“网约车平台公司基本信息请求报文格式”。';
comment on column rag_chunk.interface_code is '接口业务代码 IPCType，例如 baseInfoCompany；接口协议问答的重要过滤字段。';
comment on column rag_chunk.url is '接口 URL，例如 /baseinfo/company；仅接口定义类 chunk 使用。';
comment on column rag_chunk.http_method is '接口 HTTP 方法，例如 POST；仅接口定义类 chunk 使用。';
comment on column rag_chunk.page_start is 'chunk 来源起始页码，用于答案引用和人工核对。';
comment on column rag_chunk.page_end is 'chunk 来源结束页码，用于跨页接口或跨页表格溯源。';
comment on column rag_chunk.content_text is '用于 embedding 和模型上下文的规范化文本，表格应转成 Markdown 或自然语言描述。';
comment on column rag_chunk.content_raw is '原始结构化内容，例如 OCR block、HTML table、字段 JSON；用于溯源展示，不直接作为生成上下文。';
comment on column rag_chunk.metadata is '扩展元数据，例如 bbox、parser_confidence、columns、tenant_id、tags；新增键必须在开发文档中说明。';
comment on column rag_chunk.content_hash is 'chunk 内容哈希，用于判断切片是否变化，避免重复生成 embedding。';
comment on column rag_chunk.created_at is '记录创建时间。';
comment on column rag_chunk.updated_at is '记录最后更新时间。';
```

### 6.3 embedding 表：`rag_chunk_embedding`

```sql
create table rag_chunk_embedding (
    id bigserial primary key,
    chunk_id bigint not null references rag_chunk(id),
    embedding_model varchar(128) not null,
    embedding_dim int not null,
    embedding vector(1024) not null,
    created_at timestamp not null default now(),
    unique (chunk_id, embedding_model)
);

comment on table rag_chunk_embedding is 'RAG chunk 向量表：保存每个 chunk 在指定 embedding 模型下的向量表示。';
comment on column rag_chunk_embedding.id is 'embedding 记录主键。';
comment on column rag_chunk_embedding.chunk_id is '关联 rag_chunk.id，表示该向量属于哪个 chunk。';
comment on column rag_chunk_embedding.embedding_model is 'embedding 模型名称，例如 bge-m3、text-embedding-3-large；同一 chunk 可保存多个模型版本。';
comment on column rag_chunk_embedding.embedding_dim is '向量维度，必须和 embedding 字段定义一致，例如 1024。';
comment on column rag_chunk_embedding.embedding is 'chunk 向量；默认按 cosine distance 建索引和检索，模型变更时必须重新评估。';
comment on column rag_chunk_embedding.created_at is '向量生成时间，用于排查模型版本和入库批次。';
```

如果你后面继续用 `halfvec`：

```sql
embedding halfvec(1024) not null
```

`halfvec` 能降低存储和索引体积，但精度略有损失。生产上通常要用评测集比较召回率再决定。

### 6.4 召回日志表：`rag_retrieval_log`

```sql
create table rag_retrieval_log (
    id bigserial primary key,
    query_id varchar(128) not null,
    user_query text not null,
    doc_filter jsonb,
    retrieval_strategy varchar(64) not null,
    top_k int not null,
    result_chunk_ids jsonb not null,
    latency_ms int not null,
    created_at timestamp not null default now()
);

comment on table rag_retrieval_log is 'RAG 召回日志表：记录每次检索的 query、过滤条件、策略、结果和耗时，用于评估和排查召回问题。';
comment on column rag_retrieval_log.id is '召回日志主键。';
comment on column rag_retrieval_log.query_id is '一次 RAG 请求的唯一 ID，可与 traceId/runId 关联。';
comment on column rag_retrieval_log.user_query is '用户原始问题，保留用于复盘召回效果。';
comment on column rag_retrieval_log.doc_filter is '本次检索使用的文档和 metadata 过滤条件，例如 doc_key、chunk_type、interface_code。';
comment on column rag_retrieval_log.retrieval_strategy is '召回策略，例如 vector_only、keyword_only、hybrid_rrf、hybrid_rerank。';
comment on column rag_retrieval_log.top_k is '最终返回给上游 RAG 的 chunk 数量。';
comment on column rag_retrieval_log.result_chunk_ids is '召回结果 chunk ID 列表，按最终排序保存，便于复盘。';
comment on column rag_retrieval_log.latency_ms is '本次召回耗时，单位毫秒。';
comment on column rag_retrieval_log.created_at is '召回发生时间。';
```

这张表非常重要。

没有召回日志，就无法回答这些问题：

```text
为什么这次没召回接口定义？
是 embedding 不行，还是切片不行？
是 metadata filter 过滤错了，还是 rerank 排错了？
```

---

## 7. pgvector 知识补强

### 7.1 向量数据库不是“存一个 embedding”

生产 RAG 里的向量数据库至少承担 5 件事：

```text
1. 存向量
2. 存 metadata
3. 做相似度搜索
4. 做权限/类型/文档过滤
5. 支持索引、评估、更新、回滚
```

所以你设计表时，不能只有：

```sql
id, content, embedding
```

至少还要有：

```text
doc_id
chunk_type
section_no
table_no
interface_code
page_start/page_end
content_hash
embedding_model
metadata
```

### 7.2 距离函数怎么选

pgvector 常见距离：

| 距离 | 操作符 | 适用场景 |
|---|---|---|
| L2 distance | `<->` | 通用欧氏距离，部分 embedding 可用 |
| inner product | `<#>` | 模型明确推荐内积时使用 |
| cosine distance | `<=>` | 文本 embedding 最常用，关注方向相似度 |

本项目建议默认：

```text
cosine distance
```

原因：

```text
接口协议问答更关注语义方向，例如“订单成功接口字段”和“请求报文格式”的语义接近，而不是向量长度。
```

### 7.3 HNSW 与 IVFFlat 怎么选

| 索引 | 优点 | 缺点 | 建议 |
|---|---|---|---|
| HNSW | 召回质量好，查询快，不需要训练 | 构建慢，占内存更多 | 生产默认优先 |
| IVFFlat | 构建相对轻，适合大批量 | 需要数据量足够，召回受 lists/probes 影响明显 | 数据很大、成本敏感时考虑 |

本项目建议：

```sql
create index rag_chunk_embedding_hnsw_idx
on rag_chunk_embedding
using hnsw (embedding vector_cosine_ops);
```

如果用 `halfvec`：

```sql
create index rag_chunk_embedding_hnsw_idx
on rag_chunk_embedding
using hnsw (embedding halfvec_cosine_ops);
```

### 7.4 metadata filter 的意义

用户问：

```text
baseInfoCompany 接口有哪些字段？
```

不应该全库向量搜索。

应该先加过滤：

```text
doc_key = JTB
chunk_type in (interface_spec, table_schema)
interface_code = baseInfoCompany 或 section_title 包含 网约车平台公司基本信息
```

再做 vector search。

否则 `CompanyId` 会召回大量接口，结果非常容易混。

### 7.5 混合检索为什么必要

接口协议文档有大量精确 token：

```text
baseInfoCompany
/baseinfo/company
IPCType
CompanyId
VehicleNo
A.4.1
表 A.4
```

这些内容用纯向量不稳定。

推荐检索链路：

```text
用户问题
-> query rewrite：提取接口名 / 字段名 / 表号 / 章节号
-> metadata filter
-> dense vector search topK=30
-> keyword/BM25 search topK=30
-> RRF 融合
-> rerank topK=5
-> ReviewAdvisor 检查引用来源
-> 生成答案
```

---

## 8. 入库流程

### 8.1 ETL 总流程

Spring AI 的文档处理思想可以对应为：

```text
DocumentReader
-> DocumentTransformer
-> DocumentWriter
```

放到本案例就是：

```text
PaddleOcrJsonReader
-> JtbLayoutAwareChunkTransformer
-> PgVectorDocumentWriter
```

### 8.2 推荐实现步骤

```text
第 1 步：读取 JSON 顶层数组，生成 Page 对象
第 2 步：每页按 block_order/bbox 排序
第 3 步：过滤页码、页眉、脚注、目录
第 4 步：识别标题层级，维护 section stack
第 5 步：figure_title 绑定 table/image
第 6 步：普通正文生成 section_text
第 7 步：接口章节聚合生成 interface_spec
第 8 步：每张表生成 table_schema/code_reference
第 9 步：对 content_text 做 embedding
第 10 步：写入 rag_document/rag_chunk/rag_chunk_embedding
```

### 8.3 chunk_key 设计

建议：

```text
{doc_key}:{chunk_type}:{section_no}:{table_no}:{page_start}:{hash8}
```

示例：

```text
JTB:interface_spec:A.4.1:A.3-A.4:20:9f12ab33
JTB:table_schema:A.4.1:A.4:21:aa91cd02
```

这样重跑入库时可以做幂等更新。

---

## 9. 检索与回答策略

### 9.1 问接口怎么调用

用户问题：

```text
网约车平台公司基本信息接口怎么调用？
```

检索策略：

```text
优先 chunk_type = interface_spec
召回接口定义表 + 请求字段表
答案必须包含 IPCType、URL、HTTP 方法、Content-Type、必填字段摘要
```

回答结构：

```text
接口：网约车平台公司基本信息接口
IPCType：baseInfoCompany
URL：/baseinfo/company
HTTP 方法：POST
请求体关键必填字段：CompanyId、CompanyName、Identifier ...
来源：A.4.1，表 A.3，表 A.4，第 20-21 页
```

### 9.2 问字段含义

用户问题：

```text
CompanyName 字段长度是多少？
```

检索策略：

```text
先识别字段名 CompanyName
如果没有接口上下文，需要追问或返回多个匹配
如果有接口上下文，只查对应 table_schema
```

注意：

```text
CompanyName 可能在多个接口出现。
不能在没有接口上下文时武断回答唯一结果。
```

### 9.3 问返回码

用户问题：

```text
952 返回码是什么意思？
```

检索策略：

```text
chunk_type = code_reference
table_title = 返回码定义
keyword 精确匹配 952
```

### 9.4 问系统功能

用户问题：

```text
部级平台支持哪些基本功能？
```

检索策略：

```text
section_text + table_schema
优先召回 表6-1 部级平台基本功能配置表
```

---

## 10. 评估问题集

入库后不要只靠肉眼看答案，至少准备这些问题做回归。

接口定义类：

```text
1. baseInfoCompany 接口的 URL 和 HTTP 方法是什么？
2. 网约车平台公司支付信息接口的 IPCType 是什么？
3. 订单成功接口是否强制要求？
4. 私人小客车合乘订单支付接口的 topics 参数是什么？
```

字段 schema 类：

```text
1. 网约车平台公司基本信息接口中 CompanyName 是否必填，长度是多少？
2. 车辆基本信息接口有哪些必填字段？
3. 驾驶员基本信息接口中 DriverPhone 的类型和长度是什么？
4. 订单发起接口中 OrderId 字段含义是什么？
```

通用协议类：

```text
1. 通用报文结构包含哪些字段？
2. IPCType 在通用报文结构中表示什么？
3. 952 返回码是什么意思？
4. Content-Type 支持哪些值？
```

功能说明类：

```text
1. 网约车监管信息交互平台的建设目的是什么？
2. 部级平台和省级平台的系统边界是什么？
3. 网约车运营监管功能包括哪些？
4. 部级平台基本功能配置有哪些？
```

评估指标：

| 指标 | 含义 |
|---|---|
| `hit@5` | 正确 chunk 是否出现在前 5 个召回结果 |
| `mrr` | 正确 chunk 排名是否靠前 |
| `answer_contains_required_fields` | 答案是否包含 URL、IPCType、字段长度等关键项 |
| `citation_accuracy` | 引用的页码、表号是否正确 |
| `field_confusion_rate` | 是否把其他接口的同名字段答进来 |

---

## 11. 面试八股：为什么向量数据库不是简单相似度搜索？

题目：

```text
RAG 系统里，为什么不能只把文档切片后存向量，然后做 topK 相似度搜索？
```

标准答案：

```text
1. 真实文档有结构，标题、表格、图片、代码、接口字段的切片策略不同。
2. 同名字段和重复概念很多，必须依赖 metadata filter 缩小范围。
3. 精确词如接口名、URL、字段名不一定适合纯向量召回，需要混合检索。
4. 向量召回只解决候选集问题，最终排序通常还要 rerank。
5. 生产系统必须考虑权限、租户隔离、增量更新、版本回滚、召回日志和评估。
```

本项目体现：

```text
这份网约车接口协议里 CompanyId、UpdateTime、Flag 等字段在多个接口重复出现。
如果只做 topK 向量搜索，用户问某个接口字段时，很容易召回另一个接口的字段表。
所以本项目需要把 section_no、table_no、interface_code、chunk_type 写入 metadata，
先过滤，再混合召回，最后 rerank。
```

加分追问：

```text
1. HNSW 和 IVFFlat 怎么选？
2. 为什么接口协议文档更需要 keyword + vector 混合检索？
3. chunk 粒度过大和过小分别有什么问题？
4. metadata filter 是在向量召回前做，还是召回后做？
5. 如何评估一次切片策略是否有效？
```

---

## 12. 接口验收示例

本阶段至少提供两个 debug API，方便在 Apifox 里验证“入库是否成功”和“召回是否准确”。

### 12.1 导入 OCR JSON

请求方法：

```text
POST
```

接口地址：

```text
/api/debug/rag/jtb/import
```

Content-Type：

```text
application/json
```

请求 body：

```json
{
  "docKey": "JTB-technical-requirement",
  "title": "网络预约出租汽车监管信息交互平台 总体技术要求（暂行）",
  "sourceType": "paddleocr_json",
  "sourcePath": "C:/Users/dev/Downloads/JTB.pdf_by_PaddleOCR-VL-1.6.json",
  "parserName": "PaddleOCR-VL",
  "parserVersion": "1.6",
  "embeddingModel": "bge-m3",
  "chunkOptions": {
    "enableInterfaceAggregation": true,
    "enableTableSchemaChunk": true,
    "ignoreDirectoryPages": true,
    "maxSectionTextChars": 1200
  }
}
```

预期关键响应字段：

```json
{
  "docKey": "JTB-technical-requirement",
  "pageCount": 89,
  "blockCount": 772,
  "chunkCount": 0,
  "interfaceSpecCount": 0,
  "tableSchemaCount": 0,
  "embeddingCount": 0,
  "status": "IMPORTED"
}
```

说明：

```text
chunkCount/interfaceSpecCount/tableSchemaCount/embeddingCount 这里写 0 只是字段示例。
真实实现必须返回实际数量，例如 interfaceSpecCount 应接近接口章节数量。
```

### 12.2 搜索接口协议知识

请求方法：

```text
POST
```

接口地址：

```text
/api/debug/rag/jtb/search
```

Content-Type：

```text
application/json
```

请求 body 示例 1：查询接口调用方式

```json
{
  "query": "baseInfoCompany 接口怎么调用？URL、HTTP 方法和必填字段是什么？",
  "docKey": "JTB-technical-requirement",
  "topK": 5,
  "retrievalStrategy": "hybrid_rerank",
  "filters": {
    "chunkTypes": ["interface_spec", "table_schema"],
    "interfaceCode": "baseInfoCompany"
  },
  "includeRawContent": false
}
```

预期关键响应字段：

```json
{
  "queryId": "rag-query-20260630-0001",
  "answer": "baseInfoCompany 接口用于更新网约车平台公司基本信息，URL 为 /baseinfo/company，HTTP 方法为 POST ...",
  "citations": [
    {
      "chunkType": "interface_spec",
      "sectionNo": "A.4.1",
      "tableNo": "A.3,A.4",
      "pageStart": 20,
      "pageEnd": 21
    }
  ],
  "retrievedChunks": [
    {
      "chunkId": 1,
      "score": 0.91,
      "chunkType": "interface_spec",
      "sectionNo": "A.4.1",
      "interfaceCode": "baseInfoCompany"
    }
  ]
}
```

请求 body 示例 2：查询字段 schema

```json
{
  "query": "网约车平台公司基本信息接口中 CompanyName 字段是否必填？长度是多少？",
  "docKey": "JTB-technical-requirement",
  "topK": 5,
  "retrievalStrategy": "hybrid_rerank",
  "filters": {
    "chunkTypes": ["table_schema"],
    "sectionNo": "A.4.1"
  },
  "includeRawContent": true
}
```

请求 body 示例 3：查询通用返回码

```json
{
  "query": "952 返回码是什么意思？",
  "docKey": "JTB-technical-requirement",
  "topK": 3,
  "retrievalStrategy": "keyword_then_vector",
  "filters": {
    "chunkTypes": ["code_reference"]
  },
  "includeRawContent": false
}
```

### 12.3 查看 chunk 详情

这个接口用于 debug，不一定对前端开放。

请求方法：

```text
GET
```

接口地址：

```text
/api/debug/rag/jtb/chunks/{chunkId}
```

示例：

```text
GET /api/debug/rag/jtb/chunks/1001
```

预期关键响应字段：

```json
{
  "chunkId": 1001,
  "chunkType": "table_schema",
  "sectionNo": "A.4.1",
  "tableNo": "A.4",
  "tableTitle": "网约车平台公司基本信息请求报文格式",
  "pageStart": 21,
  "contentText": "| 元素名称 | 必选 | 类型 | 长度 | 字段名称 | 描述 | ...",
  "contentRaw": {
    "sourceBlockLabel": "table",
    "rawHtmlTable": "<table>...</table>"
  }
}
```

---

## 13. 推荐下一步落地

建议下一步单独开一个“RAG 补强阶段”，只做这件事：

```text
基于 PaddleOCR-VL JSON 的接口协议文档结构化入库
```

交付范围：

```text
1. 新增 PaddleOcrJsonReader
2. 新增 LayoutAwareChunkTransformer
3. 新增 InterfaceSpecChunkBuilder
4. 新增 rag_document/rag_chunk/rag_chunk_embedding 表
5. 新增 /api/debug/rag/jtb/import
6. 新增 /api/debug/rag/jtb/search
7. 用上面的评估问题集验收召回质量
```

阶段目标不要写成“支持 PDF 入库”，范围太大。

更准确的目标是：

```text
支持 PaddleOCR-VL 输出的接口协议类 PDF JSON 入库，并能稳定回答接口定义、字段 schema、通用返回码和系统功能问题。
```
