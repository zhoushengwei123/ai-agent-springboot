# 第五阶段 步骤 2：Apache Tika 文档解析（学习笔记）

完成时间：2026-06-15
状态：✅ 已完成并验证（含架构重构）

---

## 一、这一步做了什么

实现"用户上传文档 → Tika 自动解析成纯文本 → 文本清洗 → 入库"的完整链路。
从这一步开始，知识库不再是"硬编码 14 段文本"，而是"用户上传任意文档自动入库"。

## 二、架构重构（重要，影响整个第五阶段）

### 为什么重构

步骤 1 时为了教学价值选了"MySQL + PostgreSQL 多数据源"。但实战中发现：

```text
多数据源的麻烦远大于收益：
  - @MapperScan 包冲突（mapper.pg 子包被 MySQL 扫到，PG Mapper 被覆盖）
  - 事务管理器要分开写（@Transactional("pgTransactionManager")）
  - 跨库查询无法 JOIN（业务表在 MySQL，向量在 PG）
  - 每加一个 Mapper 都要想"这个走哪个库"
```

### 重构决策

**切换到单一 PostgreSQL**：
- 业务表（chat_session / chat_message / tool_call_log / pending_action / demo_user）迁到 PG
- 向量表（knowledge_document / knowledge_chunk）本来就在 PG
- 删除 MySQL 配置、删除多数据源配置类、删除 pgmapper 子包冲突
- 回到单数据源的简洁架构

### 重构后的架构

```text
单一 PostgreSQL 容器（ai-pgvector）
├── 业务表（5 张）：chat_session / chat_message / demo_user / tool_call_log / pending_action
└── 向量表（2 张）：knowledge_document / knowledge_chunk（含 pgvector）

Spring Boot 配置：
├── application.yml 只有一个 spring.datasource（PG）
├── MybatisPlusConfig 单一分页插件（POSTGRE_SQL 方言）
├── @MapperScan(basePackages = {"com.example.aiagent.mapper", "com.example.aiagent.pgmapper"})
└── 没有 DataSourceConfig 类（用 Spring Boot 自动配置）
```

### 企业面试话术

> "我们评估过，业务数据量和向量数据量都在中小规模（百万级），统一用 PostgreSQL 既支持 pgvector 又能保证事务一致性，避免多数据源带来的分布式事务复杂度。如果向量到亿级会引入 Milvus，但当前规模 PG 是最优解。"

## 三、关键概念（面试要点）

### 1. Apache Tika 是什么

**一个 API 解析 1000+ 种文档格式的框架**（Facade 模式）：

| 格式 | 底层解析器 |
|------|-----------|
| PDF | Apache PDFBox |
| Word/Excel/PPT | Apache POI |
| HTML | Tika 内置 HtmlParser |
| Markdown/TXT | Tika 内置 |

核心 API：
```java
AutoDetectParser parser = new AutoDetectParser();      // 自动识别类型
BodyContentHandler handler = new BodyContentHandler(); // 接收正文
Metadata metadata = new Metadata();                    // 接收元数据
parser.parse(inputStream, handler, metadata, context);
String text = handler.toString();                      // 拿到纯文本
```

### 2. Tika 的局限

```text
❌ 不理解文档结构：表格被压成乱文本，标题层级丢失
❌ 扫描件 PDF：提取空文本（需要 OCR，如 PaddleOCR/tesseract）
✅ 文本型文档（Word/Markdown/文本型 PDF）：完全够用

生产架构（按文档类型路由）：
  文本型 → Tika
  扫描件 → PaddleOCR V6（封装成 Python HTTP 服务，Java 调用）
  复杂表格 → Unstructured（保留表格结构）
```

### 3. 文本清洗（为什么需要）

Tika 解析出的原始文本是"脏的"：
- BOM 头（UTF-8 文件开头的 `\uFEFF`）
- 换行符混用（`\r\n` vs `\n`）
- 零宽字符（U+200B/C/D）
- Markdown YAML front matter（应剥离，存到 metadata）
- 多余空行（PDF 翻页产生）

不清洗会污染检索：
- 切分时多余空行让 chunk 切得太碎
- 特殊字符引入 Embedding 噪声

清洗策略（7 步）：去 BOM → 统一换行 → 去控制字符 → 去零宽字符 → 剥 YAML → 去行尾空格 → 压缩空行。

## 四、踩过的坑（5 个）

| 坑 | 错误 | 解决 |
|----|------|------|
| HNSW 维度限制 | `column cannot have more than 2000 dimensions` | vector(4096) → halfvec(4000) |
| MyBatis-Plus 配置类型 | `Configuration 无法转换为 MybatisConfiguration` | 用 `MybatisConfiguration` |
| @MapperScan 子包冲突 | `Unknown column 'file_hash'`（PG Mapper 被 MySQL 覆盖） | 切单一 PG，pgmapper 独立包 |
| 多数据源事务 | `No bean named 'pgTransactionManager'` | 切单一 PG，用默认事务 |
| PG JSONB 严格类型 | `column is of type jsonb but expression is of type character varying` | 写 JsonbTypeHandler（反射创建 PGobject） |

