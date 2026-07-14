-- ============================================================
-- 业务表 schema（PostgreSQL 版本）
-- ============================================================
-- 第五阶段架构调整：从 MySQL + PostgreSQL 双库切换到单一 PostgreSQL。
-- 原因：多数据源的事务/包扫描/跨库 JOIN 太麻烦，企业实际也很少这么干。
-- 现在所有数据（业务 + 向量）都在 PostgreSQL。
--
-- 和 MySQL 版本的语法差异：
--   AUTO_INCREMENT          → BIGSERIAL（PG 自增）
--   BIT(1)                  → BOOLEAN
--   LONGTEXT                → TEXT
--   NOW()                   → NOW()（一样）
--   ON DUPLICATE KEY UPDATE → ON CONFLICT DO NOTHING
--   ENGINE=InnoDB CHARSET   → 不需要（PG 默认 UTF-8）
--   COMMENT '...'           → COMMENT ON COLUMN（PG 语法不同）
-- ============================================================

-- 确保扩展已启用
CREATE EXTENSION IF NOT EXISTS vector;

-- ============================================================
-- 1. 聊天会话表
-- ============================================================
DROP TABLE IF EXISTS chat_session;
CREATE TABLE chat_session (
    id              VARCHAR(64) NOT NULL,            -- 会话ID（UUID）
    title           VARCHAR(200),                    -- 会话标题
    model           VARCHAR(100),                    -- 模型名称
    prompt_version  VARCHAR(50),                     -- Prompt 版本
    created_at      TIMESTAMP DEFAULT NOW(),
    updated_at      TIMESTAMP DEFAULT NOW(),
    deleted         BOOLEAN NOT NULL DEFAULT FALSE,  -- 软删除标记
    PRIMARY KEY (id)
);
CREATE INDEX idx_chat_session_updated_at ON chat_session(updated_at);
COMMENT ON TABLE chat_session IS '聊天会话表';

-- ============================================================
-- 2. 聊天消息表
-- ============================================================
DROP TABLE IF EXISTS chat_message;
CREATE TABLE chat_message (
    id          BIGSERIAL PRIMARY KEY,
    session_id  VARCHAR(64) NOT NULL,
    role        VARCHAR(20) NOT NULL,                -- user/assistant/system/tool
    content     TEXT NOT NULL,
    sequence_no BIGINT NOT NULL,                     -- 会话内消息顺序
    status      VARCHAR(20) NOT NULL,                -- SUCCESS/FAILED
    created_at  TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_chat_message_session
        FOREIGN KEY (session_id) REFERENCES chat_session(id)
);
CREATE INDEX idx_chat_message_session_sequence ON chat_message(session_id, sequence_no);
CREATE INDEX idx_chat_message_session_status_sequence ON chat_message(session_id, status, sequence_no);
COMMENT ON TABLE chat_message IS '聊天消息表';

-- ============================================================
-- 3. 演示用户表
-- ============================================================
DROP TABLE IF EXISTS demo_user;
CREATE TABLE demo_user (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(50) NOT NULL,
    phone       VARCHAR(20),
    email       VARCHAR(100),
    department  VARCHAR(100),
    status      VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMP DEFAULT NOW()
);
CREATE INDEX idx_demo_user_status ON demo_user(status);

-- 初始化 3 个演示用户
INSERT INTO demo_user (id, name, phone, email, department, status)
VALUES
    (1, '张三', '13812345678', 'zhangsan@example.com', '研发部', 'ACTIVE'),
    (2, '李四', '13987654321', 'lisi@example.com',     '产品部', 'ACTIVE'),
    (3, '王五', '13700001111', 'wangwu@example.com',   '运维部', 'DISABLED')
ON CONFLICT (id) DO NOTHING;
SELECT setval('demo_user_id_seq', GREATEST((SELECT MAX(id) FROM demo_user), 1));

-- ============================================================
-- 4. 工具调用审计日志表
-- ============================================================
DROP TABLE IF EXISTS tool_call_log;
CREATE TABLE tool_call_log (
    id              BIGSERIAL PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL,
    tool_call_id    VARCHAR(100),
    tool_name       VARCHAR(100) NOT NULL,
    arguments_json  TEXT,
    result_json     TEXT,
    status          VARCHAR(20) NOT NULL,            -- SUCCESS/FAILED
    error_message   TEXT,
    cost_ms         BIGINT,
    created_at      TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_tool_call_log_session
        FOREIGN KEY (conversation_id) REFERENCES chat_session(id)
);
CREATE INDEX idx_tool_call_log_conversation_created_at ON tool_call_log(conversation_id, created_at);
CREATE INDEX idx_tool_call_log_tool_status_created_at ON tool_call_log(tool_name, status, created_at);
COMMENT ON TABLE tool_call_log IS '工具调用审计日志表';

-- ============================================================
-- 5. 待确认动作表（动作型工具人工确认）
-- ============================================================
DROP TABLE IF EXISTS pending_action;
CREATE TABLE pending_action (
    id              BIGSERIAL PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL,
    tool_call_id    VARCHAR(100),
    tool_name       VARCHAR(100) NOT NULL,
    arguments_json  TEXT,
    status          VARCHAR(20) NOT NULL DEFAULT 'PENDING',  -- PENDING/CONFIRMED/CANCELLED/EXECUTED/FAILED
    confirm_message TEXT,
    result_json     TEXT,
    error_message   TEXT,
    confirmed_at    TIMESTAMP,
    cancelled_at    TIMESTAMP,
    executed_at     TIMESTAMP,
    created_at      TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_pending_action_session
        FOREIGN KEY (conversation_id) REFERENCES chat_session(id)
);
CREATE INDEX idx_pending_action_conversation_created_at ON pending_action(conversation_id, created_at);
CREATE INDEX idx_pending_action_status_created_at ON pending_action(status, created_at);
COMMENT ON TABLE pending_action IS '待确认动作表';
