# 第 10 阶段代码阅读指南：RAG 与向量数据库补强（JTB OCR JSON）

## 1. 阅读前整体认知

本阶段有 4 条主线：

```text
1. OCR JSON 读取线：
   PaddleOcrJsonReader -> OcrPage / OcrBlock

2. 结构化切片线：
   LayoutAwareChunkTransformer -> RagChunkDraft

3. 入库向量化线：
   JtbRagImportService -> rag_document / rag_chunk / rag_chunk_embedding

4. Debug 检索线：
   JtbRagDebugController -> JtbRagSearchService -> RagChunkEmbeddingMapper -> rag_retrieval_log
```

入口接口：

```text
POST /api/debug/rag/jtb/import
POST /api/debug/rag/jtb/search
GET  /api/debug/rag/jtb/chunks/{chunkId}
```

推荐阅读顺序：

```text
1. 先看 SQL 表结构
2. 再看 OCR 内部模型
3. 再看 Reader
4. 再看 Transformer
5. 再看 ImportService
6. 最后看 SearchService 和 Controller
```

## 2. 基础知识

### 2.1 什么是版面结构感知切片

固定长度切片只按字符数切。

版面结构感知切片会先理解：

```text
标题
正文
表题
表格
图片
页码
目录
```

然后按内容类型生成不同 chunk。

本阶段的核心是：接口协议文档不能只切文本，要把“接口标题 + 业务描述 + 表格”看成一个语义单元。

### 2.2 什么是 metadata filter

metadata filter 是检索前的结构化过滤条件。

例如用户问：

```text
baseInfoCompany 接口怎么调用？
```

不应该全库搜索，而应该过滤：

```text
docKey = JTB-technical-requirement
chunkType in (interface_spec, table_schema)
interfaceCode = baseInfoCompany
```

这样能避免同名字段在多个接口之间串召回。

### 2.3 什么是 halfvec

`halfvec` 是 pgvector 的半精度向量类型。

本项目 embedding 原始输出可能是 4096 维，但 pgvector HNSW 对 `halfvec` 的上限是 4000 维，所以项目已有 `EmbeddingService.embedForStorage()` 会截断到 4000 维，再用 `HalfvecCodec.encode()` 转成 pgvector 文本格式。

## 3. 按执行顺序逐文件精读

### 3.1 表结构：`docs/sql/postgresql-schema.sql`

文件位置：

```text
docs/sql/postgresql-schema.sql
```

关键代码块：

```sql
CREATE TABLE rag_chunk (
    id              BIGSERIAL PRIMARY KEY,
    doc_id          BIGINT NOT NULL REFERENCES rag_document(id) ON DELETE CASCADE,
    chunk_key       VARCHAR(256) NOT NULL UNIQUE,
    chunk_type      VARCHAR(64) NOT NULL,
    section_no      VARCHAR(64),
    table_no        VARCHAR(64),
    interface_code  VARCHAR(128),
    content_text    TEXT NOT NULL,
    content_raw     JSONB,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB
);
```

逐块讲解：

```text
doc_id：关联文档主表，一个 OCR JSON 会生成多个 chunk。
chunk_key：业务唯一键，用于重复导入时幂等。
chunk_type：决定检索策略，例如 interface_spec 优先回答接口调用问题。
section_no/table_no/interface_code：不是展示字段，而是召回过滤字段。
content_text：给 embedding 和模型上下文用。
content_raw：保存原始 OCR block / HTML table，用于 debug 和溯源。
metadata：保存 bbox、解析器信息等扩展字段。
```

和其它文件关系：

```text
RagChunkEntity 映射这张表。
JtbRagImportService 写入这张表。
JtbRagSearchService 通过 RagChunkEmbeddingMapper 联表查询它。
```