### 关于 JsonbTypeHandler 的企业要点

```text
PostgreSQL 的 jsonb 列类型检查严格，不接受普通 String。
MySQL 的 JSON 列没这个问题。
团队从 MySQL 迁到 PG 时，这个 TypeHandler 是必备的。

实现细节：
  - postgres 驱动是 runtime scope，编译期不可见
  - 用反射创建 PGobject，避免编译期依赖
  - 这是企业项目隔离可选依赖的常见做法
```

## 五、文档去重（企业实战要点）

```text
计算文件 SHA-256 哈希 → 插入前查 file_hash 是否已存在 → 已存在拒绝

为什么用 SHA-256 不用 MD5：
  MD5 有碰撞风险（两个不同文件可能哈希相同）
  SHA-256 碰撞概率极低（2^128 分之一）
  企业去重场景必须用 SHA-256

为什么去重：
  同一份文档上传两次，会重复入库、重复切分、重复 Embedding
  浪费存储和计算资源，检索时还会出现重复 chunk
```

## 六、本步骤产出

```text
代码：
├── pom.xml（加 tika-core + tika-parsers-standard-package）
├── config/JsonbTypeHandler.java（PG JSONB 类型处理器，反射实现）
├── service/DocumentParserService.java（Tika 解析）
├── service/TextCleanerService.java（7 步文本清洗）
├── service/KnowledgeUploadService.java（上传编排 + 去重 + 存储）
├── controller/KnowledgeUploadController.java（POST /api/knowledge/upload）
├── dto/ParsedDocument.java（解析结果 DTO）
├── pgmapper/PgKnowledgeDocumentMapper.java（PG 文档 Mapper）
└── pgmapper/entity/PgKnowledgeDocumentEntity.java（PG 文档实体，含 @TableField TypeHandler）

配置：
├── application.yml（文件上传大小 50MB + 知识库存储目录）
├── AiAgentApplication.java（@MapperScan 含两个包）
└── MybatisPlusConfig.java（POSTGRE_SQL 方言）

数据库：
├── docs/sql/postgresql-business-schema.sql（5 张业务表的 PG 版本）
├── docs/sql/postgresql-schema.sql（2 张知识库表）

测试数据：
├── data/test-docs/福利制度.md（含 YAML front matter，测试清洗）
└── data/uploads/（原始文件存储目录）
```

## 七、验证结果

上传 `福利制度.md`（1947 字节，含 YAML front matter）：

```json
{
  "success": true,
  "documentId": 2,
  "fileName": "福利制度.md",
  "fileSize": 1947,
  "message": "文档上传并解析成功，下一步将进行切分（步骤 3）"
}
```

PG 里的记录：

```text
id=2, title=福利制度（从 YAML 提取）, source_type=markdown,
status=UPLOADED, file_size=1947, file_hash=63cfbc...,
metadata=JSONB（含 Content-Type、resourceName 等 Tika 元数据）
```

## 八、企业实战要点

```text
1. 文件存储
   学习阶段：本地磁盘 ./data/uploads/
   生产环境：对象存储（MinIO / OSS / S3）
   原因：多机器共享、CDN 加速、版本管理

2. 大文件异步处理
   100MB PDF 解析要几十秒，必须异步：
   - 上传接口立即返回 documentId + status=PROCESSING
   - 后台线程池异步解析 + 切分 + Embedding
   - 前端轮询状态 或 WebSocket 推送进度
   同步处理会被 HTTP 超时杀掉。

3. 增量更新
   文档改了怎么办：
   - 删除该文档的所有 chunk（DELETE FROM knowledge_chunk WHERE document_id=?）
   - 重新解析 + 切分 + Embedding
   - 这就是为什么 chunk 表要有 document_id 外键 + ON DELETE CASCADE

4. 安全
   文件名注入：上传文件名为 "../../etc/passwd" 的文件
   解决：sanitizeFileName() 去掉路径分隔符

5. PaddleOCR 集成规划
   后续步骤会封装成 Python HTTP 服务：
   - Java 检测到 Tika 提取空文本 → 判定为扫描件
   - 调用 Python OCR 服务 → 拿到识别文本
   - 继续走切分/向量化流程
   形成"按文档类型路由"的解析链
```

## 九、下一步

**步骤 3：智能切分（RecursiveCharacterTextSplitter + chunk_overlap）**

把这一步解析出的纯文本（存在 ParsedDocument.text 里）切成多个 chunk。
切分策略直接影响检索质量，是 RAG 的核心环节。
