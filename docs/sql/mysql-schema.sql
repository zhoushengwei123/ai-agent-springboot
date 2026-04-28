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