### 3.2 OCR 内部模型：`OcrPage.java` / `OcrBlock.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/model/OcrPage.java
src/main/java/com/example/aiagent/springai/rag/jtb/model/OcrBlock.java
```

关键代码块：

```java
public record OcrBlock(String label, String content, Integer order, List<Integer> bbox, JsonNode raw) {
    public int top() {
        return bbox != null && bbox.size() > 1 ? bbox.get(1) : Integer.MAX_VALUE;
    }
}
```

逐块讲解：

```text
label：PaddleOCR 的 block_label，例如 paragraph_title/table/text。
content：block_content，表格时通常是 HTML table。
order：OCR 识别出的阅读顺序。
bbox：版面坐标，用于 order 缺失时兜底排序。
raw：保留原始 JSON，后续写入 content_raw。
```

为什么保留 raw：

```text
RAG 答错时需要回看 OCR 原始块。
如果只保存 content_text，无法判断是切片错、OCR 错还是检索错。
```

### 3.3 OCR Reader：`PaddleOcrJsonReader.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/PaddleOcrJsonReader.java
```

关键代码块：

```java
blocks.sort(Comparator
        .comparing((OcrBlock block) -> block.order() == null ? Integer.MAX_VALUE : block.order())
        .thenComparing(OcrBlock::top)
        .thenComparing(OcrBlock::left));
```

逐块讲解：

```text
第 1 步：优先用 block_order 排序，这是 OCR 给出的阅读顺序。
第 2 步：有些 table/figure_title 没有稳定 block_order，用 bbox.top 兜底。
第 3 步：同一行再用 bbox.left 排序，保证从左到右。
```

和其它文件关系：

```text
JtbRagImportService 调用 reader.read(sourcePath)。
Reader 输出 OcrPage，交给 LayoutAwareChunkTransformer。
```

### 3.4 切片核心：`LayoutAwareChunkTransformer.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/LayoutAwareChunkTransformer.java
```

关键代码块：

```java
if ("figure_title".equals(label)) {
    state.pendingFigureTitle = content;
    state.pendingFigureRaw = block.raw();
    return;
}

if ("table".equals(label)) {
    handleTable(state, pageNo, block, content);
    return;
}
```

逐块讲解：

```text
第 1 步：遇到 figure_title，不立刻生成 chunk，而是暂存。
第 2 步：遇到下一个 table，把刚才的表题绑定到这张表。
第 3 步：生成 table_schema 或 code_reference。
第 4 步：如果当前处在接口章节内，同时把表格追加到 interface_spec 聚合器。
```

接口聚合关键代码：

```java
if (state.enableInterfaceAgg && isInterfaceHeading(parsed)) {
    flushInterface(state);
    state.currentInterface = new InterfaceAccumulator(pageNo, parsed.sectionNo(), parsed.title(),
            state.currentSectionPath, raw);
}
```

逐块讲解：

```text
isInterfaceHeading 判断 A.x.x / B.x.x 且标题包含“接口”。
进入新接口前先 flush 上一个接口，避免两个接口内容串在一起。
InterfaceAccumulator 会收集业务描述、接口定义表、请求报文字段表。
```

和其它文件关系：

```text
输出 RagChunkDraft。
JtbRagImportService 把 RagChunkDraft 转成 RagChunkEntity。
```

### 3.5 导入服务：`JtbRagImportService.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagImportService.java
```

关键代码块：

```java
List<OcrPage> pages = reader.read(request.getSourcePath());
List<RagChunkDraft> drafts = transformer.transform(...);
```

逐块讲解：

```text
第 1 步：读取 JSON，得到页面和版面块。
第 2 步：转换成结构化 chunk 草稿。
第 3 步：写入 rag_document。
第 4 步：逐个 chunk 写入 rag_chunk。
第 5 步：把超长 content_text 截断成较短 embedding 输入。
第 6 步：调用 EmbeddingService.embedForStorage 生成 4000 维向量。
第 7 步：用 RagChunkEmbeddingMapper.upsertEmbedding 写入 halfvec。
```

embedding 输入截断：

```java
private static final int EMBEDDING_TEXT_MAX_CHARS = 180;

