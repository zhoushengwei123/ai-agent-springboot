-- ============================================================
-- 第六阶段 步骤 2：Agent 状态管理 + 失败恢复（DDL）
-- ============================================================
-- 目的：让 Agent 能"暂停"和"恢复"
--   1. agent_run 表：一次完整的 Agent 执行（含 messages 快照）
--   2. pending_action 加 agent_run_id：确认后能恢复循环
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/postgresql-agent-schema.sql
-- 或 DBeaver 直接执行
-- ============================================================

-- ============================================================
-- 1. agent_run 表（核心新增）
-- ============================================================
-- 一次完整的 Agent 执行。
-- 关键字段是 messages_snapshot：保存"暂停那一刻"的 messages，
-- 用户确认动作型工具后，从快照恢复继续跑循环。
ALTER TABLE pending_action DROP CONSTRAINT IF EXISTS fk_pending_action_agent_run;
DROP TABLE IF EXISTS agent_step;
DROP TABLE IF EXISTS agent_run;
CREATE TABLE agent_run (
    id                BIGSERIAL PRIMARY KEY,
    conversation_id   VARCHAR(64)  NOT NULL,                 -- 关联 chat_session.id
    status            VARCHAR(30)  NOT NULL DEFAULT 'RUNNING', -- 状态机：RUNNING/BLOCKED_ON_CONFIRM/DONE/TRUNCATED/FAILED
    messages_snapshot TEXT,                                  -- messages 数组的 JSON 快照（恢复用）
    steps_snapshot    TEXT,                                  -- steps 数组的 JSON 快照（恢复时接着累积）
    iteration_offset  INT          NOT NULL DEFAULT 0,       -- 恢复时跳过多少轮（避免重复扣 maxIterations 配额）
    final_answer      TEXT,                                  -- 最终回答（status=DONE/TRUNCATED 时填）
    error_message     TEXT,                                  -- 失败原因（status=FAILED 时填）
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_agent_run_status CHECK (
        status IN ('RUNNING', 'BLOCKED_ON_CONFIRM', 'DONE', 'TRUNCATED', 'FAILED')
    )
);

COMMENT ON TABLE agent_run IS 'Agent 执行状态表，支持暂停和恢复';
COMMENT ON COLUMN agent_run.messages_snapshot IS 'messages JSON 快照，BLOCKED 时存待恢复的完整上下文';
COMMENT ON COLUMN agent_run.iteration_offset IS '恢复时从第几轮开始循环，避免重复扣 maxIterations 配额';

-- 按会话查 run 列表（一个会话可能多次发起 Agent）
CREATE INDEX idx_agent_run_conversation_id ON agent_run(conversation_id);
-- 按状态查（查"等待确认"的 run）
CREATE INDEX idx_agent_run_status ON agent_run(status);

-- ============================================================
-- 2. agent_step 表（第 5 阶段 Spring AI ReAct Trace）
-- ============================================================
-- 一次 agent_run 里的单步明细。
-- agent_run 是总账，agent_step 是明细账；线上排查时按 runId 回放每一步。
CREATE TABLE agent_step (
    id              BIGSERIAL PRIMARY KEY,
    agent_run_id    BIGINT       NOT NULL REFERENCES agent_run(id) ON DELETE CASCADE,
    step_index      INT          NOT NULL,                 -- 第几轮，从 1 开始
    thought         TEXT,                                  -- 模型在本轮的思考文本
    action_type     VARCHAR(50)  NOT NULL,                 -- TOOL/FINAL/ERROR/ACTION_TOOL_BLOCKED/TRUNCATED
    tool_name       VARCHAR(100),                          -- 工具名，非工具步骤为空
    arguments_json  TEXT,                                  -- 模型生成的工具参数 JSON
    observation     TEXT,                                  -- 工具结果、错误信息或最终回答
    duration_ms     BIGINT,                                -- 本步骤耗时，单位毫秒
    success         BOOLEAN,                               -- 本步骤是否成功
    trace_id        VARCHAR(100),                          -- 业务 trace_id，便于串日志
    created_at      TIMESTAMP    NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE agent_step IS 'Agent 单步执行明细，记录 Thought/Action/Observation';
COMMENT ON COLUMN agent_step.agent_run_id IS '关联 agent_run.id，用于回放一次 Agent 执行';
COMMENT ON COLUMN agent_step.action_type IS '动作类型：TOOL/FINAL/ERROR/ACTION_TOOL_BLOCKED/TRUNCATED';
COMMENT ON COLUMN agent_step.arguments_json IS '模型生成的工具参数 JSON';
COMMENT ON COLUMN agent_step.observation IS '工具执行结果、错误信息或最终回答';

CREATE INDEX idx_agent_step_run_step ON agent_step(agent_run_id, step_index);
CREATE INDEX idx_agent_step_trace_id ON agent_step(trace_id);

-- ============================================================
-- 3. pending_action 表加 agent_run_id 字段
-- ============================================================
-- 步骤 1 里 pending_action 只关联到 conversation_id，
-- confirm 后无法恢复 Agent 循环。
-- 步骤 2 加 agent_run_id，把"确认"和"恢复"串起来。

-- 如果字段已存在，ALTER 会报错，先检查（PG 不支持 IF NOT EXISTS 加列在所有版本）
DO $$
BEGIN
    BEGIN
        ALTER TABLE pending_action ADD COLUMN agent_run_id BIGINT;
    EXCEPTION WHEN duplicate_column THEN
        RAISE NOTICE '字段 agent_run_id 已存在，跳过';
    END;
END $$;

COMMENT ON COLUMN pending_action.agent_run_id IS '关联的 agent_run id，confirm 后用这个 id 恢复循环';

-- 外键 + 索引
DO $$
BEGIN
    BEGIN
        ALTER TABLE pending_action
            ADD CONSTRAINT fk_pending_action_agent_run
            FOREIGN KEY (agent_run_id) REFERENCES agent_run(id);
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE '外键已存在，跳过';
    END;
END $$;

CREATE INDEX idx_pending_action_agent_run_id ON pending_action(agent_run_id);
