-- ============================================================
-- 第五阶段 步骤 7：RAG 效果评测表（PostgreSQL）
-- ============================================================
--
-- 这个文件追加 3 张评测相关的表：
--   1. evaluation_dataset  —— 评测数据集（一个数据集含多个评测条目）
--   2. evaluation_item     —— 评测条目（问题 + 期望命中的 chunkId/文档Id）
--   3. evaluation_run      —— 评测执行记录（一次评测的整体指标 + 逐条明细）
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/postgresql-evaluation-schema.sql
-- 或在 DBeaver / pgAdmin 里执行
--
-- 和 knowledge_document / knowledge_chunk 的关系：
--   evaluation_item 通过 expected_chunk_ids（BIGINT[]）和 expected_document_ids 关联知识库，
--   不用外键（评测集可能引用已删除的 chunk，要能保留历史）。
-- ============================================================

-- ============================================================
-- 1. 评测数据集表
-- ============================================================
-- 一个数据集 = 一组（问题 + 期望答案）的集合。
-- 例：公司制度评测集、报销流程评测集、IT 制度评测集。
DROP TABLE IF EXISTS evaluation_run;
DROP TABLE IF EXISTS evaluation_item;
DROP TABLE IF EXISTS evaluation_dataset;

CREATE TABLE evaluation_dataset (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(200) NOT NULL,                 -- 数据集名称
    description     TEXT,                                  -- 描述（评测目的、覆盖范围）
    source_type     VARCHAR(50) DEFAULT 'manual',          -- manual=内置种子 / uploaded=JSON上传
    item_count      INT DEFAULT 0,                         -- 评测条目数（冗余，避免 count）
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE evaluation_dataset IS 'RAG 评测数据集表';

CREATE INDEX idx_eval_dataset_source ON evaluation_dataset(source_type);

-- ============================================================
-- 2. 评测条目表
-- ============================================================
-- 一个条目 = 一个评测问题 + 它应该命中的正确 chunk。
-- 这是评测"召回率/准确率/MRR"的基准数据（ground truth）。
--
-- expected_chunk_ids    —— 期望命中的 chunk 主键数组（BIGINT[]，PG 原生数组类型）
-- expected_document_ids —— 期望命中的文档主键数组（粒度更粗，文档级评测用）
-- note                  —— 备注（如"测试歧义词召回"）
CREATE TABLE evaluation_item (
    id                      BIGSERIAL PRIMARY KEY,
    dataset_id              BIGINT NOT NULL REFERENCES evaluation_dataset(id) ON DELETE CASCADE,
    question                TEXT NOT NULL,                         -- 评测问题
    expected_chunk_ids      BIGINT[] DEFAULT '{}',                 -- 期望命中的 chunkId 数组（核心基准）
    expected_document_ids   BIGINT[] DEFAULT '{}',                 -- 期望命中的 documentId 数组
    note                    TEXT,                                  -- 备注（评测设计意图）
    created_at              TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE evaluation_item IS 'RAG 评测条目：问题 + 期望命中的 chunk';
COMMENT ON COLUMN evaluation_item.expected_chunk_ids IS '期望命中的 chunkId 数组，PG 原生 BIGINT[] 类型';

CREATE INDEX idx_eval_item_dataset ON evaluation_item(dataset_id);
-- GIN 索引支持数组包含查询（WHERE expected_chunk_ids && ARRAY[...]）
CREATE INDEX idx_eval_item_expected_chunks ON evaluation_item USING gin(expected_chunk_ids);

-- ============================================================
-- 3. 评测执行记录表
-- ============================================================
-- 一次评测（evaluation run）= 对一个数据集跑一遍检索/RAG，算出整体指标。
-- 表里存"整体指标 + 逐条明细（JSONB）"，方便回溯和对比。
--
-- dimensions 用 JSONB 存跑了哪些维度：
--   {"retrieval": true, "rerank": true, "answer": false}
-- overall_metrics 用 JSONB 存整体指标：
--   {"recallAt3": 0.9, "precisionAt3": 0.5, "mrr": 0.85, "ndcgAt3": 0.88}
-- item_details 用 JSONB 存逐条明细：
--   [{question, retrievedChunkIds, hit, rankOfFirstHit, recall, mrr}, ...]
CREATE TABLE evaluation_run (
    id              BIGSERIAL PRIMARY KEY,
    dataset_id      BIGINT NOT NULL REFERENCES evaluation_dataset(id) ON DELETE CASCADE,
    run_name        VARCHAR(200),                          -- 本次评测名称（如 "rerank-on vs rerank-off 对比"）
    dimensions      JSONB NOT NULL,                        -- 跑了哪些维度
    top_k           INT NOT NULL DEFAULT 3,                -- 本次评测的 topK
    item_count      INT NOT NULL DEFAULT 0,                -- 评测条目数
    -- 整体指标（JSONB，结构见上面注释）
    overall_metrics JSONB,
    -- 逐条明细（JSONB 数组）
    item_details    JSONB,
    cost_ms         BIGINT,                                -- 本次评测总耗时
    status          VARCHAR(20) NOT NULL DEFAULT 'DONE',   -- RUNNING/DONE/FAILED
    error_message   TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE evaluation_run IS 'RAG 评测执行记录';
COMMENT ON COLUMN evaluation_run.dimensions IS '评测维度开关 {"retrieval":true,"rerank":true,"answer":false}';
COMMENT ON COLUMN evaluation_run.overall_metrics IS '整体指标 JSON {"recallAt3","precisionAt3","mrr","ndcgAt3"}';
COMMENT ON COLUMN evaluation_run.item_details IS '逐条评测明细 JSON 数组';

CREATE INDEX idx_eval_run_dataset ON evaluation_run(dataset_id);
CREATE INDEX idx_eval_run_created ON evaluation_run(created_at DESC);
