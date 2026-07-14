# 第 10 阶段：RAG 与向量数据库补强（JTB OCR JSON）阶段总结

## 1. 本阶段做了什么

执行顺序：

```text
1. 分析 PaddleOCR-VL JSON 文件结构
2. 编写 RAG 与向量数据库补强开发文档
3. 新增 rag_document / rag_chunk / rag_chunk_embedding / rag_retrieval_log 表结构
4. 新增 PaddleOCR JSON Reader
5. 新增版面感知 Chunk Transformer
6. 新增 JTB OCR JSON 导入服务
7. 新增 JTB RAG debug 搜索服务
8. 新增 /api/debug/rag/jtb/import、/search、/chunks/{chunkId} 接口
9. 执行 Maven 编译验证
```

文件清单：

```text
docs/study-notes/rag-vector-db-strengthening-jtb.md
docs/sql/postgresql-schema.sql
src/main/java/com/example/aiagent/pgmapper/RagDocumentMapper.java
src/main/java/com/example/aiagent/pgmapper/RagChunkMapper.java
src/main/java/com/example/aiagent/pgmapper/RagChunkEmbeddingMapper.java
src/main/java/com/example/aiagent/pgmapper/RagRetrievalLogMapper.java
src/main/java/com/example/aiagent/pgmapper/entity/RagDocumentEntity.java
src/main/java/com/example/aiagent/pgmapper/entity/RagChunkEntity.java
src/main/java/com/example/aiagent/pgmapper/entity/RagChunkEmbeddingEntity.java
src/main/java/com/example/aiagent/pgmapper/entity/RagRetrievalLogEntity.java
src/main/java/com/example/aiagent/pgmapper/dto/RagChunkVectorResult.java
src/main/java/com/example/aiagent/springai/rag/jtb/PaddleOcrJsonReader.java
src/main/java/com/example/aiagent/springai/rag/jtb/LayoutAwareChunkTransformer.java
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagImportService.java
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagSearchService.java
src/main/java/com/example/aiagent/springai/rag/jtb/JtbRagDebugController.java
src/main/java/com/example/aiagent/springai/rag/jtb/model/OcrPage.java
src/main/java/com/example/aiagent/springai/rag/jtb/model/OcrBlock.java
src/main/java/com/example/aiagent/springai/rag/jtb/model/RagChunkDraft.java
src/main/java/com/example/aiagent/springai/rag/jtb/dto/*.java
```

## 2. 为什么要做

原有 RAG 链路主要面向普通文本：上传文件、Tika 解析、递归字符切分、embedding 入库、pgvector 检索。

这类能力对“员工手册、普通知识文档”够用，但对 PaddleOCR-VL 解析出的接口协议 PDF 不够。原因是这份 JTB 文档的关键知识集中在：

```text
1. 章节标题
2. 业务描述
3. 接口定义表
4. 请求报文字段表
5. 表号、页码、IPCType、URL、HTTP 方法
```

如果继续按固定字符数切片，会把接口定义和字段表拆散，导致用户问接口调用方式、字段长度、返回码时召回不完整。

本阶段解决的问题是：把 OCR JSON 从“纯文本材料”升级成“结构化 RAG 知识库”。

## 3. 这么做的原因（设计取舍）

### 3.1 为什么新增独立 rag_* 表

没有直接复用 `knowledge_document / knowledge_chunk`。

原因：

```text
1. 旧表面向通用文本，字段不足以表达 section_no、table_no、interface_code。
2. JTB 文档需要保存 content_raw，方便溯源 OCR table/html/bbox。
3. 召回评估需要单独保存 retrieval_log，不应混进旧链路。
4. 不影响已有 RAG、Spring AI RAG、评测、多 Agent 等阶段成果。
```

### 3.2 为什么使用 interface_spec 聚合 chunk

接口协议问答的核心不是单个字段，而是：

```text
接口标题 + 业务描述 + 接口定义表 + 请求字段表
```

所以新增 `interface_spec`，把一个接口聚合成一个知识单元。这样用户问 `baseInfoCompany 接口怎么调用` 时，可以一次召回 URL、IPCType、HTTP 方法和字段摘要。

### 3.3 为什么 table_schema 仍然单独入库

字段级问题需要精确召回表格。

例如：

```text
CompanyName 字段是否必填？长度是多少？
```

这类问题更适合命中 `table_schema`，而不是只命中聚合后的长 `interface_spec`。

### 3.4 为什么搜索先做 debug 摘要而不是 LLM 生成答案

本阶段目标是补强 RAG 和向量数据库，不是再做一个聊天接口。

先验证：

```text
1. 切片是否正确
2. metadata filter 是否生效
3. pgvector 是否能召回目标 chunk
4. 引用页码、表号是否准确
```