private String toEmbeddingText(String contentText) {
    if (contentText == null || contentText.length() <= EMBEDDING_TEXT_MAX_CHARS) {
        return contentText;
    }
    return contentText.substring(0, EMBEDDING_TEXT_MAX_CHARS);
}
```

为什么这样做：

```text
rag_chunk.content_text 保存的是完整规范化文本，不会被截断。
截断只发生在“送给 embedding 模型的输入”上。
本地 OpenAI 兼容 embedding 服务当前有 256 token 物理批限制；
JTB 的表格、HTML、字段说明混合后很容易超过限制，导致部分 chunk 向量化失败。
因此本阶段采用 180 字符硬截断，优先保证导入、检索、详情链路可稳定验证。
```

生产级改进方向：

```text
更推荐在 LayoutAwareChunkTransformer 阶段继续拆分超长 table_schema：
按字段组拆成多个小 chunk，同时保留同一个 table_no、interface_code 和字段序号范围。
这样既不丢语义，又不会依赖 embedding 阶段硬截断。
```

模型名校验：

```java
if (requestModel != null && !requestModel.isBlank()
        && !requestModel.equals(embeddingProperties.model())) {
    throw new IllegalArgumentException(...);
}
```

为什么这样做：

```text
实际 embedding 一定由 llm.embedding.model 生成。
如果请求 body 传另一个 embeddingModel，但数据库按请求值保存，搜索时会因为模型名不一致查不到。
所以这里强制请求模型名必须为空或等于当前配置。
```

### 3.6 向量 Mapper：`RagChunkEmbeddingMapper.java`

文件位置：

```text
src/main/java/com/example/aiagent/pgmapper/RagChunkEmbeddingMapper.java
```

关键代码块：

```java
INSERT INTO rag_chunk_embedding (chunk_id, embedding_model, embedding_dim, embedding, created_at)
VALUES (#{chunkId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
ON CONFLICT (chunk_id, embedding_model)
DO UPDATE SET
    embedding_dim = EXCLUDED.embedding_dim,
    embedding = EXCLUDED.embedding,
    created_at = now()
```

逐块讲解：

```text
embedding 必须写 #{embedding}::halfvec，否则 PostgreSQL 不知道如何把 String 转成 halfvec。
ON CONFLICT 保证重复导入时不会插入重复向量。
chunk_id + embedding_model 唯一，支持未来同一 chunk 多模型向量并存。
```

检索 SQL：

```sql
ORDER BY e.embedding <=> #{embedding}::halfvec
LIMIT #{limit}
```

为什么这样写：

```text
pgvector HNSW 索引识别“ORDER BY 向量距离 LIMIT n”模式。
<=> 是 cosine distance，越小越相似。
Java 返回时用 1 - distance 转成 similarity score。
```

### 3.7 搜索服务：`JtbRagSearchService.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagSearchService.java
```

关键代码块：

```java
float[] queryVector = embeddingService.embedQueryForSearch(request.getQuery());
String encoded = HalfvecCodec.encode(queryVector);
List<RagChunkVectorResult> results = embeddingMapper.searchByVector(...);
```

逐块讲解：

```text
第 1 步：用户问题向量化。
第 2 步：转成 pgvector halfvec 文本格式。
第 3 步：带 docKey、chunkType、interfaceCode、sectionNo 过滤检索。
第 4 步：保存 retrieval_log。
第 5 步：返回 debug answer、citations、retrievedChunks。
```

### 3.8 Controller：`JtbRagDebugController.java`

文件位置：

```text
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagDebugController.java
```

关键接口：

```text
POST /api/debug/rag/jtb/import
POST /api/debug/rag/jtb/search
GET  /api/debug/rag/jtb/chunks/{chunkId}
```

为什么放在 `/api/debug`：

```text
这些接口会暴露本地文件路径、OCR 原始内容和检索细节。
生产环境必须加权限或只在内网开放。
```

## 4. Apifox 调用示例

### 4.1 导入 OCR JSON

```http
POST /api/debug/rag/jtb/import
Content-Type: application/json
```

```json
{
  "docKey": "JTB-technical-requirement",
  "title": "网络预约出租汽车监管信息交互平台 总体技术要求（暂行）",
  "sourceType": "paddleocr_json",
  "sourcePath": "C:/Users/dev/Downloads/JTB.pdf_by_PaddleOCR-VL-1.6.json",
  "parserName": "PaddleOCR-VL",
  "parserVersion": "1.6",
  "embeddingModel": "qwen3.5-9b-q8",
  "chunkOptions": {
    "enableInterfaceAggregation": true,
    "enableTableSchemaChunk": true,
    "ignoreDirectoryPages": true,
    "maxSectionTextChars": 1200
  }
}
```

断点建议：

```text
JtbRagImportService.importJson()
PaddleOcrJsonReader.read()
LayoutAwareChunkTransformer.transform()
RagChunkEmbeddingMapper.upsertEmbedding()
```

重点观察变量：

```text
pages.size() 是否为 89
blockCount 是否为 772 左右
drafts 中 interface_spec/table_schema 数量是否合理
embeddingCount 是否接近 chunkCount
```

### 4.2 查询接口调用方式

```http
POST /api/debug/rag/jtb/search
Content-Type: application/json
```

```json
{
  "query": "baseInfoCompany 接口怎么调用？URL、HTTP 方法和必填字段是什么？",
  "docKey": "JTB-technical-requirement",
  "topK": 5,
  "retrievalStrategy": "vector_with_filter",
  "filters": {
    "chunkTypes": ["interface_spec", "table_schema"],
    "interfaceCode": "baseInfoCompany"
  },
  "includeRawContent": false
}
```

断点建议：

```text
JtbRagSearchService.search()
RagChunkEmbeddingMapper.searchByVector()
```

重点观察变量：

```text
filters.interfaceCode 是否为 baseInfoCompany
results[0].chunkType 是否优先命中 interface_spec
citations 是否包含 sectionNo/tableNo/pageStart/pageEnd
```

### 4.3 查询字段 schema

```json
{
  "query": "网约车平台公司基本信息接口中 CompanyName 字段是否必填？长度是多少？",
  "docKey": "JTB-technical-requirement",
  "topK": 5,
  "retrievalStrategy": "vector_with_filter",
  "filters": {
    "chunkTypes": ["table_schema"],
    "sectionNo": "A.4.1"
  },
  "includeRawContent": true
}
```

## 5. 阶段总流程图

```text
POST /api/debug/rag/jtb/import
  -> JtbRagDebugController.importJson()
  -> JtbRagImportService.importJson()
  -> PaddleOcrJsonReader.read()
  -> LayoutAwareChunkTransformer.transform()
  -> RagDocumentMapper.insert()
  -> RagChunkMapper.insert()
  -> EmbeddingService.embedForStorage()
  -> HalfvecCodec.encode()
  -> RagChunkEmbeddingMapper.upsertEmbedding()

POST /api/debug/rag/jtb/search
  -> JtbRagDebugController.search()
  -> JtbRagSearchService.search()
  -> EmbeddingService.embedQueryForSearch()
  -> HalfvecCodec.encode()
  -> RagChunkEmbeddingMapper.searchByVector()
  -> RagRetrievalLogMapper.insert()
  -> JtbRagSearchResponse
```

## 6. 阅读完成自测题

1. 为什么本阶段不直接复用 `knowledge_chunk`？

答案：因为 JTB OCR 接口协议需要保存 `chunk_type/section_no/table_no/interface_code/content_raw/retrieval_log` 等结构化字段，旧表面向通用文本，表达能力不足。

2. `interface_spec` 和 `table_schema` 的区别是什么？

答案：`interface_spec` 聚合一个接口的标题、业务描述、接口定义表和字段表；`table_schema` 单独保存某张表，适合字段级精确召回。

3. 为什么 `figure_title` 不立即生成 chunk？

答案：因为它通常是后面表格的标题，必须暂存后绑定到下一个 `table`，否则表格会失去表号和表题。

4. 为什么 `content_raw` 要保存原始 OCR 内容？

答案：用于溯源和 debug。RAG 答错时可以判断是 OCR 错、切片错、还是检索错。

5. 为什么 halfvec 写入要用 `#{embedding}::halfvec`？

答案：MyBatis-Plus 不认识 pgvector 的 halfvec 类型，必须在 PostgreSQL SQL 中显式类型转换。

6. 为什么搜索时要带 `interfaceCode` 或 `sectionNo` 过滤？

答案：接口协议里同名字段很多，不过滤会把不同接口的字段表混召回。

7. 为什么本阶段搜索接口返回 debug answer，而不是直接 LLM 回答？

答案：本阶段目标是验证切片和召回质量。召回正确后再接 LLM 生成答案，风险更低。

8. 如何判断导入是否基本成功？

答案：`pageCount` 应为 89，`blockCount` 应接近 772，`interfaceSpecCount/tableSchemaCount` 有合理数量，`embeddingCount` 应接近 `chunkCount`。
