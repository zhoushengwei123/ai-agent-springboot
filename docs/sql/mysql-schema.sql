CREATE DATABASE IF NOT EXISTS ai_agent
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE ai_agent;

CREATE TABLE IF NOT EXISTS chat_session (
  id VARCHAR(64) NOT NULL COMMENT '会话ID',
  title VARCHAR(200) DEFAULT NULL COMMENT '会话标题',
  model VARCHAR(100) DEFAULT NULL COMMENT '模型名称',
  prompt_version VARCHAR(50) DEFAULT NULL COMMENT 'Prompt版本',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  updated_at DATETIME DEFAULT NULL COMMENT '更新时间',
  deleted BIT(1) DEFAULT b'0' COMMENT '软删除标记',
  PRIMARY KEY (id),
  KEY idx_chat_session_updated_at (updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='聊天会话表';

CREATE TABLE IF NOT EXISTS chat_message (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '消息ID',
  session_id VARCHAR(64) NOT NULL COMMENT '会话ID',
  role VARCHAR(20) NOT NULL COMMENT '消息角色：user/assistant/system/tool',
  content LONGTEXT NOT NULL COMMENT '消息内容',
  sequence_no BIGINT NOT NULL COMMENT '会话内消息顺序',
  status VARCHAR(20) NOT NULL COMMENT '消息状态：SUCCESS/FAILED',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (id),
  KEY idx_chat_message_session_sequence (session_id, sequence_no),
  KEY idx_chat_message_session_status_sequence (session_id, status, sequence_no),
  CONSTRAINT fk_chat_message_session
    FOREIGN KEY (session_id)
    REFERENCES chat_session (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='聊天消息表';

CREATE TABLE IF NOT EXISTS demo_user (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '用户ID',
  name VARCHAR(50) NOT NULL COMMENT '用户姓名',
  phone VARCHAR(20) DEFAULT NULL COMMENT '手机号',
  email VARCHAR(100) DEFAULT NULL COMMENT '邮箱',
  department VARCHAR(100) DEFAULT NULL COMMENT '所属部门',
  status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '用户状态：ACTIVE/DISABLED',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (id),
  KEY idx_demo_user_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='演示用户表';

CREATE TABLE IF NOT EXISTS tool_call_log (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '工具调用日志ID',
  conversation_id VARCHAR(64) NOT NULL COMMENT '会话ID',
  tool_call_id VARCHAR(100) DEFAULT NULL COMMENT '模型返回的工具调用ID',
  tool_name VARCHAR(100) NOT NULL COMMENT '工具名称',
  arguments_json LONGTEXT DEFAULT NULL COMMENT '模型生成的工具参数JSON',
  result_json LONGTEXT DEFAULT NULL COMMENT '工具执行结果JSON',
  status VARCHAR(20) NOT NULL COMMENT '执行状态：SUCCESS/FAILED',
  error_message TEXT DEFAULT NULL COMMENT '失败原因',
  cost_ms BIGINT DEFAULT NULL COMMENT '工具执行耗时，单位毫秒',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (id),
  KEY idx_tool_call_log_conversation_created_at (conversation_id, created_at),
  KEY idx_tool_call_log_tool_status_created_at (tool_name, status, created_at),
  CONSTRAINT fk_tool_call_log_session
    FOREIGN KEY (conversation_id)
    REFERENCES chat_session (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具调用审计日志表';

-- ============================================================
-- Agent 执行总账表：记录一次完整 ReAct 执行
-- ============================================================
-- 核心理解：
--   agent_run 是“一次任务”的总账，保存状态、最终答案和 messages/steps 快照。
--   第 5 阶段 Spring AI 版 Agent 会创建 run，并把 stopReason 对应成状态：
--   FINAL_ANSWER / FINISH_TOOL -> DONE
--   MAX_ITERATIONS             -> TRUNCATED
--   BLOCKED_ON_CONFIRM         -> BLOCKED_ON_CONFIRM
-- ============================================================
CREATE TABLE IF NOT EXISTS agent_run (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Agent 执行ID',
  conversation_id VARCHAR(64) NOT NULL COMMENT '关联会话ID',
  status VARCHAR(30) NOT NULL DEFAULT 'RUNNING' COMMENT '状态：RUNNING/BLOCKED_ON_CONFIRM/DONE/TRUNCATED/FAILED',
  messages_snapshot LONGTEXT DEFAULT NULL COMMENT 'messages JSON 快照，用于调试和恢复',
  steps_snapshot LONGTEXT DEFAULT NULL COMMENT 'steps JSON 快照，用于回放和恢复',
  iteration_offset INT NOT NULL DEFAULT 0 COMMENT '恢复时已执行的轮数偏移',
  final_answer LONGTEXT DEFAULT NULL COMMENT '最终回答',
  error_message TEXT DEFAULT NULL COMMENT '失败原因',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  updated_at DATETIME DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (id),
  KEY idx_agent_run_conversation_id (conversation_id),
  KEY idx_agent_run_status (status),
  CONSTRAINT fk_agent_run_session
    FOREIGN KEY (conversation_id)
    REFERENCES chat_session (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 执行总账表';

-- ============================================================
-- Agent 执行明细表：记录 Thought / Action / Observation
-- ============================================================
-- 核心理解：
--   agent_step 是“一次任务里的每一步”。
--   线上排查 Agent 问题时，不只看最终回答，而是按 runId 回放每轮：
--   模型想了什么、调了哪个工具、参数是什么、工具返回了什么、耗时多少。
-- ============================================================
CREATE TABLE IF NOT EXISTS agent_step (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Agent 步骤ID',
  agent_run_id BIGINT NOT NULL COMMENT '关联 agent_run.id',
  step_index INT NOT NULL COMMENT '步骤序号，从1开始',
  thought LONGTEXT DEFAULT NULL COMMENT '模型在本轮的思考文本',
  action_type VARCHAR(50) NOT NULL COMMENT '动作类型：TOOL/FINAL/ERROR/ACTION_TOOL_BLOCKED/TRUNCATED',
  tool_name VARCHAR(100) DEFAULT NULL COMMENT '工具名',
  arguments_json LONGTEXT DEFAULT NULL COMMENT '工具参数JSON',
  observation LONGTEXT DEFAULT NULL COMMENT '工具结果、错误信息或最终回答',
  duration_ms BIGINT DEFAULT NULL COMMENT '本步骤耗时，单位毫秒',
  success BIT(1) DEFAULT NULL COMMENT '本步骤是否成功',
  trace_id VARCHAR(100) DEFAULT NULL COMMENT '链路追踪ID',
  created_at DATETIME DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (id),
  KEY idx_agent_step_run_step (agent_run_id, step_index),
  KEY idx_agent_step_trace_id (trace_id),
  CONSTRAINT fk_agent_step_run
    FOREIGN KEY (agent_run_id)
    REFERENCES agent_run (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 执行明细表';

-- ============================================================
-- 待确认动作表：动作型工具执行前需要人工确认
-- ============================================================
-- 核心理解：
--   查询型工具（查询时间、查询订单）→ 后端直接执行，不需要确认
--   动作型工具（发通知、改状态、删除）→ 先创建 pending_action，等用户确认后再执行
--
-- 状态流转：
--   PENDING → CONFIRMED（用户确认）→ EXECUTED（后端执行成功）/ FAILED（后端执行失败）
--   PENDING → CANCELLED（用户取消）
-- ============================================================
CREATE TABLE IF NOT EXISTS pending_action (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '待确认动作ID',
  conversation_id VARCHAR(64) NOT NULL COMMENT '关联会话ID',
  tool_call_id VARCHAR(100) DEFAULT NULL COMMENT '模型返回的工具调用ID',
  tool_name VARCHAR(100) NOT NULL COMMENT '要调用的工具名称',
  arguments_json LONGTEXT DEFAULT NULL COMMENT '工具参数JSON（模型生成的原始参数）',
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING/CONFIRMED/CANCELLED/EXECUTED/FAILED',
  confirm_message LONGTEXT DEFAULT NULL COMMENT '返回给用户的人工确认提示内容',
  result_json LONGTEXT DEFAULT NULL COMMENT '确认执行后的工具结果JSON',
  error_message TEXT DEFAULT NULL COMMENT '执行失败时的错误信息',
  agent_run_id BIGINT DEFAULT NULL COMMENT '关联的 agent_run id，确认后可恢复 Agent 循环',
  confirmed_at DATETIME DEFAULT NULL COMMENT '用户确认时间',
  cancelled_at DATETIME DEFAULT NULL COMMENT '用户取消时间',
  executed_at DATETIME DEFAULT NULL COMMENT '后端实际执行时间',
  created_at DATETIME DEFAULT NULL COMMENT '记录创建时间',
  PRIMARY KEY (id),
  KEY idx_pending_action_conversation_created_at (conversation_id, created_at),
  KEY idx_pending_action_status_created_at (status, created_at),
  KEY idx_pending_action_agent_run_id (agent_run_id),
  CONSTRAINT fk_pending_action_session
    FOREIGN KEY (conversation_id)
    REFERENCES chat_session (id),
  CONSTRAINT fk_pending_action_agent_run
    FOREIGN KEY (agent_run_id)
    REFERENCES agent_run (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='待确认动作表';

-- ============================================================
-- 知识库文档表：记录上传的文档信息
-- ============================================================
CREATE TABLE IF NOT EXISTS knowledge_document (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文档ID',
  title VARCHAR(200) NOT NULL COMMENT '文档标题',
  source_type VARCHAR(50) DEFAULT 'manual' COMMENT '来源类型: manual, pdf, word, markdown',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识库文档表';

-- ============================================================
-- 知识库文本块表：存储切片后的文本和对应的向量
-- ============================================================
-- 核心理解：
--   一个文档被切成多个 chunk，每个 chunk 独立做 Embedding。
--   embedding_json 存的是浮点数组的 JSON 字符串，比如 "[0.023, -0.041, ...]"。
--   本阶段用 MySQL 存储向量（简单），企业级阶段会迁移到向量数据库。
-- ============================================================
CREATE TABLE IF NOT EXISTS knowledge_chunk (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'chunk ID',
  document_id BIGINT NOT NULL COMMENT '所属文档ID',
  content TEXT NOT NULL COMMENT 'chunk 文本内容',
  chunk_index INT NOT NULL COMMENT '在原文中的位置序号（从0开始）',
  embedding_json LONGTEXT DEFAULT NULL COMMENT '向量JSON（float数组）',
  source VARCHAR(200) DEFAULT NULL COMMENT '来源文档标题（冗余字段，方便检索结果展示）',
  char_count INT DEFAULT NULL COMMENT '字符数',
  status VARCHAR(20) NOT NULL DEFAULT 'active' COMMENT '状态: active/disabled',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (id),
  KEY idx_knowledge_chunk_document_id (document_id),
  KEY idx_knowledge_chunk_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识库文本块表';

INSERT INTO demo_user (id, name, phone, email, department, status, created_at)
VALUES
  (1, '张三', '13812345678', 'zhangsan@example.com', '研发部', 'ACTIVE', NOW()),
  (2, '李四', '13987654321', 'lisi@example.com', '产品部', 'ACTIVE', NOW()),
  (3, '王五', '13700001111', 'wangwu@example.com', '运维部', 'DISABLED', NOW())
ON DUPLICATE KEY UPDATE
  name = VALUES(name),
  phone = VALUES(phone),
  email = VALUES(email),
  department = VALUES(department),
  status = VALUES(status);