只有召回质量稳定后，再接 ChatClient 生成答案才有意义。

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/study-notes/rag-vector-db-strengthening-jtb.md` | 新增/修改 | 作为本阶段开发文档，定义切片策略、表结构、API 示例和硬性要求 |
| `docs/sql/postgresql-schema.sql` | 修改 | 追加 `rag_*` 表结构、字段注释和 pgvector HNSW 索引 |
| `RagDocumentEntity.java` | 新增 | 映射 `rag_document` 文档主表 |
| `RagChunkEntity.java` | 新增 | 映射结构化 chunk，包含章节、表格、接口字段 |
| `RagChunkEmbeddingEntity.java` | 新增 | 映射 chunk 向量表 |
| `RagRetrievalLogEntity.java` | 新增 | 映射召回日志表 |
| `RagDocumentMapper.java` | 新增 | 文档主表 CRUD |
| `RagChunkMapper.java` | 新增 | chunk 主表 CRUD |
| `RagChunkEmbeddingMapper.java` | 新增 | halfvec upsert 和带 metadata filter 的向量检索 |
| `RagRetrievalLogMapper.java` | 新增 | 召回日志写入 |
| `PaddleOcrJsonReader.java` | 新增 | 读取 PaddleOCR-VL JSON 并转换为内部页/块模型 |
| `LayoutAwareChunkTransformer.java` | 新增 | 按标题、表题、表格和接口章节生成结构化 chunk |
| `JtbRagImportService.java` | 新增 | 导入 OCR JSON、写 chunk、生成 embedding |
| `JtbRagSearchService.java` | 新增 | 执行 debug 检索并保存召回日志 |
| `JtbRagDebugController.java` | 新增 | 暴露导入、搜索、chunk 详情 debug API |
| `springai/rag/jtb/dto/*` | 新增 | 定义导入、搜索、chunk 详情请求响应 |

## 5. 验收结果

### 5.1 编译验证

实际命令：

```powershell
mvn -DskipTests compile
```

真实结果：

```text
[INFO] Compiling 229 source files with javac [debug parameters release 17] to target\classes
[WARNING] Jackson2WebConfig.java 使用或覆盖了已过时的 API
[WARNING] RestClientConfig.java 使用了已过时的 RestClient.Builder.messageConverters(...)
[INFO] BUILD SUCCESS
[INFO] Total time:  11.719 s
```

结论：编译通过。warning 是既有 Spring 7 / Boot 4 过时 API 提醒，本阶段未处理。

### 5.2 启动验证

实际命令：

```powershell
mvn -DskipTests spring-boot:run
```

真实结果：

```text
Tomcat started on port 8081 (http) with context path '/'
Started AiAgentApplication in 5.496 seconds (process running for 6.045)
MCP Server local-server 连接成功，注册 5 个工具
```

结论：项目已能正常启动，HTTP 端口为 `8081`。

本次启动前发现过一个真实启动失败点：

```text
RagChunkEmbeddingMapper 使用 MyBatis 注解 <script> 拼 SQL，
pgvector 的 <=> 操作符会被 XML 解析器误认为标签起始符。
```

修复方式：

```text
把 SQL 中的 e.embedding <=> #{embedding}::halfvec
改成 e.embedding &lt;=&gt; #{embedding}::halfvec。
```

### 5.3 数据库表验证

已执行新增 RAG 表结构，确认存在：

```text
rag_document
rag_chunk
rag_chunk_embedding
rag_retrieval_log
```

确认索引存在：

```text
idx_rag_chunk_embedding_hnsw
idx_rag_chunk_doc_id
idx_rag_chunk_interface_code
idx_rag_chunk_section_no
idx_rag_chunk_table_no
idx_rag_chunk_type
```

### 5.4 导入接口验证

实际请求：

```powershell
$body = @{
  docKey = 'JTB-technical-requirement'
  title = '网络预约出租汽车监管信息交互平台 总体技术要求（暂行）'
  sourceType = 'paddleocr_json'
  sourcePath = 'C:/Users/dev/Downloads/JTB.pdf_by_PaddleOCR-VL-1.6.json'
  parserName = 'PaddleOCR-VL'
  parserVersion = '1.6'
  embeddingModel = 'qwen3.5-9b-q8'
  chunkOptions = @{
    enableInterfaceAggregation = $true
    enableTableSchemaChunk = $true
    ignoreDirectoryPages = $true
    maxSectionTextChars = 1200
  }
} | ConvertTo-Json -Depth 6

Invoke-RestMethod `
  -Method Post `
  -Uri 'http://127.0.0.1:8081/api/debug/rag/jtb/import' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body `
  -TimeoutSec 300
```

真实响应：

```json
{
  "docKey": "JTB-technical-requirement",
  "documentId": 4,
  "pageCount": 89,
  "blockCount": 772,
  "chunkCount": 283,
  "interfaceSpecCount": 53,
  "tableSchemaCount": 136,
  "embeddingCount": 283,
  "embeddingFailedCount": 0,
  "status": "IMPORTED"
}
```

结论：导入接口通过，283 个 chunk 全部生成 embedding。

### 5.5 入库统计验证

实际命令：

```powershell
@'
SELECT count(*) AS docs FROM rag_document;
SELECT chunk_type, count(*) FROM rag_chunk WHERE doc_id = 4 GROUP BY chunk_type ORDER BY chunk_type;
SELECT count(*) AS embeddings
FROM rag_chunk_embedding e
JOIN rag_chunk c ON c.id = e.chunk_id
WHERE c.doc_id = 4;
SELECT count(*) AS missing_embeddings
FROM rag_chunk c
LEFT JOIN rag_chunk_embedding e ON e.chunk_id = c.id
WHERE c.doc_id = 4 AND e.id IS NULL;
'@ | docker exec -i ai-pgvector psql -U aiagent -d ai_agent
```

真实结果：

```text
docs = 1

chunk_type     count
code_reference 4
image_context  2
interface_spec 53
section_text   88
table_schema   136

embeddings = 283
missing_embeddings = 0
```

### 5.6 检索接口验证

实际请求：

```powershell
$body = @{
  query = 'baseInfoCompany 接口怎么调用？URL、HTTP 方法和必填字段是什么？'
  docKey = 'JTB-technical-requirement'
  topK = 5
  retrievalStrategy = 'vector_with_filter'
  filters = @{
    chunkTypes = @('interface_spec','table_schema')
    interfaceCode = 'baseInfoCompany'
  }
  includeRawContent = $false
} | ConvertTo-Json -Depth 6

Invoke-RestMethod `
  -Method Post `
  -Uri 'http://127.0.0.1:8081/api/debug/rag/jtb/search' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $body `
  -TimeoutSec 60
```

真实关键结果：

```text
queryId = rag-query-90f5ba93-805e-481b-ae05-ce21b0dc4bc6
top1 chunkId = 888
top1 chunkType = table_schema
sectionNo = A.4.1
sectionTitle = 网约车平台公司基本信息接口
tableNo = A.3
interfaceCode = baseInfoCompany
url = /baseinfo/company
httpMethod = POST
score ≈ 0.7145
```

结论：检索接口通过，能够按 `interfaceCode=baseInfoCompany` 召回接口定义和字段表。

### 5.7 chunk 详情接口验证

实际请求：

```powershell
Invoke-RestMethod `
  -Method Get `
  -Uri 'http://127.0.0.1:8081/api/debug/rag/jtb/chunks/888' `
  -TimeoutSec 60
```

真实关键结果：

```text
chunkId = 888
chunkType = table_schema
sectionNo = A.4.1
sectionTitle = 网约车平台公司基本信息接口
tableNo = A.3
interfaceCode = baseInfoCompany
url = /baseinfo/company
httpMethod = POST
contentText 包含：
业务接口代码(IPCType) 必选 baseInfoCompany
URL 必选 /baseinfo/company
HTTP 方法 必选 POST
Content-Type 头域 必选 application/json 或 application/x-protobuf
```

结论：详情接口通过，能返回结构化元数据、规范化文本和原始 OCR JSON。

### 5.8 自动化测试

实际命令：

```powershell
mvn test
```

真实结果：

```text
Tests run: 57, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 10.685 s
```

### 5.9 编码结论

接口响应在 PowerShell `Invoke-RestMethod | ConvertTo-Json` 下曾出现中文乱码。
用 `Invoke-WebRequest` 取原始内容并按 UTF-8 字节重新解码后，中文正常显示：

```text
网约车平台公司基本信息接口
表 A.3 网约车平台公司基本信息接口定义
URL 必选 /baseinfo/company
HTTP 方法 必选 POST
```

结论：文件未坏，数据库内容未坏，接口数据未坏，属于 PowerShell 响应显示/解码链路问题。

## 6. ★ 一道面试常问八股文题目

题目：

```text
RAG 系统中，为什么不能只按固定长度切片？结构化文档应该如何切片？
```

标准答案：

```text
1. 固定长度切片只考虑字符数，不理解文档结构。
2. 真实文档里有标题、表格、代码、图片、接口字段、目录和页眉页脚，不同内容应该用不同切片策略。
3. 表格和接口协议不能被随意拆散，否则字段名、字段类型、长度、描述会丢上下文。
4. 同名字段在多个接口里重复出现，必须用 metadata 保存 section_no、table_no、interface_code 等过滤字段。
5. 生产 RAG 通常采用结构化切片 + metadata filter + 混合检索 + rerank，而不是单纯 topK 向量搜索。
```

本项目如何体现：

```text
JTB 文档中有大量接口定义表和请求报文字段表。
本阶段新增 section_text、interface_spec、table_schema、code_reference 四类 chunk。
其中 interface_spec 聚合接口标题、业务描述、接口定义表和请求字段表；
table_schema 单独保存字段表，便于字段级精确召回。
```

加分点 / 深挖追问：

```text
1. interface_spec 和 table_schema 为什么都要保留？
2. metadata filter 放在向量召回前还是召回后？
3. pgvector HNSW 查询为什么强调 ORDER BY embedding <=> query LIMIT n？
4. OCR JSON 解析时为什么要保留 content_raw？
5. 如何评估切片策略是否比固定长度更好？
```
