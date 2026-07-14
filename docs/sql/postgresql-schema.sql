-- ============================================================
-- 第五阶段：企业级 RAG 数据库 schema（PostgreSQL + pgvector）
-- ============================================================
--
-- 这个文件在 PostgreSQL 容器里执行。
-- 对应第四阶段的 MySQL 版本，但有几个关键升级：
--   1. embedding 字段从 LONGTEXT(存 JSON) 改成 vector(4096) 原生类型
--   2. 新增 HNSW 索引（ANN 近似最近邻，毫秒级检索）
--   3. 新增 metadata JSONB 字段（存章节、来源、作者等结构化元数据）
--   4. 新增 tsv 全文检索列 + GIN 索引（为步骤 5 的 BM25 准备）
--   5. 文档表增加文件哈希、状态、处理错误等企业字段
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/postgresql-schema.sql
-- 或在 DBeaver / pgAdmin 里执行
-- ============================================================

-- 扩展（如果还没启用）
CREATE EXTENSION IF NOT EXISTS vector;

-- ============================================================
-- 1. 知识库文档表（升级版）
-- ============================================================
-- 和第四阶段 MySQL 版本对比：
--   新增 file_hash      - 文件哈希，用于去重（同一文件不重复入库）
--   新增 file_path      - 原始文件存储路径（本地或对象存储）
--   新增 file_size      - 文件大小（字节）
--   新增 mime_type      - 文件类型（application/pdf 等）
--   新增 status         - 处理状态（PENDING/PROCESSING/READY/FAILED）
--   新增 error_message  - 处理失败时的错误信息
--   新增 chunk_count    - 切分后生成了多少个 chunk（冗余字段，避免 count 查询）
--   新增 metadata       - JSONB，存任意元数据（作者、部门、有效期等）
DROP TABLE IF EXISTS knowledge_document;
CREATE TABLE knowledge_document (
    id              BIGSERIAL PRIMARY KEY,
    title           VARCHAR(500) NOT NULL,
    source_type     VARCHAR(50) DEFAULT 'manual',    -- manual / pdf / word / markdown / html
    file_hash       VARCHAR(64),                     -- SHA-256，去重用
    file_path       VARCHAR(1000),                   -- 原始文件存储路径
    file_size       BIGINT,                          -- 文件大小（字节）
    mime_type       VARCHAR(100),                    -- application/pdf 等
    status          VARCHAR(20) NOT NULL DEFAULT 'READY',  -- PENDING/PROCESSING/READY/FAILED
    error_message   TEXT,                            -- 处理失败时的错误信息
    chunk_count     INT DEFAULT 0,                   -- 切分后的 chunk 数量
    metadata        JSONB,                           -- 任意元数据（作者、部门、有效期等）
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE knowledge_document IS '知识库文档表';
COMMENT ON COLUMN knowledge_document.file_hash IS '文件 SHA-256 哈希，用于去重';
COMMENT ON COLUMN knowledge_document.status IS '处理状态: PENDING/PROCESSING/READY/FAILED';
COMMENT ON COLUMN knowledge_document.metadata IS 'JSONB 元数据，可存作者、部门、有效期等';

-- 文件哈希索引（去重查询用）
CREATE INDEX idx_document_file_hash ON knowledge_document(file_hash) WHERE file_hash IS NOT NULL;
-- 状态索引（查询待处理文档用）
CREATE INDEX idx_document_status ON knowledge_document(status);

-- ============================================================
-- 2. 知识库文本块表（核心！向量就存在这里）
-- ============================================================
-- 和第四阶段 MySQL 版本对比：
--   embedding 字段：LONGTEXT(存 JSON) → vector(4096) 原生类型
--   新增 tsv 字段：tsvector，全文检索用（步骤 5 的 BM25）
--   新增 metadata 字段：JSONB，存章节路径（如 {"chapter":"请假制度","section":"年假"}）
DROP TABLE IF EXISTS knowledge_chunk;
CREATE TABLE knowledge_chunk (
    id              BIGSERIAL PRIMARY KEY,
    document_id     BIGINT NOT NULL REFERENCES knowledge_document(id) ON DELETE CASCADE,
    content         TEXT NOT NULL,                   -- chunk 文本内容
    chunk_index     INT NOT NULL,                    -- 在原文中的位置（从 0 开始）
    embedding       vector(4096),                    -- ← pgvector 向量类型（后面会 ALTER 成 halfvec(4000)）
    source          VARCHAR(500),                    -- 来源描述（如"员工手册 - 请假制度 - 年假"）
    metadata        JSONB,                           -- 章节、标题路径等结构化元数据
    char_count      INT,                             -- 文本字符数
    status          VARCHAR(20) NOT NULL DEFAULT 'active',  -- active / disabled
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE knowledge_chunk IS '知识库文本块表，每个 chunk 是文档切分后的一段，含向量';
COMMENT ON COLUMN knowledge_chunk.embedding IS 'pgvector 向量，4096 维，由 qwen3.5-9b Embedding 生成';
COMMENT ON COLUMN knowledge_chunk.metadata IS 'JSONB 元数据，如 {"chapter":"第三章","section":"年假"}';

-- 外键索引（按文档查询所有 chunk）
CREATE INDEX idx_chunk_document_id ON knowledge_chunk(document_id);
-- 状态索引（检索时过滤 active）
CREATE INDEX idx_chunk_status ON knowledge_chunk(status);

-- ============================================================
-- 3. HNSW 向量索引（性能核心！）
-- ============================================================
-- 这是企业级 RAG 和 demo 的本质区别：
--   没有索引：SELECT 全表扫描，10 万 chunk 要几秒
--   有 HNSW：O(log n)，10 万 chunk 毫秒级
--
-- ⚠️ 重要：pgvector 的 HNSW 索引有维度限制
--   vector  类型：HNSW 最多 2000 维
--   halfvec 类型：HNSW 最多 4000 维
-- 我们用的 qwen3.5-9b 输出 4096 维，超过 halfvec 的 4000 限制。
-- 解决方案：把 embedding 列定义成 halfvec(4000)，Java 侧从 4096 维数组截取前 4000 维。
--
-- 为什么用 halfvec 而不是 vector：
--   1. halfvec 支持最高 4000 维（vector 只 2000）
--   2. halfvec 每维 2 字节，vector 每维 4 字节，省一半存储
--   3. 精度损失极小（float16 vs float32 对余弦相似度影响 < 0.1%）
--
-- HNSW 参数说明：
--   m = 16                 每个节点的连接数（越大越准越慢，默认 16）
--   ef_construction = 64   构建时候选队列大小（越大构建越慢但质量越好）
-- 查询时还可以 SET hnsw.ef_search = 40 调整精度（默认 40）

-- 注意：embedding 列在表定义里是 vector(4096)，这里要先转成 halfvec(4000)
ALTER TABLE knowledge_chunk ALTER COLUMN embedding TYPE halfvec(4000) USING NULL;

CREATE INDEX idx_chunk_embedding_hnsw
    ON knowledge_chunk
    USING hnsw (embedding halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- ============================================================
-- 4. 全文检索索引（为步骤 5 的 BM25 关键词检索准备）
-- ============================================================
-- 这一行会自动维护 tsv 列：content 改动时自动重新生成全文索引
-- 'simple' 配置不分词（按空格切），中文场景后面会换成 zhparser
-- 注意：GENERATED ALWAYS AS ... STORED 是 PG 12+ 的"生成列"语法
ALTER TABLE knowledge_chunk ADD COLUMN tsv tsvector
    GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED;

-- GIN 索引（全文检索专用，类似 Elasticsearch 的倒排索引）
CREATE INDEX idx_chunk_tsv ON knowledge_chunk USING gin(tsv);

-- ============================================================
-- 5. 初始文档记录（和第四阶段保持兼容，方便迁移）
-- ============================================================
-- 先插一条文档记录，documentId=1，对应"公司员工手册（示例）"
INSERT INTO knowledge_document (id, title, source_type, status, chunk_count)
VALUES (1, '公司员工手册（示例）', 'manual', 'READY', 0)
ON CONFLICT (id) DO NOTHING;

-- 让自增序列跳过已用的 id（避免后续插入冲突）
SELECT setval('knowledge_document_id_seq', GREATEST((SELECT MAX(id) FROM knowledge_document), 1));

-- ============================================================
-- 6. RAG 补强：PaddleOCR-VL 接口协议文档结构化入库表
-- ============================================================
-- 这组表服务于 docs/study-notes/rag-vector-db-strengthening-jtb.md 中的 JTB 案例。
-- 不复用 knowledge_document / knowledge_chunk 的原因：
--   1. JTB 是 OCR JSON + 接口协议表格，切片语义和普通文本不同；
--   2. 需要保存 section_no、table_no、interface_code、page_start 等强结构字段；
--   3. 需要单独记录召回日志，便于评估“接口定义/字段 schema/返回码”类问题。

DROP TABLE IF EXISTS rag_retrieval_log;
DROP TABLE IF EXISTS rag_chunk_embedding;
DROP TABLE IF EXISTS rag_chunk;
DROP TABLE IF EXISTS rag_document;

CREATE TABLE rag_document (
    id              BIGSERIAL PRIMARY KEY,
    doc_key         VARCHAR(128) NOT NULL UNIQUE,
    title           VARCHAR(512) NOT NULL,
    source_type     VARCHAR(64) NOT NULL,
    source_path     TEXT NOT NULL,
    parser_name     VARCHAR(128) NOT NULL,
    parser_version  VARCHAR(64) NOT NULL,
    content_hash    VARCHAR(128) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE rag_document IS 'RAG 文档主表：记录一次可入库知识源的文档级信息，例如 OCR JSON 来源、解析器版本和内容哈希。';
COMMENT ON COLUMN rag_document.id IS '文档主键，供 chunk 表关联使用。';
COMMENT ON COLUMN rag_document.doc_key IS '业务唯一文档标识，例如 JTB-technical-requirement；用于重复入库时做幂等判断。';
COMMENT ON COLUMN rag_document.title IS '文档标题，例如“网络预约出租汽车监管信息交互平台 总体技术要求（暂行）”。';
COMMENT ON COLUMN rag_document.source_type IS '文档来源类型，例如 paddleocr_json、pdf、markdown；用于区分不同解析入口。';
COMMENT ON COLUMN rag_document.source_path IS '原始文件路径或对象存储地址，用于问题溯源和重新解析。';
COMMENT ON COLUMN rag_document.parser_name IS '解析器名称，例如 PaddleOCR-VL；用于评估不同解析器效果。';
COMMENT ON COLUMN rag_document.parser_version IS '解析器版本，例如 1.6；解析器升级后可以重新入库并对比召回效果。';
COMMENT ON COLUMN rag_document.content_hash IS '文档内容哈希，用于判断源文件是否变化，避免重复 embedding。';
COMMENT ON COLUMN rag_document.created_at IS '记录创建时间。';
COMMENT ON COLUMN rag_document.updated_at IS '记录最后更新时间。';

CREATE TABLE rag_chunk (
    id              BIGSERIAL PRIMARY KEY,
    doc_id          BIGINT NOT NULL REFERENCES rag_document(id) ON DELETE CASCADE,
    chunk_key       VARCHAR(256) NOT NULL UNIQUE,
    chunk_type      VARCHAR(64) NOT NULL,
    section_no      VARCHAR(64),
    section_title   VARCHAR(512),
    section_path    TEXT,
    table_no        VARCHAR(64),
    table_title     VARCHAR(512),
    interface_code  VARCHAR(128),
    url             TEXT,
    http_method     VARCHAR(16),
    page_start      INT,
    page_end        INT,
    content_text    TEXT NOT NULL,
    content_raw     JSONB,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    content_hash    VARCHAR(128) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE rag_chunk IS 'RAG chunk 主表：保存结构化切片文本、章节信息、表格信息、接口信息和溯源元数据。';
COMMENT ON COLUMN rag_chunk.id IS 'chunk 主键，供 embedding 表和召回日志引用。';
COMMENT ON COLUMN rag_chunk.doc_id IS '所属文档 ID，关联 rag_document.id。';
COMMENT ON COLUMN rag_chunk.chunk_key IS 'chunk 业务唯一键，建议由 doc_key、chunk_type、section_no、table_no、hash 组成，用于幂等更新。';
COMMENT ON COLUMN rag_chunk.chunk_type IS 'chunk 类型，例如 section_text、interface_spec、table_schema、code_reference、image_context；直接影响检索过滤策略。';
COMMENT ON COLUMN rag_chunk.section_no IS '章节编号，例如 6.2.1、A.4.1、B.9.4；用于精确定位文档结构。';
COMMENT ON COLUMN rag_chunk.section_title IS '章节标题，例如“网约车平台公司基本信息接口”。';
COMMENT ON COLUMN rag_chunk.section_path IS '完整章节路径，例如“附录 A > A.4 > A.4.1”，用于回答时补充上下文。';
COMMENT ON COLUMN rag_chunk.table_no IS '表号，例如 A.4、B.33；表格类 chunk 必填。';
COMMENT ON COLUMN rag_chunk.table_title IS '表题，例如“网约车平台公司基本信息请求报文格式”。';
COMMENT ON COLUMN rag_chunk.interface_code IS '接口业务代码 IPCType，例如 baseInfoCompany；接口协议问答的重要过滤字段。';
COMMENT ON COLUMN rag_chunk.url IS '接口 URL，例如 /baseinfo/company；仅接口定义类 chunk 使用。';
COMMENT ON COLUMN rag_chunk.http_method IS '接口 HTTP 方法，例如 POST；仅接口定义类 chunk 使用。';
COMMENT ON COLUMN rag_chunk.page_start IS 'chunk 来源起始页码，用于答案引用和人工核对。';
COMMENT ON COLUMN rag_chunk.page_end IS 'chunk 来源结束页码，用于跨页接口或跨页表格溯源。';
COMMENT ON COLUMN rag_chunk.content_text IS '用于 embedding 和模型上下文的规范化文本，表格应转成 Markdown 或自然语言描述。';
COMMENT ON COLUMN rag_chunk.content_raw IS '原始结构化内容，例如 OCR block、HTML table、字段 JSON；用于溯源展示，不直接作为生成上下文。';
COMMENT ON COLUMN rag_chunk.metadata IS '扩展元数据，例如 bbox、parser_confidence、columns、tenant_id、tags；新增键必须在开发文档中说明。';
COMMENT ON COLUMN rag_chunk.content_hash IS 'chunk 内容哈希，用于判断切片是否变化，避免重复生成 embedding。';
COMMENT ON COLUMN rag_chunk.created_at IS '记录创建时间。';
COMMENT ON COLUMN rag_chunk.updated_at IS '记录最后更新时间。';

CREATE INDEX idx_rag_chunk_doc_id ON rag_chunk(doc_id);
CREATE INDEX idx_rag_chunk_type ON rag_chunk(chunk_type);
CREATE INDEX idx_rag_chunk_section_no ON rag_chunk(section_no);
CREATE INDEX idx_rag_chunk_interface_code ON rag_chunk(interface_code);
CREATE INDEX idx_rag_chunk_table_no ON rag_chunk(table_no);

CREATE TABLE rag_chunk_embedding (
    id              BIGSERIAL PRIMARY KEY,
    chunk_id        BIGINT NOT NULL REFERENCES rag_chunk(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    embedding_dim   INT NOT NULL,
    embedding       halfvec(4000) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE (chunk_id, embedding_model)
);

COMMENT ON TABLE rag_chunk_embedding IS 'RAG chunk 向量表：保存每个 chunk 在指定 embedding 模型下的向量表示。';
COMMENT ON COLUMN rag_chunk_embedding.id IS 'embedding 记录主键。';
COMMENT ON COLUMN rag_chunk_embedding.chunk_id IS '关联 rag_chunk.id，表示该向量属于哪个 chunk。';
COMMENT ON COLUMN rag_chunk_embedding.embedding_model IS 'embedding 模型名称，例如 bge-m3、text-embedding-3-large；同一 chunk 可保存多个模型版本。';
COMMENT ON COLUMN rag_chunk_embedding.embedding_dim IS '向量维度，必须和 embedding 字段定义一致，例如 4000。';
COMMENT ON COLUMN rag_chunk_embedding.embedding IS 'chunk 向量；默认按 cosine distance 建索引和检索，模型变更时必须重新评估。';
COMMENT ON COLUMN rag_chunk_embedding.created_at IS '向量生成时间，用于排查模型版本和入库批次。';

CREATE INDEX idx_rag_chunk_embedding_hnsw
    ON rag_chunk_embedding
    USING hnsw (embedding halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64);

CREATE INDEX idx_rag_chunk_embedding_model ON rag_chunk_embedding(embedding_model);

CREATE TABLE rag_retrieval_log (
    id                 BIGSERIAL PRIMARY KEY,
    query_id           VARCHAR(128) NOT NULL,
    user_query         TEXT NOT NULL,
    doc_filter         JSONB,
    retrieval_strategy VARCHAR(64) NOT NULL,
    top_k              INT NOT NULL,
    result_chunk_ids   JSONB NOT NULL,
    latency_ms         INT NOT NULL,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE rag_retrieval_log IS 'RAG 召回日志表：记录每次检索的 query、过滤条件、策略、结果和耗时，用于评估和排查召回问题。';
COMMENT ON COLUMN rag_retrieval_log.id IS '召回日志主键。';
COMMENT ON COLUMN rag_retrieval_log.query_id IS '一次 RAG 请求的唯一 ID，可与 traceId/runId 关联。';
COMMENT ON COLUMN rag_retrieval_log.user_query IS '用户原始问题，保留用于复盘召回效果。';
COMMENT ON COLUMN rag_retrieval_log.doc_filter IS '本次检索使用的文档和 metadata 过滤条件，例如 doc_key、chunk_type、interface_code。';
COMMENT ON COLUMN rag_retrieval_log.retrieval_strategy IS '召回策略，例如 vector_only、keyword_only、hybrid_rrf、hybrid_rerank。';
COMMENT ON COLUMN rag_retrieval_log.top_k IS '最终返回给上游 RAG 的 chunk 数量。';
COMMENT ON COLUMN rag_retrieval_log.result_chunk_ids IS '召回结果 chunk ID 列表，按最终排序保存，便于复盘。';
COMMENT ON COLUMN rag_retrieval_log.latency_ms IS '本次召回耗时，单位毫秒。';
COMMENT ON COLUMN rag_retrieval_log.created_at IS '召回发生时间。';

CREATE INDEX idx_rag_retrieval_log_query_id ON rag_retrieval_log(query_id);
CREATE INDEX idx_rag_retrieval_log_created_at ON rag_retrieval_log(created_at);
