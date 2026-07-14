-- ============================================================
-- AgentGraph 全链路评估表（PostgreSQL）
-- ============================================================
--
-- 目标：
--   对 chatWithGraph / CustomerServiceAgentGraphService 做可复现、可对比的全链路评估。
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/customer-agent-eval-schema.sql
--
-- 表清单：
--   cs_agent_eval_dataset      评估数据集
--   cs_agent_eval_item         单条评估样本
--   cs_agent_eval_run          一次评估任务
--   cs_agent_eval_item_result  单条样本结果
--   cs_agent_eval_trace_event  节点 trace 事件
--   cs_agent_online_eval_event 真实 chatWithGraph 流量自动评估事件
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_agent_eval_dataset (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL,
    dataset_code    VARCHAR(100) NOT NULL,
    version         VARCHAR(50) NOT NULL,
    name            VARCHAR(200) NOT NULL,
    description     TEXT,
    domain          VARCHAR(100) NOT NULL DEFAULT 'ecommerce-customer-service',
    status          VARCHAR(30) NOT NULL DEFAULT 'READY',
    item_count      INT NOT NULL DEFAULT 0,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_eval_dataset IS 'AgentGraph 全链路评估数据集';
COMMENT ON COLUMN cs_agent_eval_dataset.dataset_code IS '数据集编码，例如 after_sales_regression';
COMMENT ON COLUMN cs_agent_eval_dataset.version IS '数据集版本，例如 v0.1.0';

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_eval_dataset_code_version
    ON cs_agent_eval_dataset(tenant_id, dataset_code, version);
CREATE INDEX IF NOT EXISTS idx_agent_eval_dataset_tenant
    ON cs_agent_eval_dataset(tenant_id, created_at DESC);

CREATE TABLE IF NOT EXISTS cs_agent_eval_item (
    id                      BIGSERIAL PRIMARY KEY,
    dataset_id              BIGINT NOT NULL REFERENCES cs_agent_eval_dataset(id) ON DELETE CASCADE,
    tenant_id               BIGINT NOT NULL,
    customer_id             BIGINT NOT NULL,
    conversation_seed_json  TEXT,
    message_text            TEXT NOT NULL,
    order_no                VARCHAR(64),
    scenario                VARCHAR(100),
    expected_json           TEXT NOT NULL,
    tags_json               TEXT,
    source_type             VARCHAR(50) NOT NULL DEFAULT 'manual',
    label_quality           VARCHAR(50) NOT NULL DEFAULT 'gold',
    created_at              TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_eval_item IS 'AgentGraph 全链路评估样本';
COMMENT ON COLUMN cs_agent_eval_item.expected_json IS '节点级期望，包含 intent/tools/approval/answer 等';

CREATE INDEX IF NOT EXISTS idx_agent_eval_item_dataset
    ON cs_agent_eval_item(dataset_id, id);
CREATE INDEX IF NOT EXISTS idx_agent_eval_item_tenant
    ON cs_agent_eval_item(tenant_id, dataset_id);
CREATE INDEX IF NOT EXISTS idx_agent_eval_item_scenario
    ON cs_agent_eval_item(scenario);

CREATE TABLE IF NOT EXISTS cs_agent_eval_run (
    id                          BIGSERIAL PRIMARY KEY,
    tenant_id                   BIGINT NOT NULL,
    dataset_id                  BIGINT NOT NULL REFERENCES cs_agent_eval_dataset(id) ON DELETE CASCADE,
    run_name                    VARCHAR(200),
    run_status                  VARCHAR(30) NOT NULL DEFAULT 'RUNNING',
    agent_version               VARCHAR(100),
    intent_model_version        VARCHAR(100),
    rag_config_snapshot_json    TEXT,
    eval_config_json            TEXT,
    item_count                  INT NOT NULL DEFAULT 0,
    passed_count                INT NOT NULL DEFAULT 0,
    overall_metrics_json        TEXT,
    baseline_run_id             BIGINT,
    diff_metrics_json           TEXT,
    cost_ms                     BIGINT,
    error_message               TEXT,
    created_at                  TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at                  TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_eval_run IS 'AgentGraph 全链路评估任务';
COMMENT ON COLUMN cs_agent_eval_run.overall_metrics_json IS '整体指标，例如 passRate/avgScore/itemCount';

CREATE INDEX IF NOT EXISTS idx_agent_eval_run_dataset
    ON cs_agent_eval_run(dataset_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_eval_run_tenant
    ON cs_agent_eval_run(tenant_id, created_at DESC);

CREATE TABLE IF NOT EXISTS cs_agent_eval_item_result (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              BIGINT NOT NULL REFERENCES cs_agent_eval_run(id) ON DELETE CASCADE,
    item_id             BIGINT NOT NULL REFERENCES cs_agent_eval_item(id) ON DELETE CASCADE,
    tenant_id           BIGINT NOT NULL,
    status              VARCHAR(30) NOT NULL,
    score               NUMERIC(8,4) NOT NULL DEFAULT 0,
    node_scores_json    TEXT,
    expected_json       TEXT,
    actual_json         TEXT,
    findings_json       TEXT,
    latency_ms          BIGINT,
    error_message       TEXT,
    created_at          TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_eval_item_result IS 'AgentGraph 单条评估样本结果';
COMMENT ON COLUMN cs_agent_eval_item_result.findings_json IS '失败原因列表';

CREATE INDEX IF NOT EXISTS idx_agent_eval_result_run
    ON cs_agent_eval_item_result(run_id, id);
CREATE INDEX IF NOT EXISTS idx_agent_eval_result_status
    ON cs_agent_eval_item_result(run_id, status);
CREATE INDEX IF NOT EXISTS idx_agent_eval_result_item
    ON cs_agent_eval_item_result(item_id);

CREATE TABLE IF NOT EXISTS cs_agent_eval_trace_event (
    id                      BIGSERIAL PRIMARY KEY,
    run_id                  BIGINT NOT NULL REFERENCES cs_agent_eval_run(id) ON DELETE CASCADE,
    item_result_id          BIGINT NOT NULL REFERENCES cs_agent_eval_item_result(id) ON DELETE CASCADE,
    agent_run_id            BIGINT,
    node_name               VARCHAR(100) NOT NULL,
    node_status             VARCHAR(50),
    input_summary_json      TEXT,
    output_summary_json     TEXT,
    metrics_context_json    TEXT,
    cost_ms                 BIGINT,
    error_code              VARCHAR(100),
    error_message           TEXT,
    created_at              TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_eval_trace_event IS 'AgentGraph 评估节点 trace 事件';

CREATE INDEX IF NOT EXISTS idx_agent_eval_trace_result
    ON cs_agent_eval_trace_event(item_result_id, id);
CREATE INDEX IF NOT EXISTS idx_agent_eval_trace_node
    ON cs_agent_eval_trace_event(run_id, node_name);

CREATE TABLE IF NOT EXISTS cs_agent_online_eval_event (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT NOT NULL,
    customer_id             BIGINT,
    conversation_id         BIGINT,
    agent_run_id            BIGINT,
    channel_type            VARCHAR(50),
    query_hash              VARCHAR(128),
    graph_status            VARCHAR(50),
    intent_code             VARCHAR(100),
    risk_level              VARCHAR(50),
    should_escalate         BOOLEAN,
    tool_count              INT NOT NULL DEFAULT 0,
    pending_action_count    INT NOT NULL DEFAULT 0,
    trace_node_count        INT NOT NULL DEFAULT 0,
    memory_loaded           BOOLEAN,
    memory_slot_count       INT NOT NULL DEFAULT 0,
    memory_related_count    INT NOT NULL DEFAULT 0,
    rewrite_strategy        VARCHAR(50),
    rewrite_effective       BOOLEAN,
    rewrite_latency_ms      BIGINT,
    rag_hit_status          VARCHAR(50),
    rag_citation_count      INT NOT NULL DEFAULT 0,
    estimated_input_tokens  INT NOT NULL DEFAULT 0,
    estimated_output_tokens INT NOT NULL DEFAULT 0,
    estimated_total_tokens  INT NOT NULL DEFAULT 0,
    estimated_cost_cny      NUMERIC(12,8) NOT NULL DEFAULT 0,
    auto_score              NUMERIC(8,4) NOT NULL DEFAULT 0,
    auto_passed             BOOLEAN NOT NULL DEFAULT TRUE,
    signals_json            TEXT,
    findings_json           TEXT,
    latency_ms              BIGINT,
    created_at              TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_agent_online_eval_event IS '真实 chatWithGraph 流量自动评估事件';
COMMENT ON COLUMN cs_agent_online_eval_event.query_hash IS '用户 query 的 SHA-256 hash，不保存原文以保护隐私';

ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS memory_loaded BOOLEAN;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS memory_slot_count INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS memory_related_count INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS rewrite_strategy VARCHAR(50);
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS rewrite_effective BOOLEAN;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS rewrite_latency_ms BIGINT;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS rag_hit_status VARCHAR(50);
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS rag_citation_count INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS estimated_input_tokens INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS estimated_output_tokens INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS estimated_total_tokens INT NOT NULL DEFAULT 0;
ALTER TABLE cs_agent_online_eval_event ADD COLUMN IF NOT EXISTS estimated_cost_cny NUMERIC(12,8) NOT NULL DEFAULT 0;

COMMENT ON COLUMN cs_agent_online_eval_event.memory_loaded IS 'memory_load 节点是否加载到结构化记忆上下文';
COMMENT ON COLUMN cs_agent_online_eval_event.memory_slot_count IS '会话记忆 activeSlots 数量';
COMMENT ON COLUMN cs_agent_online_eval_event.memory_related_count IS '跨会话长期记忆召回数量';
COMMENT ON COLUMN cs_agent_online_eval_event.rewrite_strategy IS 'query_rewrite 策略：SKIP/REWRITE/DECOMPRESS/DECOMPOSE';
COMMENT ON COLUMN cs_agent_online_eval_event.rewrite_effective IS 'query_rewrite 是否实际改写了 query';
COMMENT ON COLUMN cs_agent_online_eval_event.rewrite_latency_ms IS 'query_rewrite 节点耗时';
COMMENT ON COLUMN cs_agent_online_eval_event.rag_hit_status IS 'RAG 命中状态：HIT/LOW_CONFIDENCE/NO_HIT/NOT_CALLED';
COMMENT ON COLUMN cs_agent_online_eval_event.rag_citation_count IS 'RAG 引用来源数量';
COMMENT ON COLUMN cs_agent_online_eval_event.estimated_total_tokens IS '估算总 token，用于趋势监控，不作为财务结算';
COMMENT ON COLUMN cs_agent_online_eval_event.estimated_cost_cny IS '估算人民币成本，用于趋势监控，不作为财务结算';
COMMENT ON COLUMN cs_agent_online_eval_event.signals_json IS '自动评估信号，例如 graphFailed/actionHallucination/toolFailedCount';
COMMENT ON COLUMN cs_agent_online_eval_event.findings_json IS '自动发现的问题列表';

CREATE INDEX IF NOT EXISTS idx_agent_online_eval_tenant_created
    ON cs_agent_online_eval_event(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_online_eval_passed
    ON cs_agent_online_eval_event(tenant_id, auto_passed, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_online_eval_status
    ON cs_agent_online_eval_event(tenant_id, graph_status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_online_eval_rag
    ON cs_agent_online_eval_event(tenant_id, rag_hit_status, created_at DESC);
