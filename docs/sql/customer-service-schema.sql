-- ============================================================
-- 智能客服 Agent 平台基础域 Schema（PostgreSQL + pgvector）
-- ============================================================
--
-- 当前范围：
--   1. 平台基础域
--   2. 客户与会话域
--   3. 工单域
--   4. Agent 运行与业务动作域
--   5. 知识库与 RAG 域
--   6. 风险 / 主动服务 / 质检基础域
--
-- 暂不包含：
--   10 大行业功能域的最终业务表。
--
-- 设计原则：
--   1. 不写 DROP TABLE，避免误执行导致数据丢失。
--   2. 所有产品化业务表都带 tenant_id。
--   3. 所有表和字段都写 COMMENT。
--   4. 所有业务唯一约束优先使用 tenant_id + business_no。
--   5. 所有高频查询索引默认包含 tenant_id。
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/customer-service-schema.sql
--
-- 注意：
--   这份 SQL 是第一版基础域结构。后续行业域表会按批次追加到独立 SQL 文件或本文件后续章节。
-- ============================================================

CREATE EXTENSION IF NOT EXISTS vector;

-- ============================================================
-- 1. 平台基础域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_tenant (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_code          VARCHAR(64) NOT NULL,
    tenant_name          VARCHAR(256) NOT NULL,
    tenant_status        VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    industry_type        VARCHAR(64) NOT NULL DEFAULT 'GENERAL',
    contact_name         VARCHAR(128),
    contact_email        VARCHAR(256),
    contact_phone_masked VARCHAR(64),
    metadata             JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at           TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id             VARCHAR(128),
    CONSTRAINT uk_cs_tenant_code UNIQUE (tenant_code)
);

COMMENT ON TABLE cs_tenant IS '智能客服平台租户主表：表示一个企业客户或一个独立业务组织。';
COMMENT ON COLUMN cs_tenant.id IS '租户主键，供全平台 tenant_id 外键引用。';
COMMENT ON COLUMN cs_tenant.tenant_code IS '租户编码，全局唯一，例如 tenant_demo_retail。';
COMMENT ON COLUMN cs_tenant.tenant_name IS '租户名称，例如演示电商租户。';
COMMENT ON COLUMN cs_tenant.tenant_status IS '租户状态：ACTIVE=启用，SUSPENDED=暂停，CLOSED=关闭。';
COMMENT ON COLUMN cs_tenant.industry_type IS '租户所属行业：GENERAL、RETAIL、FINANCE、GOV、SAAS、HEALTHCARE 等。';
COMMENT ON COLUMN cs_tenant.contact_name IS '租户联系人姓名。';
COMMENT ON COLUMN cs_tenant.contact_email IS '租户联系人邮箱。';
COMMENT ON COLUMN cs_tenant.contact_phone_masked IS '脱敏后的联系人手机号，禁止保存明文敏感手机号。';
COMMENT ON COLUMN cs_tenant.metadata IS '租户扩展配置，例如套餐、地区、行业特性；新增 key 必须在文档中说明。';
COMMENT ON COLUMN cs_tenant.created_at IS '租户创建时间。';
COMMENT ON COLUMN cs_tenant.updated_at IS '租户最后更新时间。';
COMMENT ON COLUMN cs_tenant.trace_id IS '创建或更新租户时的链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_permission (
    id                BIGSERIAL PRIMARY KEY,
    permission_code   VARCHAR(128) NOT NULL,
    permission_name   VARCHAR(128) NOT NULL,
    permission_group  VARCHAR(64) NOT NULL,
    permission_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    description       TEXT,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_permission_code UNIQUE (permission_code)
);

COMMENT ON TABLE cs_permission IS '权限点表：定义系统可授权的操作，例如查看工单、审批退款、管理知识库。';
COMMENT ON COLUMN cs_permission.id IS '权限主键。';
COMMENT ON COLUMN cs_permission.permission_code IS '权限编码，全局唯一，例如 ticket:read、refund:approve。';
COMMENT ON COLUMN cs_permission.permission_name IS '权限名称，用于后台展示。';
COMMENT ON COLUMN cs_permission.permission_group IS '权限分组，例如 TICKET、KNOWLEDGE、APPROVAL、ADMIN。';
COMMENT ON COLUMN cs_permission.permission_status IS '权限状态：ACTIVE=启用，DISABLED=禁用。';
COMMENT ON COLUMN cs_permission.description IS '权限说明，解释该权限允许执行什么动作。';
COMMENT ON COLUMN cs_permission.created_at IS '权限创建时间。';
COMMENT ON COLUMN cs_permission.updated_at IS '权限最后更新时间。';
COMMENT ON COLUMN cs_permission.trace_id IS '创建或更新权限时的链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_user (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    user_no        VARCHAR(64) NOT NULL,
    username       VARCHAR(128) NOT NULL,
    display_name   VARCHAR(128) NOT NULL,
    user_type      VARCHAR(32) NOT NULL,
    user_status    VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    email          VARCHAR(256),
    phone_masked   VARCHAR(64),
    last_login_at  TIMESTAMP,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by     BIGINT,
    updated_by     BIGINT,
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_user_tenant_no UNIQUE (tenant_id, user_no),
    CONSTRAINT uk_cs_user_tenant_username UNIQUE (tenant_id, username)
);

COMMENT ON TABLE cs_user IS '平台用户表：包括客服、主管、管理员、系统机器人账号。';
COMMENT ON COLUMN cs_user.id IS '用户主键。';
COMMENT ON COLUMN cs_user.tenant_id IS '所属租户 ID，所有用户必须归属于一个租户。';
COMMENT ON COLUMN cs_user.user_no IS '租户内用户编号，租户内唯一。';
COMMENT ON COLUMN cs_user.username IS '登录名，租户内唯一。';
COMMENT ON COLUMN cs_user.display_name IS '用户展示名，例如客服小王。';
COMMENT ON COLUMN cs_user.user_type IS '用户类型：ADMIN=管理员，AGENT=客服，SUPERVISOR=主管，SYSTEM=系统账号。';
COMMENT ON COLUMN cs_user.user_status IS '用户状态：ACTIVE=启用，DISABLED=禁用，LOCKED=锁定。';
COMMENT ON COLUMN cs_user.email IS '用户邮箱。';
COMMENT ON COLUMN cs_user.phone_masked IS '脱敏手机号，禁止保存明文敏感手机号。';
COMMENT ON COLUMN cs_user.last_login_at IS '最后登录时间，用于安全审计。';
COMMENT ON COLUMN cs_user.metadata IS '用户扩展属性，例如技能标签、语言能力、班次信息。';
COMMENT ON COLUMN cs_user.created_at IS '用户创建时间。';
COMMENT ON COLUMN cs_user.updated_at IS '用户最后更新时间。';
COMMENT ON COLUMN cs_user.created_by IS '创建该用户的操作人 ID。';
COMMENT ON COLUMN cs_user.updated_by IS '最后更新该用户的操作人 ID。';
COMMENT ON COLUMN cs_user.trace_id IS '创建或更新用户时的链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_user_tenant_status ON cs_user(tenant_id, user_status);

CREATE TABLE IF NOT EXISTS cs_role (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL REFERENCES cs_tenant(id),
    role_code     VARCHAR(64) NOT NULL,
    role_name     VARCHAR(128) NOT NULL,
    role_type     VARCHAR(32) NOT NULL DEFAULT 'CUSTOM',
    role_status   VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    description   TEXT,
    created_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by    BIGINT,
    updated_by    BIGINT,
    trace_id      VARCHAR(128),
    CONSTRAINT uk_cs_role_tenant_code UNIQUE (tenant_id, role_code)
);

COMMENT ON TABLE cs_role IS '角色表：定义租户内的管理员、客服、主管、质检员、审计员等角色。';
COMMENT ON COLUMN cs_role.id IS '角色主键。';
COMMENT ON COLUMN cs_role.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_role.role_code IS '租户内角色编码，例如 tenant_admin、support_agent。';
COMMENT ON COLUMN cs_role.role_name IS '角色名称。';
COMMENT ON COLUMN cs_role.role_type IS '角色类型：SYSTEM=系统内置角色，CUSTOM=租户自定义角色。';
COMMENT ON COLUMN cs_role.role_status IS '角色状态：ACTIVE=启用，DISABLED=禁用。';
COMMENT ON COLUMN cs_role.description IS '角色说明。';
COMMENT ON COLUMN cs_role.created_at IS '角色创建时间。';
COMMENT ON COLUMN cs_role.updated_at IS '角色最后更新时间。';
COMMENT ON COLUMN cs_role.created_by IS '创建该角色的操作人 ID。';
COMMENT ON COLUMN cs_role.updated_by IS '最后更新该角色的操作人 ID。';
COMMENT ON COLUMN cs_role.trace_id IS '创建或更新角色时的链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_user_role (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT NOT NULL REFERENCES cs_tenant(id),
    user_id     BIGINT NOT NULL REFERENCES cs_user(id) ON DELETE CASCADE,
    role_id     BIGINT NOT NULL REFERENCES cs_role(id) ON DELETE CASCADE,
    assigned_by BIGINT,
    assigned_at TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id    VARCHAR(128),
    CONSTRAINT uk_cs_user_role UNIQUE (tenant_id, user_id, role_id)
);

COMMENT ON TABLE cs_user_role IS '用户角色关联表：记录租户内用户拥有的角色。';
COMMENT ON COLUMN cs_user_role.id IS '关联主键。';
COMMENT ON COLUMN cs_user_role.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_user_role.user_id IS '用户 ID。';
COMMENT ON COLUMN cs_user_role.role_id IS '角色 ID。';
COMMENT ON COLUMN cs_user_role.assigned_by IS '授权操作人 ID。';
COMMENT ON COLUMN cs_user_role.assigned_at IS '授权时间。';
COMMENT ON COLUMN cs_user_role.trace_id IS '授权操作链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_role_permission (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL REFERENCES cs_tenant(id),
    role_id       BIGINT NOT NULL REFERENCES cs_role(id) ON DELETE CASCADE,
    permission_id BIGINT NOT NULL REFERENCES cs_permission(id) ON DELETE CASCADE,
    assigned_by   BIGINT,
    assigned_at   TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id      VARCHAR(128),
    CONSTRAINT uk_cs_role_permission UNIQUE (tenant_id, role_id, permission_id)
);

COMMENT ON TABLE cs_role_permission IS '角色权限关联表：记录租户内角色拥有的权限点。';
COMMENT ON COLUMN cs_role_permission.id IS '关联主键。';
COMMENT ON COLUMN cs_role_permission.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_role_permission.role_id IS '角色 ID。';
COMMENT ON COLUMN cs_role_permission.permission_id IS '权限 ID。';
COMMENT ON COLUMN cs_role_permission.assigned_by IS '授权操作人 ID。';
COMMENT ON COLUMN cs_role_permission.assigned_at IS '授权时间。';
COMMENT ON COLUMN cs_role_permission.trace_id IS '授权操作链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_channel_account (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    channel_code   VARCHAR(64) NOT NULL,
    channel_type   VARCHAR(32) NOT NULL,
    channel_name   VARCHAR(128) NOT NULL,
    channel_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    config_json    JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by     BIGINT,
    updated_by     BIGINT,
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_channel_tenant_code UNIQUE (tenant_id, channel_code)
);

COMMENT ON TABLE cs_channel_account IS '渠道账号表：记录租户接入的客服渠道，例如 Web、App、微信、邮件、电话、API。';
COMMENT ON COLUMN cs_channel_account.id IS '渠道账号主键。';
COMMENT ON COLUMN cs_channel_account.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_channel_account.channel_code IS '租户内渠道编码。';
COMMENT ON COLUMN cs_channel_account.channel_type IS '渠道类型：WEB、APP、WECHAT、EMAIL、PHONE、API。';
COMMENT ON COLUMN cs_channel_account.channel_name IS '渠道名称，用于后台展示。';
COMMENT ON COLUMN cs_channel_account.channel_status IS '渠道状态：ACTIVE=启用，DISABLED=禁用。';
COMMENT ON COLUMN cs_channel_account.config_json IS '渠道配置 JSON，敏感密钥不得明文保存。';
COMMENT ON COLUMN cs_channel_account.created_at IS '渠道创建时间。';
COMMENT ON COLUMN cs_channel_account.updated_at IS '渠道最后更新时间。';
COMMENT ON COLUMN cs_channel_account.created_by IS '创建渠道的操作人 ID。';
COMMENT ON COLUMN cs_channel_account.updated_by IS '最后更新渠道的操作人 ID。';
COMMENT ON COLUMN cs_channel_account.trace_id IS '创建或更新渠道时的链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_channel_tenant_type ON cs_channel_account(tenant_id, channel_type, channel_status);

-- ============================================================
-- 2. 客户与会话域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_customer (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_no   VARCHAR(64) NOT NULL,
    customer_name VARCHAR(128),
    customer_level VARCHAR(32) NOT NULL DEFAULT 'NORMAL',
    customer_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    phone_masked  VARCHAR(64),
    email_masked  VARCHAR(256),
    metadata      JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by    BIGINT,
    updated_by    BIGINT,
    trace_id      VARCHAR(128),
    CONSTRAINT uk_cs_customer_tenant_no UNIQUE (tenant_id, customer_no)
);

COMMENT ON TABLE cs_customer IS '客户主档表：记录租户下的终端客户基础信息。';
COMMENT ON COLUMN cs_customer.id IS '客户主键。';
COMMENT ON COLUMN cs_customer.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_customer.customer_no IS '租户内客户编号。';
COMMENT ON COLUMN cs_customer.customer_name IS '客户姓名或昵称。';
COMMENT ON COLUMN cs_customer.customer_level IS '客户等级：NORMAL=普通，VIP=重要客户，BLACKLIST=黑名单，INTERNAL=内部用户。';
COMMENT ON COLUMN cs_customer.customer_status IS '客户状态：ACTIVE=启用，DISABLED=禁用。';
COMMENT ON COLUMN cs_customer.phone_masked IS '脱敏手机号。';
COMMENT ON COLUMN cs_customer.email_masked IS '脱敏邮箱。';
COMMENT ON COLUMN cs_customer.metadata IS '客户扩展属性，例如会员等级、行业标签、地区等。';
COMMENT ON COLUMN cs_customer.created_at IS '客户创建时间。';
COMMENT ON COLUMN cs_customer.updated_at IS '客户最后更新时间。';
COMMENT ON COLUMN cs_customer.created_by IS '创建客户的操作人 ID。';
COMMENT ON COLUMN cs_customer.updated_by IS '最后更新客户的操作人 ID。';
COMMENT ON COLUMN cs_customer.trace_id IS '创建或更新客户时的链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_customer_tenant_level ON cs_customer(tenant_id, customer_level);

CREATE TABLE IF NOT EXISTS cs_customer_identity (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id           BIGINT NOT NULL REFERENCES cs_customer(id) ON DELETE CASCADE,
    identity_type         VARCHAR(32) NOT NULL,
    identity_value_hash   VARCHAR(128) NOT NULL,
    identity_value_masked VARCHAR(256) NOT NULL,
    verified              BOOLEAN NOT NULL DEFAULT FALSE,
    created_at            TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id              VARCHAR(128),
    CONSTRAINT uk_cs_customer_identity UNIQUE (tenant_id, identity_type, identity_value_hash)
);

COMMENT ON TABLE cs_customer_identity IS '客户身份绑定表：把手机号、邮箱、会员号、OpenId、外部系统 ID 等身份归并到客户主档。';
COMMENT ON COLUMN cs_customer_identity.id IS '身份记录主键。';
COMMENT ON COLUMN cs_customer_identity.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_customer_identity.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_customer_identity.identity_type IS '身份类型：PHONE、EMAIL、MEMBER_NO、OPEN_ID、EXTERNAL_ID。';
COMMENT ON COLUMN cs_customer_identity.identity_value_hash IS '身份值哈希，用于匹配和唯一约束，避免保存敏感明文。';
COMMENT ON COLUMN cs_customer_identity.identity_value_masked IS '脱敏后的身份展示值。';
COMMENT ON COLUMN cs_customer_identity.verified IS '该身份是否已通过验证。';
COMMENT ON COLUMN cs_customer_identity.created_at IS '身份绑定创建时间。';
COMMENT ON COLUMN cs_customer_identity.updated_at IS '身份绑定最后更新时间。';
COMMENT ON COLUMN cs_customer_identity.trace_id IS '身份绑定链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_customer_identity_customer ON cs_customer_identity(tenant_id, customer_id);

CREATE TABLE IF NOT EXISTS cs_support_queue (
    id                     BIGSERIAL PRIMARY KEY,
    tenant_id              BIGINT NOT NULL REFERENCES cs_tenant(id),
    queue_code             VARCHAR(64) NOT NULL,
    queue_name             VARCHAR(128) NOT NULL,
    queue_type             VARCHAR(64) NOT NULL,
    queue_status           VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    sla_minutes            INT NOT NULL DEFAULT 1440,
    max_concurrent_tickets INT,
    business_hours_json    JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at             TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by             BIGINT,
    updated_by             BIGINT,
    trace_id               VARCHAR(128),
    CONSTRAINT uk_cs_support_queue_tenant_code UNIQUE (tenant_id, queue_code)
);

COMMENT ON TABLE cs_support_queue IS '客服队列/技能组表：例如售后组、投诉组、技术支持组、金融业务组。';
COMMENT ON COLUMN cs_support_queue.id IS '队列主键。';
COMMENT ON COLUMN cs_support_queue.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_support_queue.queue_code IS '租户内队列编码。';
COMMENT ON COLUMN cs_support_queue.queue_name IS '队列名称。';
COMMENT ON COLUMN cs_support_queue.queue_type IS '队列类型：AFTER_SALES、COMPLAINT、TECH_SUPPORT、FINANCE、GOV 等。';
COMMENT ON COLUMN cs_support_queue.queue_status IS '队列状态：ACTIVE=启用，DISABLED=禁用。';
COMMENT ON COLUMN cs_support_queue.sla_minutes IS '默认工单解决 SLA，单位分钟。';
COMMENT ON COLUMN cs_support_queue.max_concurrent_tickets IS '队列最大并发处理工单数，用于分配策略。';
COMMENT ON COLUMN cs_support_queue.business_hours_json IS '队列工作时间配置，例如工作日、节假日、时区。';
COMMENT ON COLUMN cs_support_queue.created_at IS '队列创建时间。';
COMMENT ON COLUMN cs_support_queue.updated_at IS '队列最后更新时间。';
COMMENT ON COLUMN cs_support_queue.created_by IS '创建队列的操作人 ID。';
COMMENT ON COLUMN cs_support_queue.updated_by IS '最后更新队列的操作人 ID。';
COMMENT ON COLUMN cs_support_queue.trace_id IS '创建或更新队列时的链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_queue_tenant_type ON cs_support_queue(tenant_id, queue_type, queue_status);

CREATE TABLE IF NOT EXISTS cs_conversation (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_no      VARCHAR(64) NOT NULL,
    customer_id          BIGINT REFERENCES cs_customer(id),
    channel_account_id   BIGINT REFERENCES cs_channel_account(id),
    channel_type         VARCHAR(32) NOT NULL,
    conversation_status  VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    current_intent       VARCHAR(64),
    sentiment            VARCHAR(32) NOT NULL DEFAULT 'NEUTRAL',
    risk_level           VARCHAR(32) NOT NULL DEFAULT 'NONE',
    assigned_queue_id    BIGINT REFERENCES cs_support_queue(id),
    assigned_agent_id    BIGINT REFERENCES cs_user(id),
    first_response_at    TIMESTAMP,
    last_message_at      TIMESTAMP,
    resolved_at          TIMESTAMP,
    closed_at            TIMESTAMP,
    metadata             JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at           TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by           BIGINT,
    updated_by           BIGINT,
    trace_id             VARCHAR(128),
    CONSTRAINT uk_cs_conversation_tenant_no UNIQUE (tenant_id, conversation_no)
);

COMMENT ON TABLE cs_conversation IS '客服会话主表：统一承接 Web、App、微信、邮件、电话、API 等渠道的一次客服会话。';
COMMENT ON COLUMN cs_conversation.id IS '会话主键。';
COMMENT ON COLUMN cs_conversation.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_conversation.conversation_no IS '租户内会话编号。';
COMMENT ON COLUMN cs_conversation.customer_id IS '客户 ID，匿名用户可为空。';
COMMENT ON COLUMN cs_conversation.channel_account_id IS '渠道账号 ID。';
COMMENT ON COLUMN cs_conversation.channel_type IS '渠道类型：WEB、APP、WECHAT、EMAIL、PHONE、API。';
COMMENT ON COLUMN cs_conversation.conversation_status IS '会话状态：OPEN、BOT_HANDLING、HUMAN_HANDLING、RESOLVED、CLOSED。';
COMMENT ON COLUMN cs_conversation.current_intent IS '当前主意图，例如 REFUND、LOGISTICS、COMPLAINT。';
COMMENT ON COLUMN cs_conversation.sentiment IS '会话情绪：POSITIVE、NEUTRAL、NEGATIVE、ANGRY。';
COMMENT ON COLUMN cs_conversation.risk_level IS '会话风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_conversation.assigned_queue_id IS '当前人工处理队列 ID。';
COMMENT ON COLUMN cs_conversation.assigned_agent_id IS '当前分配客服 ID。';
COMMENT ON COLUMN cs_conversation.first_response_at IS '首次响应时间，用于客服首响指标。';
COMMENT ON COLUMN cs_conversation.last_message_at IS '最后一条消息时间，用于会话列表排序。';
COMMENT ON COLUMN cs_conversation.resolved_at IS '会话解决时间。';
COMMENT ON COLUMN cs_conversation.closed_at IS '会话关闭时间。';
COMMENT ON COLUMN cs_conversation.metadata IS '会话扩展属性，例如渠道 payload、用户环境、模型分析结果。';
COMMENT ON COLUMN cs_conversation.created_at IS '会话创建时间。';
COMMENT ON COLUMN cs_conversation.updated_at IS '会话最后更新时间。';
COMMENT ON COLUMN cs_conversation.created_by IS '创建会话的操作人 ID；系统创建时可为空。';
COMMENT ON COLUMN cs_conversation.updated_by IS '最后更新会话的操作人 ID。';
COMMENT ON COLUMN cs_conversation.trace_id IS '会话链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_conversation_tenant_status_time ON cs_conversation(tenant_id, conversation_status, last_message_at);
CREATE INDEX IF NOT EXISTS idx_cs_conversation_tenant_customer ON cs_conversation(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_conversation_tenant_agent ON cs_conversation(tenant_id, assigned_agent_id, conversation_status);
CREATE INDEX IF NOT EXISTS idx_cs_conversation_tenant_risk ON cs_conversation(tenant_id, risk_level, created_at);

CREATE TABLE IF NOT EXISTS cs_message (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id BIGINT NOT NULL REFERENCES cs_conversation(id) ON DELETE CASCADE,
    sender_type     VARCHAR(32) NOT NULL,
    sender_id       BIGINT,
    message_type    VARCHAR(32) NOT NULL DEFAULT 'TEXT',
    content_text    TEXT,
    content_json    JSONB NOT NULL DEFAULT '{}'::JSONB,
    llm_generated   BOOLEAN NOT NULL DEFAULT FALSE,
    risk_level      VARCHAR(32) NOT NULL DEFAULT 'NONE',
    intent_code     VARCHAR(64),
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_message IS '客服会话消息表：保存用户、AI、人工客服、系统事件消息。';
COMMENT ON COLUMN cs_message.id IS '消息主键。';
COMMENT ON COLUMN cs_message.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_message.conversation_id IS '会话 ID。';
COMMENT ON COLUMN cs_message.sender_type IS '发送者类型：CUSTOMER、AI、AGENT、SYSTEM。';
COMMENT ON COLUMN cs_message.sender_id IS '发送者 ID，客户/客服/系统账号按 sender_type 解释。';
COMMENT ON COLUMN cs_message.message_type IS '消息类型：TEXT、IMAGE、FILE、EVENT、FORM。';
COMMENT ON COLUMN cs_message.content_text IS '消息文本内容。';
COMMENT ON COLUMN cs_message.content_json IS '富内容 JSON，例如图片、附件、表单、事件详情。';
COMMENT ON COLUMN cs_message.llm_generated IS '是否由 LLM 生成。';
COMMENT ON COLUMN cs_message.risk_level IS '消息级风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_message.intent_code IS '消息级意图识别结果。';
COMMENT ON COLUMN cs_message.metadata IS '消息扩展属性，例如渠道原始 payload、模型分析详情。';
COMMENT ON COLUMN cs_message.created_at IS '消息创建时间。';
COMMENT ON COLUMN cs_message.trace_id IS '消息链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_message_tenant_conversation_time ON cs_message(tenant_id, conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_message_tenant_intent ON cs_message(tenant_id, intent_code, created_at);

CREATE TABLE IF NOT EXISTS cs_conversation_summary (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id   BIGINT NOT NULL REFERENCES cs_conversation(id) ON DELETE CASCADE,
    summary_type      VARCHAR(32) NOT NULL,
    summary_text      TEXT NOT NULL,
    key_intents       JSONB NOT NULL DEFAULT '[]'::JSONB,
    risk_summary      TEXT,
    created_by_type   VARCHAR(32) NOT NULL,
    created_by        BIGINT,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128)
);

COMMENT ON TABLE cs_conversation_summary IS '会话摘要表：保存 AI 或人工生成的阶段性总结，服务 Copilot、转人工、质检和复盘。';
COMMENT ON COLUMN cs_conversation_summary.id IS '摘要主键。';
COMMENT ON COLUMN cs_conversation_summary.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_conversation_summary.conversation_id IS '会话 ID。';
COMMENT ON COLUMN cs_conversation_summary.summary_type IS '摘要类型：AUTO、MANUAL、HANDOFF、CLOSING。';
COMMENT ON COLUMN cs_conversation_summary.summary_text IS '摘要正文。';
COMMENT ON COLUMN cs_conversation_summary.key_intents IS '关键意图 JSON 数组。';
COMMENT ON COLUMN cs_conversation_summary.risk_summary IS '风险摘要。';
COMMENT ON COLUMN cs_conversation_summary.created_by_type IS '创建者类型：AI、AGENT、SYSTEM。';
COMMENT ON COLUMN cs_conversation_summary.created_by IS '创建人 ID。';
COMMENT ON COLUMN cs_conversation_summary.created_at IS '摘要创建时间。';
COMMENT ON COLUMN cs_conversation_summary.trace_id IS '摘要生成链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_summary_tenant_conversation ON cs_conversation_summary(tenant_id, conversation_id, created_at);

-- ------------------------------------------------------------
-- 2.X 会话记忆槽位（阶段 A：Conversation Memory + Slot Memory）
--
-- 设计目标：把客服 Agent 从「依赖最近 12 条消息的纯文本上下文」升级为
--           「带结构化槽位的会话记忆」，解决多轮指代消解（这个订单/刚才那个售后）。
-- 一个会话一行（UNIQUE tenant_id + conversation_id）。
-- slots_json 存结构化槽位（activeOrderNo / lastPendingActionId / lastActionType 等），
-- summary 存 LLM 每轮覆盖式滚动摘要。
-- 注意：本表只服务 /api/v1/cs/agent/chat-graph 生产路径，不接学习路径的 ChatMemory。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_conversation_memory (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id   BIGINT NOT NULL REFERENCES cs_conversation(id) ON DELETE CASCADE,
    customer_id       BIGINT NOT NULL,
    current_topic     VARCHAR(64),
    last_intent       VARCHAR(64),
    last_risk_level   VARCHAR(32),
    summary           TEXT,
    slots_json        JSONB NOT NULL DEFAULT '{}'::JSONB,
    -- 预留字段：本轮（阶段 A）不读写，给 B/C/D 阶段用，避免后续 ALTER TABLE。
    last_accessed_at  TIMESTAMP,
    version           INT NOT NULL DEFAULT 0,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_conv_memory_tenant_conv UNIQUE (tenant_id, conversation_id)
);

COMMENT ON TABLE cs_conversation_memory IS '会话记忆槽位表：保存单个会话的结构化槽位（activeOrderNo 等）和滚动摘要，解决多轮指代消解。一个会话一行。';

COMMENT ON COLUMN cs_conversation_memory.id IS '记忆主键，自增。';
COMMENT ON COLUMN cs_conversation_memory.tenant_id IS '所属租户 ID（多租户隔离边界）。';
COMMENT ON COLUMN cs_conversation_memory.conversation_id IS '关联会话 ID；会话删除时级联删除本行（ON DELETE CASCADE）。';
COMMENT ON COLUMN cs_conversation_memory.customer_id IS '客户 ID，用于跨会话按客户检索（阶段 B 长期记忆会用）。';
COMMENT ON COLUMN cs_conversation_memory.current_topic IS '当前售后主题，例如 AFTER_SALES_REFUND、LOGISTICS_CONSULT。';
COMMENT ON COLUMN cs_conversation_memory.last_intent IS '最近一次意图 code（来自 IntentRisk 节点）。';
COMMENT ON COLUMN cs_conversation_memory.last_risk_level IS '最近一次风险等级：NONE/LOW/MEDIUM/HIGH/CRITICAL。';
COMMENT ON COLUMN cs_conversation_memory.summary IS 'LLM 每轮覆盖式滚动摘要（一句话总结本轮对话）。与 cs_conversation_summary 区别：这里是实时滚动，那里是阶段快照。';
COMMENT ON COLUMN cs_conversation_memory.slots_json IS '结构化槽位 JSON：activeOrderNo、lastPendingActionId、lastActionType、lastKnowledgeSpaceId 等。';
COMMENT ON COLUMN cs_conversation_memory.last_accessed_at IS '【预留】最近一次被 MemoryLoad 召回的时间，D 阶段主动遗忘归档用。';
COMMENT ON COLUMN cs_conversation_memory.version IS '【预留】乐观锁版本号，§8.7 同会话并发写用。本轮不实现逻辑。';
COMMENT ON COLUMN cs_conversation_memory.created_at IS '首次写入时间。';
COMMENT ON COLUMN cs_conversation_memory.updated_at IS '最近一次更新时间。';
COMMENT ON COLUMN cs_conversation_memory.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_conv_memory_tenant_customer ON cs_conversation_memory(tenant_id, customer_id);

-- ------------------------------------------------------------
-- 2.Y 客户长期事件记忆（阶段 B：事件型长期记忆）
--
-- 设计目标：把客服过程中的「可验证重要业务事件」沉淀为客户长期记忆，
--           为阶段 C 的跨会话语义召回提供召回素材。
-- 写入门禁（计划书 §6）：只写业务系统/工具/审批/工单的可验证产物，不写模型猜测。
-- 本表「只写不读」（阶段 B）：阶段 C 才接向量检索读取。
-- 与 cs_conversation_memory 区别：本表是事件流（append-only，每事件一行），
--      cs_conversation_memory 是会话状态（一对话一行，upsert）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_customer_memory_event (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    -- customer_id 可空：BUSINESS_ACTION_EXECUTED 的 CREATE_AFTER_SALES/CREATE_INVOICE 拿不到
    -- customerId（CsBusinessActionEntity 无此字段），ISSUE_COUPON 才能从 payload 取。
    customer_id       BIGINT,
    -- conversation_id 可空：跨会话聚合的 PROFILE 行无会话；不加 ON DELETE CASCADE（可空外键不能加 CASCADE 语义）。
    conversation_id   BIGINT REFERENCES cs_conversation(id) ON DELETE CASCADE,
    source_type       VARCHAR(64) NOT NULL,
    source_id         BIGINT,
    event_type        VARCHAR(64) NOT NULL,
    memory_level      VARCHAR(32) NOT NULL,
    content           TEXT NOT NULL,
    content_json      JSONB,
    confidence        DECIMAL(5,4) NOT NULL DEFAULT 1.0000,
    importance        DECIMAL(5,4) NOT NULL DEFAULT 0.5000,
    risk_level        VARCHAR(32),
    pii_level         VARCHAR(32) NOT NULL DEFAULT 'LOW',
    expires_at        TIMESTAMP,
      -- 预留字段（C/D/H 阶段用，避免后续 ALTER TABLE）
      embedding_status  VARCHAR(16),
    last_accessed_at  TIMESTAMP,
    archived_at       TIMESTAMP,
    version           INT NOT NULL DEFAULT 0,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128)
);

COMMENT ON TABLE cs_customer_memory_event IS '客户长期事件记忆表：保存可验证的重要业务事件（动作执行/工单/工具查询），跨会话累积，服务阶段 C 向量召回。';

COMMENT ON COLUMN cs_customer_memory_event.id IS '事件主键，自增。';
COMMENT ON COLUMN cs_customer_memory_event.tenant_id IS '所属租户 ID（多租户隔离边界）。';
COMMENT ON COLUMN cs_customer_memory_event.customer_id IS '客户 ID；BUSINESS_ACTION 部分动作拿不到时为 NULL。';
COMMENT ON COLUMN cs_customer_memory_event.conversation_id IS '来源会话 ID；跨会话聚合的 PROFILE 行为 NULL。';
COMMENT ON COLUMN cs_customer_memory_event.source_type IS '事件来源类型：BUSINESS_ACTION、TOOL_RESULT、TICKET、RISK_EVENT、HUMAN_AGENT、AGENT_SUMMARY。';
COMMENT ON COLUMN cs_customer_memory_event.source_id IS '来源对象 ID，如 businessActionId / ticketId；可空。';
COMMENT ON COLUMN cs_customer_memory_event.event_type IS '事件类型：BUSINESS_ACTION_EXECUTED、ORDER_QUERIED、RETURN_ELIGIBILITY_CHECKED、HIGH_RISK_COMPLAINT 等。';
COMMENT ON COLUMN cs_customer_memory_event.memory_level IS '记忆层级：EPISODIC（事件级）、CONVERSATION（会话级）、PROFILE（画像级，由 EPISODIC 聚合）。';
COMMENT ON COLUMN cs_customer_memory_event.content IS '人可读事件描述（自然语言一句话）。';
COMMENT ON COLUMN cs_customer_memory_event.content_json IS '结构化内容 JSON：订单号、动作类型、错误信息、工单号等。';
COMMENT ON COLUMN cs_customer_memory_event.confidence IS '置信度（0~1），按 source_type 默认：BUSINESS_ACTION=1.0、TOOL_RESULT=0.95、TICKET/RISK_EVENT=0.90。';
COMMENT ON COLUMN cs_customer_memory_event.importance IS '重要性（0~1），决定是否生成 embedding：≥0.4 才向量化（计划书 §8.6.1）。';
COMMENT ON COLUMN cs_customer_memory_event.risk_level IS '风险等级：NONE/LOW/MEDIUM/HIGH/CRITICAL。';
COMMENT ON COLUMN cs_customer_memory_event.pii_level IS 'PII 等级：NONE/LOW/MEDIUM/HIGH；阶段 G 起 HIGH 由 MemoryPiiSanitizer 识别并脱敏后入库。';
COMMENT ON COLUMN cs_customer_memory_event.expires_at IS '过期时间；HIGH PII 必填，NULL 表示不过期（按 D 阶段主动遗忘规则归档）。';
COMMENT ON COLUMN cs_customer_memory_event.embedding_status IS 'embedding 状态：NULL=不需要 / PENDING / RETRYABLE / DONE / FAILED；阶段 H 起由 Outbox Worker 异步推进。';
COMMENT ON COLUMN cs_customer_memory_event.last_accessed_at IS '【预留】最近一次被召回的时间，D 阶段归档用。';
COMMENT ON COLUMN cs_customer_memory_event.archived_at IS '【预留】归档时间，NULL 表示在用，D 阶段用。';
COMMENT ON COLUMN cs_customer_memory_event.version IS '【预留】乐观锁版本号，PROFILE 行被固化任务覆盖时用。';
COMMENT ON COLUMN cs_customer_memory_event.created_at IS '事件首次写入时间。';
COMMENT ON COLUMN cs_customer_memory_event.updated_at IS '事件最近更新时间。';
COMMENT ON COLUMN cs_customer_memory_event.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_customer_time ON cs_customer_memory_event(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_type         ON cs_customer_memory_event(tenant_id, customer_id, event_type);
CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_source       ON cs_customer_memory_event(tenant_id, source_type, source_id);
CREATE INDEX IF NOT EXISTS idx_cs_mem_event_tenant_pii_expires  ON cs_customer_memory_event(tenant_id, pii_level, expires_at)
    WHERE expires_at IS NOT NULL;

-- ------------------------------------------------------------
-- 2.Z 客户长期事件记忆向量索引（阶段 C：向量检索）
--
-- 设计目标：给 cs_customer_memory_event 中 importance≥0.4 的事件建 halfvec(4000) 向量索引，
--           支持跨会话语义召回（"我之前那个质量问题怎么处理了"）。
-- 选择性 embedding（计划书 §8.6.1）：importance<0.4（如 ORDER_QUERIED=0.3）不向量化，
--           走 SQL 结构化召回（按 customer_id + created_at）。
-- 表结构对齐 cs_knowledge_chunk_embedding（schema 内已有的 RAG 向量表），halfvec(4000) + HNSW + halfvec_cosine_ops。
-- 复用 EmbeddingService（5120→4000 截断）+ HalfvecCodec（float[]→"[...]"编码）+ ::halfvec SQL 转型。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_customer_memory_embedding (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    memory_event_id BIGINT NOT NULL REFERENCES cs_customer_memory_event(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    embedding_dim   INT NOT NULL,
    -- halfvec(4000)：对齐项目基线（EmbeddingService 截断到 4000 维，halfvec_cosine_ops 对应 <=> 操作符）。
    embedding       halfvec(4000) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_mem_event_embedding UNIQUE (tenant_id, memory_event_id, embedding_model)
);

COMMENT ON TABLE cs_customer_memory_embedding IS '客户长期事件记忆向量索引表：给 importance≥0.4 的事件建 halfvec(4000) 向量，支持跨会话语义召回。';

COMMENT ON COLUMN cs_customer_memory_embedding.id IS '向量索引主键，自增。';
COMMENT ON COLUMN cs_customer_memory_embedding.tenant_id IS '所属租户 ID（多租户隔离边界）。';
COMMENT ON COLUMN cs_customer_memory_embedding.memory_event_id IS '关联事件 ID；事件删除时级联删除本行（ON DELETE CASCADE）。';
COMMENT ON COLUMN cs_customer_memory_embedding.embedding_model IS '生成向量的模型名（如 Qwen3.6-27B-Q3_K_M.gguf），换模型时靠此字段区分。';
COMMENT ON COLUMN cs_customer_memory_embedding.embedding_dim IS '实际向量维度（4000）。';
COMMENT ON COLUMN cs_customer_memory_embedding.embedding IS 'halfvec(4000) 向量；用 <=> 做余弦距离检索。';
COMMENT ON COLUMN cs_customer_memory_embedding.created_at IS '向量首次写入时间。';
COMMENT ON COLUMN cs_customer_memory_embedding.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_mem_embedding_model ON cs_customer_memory_embedding(tenant_id, embedding_model);

-- HNSW 向量索引：核心。类型 hnsw，ops halfvec_cosine_ops（对应 <=> 操作符）。
-- 参数 m=16, ef_construction=64 对齐 cs_knowledge_chunk_embedding_hnsw。
CREATE INDEX IF NOT EXISTS idx_cs_mem_embedding_hnsw
    ON cs_customer_memory_embedding USING hnsw (embedding halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- ------------------------------------------------------------
-- 2.X 客户长期记忆 embedding Outbox（阶段 H：异步重试）
--
-- 设计目标：把“长期事件落库”和“向量索引构建”解耦。
-- insertEvent 只负责写 cs_customer_memory_event + outbox(PENDING)，
-- Worker 再批量拉取 PENDING/RETRYABLE 任务生成 embedding。
-- 这样 embedding 服务慢/失败不会拖垮业务写入，也能统一重试、补偿和观测。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_memory_embedding_outbox (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    memory_event_id BIGINT NOT NULL REFERENCES cs_customer_memory_event(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    outbox_status   VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    retry_count     INT NOT NULL DEFAULT 0,
    max_retries     INT NOT NULL DEFAULT 5,
    next_retry_at   TIMESTAMP NOT NULL DEFAULT NOW(),
    locked_at       TIMESTAMP,
    locked_by       VARCHAR(128),
    last_error      TEXT,
    processed_at    TIMESTAMP,
    -- 阶段 K 新增：Kafka 投递时间戳。
    -- 与 outbox_status 正交：outbox_status 表达"embedding 构建状态"（consumer 侧），
    -- kafka_published_at 表达"是否已投递到 Kafka"（publisher 侧）。
    -- 这样 Polling Publisher 扫 kafka_published_at IS NULL，Consumer 扫 outbox_status=DONE/FAILED，
    -- 两个阶段职责彻底分离，互不干扰。
    -- NULL=未投递；非 NULL=已投递（publisher 写入）。
    kafka_published_at TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_mem_embedding_outbox_event_model UNIQUE (tenant_id, memory_event_id, embedding_model)
);

COMMENT ON TABLE cs_memory_embedding_outbox IS '客户长期记忆 embedding Outbox：记录待生成/待重试的长期事件向量任务。';
COMMENT ON COLUMN cs_memory_embedding_outbox.id IS 'Outbox 主键。';
COMMENT ON COLUMN cs_memory_embedding_outbox.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_memory_embedding_outbox.memory_event_id IS '关联长期记忆事件 ID；事件删除时级联删除 outbox。';
COMMENT ON COLUMN cs_memory_embedding_outbox.embedding_model IS '目标 embedding 模型名；换模型时可重新投递任务。';
COMMENT ON COLUMN cs_memory_embedding_outbox.outbox_status IS '任务状态（embedding 构建状态）：PENDING（待处理）、PROCESSING（消费中）、RETRYABLE（失败可重试）、DONE（向量已完成）、FAILED（超过最大重试）。阶段 K 起：PENDING 状态由 Polling Publisher 投递到 Kafka，由 @KafkaListener 推进到 DONE/FAILED。';
COMMENT ON COLUMN cs_memory_embedding_outbox.retry_count IS '已重试次数。';
COMMENT ON COLUMN cs_memory_embedding_outbox.max_retries IS '最大重试次数，超过后置为 FAILED。';
COMMENT ON COLUMN cs_memory_embedding_outbox.next_retry_at IS '下次可处理时间；失败后按指数退避推进。';
COMMENT ON COLUMN cs_memory_embedding_outbox.locked_at IS 'Worker 领取任务时间；第一版手动 API 使用，后续多实例可升级 SKIP LOCKED。';
COMMENT ON COLUMN cs_memory_embedding_outbox.locked_by IS '领取任务的 Worker 标识。';
COMMENT ON COLUMN cs_memory_embedding_outbox.last_error IS '最近一次失败原因。';
COMMENT ON COLUMN cs_memory_embedding_outbox.processed_at IS '任务成功或最终失败时间。';
COMMENT ON COLUMN cs_memory_embedding_outbox.kafka_published_at IS '阶段 K：Polling Publisher 成功发送到 Kafka 的时间戳。NULL=未投递；非 NULL=已投递。与 outbox_status 正交（publish 阶段 vs consume 阶段）。';
COMMENT ON COLUMN cs_memory_embedding_outbox.created_at IS '任务创建时间。';
COMMENT ON COLUMN cs_memory_embedding_outbox.updated_at IS '任务更新时间。';
COMMENT ON COLUMN cs_memory_embedding_outbox.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_mem_embed_outbox_due
    ON cs_memory_embedding_outbox(tenant_id, outbox_status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_embed_outbox_event
    ON cs_memory_embedding_outbox(tenant_id, memory_event_id);
CREATE INDEX IF NOT EXISTS idx_cs_mem_embed_outbox_status_time
    ON cs_memory_embedding_outbox(tenant_id, outbox_status, updated_at);
-- 阶段 K：Polling Publisher 投递扫描专用索引。
-- 查询条件：WHERE tenant_id=? AND outbox_status='PENDING' AND kafka_published_at IS NULL
-- 这个复合索引让扫描走索引下推，不回表过滤。
CREATE INDEX IF NOT EXISTS idx_cs_mem_embed_outbox_publish
    ON cs_memory_embedding_outbox(tenant_id, outbox_status, kafka_published_at);

-- ------------------------------------------------------------
-- 2.W 客户长期记忆召回日志（阶段 E：可观测 + Eval 闭环）
--
-- 设计目标：记录每次 MemoryLoad 做了什么召回、召回了哪些事件、最终注入 prompt 几条。
-- 没有这张表，长期记忆只能证明“代码能跑”，无法证明“召回是否准确”，也无法做 Recall@K/Precision@K。
-- 这张表对齐 cs_knowledge_retrieval_log 的思想：RAG 有检索日志，Memory 也必须有召回日志。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_memory_recall_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id     BIGINT NOT NULL REFERENCES cs_customer(id),
    conversation_id BIGINT NOT NULL REFERENCES cs_conversation(id),
    -- 这里不直接加 REFERENCES cs_agent_run(id)：本表位于 Schema 的记忆域，cs_agent_run 在后面的 Agent 域才创建。
    -- 用逻辑关联避免全量建库时外键顺序失败；查询时仍按 agent_run_id 串联一次运行。
    agent_run_id    BIGINT,
    query_text      TEXT NOT NULL,
    top_k           INT NOT NULL,
    candidates_json JSONB NOT NULL DEFAULT '[]'::JSONB,
    adopted_count   INT NOT NULL DEFAULT 0,
    adopted_ids     BIGINT[],
    recall_ms       INT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_memory_recall_log IS '客户长期记忆召回日志表：记录 MemoryLoad 每次召回的 query、候选事件、采纳数量和耗时，用于排查与 Eval。';
COMMENT ON COLUMN cs_memory_recall_log.id IS '召回日志主键。';
COMMENT ON COLUMN cs_memory_recall_log.tenant_id IS '所属租户 ID（多租户隔离边界）。';
COMMENT ON COLUMN cs_memory_recall_log.customer_id IS '客户 ID，按客户分析记忆召回效果。';
COMMENT ON COLUMN cs_memory_recall_log.conversation_id IS '来源会话 ID，关联一次用户对话。';
COMMENT ON COLUMN cs_memory_recall_log.agent_run_id IS '来源 Agent Run ID；逻辑关联 cs_agent_run.id，用于把召回日志串回一次图执行。';
COMMENT ON COLUMN cs_memory_recall_log.query_text IS '本次 MemoryLoad 使用的查询文本，通常是用户本轮 messageText。';
COMMENT ON COLUMN cs_memory_recall_log.top_k IS '本次请求最终返回给 prompt 的 topK 上限。';
COMMENT ON COLUMN cs_memory_recall_log.candidates_json IS '召回结果 JSON：每条含 eventId/eventType/content/score/source/confidence/importance 等。';
COMMENT ON COLUMN cs_memory_recall_log.adopted_count IS '最终注入 prompt 的记忆条数；第一版等于 candidates_json 条数，后续 Token Budget 裁剪后可小于候选数。';
COMMENT ON COLUMN cs_memory_recall_log.adopted_ids IS '最终注入 prompt 的 memory_event_id 数组，便于离线 Eval 直接算 Recall@K。';
COMMENT ON COLUMN cs_memory_recall_log.recall_ms IS '召回耗时，单位毫秒，含向量召回、SQL 召回、合并排序与日志记录前的主流程耗时。';
COMMENT ON COLUMN cs_memory_recall_log.created_at IS '召回发生时间。';
COMMENT ON COLUMN cs_memory_recall_log.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_customer
    ON cs_memory_recall_log(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_conversation
    ON cs_memory_recall_log(tenant_id, conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_recall_tenant_run
    ON cs_memory_recall_log(tenant_id, agent_run_id, created_at);

-- ------------------------------------------------------------
-- 2.V 客户长期记忆治理审计（阶段 F：权限占位 + 操作审计）
--
-- 设计目标：所有记忆治理动作（查询/归档/删除/清 HIGH PII）都必须留下不可篡改审计流水。
-- 注意：这是应用层权限占位，不等于完整认证系统；完整登录态/RBAC 可在后续接 Spring Security。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cs_memory_governance_audit (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    action_type        VARCHAR(64) NOT NULL,
    action_status      VARCHAR(32) NOT NULL,
    target_type        VARCHAR(64) NOT NULL,
    target_customer_id BIGINT,
    operator_id        BIGINT,
    operator_role      VARCHAR(64),
    reason             TEXT,
    request_id         VARCHAR(128),
    request_json       JSONB NOT NULL DEFAULT '{}'::JSONB,
    affected_count     INT NOT NULL DEFAULT 0,
    error_message      TEXT,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);

COMMENT ON TABLE cs_memory_governance_audit IS '客户长期记忆治理审计表：记录查询、归档、物理删除、HIGH PII 清理等治理动作。';
COMMENT ON COLUMN cs_memory_governance_audit.id IS '治理审计主键。';
COMMENT ON COLUMN cs_memory_governance_audit.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_memory_governance_audit.action_type IS '治理动作类型：LIST、LIST_RECALL_LOG、LIST_AUDIT、ARCHIVE_OLD、DELETE_CUSTOMER、PURGE_HIGH_PII、RUN_GOVERNANCE、RESTORE、LIST_EMBEDDING_OUTBOX、RUN_EMBEDDING_OUTBOX、PUBLISH_EMBEDDING_OUTBOX（阶段K：手动触发 Polling Publisher）、REPLAY_EMBEDDING_DLT（阶段K：重投 DLT 失败消息）。';
COMMENT ON COLUMN cs_memory_governance_audit.action_status IS '动作状态：SUCCESS、FAILED、DENIED。';
COMMENT ON COLUMN cs_memory_governance_audit.target_type IS '治理目标类型：CUSTOMER、CONVERSATION、TENANT、AUDIT_LOG、EMBEDDING_OUTBOX、KAFKA_DLT（阶段K：Kafka 死信队列）。';
COMMENT ON COLUMN cs_memory_governance_audit.target_customer_id IS '目标客户 ID；租户级批处理时为空。';
COMMENT ON COLUMN cs_memory_governance_audit.operator_id IS '操作人 ID；当前阶段由请求参数传入，后续可接登录态。';
COMMENT ON COLUMN cs_memory_governance_audit.operator_role IS '操作人角色：ADMIN、SUPERVISOR、COMPLIANCE 等。';
COMMENT ON COLUMN cs_memory_governance_audit.reason IS '操作原因；破坏性动作必须填写。';
COMMENT ON COLUMN cs_memory_governance_audit.request_id IS '外部请求 ID，用于把前端/工单/合规流程与本次治理动作串起来。';
COMMENT ON COLUMN cs_memory_governance_audit.request_json IS '请求参数快照 JSON，保存 confirm、limit、targetId 等上下文。';
COMMENT ON COLUMN cs_memory_governance_audit.affected_count IS '影响条数，例如删除/归档/查询返回数量。';
COMMENT ON COLUMN cs_memory_governance_audit.error_message IS 'FAILED 或 DENIED 时的原因。';
COMMENT ON COLUMN cs_memory_governance_audit.created_at IS '审计发生时间。';
COMMENT ON COLUMN cs_memory_governance_audit.trace_id IS '链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_mem_gov_audit_tenant_time
    ON cs_memory_governance_audit(tenant_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_gov_audit_operator
    ON cs_memory_governance_audit(tenant_id, operator_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_mem_gov_audit_request
    ON cs_memory_governance_audit(tenant_id, request_id);
CREATE INDEX IF NOT EXISTS idx_cs_mem_gov_audit_action_status
    ON cs_memory_governance_audit(tenant_id, action_type, action_status, created_at);

-- ============================================================
-- 2.4 长期记忆评测域（阶段 I：finalScore + Eval Runner）
-- ============================================================
-- 这一组 3 张表是「记忆专属评测」，并行于 RAG 的 evaluation_*（postgresql-evaluation-schema.sql），
-- 不复用 RAG 表的原因：
--   1. evaluation_item.expected_chunk_ids 是 chunkId 语义，塞 eventId 会让代码自相矛盾；
--   2. 「手写版只增不删」原则——RAG eval 已上线，改动它有回归风险；
--   3. 记忆评测需要 customer_id / scenario 等 RAG 没有的字段。
--
-- 三张表的职责：
--   cs_memory_eval_dataset —— 评测数据集（一个数据集含多个条目）
--   cs_memory_eval_item    —— 评测条目（query + 期望命中的 memory_event_id 数组）
--   cs_memory_eval_run     —— 评测执行记录（整体指标 + 逐条明细，JSONB 持久化）

CREATE TABLE IF NOT EXISTS cs_memory_eval_dataset (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    name            VARCHAR(200) NOT NULL,                 -- 数据集名称
    description     TEXT,                                  -- 评测目的、覆盖范围
    source_type     VARCHAR(50) NOT NULL DEFAULT 'llm-generated',  -- manual / llm-generated / uploaded
    item_count      INT NOT NULL DEFAULT 0,                -- 条目数（冗余，避免 count）
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_memory_eval_dataset IS '客户长期记忆评测数据集表（阶段 I）';
COMMENT ON COLUMN cs_memory_eval_dataset.source_type IS 'manual=手写 / llm-generated=LLM 基于 seed 事件生成 / uploaded=JSON 上传';

CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_dataset_tenant
    ON cs_memory_eval_dataset(tenant_id, created_at DESC);

-- 评测条目：一条 query + 期望命中的 memory_event_id 集合（ground truth）。
-- expected_event_ids 用 BIGINT[]（对齐 cs_memory_recall_log.adopted_ids 的 TypeHandler 复用）。
CREATE TABLE IF NOT EXISTS cs_memory_eval_item (
    id                  BIGSERIAL PRIMARY KEY,
    dataset_id          BIGINT NOT NULL REFERENCES cs_memory_eval_dataset(id) ON DELETE CASCADE,
    tenant_id           BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id         BIGINT,                               -- 关联客户（可空：跨客户评测时为 NULL）
    query_text          TEXT NOT NULL,                        -- 评测用自然语言 query
    expected_event_ids  BIGINT[] NOT NULL DEFAULT '{}',       -- 期望命中的 memory_event_id 数组（基准）
    scenario            VARCHAR(64),                          -- 场景标签（order-query / return-check / ...）
    note                TEXT,                                 -- 备注（如"测试跨会话语义召回"）
    created_at          TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_memory_eval_item IS '客户长期记忆评测条目：query + 期望命中的事件 id';
COMMENT ON COLUMN cs_memory_eval_item.expected_event_ids IS '期望命中的 memory_event_id 数组，PG 原生 BIGINT[]';

CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_item_dataset
    ON cs_memory_eval_item(dataset_id);
CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_item_tenant_customer
    ON cs_memory_eval_item(tenant_id, customer_id);
-- GIN 索引支持数组包含查询（WHERE expected_event_ids && ARRAY[...]）
CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_item_expected
    ON cs_memory_eval_item USING gin(expected_event_ids);

-- 评测执行记录：一次 run = 对一个数据集跑一遍记忆召回，算出整体指标。
-- overall_metrics 形如 {"recallAt5":0.8,"precisionAt5":0.6,"mrr":0.75,"ndcgAt5":0.78,"hitRate":0.9}
-- item_details 形如 [{itemId, query, retrievedEventIds, expectedEventIds, hit, rankOfFirstHit, recall, mrr}, ...]
-- dimensions 形如 {"topK":5,"weights":{"semantic":0.45,"importance":0.25,"recency":0.15,"sourceTrust":0.15}}
CREATE TABLE IF NOT EXISTS cs_memory_eval_run (
    id              BIGSERIAL PRIMARY KEY,
    dataset_id      BIGINT NOT NULL REFERENCES cs_memory_eval_dataset(id) ON DELETE CASCADE,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    run_name        VARCHAR(200),                          -- 本次评测名称（如 "semantic-0.6 调参对比"）
    dimensions      JSONB NOT NULL,                        -- 跑了哪些维度（topK + 权重快照）
    top_k           INT NOT NULL DEFAULT 5,                -- 本次评测的 topK
    item_count      INT NOT NULL DEFAULT 0,                -- 条目数
    overall_metrics JSONB,                                 -- 整体指标 JSON
    item_details    JSONB,                                 -- 逐条明细 JSON 数组
    cost_ms         BIGINT,                                -- 本次评测总耗时
    status          VARCHAR(20) NOT NULL DEFAULT 'DONE',   -- RUNNING/DONE/FAILED
    error_message   TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE cs_memory_eval_run IS '客户长期记忆评测执行记录（阶段 I）';
COMMENT ON COLUMN cs_memory_eval_run.dimensions IS '评测维度快照 {"topK":5,"weights":{...}}';
COMMENT ON COLUMN cs_memory_eval_run.overall_metrics IS '整体指标 JSON {"recallAt5","precisionAt5","mrr","ndcgAt5","hitRate"}';
COMMENT ON COLUMN cs_memory_eval_run.item_details IS '逐条评测明细 JSON 数组';

CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_run_dataset
    ON cs_memory_eval_run(dataset_id);
CREATE INDEX IF NOT EXISTS idx_cs_mem_eval_run_tenant_time
    ON cs_memory_eval_run(tenant_id, created_at DESC);

-- ============================================================
-- 3. 工单域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_ticket (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_no             VARCHAR(64) NOT NULL,
    customer_id           BIGINT REFERENCES cs_customer(id),
    conversation_id       BIGINT REFERENCES cs_conversation(id),
    ticket_type           VARCHAR(64) NOT NULL,
    ticket_status         VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    priority              VARCHAR(32) NOT NULL DEFAULT 'NORMAL',
    risk_level            VARCHAR(32) NOT NULL DEFAULT 'NONE',
    sentiment             VARCHAR(32) NOT NULL DEFAULT 'NEUTRAL',
    assigned_queue_id     BIGINT REFERENCES cs_support_queue(id),
    assigned_agent_id     BIGINT REFERENCES cs_user(id),
    title                 VARCHAR(512) NOT NULL,
    description           TEXT,
    sla_due_at            TIMESTAMP,
    first_response_due_at TIMESTAMP,
    first_response_at     TIMESTAMP,
    escalated             BOOLEAN NOT NULL DEFAULT FALSE,
    escalated_at          TIMESTAMP,
    resolved_at           TIMESTAMP,
    closed_at             TIMESTAMP,
    metadata              JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at            TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by            BIGINT,
    updated_by            BIGINT,
    trace_id              VARCHAR(128),
    CONSTRAINT uk_cs_ticket_tenant_no UNIQUE (tenant_id, ticket_no)
);

COMMENT ON TABLE cs_ticket IS '工单主表：承接无法一次性自动解决或需要持续跟进的问题。';
COMMENT ON COLUMN cs_ticket.id IS '工单主键。';
COMMENT ON COLUMN cs_ticket.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket.ticket_no IS '租户内工单编号。';
COMMENT ON COLUMN cs_ticket.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_ticket.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_ticket.ticket_type IS '工单类型：REFUND、LOGISTICS、COMPLAINT、APPOINTMENT、CLAIM、TECH_SUPPORT、POLICY。';
COMMENT ON COLUMN cs_ticket.ticket_status IS '工单状态：OPEN、ASSIGNED、PENDING_CUSTOMER、PENDING_INTERNAL、RESOLVED、CLOSED、CANCELLED。';
COMMENT ON COLUMN cs_ticket.priority IS '优先级：LOW、NORMAL、HIGH、URGENT。';
COMMENT ON COLUMN cs_ticket.risk_level IS '风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_ticket.sentiment IS '用户情绪：POSITIVE、NEUTRAL、NEGATIVE、ANGRY。';
COMMENT ON COLUMN cs_ticket.assigned_queue_id IS '当前分配队列 ID。';
COMMENT ON COLUMN cs_ticket.assigned_agent_id IS '当前分配客服 ID。';
COMMENT ON COLUMN cs_ticket.title IS '工单标题。';
COMMENT ON COLUMN cs_ticket.description IS '工单问题描述。';
COMMENT ON COLUMN cs_ticket.sla_due_at IS '工单解决 SLA 截止时间。';
COMMENT ON COLUMN cs_ticket.first_response_due_at IS '首次响应 SLA 截止时间。';
COMMENT ON COLUMN cs_ticket.first_response_at IS '实际首次响应时间。';
COMMENT ON COLUMN cs_ticket.escalated IS '是否已升级。';
COMMENT ON COLUMN cs_ticket.escalated_at IS '升级时间。';
COMMENT ON COLUMN cs_ticket.resolved_at IS '解决时间。';
COMMENT ON COLUMN cs_ticket.closed_at IS '关闭时间。';
COMMENT ON COLUMN cs_ticket.metadata IS '工单扩展属性，例如行业业务编号、模型分类结果。';
COMMENT ON COLUMN cs_ticket.created_at IS '工单创建时间。';
COMMENT ON COLUMN cs_ticket.updated_at IS '工单最后更新时间。';
COMMENT ON COLUMN cs_ticket.created_by IS '创建工单的操作人 ID。';
COMMENT ON COLUMN cs_ticket.updated_by IS '最后更新工单的操作人 ID。';
COMMENT ON COLUMN cs_ticket.trace_id IS '工单链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_tenant_status_priority ON cs_ticket(tenant_id, ticket_status, priority);
CREATE INDEX IF NOT EXISTS idx_cs_ticket_tenant_queue_status ON cs_ticket(tenant_id, assigned_queue_id, ticket_status);
CREATE INDEX IF NOT EXISTS idx_cs_ticket_tenant_customer_time ON cs_ticket(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_ticket_tenant_risk_time ON cs_ticket(tenant_id, risk_level, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_ticket_tenant_sla ON cs_ticket(tenant_id, sla_due_at, ticket_status);

CREATE TABLE IF NOT EXISTS cs_ticket_message (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_id    BIGINT NOT NULL REFERENCES cs_ticket(id) ON DELETE CASCADE,
    message_id   BIGINT REFERENCES cs_message(id),
    sender_type  VARCHAR(32) NOT NULL,
    sender_id    BIGINT,
    visibility   VARCHAR(32) NOT NULL DEFAULT 'PUBLIC',
    content_text TEXT,
    content_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at   TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id     VARCHAR(128)
);

COMMENT ON TABLE cs_ticket_message IS '工单消息表：保存工单处理过程中的客户回复、客服回复、内部备注和系统通知。';
COMMENT ON COLUMN cs_ticket_message.id IS '工单消息主键。';
COMMENT ON COLUMN cs_ticket_message.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_message.ticket_id IS '工单 ID。';
COMMENT ON COLUMN cs_ticket_message.message_id IS '来源会话消息 ID，如果消息来自会话则填写。';
COMMENT ON COLUMN cs_ticket_message.sender_type IS '发送者类型：CUSTOMER、AGENT、AI、SYSTEM。';
COMMENT ON COLUMN cs_ticket_message.sender_id IS '发送者 ID。';
COMMENT ON COLUMN cs_ticket_message.visibility IS '可见性：PUBLIC=客户可见，INTERNAL=内部可见。';
COMMENT ON COLUMN cs_ticket_message.content_text IS '消息文本。';
COMMENT ON COLUMN cs_ticket_message.content_json IS '富内容 JSON。';
COMMENT ON COLUMN cs_ticket_message.created_at IS '消息创建时间。';
COMMENT ON COLUMN cs_ticket_message.trace_id IS '消息链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_message_tenant_ticket_time ON cs_ticket_message(tenant_id, ticket_id, created_at);

CREATE TABLE IF NOT EXISTS cs_ticket_event (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_id     BIGINT NOT NULL REFERENCES cs_ticket(id) ON DELETE CASCADE,
    event_type    VARCHAR(64) NOT NULL,
    from_status   VARCHAR(32),
    to_status     VARCHAR(32),
    operator_type VARCHAR(32) NOT NULL,
    operator_id   BIGINT,
    event_summary TEXT NOT NULL,
    event_payload JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id      VARCHAR(128)
);

COMMENT ON TABLE cs_ticket_event IS '工单事件流表：记录工单从创建到关闭的所有状态变化和关键动作。';
COMMENT ON COLUMN cs_ticket_event.id IS '事件主键。';
COMMENT ON COLUMN cs_ticket_event.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_event.ticket_id IS '工单 ID。';
COMMENT ON COLUMN cs_ticket_event.event_type IS '事件类型：CREATED、ASSIGNED、STATUS_CHANGED、COMMENTED、ACTION_LINKED、ESCALATED、RESOLVED、CLOSED。';
COMMENT ON COLUMN cs_ticket_event.from_status IS '状态变更前状态。';
COMMENT ON COLUMN cs_ticket_event.to_status IS '状态变更后状态。';
COMMENT ON COLUMN cs_ticket_event.operator_type IS '操作人类型：CUSTOMER、AI、AGENT、SUPERVISOR、SYSTEM。';
COMMENT ON COLUMN cs_ticket_event.operator_id IS '操作人 ID。';
COMMENT ON COLUMN cs_ticket_event.event_summary IS '事件摘要。';
COMMENT ON COLUMN cs_ticket_event.event_payload IS '事件 JSON 快照。';
COMMENT ON COLUMN cs_ticket_event.created_at IS '事件发生时间。';
COMMENT ON COLUMN cs_ticket_event.trace_id IS '事件链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_event_tenant_ticket_time ON cs_ticket_event(tenant_id, ticket_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_ticket_event_tenant_type_time ON cs_ticket_event(tenant_id, event_type, created_at);

CREATE TABLE IF NOT EXISTS cs_ticket_assignment (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_id         BIGINT NOT NULL REFERENCES cs_ticket(id) ON DELETE CASCADE,
    from_queue_id     BIGINT REFERENCES cs_support_queue(id),
    to_queue_id       BIGINT REFERENCES cs_support_queue(id),
    from_agent_id     BIGINT REFERENCES cs_user(id),
    to_agent_id       BIGINT REFERENCES cs_user(id),
    assignment_type   VARCHAR(32) NOT NULL,
    assignment_reason TEXT,
    assigned_by       BIGINT,
    assigned_at       TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128)
);

COMMENT ON TABLE cs_ticket_assignment IS '工单分配记录表：记录工单每次被自动分流、手动分配、转派、升级的过程。';
COMMENT ON COLUMN cs_ticket_assignment.id IS '分配记录主键。';
COMMENT ON COLUMN cs_ticket_assignment.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_assignment.ticket_id IS '工单 ID。';
COMMENT ON COLUMN cs_ticket_assignment.from_queue_id IS '原队列 ID。';
COMMENT ON COLUMN cs_ticket_assignment.to_queue_id IS '目标队列 ID。';
COMMENT ON COLUMN cs_ticket_assignment.from_agent_id IS '原客服 ID。';
COMMENT ON COLUMN cs_ticket_assignment.to_agent_id IS '目标客服 ID。';
COMMENT ON COLUMN cs_ticket_assignment.assignment_type IS '分配类型：AUTO_ROUTED、MANUAL_ASSIGN、ESCALATION、TRANSFER。';
COMMENT ON COLUMN cs_ticket_assignment.assignment_reason IS '分配原因。';
COMMENT ON COLUMN cs_ticket_assignment.assigned_by IS '执行分配的操作人 ID。';
COMMENT ON COLUMN cs_ticket_assignment.assigned_at IS '分配时间。';
COMMENT ON COLUMN cs_ticket_assignment.trace_id IS '分配链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_assignment_tenant_ticket ON cs_ticket_assignment(tenant_id, ticket_id, assigned_at);

CREATE TABLE IF NOT EXISTS cs_ticket_sla (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_id      BIGINT NOT NULL REFERENCES cs_ticket(id) ON DELETE CASCADE,
    sla_type       VARCHAR(32) NOT NULL,
    sla_status     VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    due_at         TIMESTAMP NOT NULL,
    met_at         TIMESTAMP,
    breached_at    TIMESTAMP,
    breach_minutes INT,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128)
);

COMMENT ON TABLE cs_ticket_sla IS '工单 SLA 表：记录首响、解决、升级等 SLA 是否达成或超时。';
COMMENT ON COLUMN cs_ticket_sla.id IS 'SLA 记录主键。';
COMMENT ON COLUMN cs_ticket_sla.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_sla.ticket_id IS '工单 ID。';
COMMENT ON COLUMN cs_ticket_sla.sla_type IS 'SLA 类型：FIRST_RESPONSE、RESOLUTION、ESCALATION。';
COMMENT ON COLUMN cs_ticket_sla.sla_status IS 'SLA 状态：RUNNING、MET、BREACHED、CANCELLED。';
COMMENT ON COLUMN cs_ticket_sla.due_at IS 'SLA 截止时间。';
COMMENT ON COLUMN cs_ticket_sla.met_at IS 'SLA 达成时间。';
COMMENT ON COLUMN cs_ticket_sla.breached_at IS 'SLA 超时时间。';
COMMENT ON COLUMN cs_ticket_sla.breach_minutes IS '超时分钟数。';
COMMENT ON COLUMN cs_ticket_sla.created_at IS 'SLA 记录创建时间。';
COMMENT ON COLUMN cs_ticket_sla.updated_at IS 'SLA 记录最后更新时间。';
COMMENT ON COLUMN cs_ticket_sla.trace_id IS 'SLA 链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_sla_tenant_status_due ON cs_ticket_sla(tenant_id, sla_status, due_at);

-- ============================================================
-- 4. Agent 运行与业务动作域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_agent_run (
    id                     BIGSERIAL PRIMARY KEY,
    tenant_id              BIGINT NOT NULL REFERENCES cs_tenant(id),
    run_no                 VARCHAR(64) NOT NULL,
    conversation_id        BIGINT REFERENCES cs_conversation(id),
    ticket_id              BIGINT REFERENCES cs_ticket(id),
    run_type               VARCHAR(32) NOT NULL,
    run_status             VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    stop_reason            VARCHAR(64),
    input_summary          TEXT,
    output_summary         TEXT,
    messages_snapshot      JSONB,
    workflow_checkpoint_id VARCHAR(128),
    error_message          TEXT,
    started_at             TIMESTAMP NOT NULL DEFAULT NOW(),
    finished_at            TIMESTAMP,
    created_at             TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id               VARCHAR(128),
    CONSTRAINT uk_cs_agent_run_tenant_no UNIQUE (tenant_id, run_no)
);

COMMENT ON TABLE cs_agent_run IS '产品化 Agent 运行主账：关联会话、工单、业务动作和 trace。';
COMMENT ON COLUMN cs_agent_run.id IS 'Agent Run 主键。';
COMMENT ON COLUMN cs_agent_run.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_agent_run.run_no IS '租户内运行编号。';
COMMENT ON COLUMN cs_agent_run.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_agent_run.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_agent_run.run_type IS '运行类型：CHAT、WORKFLOW、COPILOT、QUALITY_CHECK、PROACTIVE。';
COMMENT ON COLUMN cs_agent_run.run_status IS '运行状态：RUNNING、BLOCKED、DONE、FAILED、CANCELLED。';
COMMENT ON COLUMN cs_agent_run.stop_reason IS '停止原因：FINAL_ANSWER、TOOL_ERROR、HUMAN_APPROVAL、MAX_ITERATIONS、POLICY_BLOCK。';
COMMENT ON COLUMN cs_agent_run.input_summary IS '输入摘要。';
COMMENT ON COLUMN cs_agent_run.output_summary IS '输出摘要。';
COMMENT ON COLUMN cs_agent_run.messages_snapshot IS '消息快照，用于恢复和审计。';
COMMENT ON COLUMN cs_agent_run.workflow_checkpoint_id IS '工作流 checkpoint 标识。';
COMMENT ON COLUMN cs_agent_run.error_message IS '失败原因。';
COMMENT ON COLUMN cs_agent_run.started_at IS '运行开始时间。';
COMMENT ON COLUMN cs_agent_run.finished_at IS '运行结束时间。';
COMMENT ON COLUMN cs_agent_run.created_at IS '记录创建时间。';
COMMENT ON COLUMN cs_agent_run.updated_at IS '记录最后更新时间。';
COMMENT ON COLUMN cs_agent_run.trace_id IS '运行链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_agent_run_tenant_status ON cs_agent_run(tenant_id, run_status, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_agent_run_tenant_conversation ON cs_agent_run(tenant_id, conversation_id, created_at);

CREATE TABLE IF NOT EXISTS cs_agent_step (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    agent_run_id   BIGINT NOT NULL REFERENCES cs_agent_run(id) ON DELETE CASCADE,
    step_no        INT NOT NULL,
    step_type      VARCHAR(32) NOT NULL,
    tool_name      VARCHAR(128),
    tool_call_id   VARCHAR(128),
    input_json     JSONB,
    output_json    JSONB,
    step_status    VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    latency_ms     INT,
    error_message  TEXT,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_agent_step_run_no UNIQUE (tenant_id, agent_run_id, step_no)
);

COMMENT ON TABLE cs_agent_step IS 'Agent 步骤明细表：记录一次 run 中的 thought、tool_call、observation、final answer 等步骤。';
COMMENT ON COLUMN cs_agent_step.id IS '步骤主键。';
COMMENT ON COLUMN cs_agent_step.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_agent_step.agent_run_id IS 'Agent Run ID。';
COMMENT ON COLUMN cs_agent_step.step_no IS '步骤序号，从 1 开始。';
COMMENT ON COLUMN cs_agent_step.step_type IS '步骤类型：THOUGHT、TOOL_CALL、TOOL_RESULT、FINAL、ERROR。';
COMMENT ON COLUMN cs_agent_step.tool_name IS '工具名称。';
COMMENT ON COLUMN cs_agent_step.tool_call_id IS '模型返回的 tool_call_id。';
COMMENT ON COLUMN cs_agent_step.input_json IS '步骤输入 JSON。';
COMMENT ON COLUMN cs_agent_step.output_json IS '步骤输出 JSON。';
COMMENT ON COLUMN cs_agent_step.step_status IS '步骤状态：RUNNING、SUCCEEDED、FAILED、BLOCKED。';
COMMENT ON COLUMN cs_agent_step.latency_ms IS '步骤耗时，单位毫秒。';
COMMENT ON COLUMN cs_agent_step.error_message IS '步骤失败原因。';
COMMENT ON COLUMN cs_agent_step.created_at IS '步骤创建时间。';
COMMENT ON COLUMN cs_agent_step.trace_id IS '步骤链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_agent_step_tenant_run ON cs_agent_step(tenant_id, agent_run_id, step_no);

CREATE TABLE IF NOT EXISTS cs_business_action (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    action_no         VARCHAR(64) NOT NULL,
    conversation_id   BIGINT REFERENCES cs_conversation(id),
    ticket_id         BIGINT REFERENCES cs_ticket(id),
    agent_run_id      BIGINT REFERENCES cs_agent_run(id),
    action_type       VARCHAR(64) NOT NULL,
    action_status     VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    risk_level        VARCHAR(32) NOT NULL DEFAULT 'NONE',
    requires_approval BOOLEAN NOT NULL DEFAULT FALSE,
    request_payload   JSONB NOT NULL DEFAULT '{}'::JSONB,
    response_payload  JSONB,
    error_message     TEXT,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by        BIGINT,
    updated_by        BIGINT,
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_business_action_tenant_no UNIQUE (tenant_id, action_no)
);

COMMENT ON TABLE cs_business_action IS '业务动作主表：记录退款、发票补开、发券、预约、理赔提交、通知发送等动作。';
COMMENT ON COLUMN cs_business_action.id IS '业务动作主键。';
COMMENT ON COLUMN cs_business_action.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_business_action.action_no IS '租户内业务动作编号。';
COMMENT ON COLUMN cs_business_action.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_business_action.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_business_action.agent_run_id IS '触发动作的 Agent Run ID。';
COMMENT ON COLUMN cs_business_action.action_type IS '动作类型：REFUND、RETURN_REQUEST、COUPON_ISSUE、APPOINTMENT_CANCEL、CLAIM_SUBMIT、NOTIFICATION_SEND。';
COMMENT ON COLUMN cs_business_action.action_status IS '动作状态：DRAFT、PENDING_APPROVAL、APPROVED、EXECUTING、SUCCEEDED、FAILED、REJECTED、CANCELLED。';
COMMENT ON COLUMN cs_business_action.risk_level IS '动作风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_business_action.requires_approval IS '是否需要人工审批。';
COMMENT ON COLUMN cs_business_action.request_payload IS '动作请求快照。';
COMMENT ON COLUMN cs_business_action.response_payload IS '动作响应快照。';
COMMENT ON COLUMN cs_business_action.error_message IS '动作失败原因。';
COMMENT ON COLUMN cs_business_action.created_at IS '动作创建时间。';
COMMENT ON COLUMN cs_business_action.updated_at IS '动作最后更新时间。';
COMMENT ON COLUMN cs_business_action.created_by IS '创建动作的操作人 ID。';
COMMENT ON COLUMN cs_business_action.updated_by IS '最后更新动作的操作人 ID。';
COMMENT ON COLUMN cs_business_action.trace_id IS '动作链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_action_tenant_status ON cs_business_action(tenant_id, action_status, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_action_tenant_ticket ON cs_business_action(tenant_id, ticket_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_action_tenant_risk ON cs_business_action(tenant_id, risk_level, created_at);

CREATE TABLE IF NOT EXISTS cs_pending_action (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    business_action_id BIGINT NOT NULL REFERENCES cs_business_action(id) ON DELETE CASCADE,
    agent_run_id       BIGINT REFERENCES cs_agent_run(id),
    approval_status    VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    approval_reason    TEXT NOT NULL,
    requested_by       BIGINT,
    approved_by        BIGINT,
    approved_at        TIMESTAMP,
    expires_at         TIMESTAMP,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);

COMMENT ON TABLE cs_pending_action IS '待审批动作表：承接 Human-in-the-loop，高风险业务动作必须先进入该表等待人工确认。';
COMMENT ON COLUMN cs_pending_action.id IS '待审批主键。';
COMMENT ON COLUMN cs_pending_action.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_pending_action.business_action_id IS '关联业务动作 ID。';
COMMENT ON COLUMN cs_pending_action.agent_run_id IS '触发审批的 Agent Run ID。';
COMMENT ON COLUMN cs_pending_action.approval_status IS '审批状态：PENDING、APPROVED、REJECTED、EXPIRED、CANCELLED。';
COMMENT ON COLUMN cs_pending_action.approval_reason IS '需要审批的原因。';
COMMENT ON COLUMN cs_pending_action.requested_by IS '审批发起人 ID。';
COMMENT ON COLUMN cs_pending_action.approved_by IS '审批人 ID。';
COMMENT ON COLUMN cs_pending_action.approved_at IS '审批时间。';
COMMENT ON COLUMN cs_pending_action.expires_at IS '审批过期时间。';
COMMENT ON COLUMN cs_pending_action.created_at IS '审批记录创建时间。';
COMMENT ON COLUMN cs_pending_action.updated_at IS '审批记录最后更新时间。';
COMMENT ON COLUMN cs_pending_action.trace_id IS '审批链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_pending_tenant_status ON cs_pending_action(tenant_id, approval_status, created_at);

CREATE TABLE IF NOT EXISTS cs_tool_call_log (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    agent_run_id       BIGINT REFERENCES cs_agent_run(id),
    business_action_id BIGINT REFERENCES cs_business_action(id),
    tool_name          VARCHAR(128) NOT NULL,
    tool_type          VARCHAR(32) NOT NULL,
    risk_level         VARCHAR(32) NOT NULL DEFAULT 'NONE',
    request_json       JSONB,
    response_json      JSONB,
    tool_status        VARCHAR(32) NOT NULL,
    latency_ms         INT,
    error_message      TEXT,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);

COMMENT ON TABLE cs_tool_call_log IS '工具调用日志表：记录 Agent 或 Workflow 调用内部/外部工具的审计信息。';
COMMENT ON COLUMN cs_tool_call_log.id IS '工具调用主键。';
COMMENT ON COLUMN cs_tool_call_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_tool_call_log.agent_run_id IS 'Agent Run ID。';
COMMENT ON COLUMN cs_tool_call_log.business_action_id IS '关联业务动作 ID。';
COMMENT ON COLUMN cs_tool_call_log.tool_name IS '工具名称。';
COMMENT ON COLUMN cs_tool_call_log.tool_type IS '工具类型：QUERY、ACTION、MCP、INTERNAL。';
COMMENT ON COLUMN cs_tool_call_log.risk_level IS '工具风险等级：NONE、LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_tool_call_log.request_json IS '工具请求 JSON。';
COMMENT ON COLUMN cs_tool_call_log.response_json IS '工具响应 JSON。';
COMMENT ON COLUMN cs_tool_call_log.tool_status IS '工具状态：SUCCEEDED、FAILED、BLOCKED、TIMEOUT。';
COMMENT ON COLUMN cs_tool_call_log.latency_ms IS '工具调用耗时，单位毫秒。';
COMMENT ON COLUMN cs_tool_call_log.error_message IS '工具失败原因。';
COMMENT ON COLUMN cs_tool_call_log.created_at IS '工具调用时间。';
COMMENT ON COLUMN cs_tool_call_log.trace_id IS '工具调用链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_tool_tenant_run ON cs_tool_call_log(tenant_id, agent_run_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_tool_tenant_name_status ON cs_tool_call_log(tenant_id, tool_name, tool_status);

CREATE TABLE IF NOT EXISTS cs_action_audit (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    business_action_id BIGINT NOT NULL REFERENCES cs_business_action(id) ON DELETE CASCADE,
    audit_type         VARCHAR(64) NOT NULL,
    operator_type      VARCHAR(32) NOT NULL,
    operator_id        BIGINT,
    audit_summary      TEXT NOT NULL,
    audit_payload      JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);

COMMENT ON TABLE cs_action_audit IS '业务动作审计表：记录业务动作从创建、审批、执行到失败/成功的全过程。';
COMMENT ON COLUMN cs_action_audit.id IS '审计主键。';
COMMENT ON COLUMN cs_action_audit.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_action_audit.business_action_id IS '业务动作 ID。';
COMMENT ON COLUMN cs_action_audit.audit_type IS '审计类型：CREATED、APPROVAL_REQUESTED、APPROVED、REJECTED、EXECUTED、FAILED、CANCELLED。';
COMMENT ON COLUMN cs_action_audit.operator_type IS '操作人类型：AI、AGENT、SUPERVISOR、SYSTEM。';
COMMENT ON COLUMN cs_action_audit.operator_id IS '操作人 ID。';
COMMENT ON COLUMN cs_action_audit.audit_summary IS '审计摘要。';
COMMENT ON COLUMN cs_action_audit.audit_payload IS '审计 JSON 快照。';
COMMENT ON COLUMN cs_action_audit.created_at IS '审计时间。';
COMMENT ON COLUMN cs_action_audit.trace_id IS '审计链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_action_audit_tenant_action ON cs_action_audit(tenant_id, business_action_id, created_at);

-- ============================================================
-- 5. 知识库与 RAG 域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_knowledge_space (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    space_code     VARCHAR(64) NOT NULL,
    space_name     VARCHAR(256) NOT NULL,
    space_type     VARCHAR(64) NOT NULL,
    space_status   VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    default_locale VARCHAR(32) NOT NULL DEFAULT 'zh-CN',
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by     BIGINT,
    updated_by     BIGINT,
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_knowledge_space_tenant_code UNIQUE (tenant_id, space_code)
);

COMMENT ON TABLE cs_knowledge_space IS '知识库空间表：例如售后政策库、政务政策库、产品文档库、保险理赔库。';
COMMENT ON COLUMN cs_knowledge_space.id IS '知识库空间主键。';
COMMENT ON COLUMN cs_knowledge_space.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_space.space_code IS '租户内知识库编码。';
COMMENT ON COLUMN cs_knowledge_space.space_name IS '知识库名称。';
COMMENT ON COLUMN cs_knowledge_space.space_type IS '知识库类型：FAQ、POLICY、PRODUCT_DOC、API_DOC、TROUBLESHOOTING。';
COMMENT ON COLUMN cs_knowledge_space.space_status IS '知识库状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_knowledge_space.default_locale IS '默认语言，例如 zh-CN。';
COMMENT ON COLUMN cs_knowledge_space.metadata IS '知识库扩展配置，例如召回策略、默认阈值、标签。';
COMMENT ON COLUMN cs_knowledge_space.created_at IS '知识库创建时间。';
COMMENT ON COLUMN cs_knowledge_space.updated_at IS '知识库最后更新时间。';
COMMENT ON COLUMN cs_knowledge_space.created_by IS '创建人 ID。';
COMMENT ON COLUMN cs_knowledge_space.updated_by IS '最后更新人 ID。';
COMMENT ON COLUMN cs_knowledge_space.trace_id IS '知识库链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_knowledge_document (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    knowledge_space_id BIGINT NOT NULL REFERENCES cs_knowledge_space(id),
    document_key       VARCHAR(128) NOT NULL,
    title              VARCHAR(512) NOT NULL,
    source_type        VARCHAR(64) NOT NULL,
    source_uri         TEXT NOT NULL,
    active_version_id  BIGINT,
    document_status    VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    metadata           JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by         BIGINT,
    updated_by         BIGINT,
    trace_id           VARCHAR(128),
    CONSTRAINT uk_cs_knowledge_document_key UNIQUE (tenant_id, knowledge_space_id, document_key)
);

COMMENT ON TABLE cs_knowledge_document IS '知识库文档主表：记录 PDF、Word、Markdown、OCR JSON、网页等文档级信息。';
COMMENT ON COLUMN cs_knowledge_document.id IS '文档主键。';
COMMENT ON COLUMN cs_knowledge_document.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_document.knowledge_space_id IS '知识库空间 ID。';
COMMENT ON COLUMN cs_knowledge_document.document_key IS '租户知识库内文档业务键。';
COMMENT ON COLUMN cs_knowledge_document.title IS '文档标题。';
COMMENT ON COLUMN cs_knowledge_document.source_type IS '来源类型：PDF、WORD、MARKDOWN、OCR_JSON、HTML、API_DOC。';
COMMENT ON COLUMN cs_knowledge_document.source_uri IS '源文件地址，可以是本地路径、对象存储 URL 或外部文档地址。';
COMMENT ON COLUMN cs_knowledge_document.active_version_id IS '当前生效版本 ID；为避免循环外键，此字段不强制 FK。';
COMMENT ON COLUMN cs_knowledge_document.document_status IS '文档状态：DRAFT、PROCESSING、ACTIVE、DISABLED、FAILED。';
COMMENT ON COLUMN cs_knowledge_document.metadata IS '文档扩展元数据，例如作者、部门、标签、有效期。';
COMMENT ON COLUMN cs_knowledge_document.created_at IS '文档创建时间。';
COMMENT ON COLUMN cs_knowledge_document.updated_at IS '文档最后更新时间。';
COMMENT ON COLUMN cs_knowledge_document.created_by IS '创建文档的操作人 ID。';
COMMENT ON COLUMN cs_knowledge_document.updated_by IS '最后更新文档的操作人 ID。';
COMMENT ON COLUMN cs_knowledge_document.trace_id IS '文档链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_doc_tenant_space_status ON cs_knowledge_document(tenant_id, knowledge_space_id, document_status);

CREATE TABLE IF NOT EXISTS cs_knowledge_document_version (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL REFERENCES cs_tenant(id),
    document_id         BIGINT NOT NULL REFERENCES cs_knowledge_document(id) ON DELETE CASCADE,
    version_no          INT NOT NULL,
    source_hash         VARCHAR(128) NOT NULL,
    parser_name         VARCHAR(128) NOT NULL,
    parser_version      VARCHAR(64) NOT NULL,
    version_status      VARCHAR(32) NOT NULL DEFAULT 'STAGING',
    chunk_count         INT NOT NULL DEFAULT 0,
    embedding_count     INT NOT NULL DEFAULT 0,
    activated_at        TIMESTAMP,
    error_message       TEXT,
    created_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id            VARCHAR(128),
    CONSTRAINT uk_cs_doc_version UNIQUE (tenant_id, document_id, version_no)
);

COMMENT ON TABLE cs_knowledge_document_version IS '知识库文档版本表：支持文档更新、增量 diff、staging -> active 和失败回滚。';
COMMENT ON COLUMN cs_knowledge_document_version.id IS '版本主键。';
COMMENT ON COLUMN cs_knowledge_document_version.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_document_version.document_id IS '文档 ID。';
COMMENT ON COLUMN cs_knowledge_document_version.version_no IS '文档版本号，从 1 递增。';
COMMENT ON COLUMN cs_knowledge_document_version.source_hash IS '源文件 SHA-256 等内容哈希，用于判断文档是否变化。';
COMMENT ON COLUMN cs_knowledge_document_version.parser_name IS '解析器名称，例如 Tika、PaddleOCR-VL。';
COMMENT ON COLUMN cs_knowledge_document_version.parser_version IS '解析器版本。';
COMMENT ON COLUMN cs_knowledge_document_version.version_status IS '版本状态：STAGING、ACTIVE、FAILED、ARCHIVED。';
COMMENT ON COLUMN cs_knowledge_document_version.chunk_count IS '该版本 chunk 数量。';
COMMENT ON COLUMN cs_knowledge_document_version.embedding_count IS '该版本成功生成的 embedding 数量。';
COMMENT ON COLUMN cs_knowledge_document_version.activated_at IS '版本激活时间。';
COMMENT ON COLUMN cs_knowledge_document_version.error_message IS '解析或入库失败原因。';
COMMENT ON COLUMN cs_knowledge_document_version.created_at IS '版本创建时间。';
COMMENT ON COLUMN cs_knowledge_document_version.updated_at IS '版本最后更新时间。';
COMMENT ON COLUMN cs_knowledge_document_version.trace_id IS '版本处理链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_doc_version_tenant_status ON cs_knowledge_document_version(tenant_id, document_id, version_status);

CREATE TABLE IF NOT EXISTS cs_knowledge_chunk (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL REFERENCES cs_tenant(id),
    document_id         BIGINT NOT NULL REFERENCES cs_knowledge_document(id) ON DELETE CASCADE,
    document_version_id BIGINT NOT NULL REFERENCES cs_knowledge_document_version(id) ON DELETE CASCADE,
    stable_chunk_key    VARCHAR(256) NOT NULL,
    chunk_type          VARCHAR(64) NOT NULL,
    section_no          VARCHAR(64),
    section_title       VARCHAR(512),
    section_path        TEXT,
    page_start          INT,
    page_end            INT,
    content_text        TEXT NOT NULL,
    content_raw         JSONB,
    content_hash        VARCHAR(128) NOT NULL,
    chunk_status        VARCHAR(32) NOT NULL DEFAULT 'STAGING',
    metadata            JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id            VARCHAR(128),
    CONSTRAINT uk_cs_chunk_stable_key UNIQUE (tenant_id, document_version_id, stable_chunk_key)
);

COMMENT ON TABLE cs_knowledge_chunk IS '知识库 chunk 主表：保存可检索知识单元。';
COMMENT ON COLUMN cs_knowledge_chunk.id IS 'chunk 主键。';
COMMENT ON COLUMN cs_knowledge_chunk.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_chunk.document_id IS '文档 ID。';
COMMENT ON COLUMN cs_knowledge_chunk.document_version_id IS '文档版本 ID。';
COMMENT ON COLUMN cs_knowledge_chunk.stable_chunk_key IS '稳定 chunk key，不包含 content_hash，用于版本间 diff。';
COMMENT ON COLUMN cs_knowledge_chunk.chunk_type IS 'chunk 类型：section_text、table_schema、interface_spec、faq、policy_clause、troubleshooting_step 等。';
COMMENT ON COLUMN cs_knowledge_chunk.section_no IS '章节编号。';
COMMENT ON COLUMN cs_knowledge_chunk.section_title IS '章节标题。';
COMMENT ON COLUMN cs_knowledge_chunk.section_path IS '完整章节路径。';
COMMENT ON COLUMN cs_knowledge_chunk.page_start IS '来源起始页。';
COMMENT ON COLUMN cs_knowledge_chunk.page_end IS '来源结束页。';
COMMENT ON COLUMN cs_knowledge_chunk.content_text IS '给 embedding 和模型上下文使用的规范化文本。';
COMMENT ON COLUMN cs_knowledge_chunk.content_raw IS '原始结构化内容，例如 OCR block、HTML table、字段 JSON。';
COMMENT ON COLUMN cs_knowledge_chunk.content_hash IS 'chunk 内容哈希，用于判断内容是否变化。';
COMMENT ON COLUMN cs_knowledge_chunk.chunk_status IS 'chunk 状态：STAGING、ACTIVE、DISABLED、DELETED。';
COMMENT ON COLUMN cs_knowledge_chunk.metadata IS 'chunk 扩展元数据，例如标签、bbox、字段范围、权限标记。';
COMMENT ON COLUMN cs_knowledge_chunk.created_at IS 'chunk 创建时间。';
COMMENT ON COLUMN cs_knowledge_chunk.updated_at IS 'chunk 最后更新时间。';
COMMENT ON COLUMN cs_knowledge_chunk.trace_id IS 'chunk 处理链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_chunk_tenant_doc_status ON cs_knowledge_chunk(tenant_id, document_id, chunk_status);
CREATE INDEX IF NOT EXISTS idx_cs_chunk_tenant_type ON cs_knowledge_chunk(tenant_id, chunk_type);
CREATE INDEX IF NOT EXISTS idx_cs_chunk_tenant_section ON cs_knowledge_chunk(tenant_id, section_no);

CREATE TABLE IF NOT EXISTS cs_knowledge_chunk_embedding (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    chunk_id        BIGINT NOT NULL REFERENCES cs_knowledge_chunk(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    embedding_dim   INT NOT NULL,
    embedding       halfvec(4000) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_chunk_embedding UNIQUE (tenant_id, chunk_id, embedding_model)
);

COMMENT ON TABLE cs_knowledge_chunk_embedding IS '知识库 chunk 向量表：保存每个 chunk 在指定 embedding 模型下的向量表示。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.id IS '向量记录主键。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.chunk_id IS 'chunk ID。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.embedding_model IS 'embedding 模型名称，同一 chunk 可保存多个模型版本。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.embedding_dim IS '向量维度，当前 halfvec 字段按 4000 维设计。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.embedding IS 'chunk 向量，使用 halfvec(4000)，默认按 cosine distance 检索。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.created_at IS '向量生成时间。';
COMMENT ON COLUMN cs_knowledge_chunk_embedding.trace_id IS '向量生成链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_chunk_embedding_model ON cs_knowledge_chunk_embedding(tenant_id, embedding_model);
CREATE INDEX IF NOT EXISTS idx_cs_chunk_embedding_hnsw
    ON cs_knowledge_chunk_embedding
    USING hnsw (embedding halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64);

CREATE TABLE IF NOT EXISTS cs_knowledge_retrieval_log (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL REFERENCES cs_tenant(id),
    query_id            VARCHAR(128) NOT NULL,
    conversation_id     BIGINT REFERENCES cs_conversation(id),
    message_id          BIGINT REFERENCES cs_message(id),
    knowledge_space_id  BIGINT REFERENCES cs_knowledge_space(id),
    user_query          TEXT NOT NULL,
    rewritten_query     TEXT,
    retrieval_strategy  VARCHAR(64) NOT NULL,
    filter_json         JSONB NOT NULL DEFAULT '{}'::JSONB,
    top_k               INT NOT NULL,
    result_chunk_ids    JSONB NOT NULL,
    trace_json          JSONB NOT NULL DEFAULT '{}'::JSONB,
    latency_ms          INT NOT NULL,
    hit_status          VARCHAR(32) NOT NULL,
    created_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id            VARCHAR(128),
    CONSTRAINT uk_cs_retrieval_query UNIQUE (tenant_id, query_id)
);

COMMENT ON TABLE cs_knowledge_retrieval_log IS 'RAG 检索日志表：记录每次检索的 query、过滤条件、策略、结果和耗时，用于评估和排查召回问题。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.id IS '检索日志主键。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.query_id IS '一次检索请求 ID。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.message_id IS '来源消息 ID。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.knowledge_space_id IS '知识库空间 ID。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.user_query IS '用户原始问题。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.rewritten_query IS '改写后的检索问题。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.retrieval_strategy IS '检索策略：VECTOR、KEYWORD、HYBRID、HYBRID_RERANK。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.filter_json IS '检索过滤条件，例如 doc、chunk_type、权限、行业标签。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.top_k IS '请求返回的 topK 数量。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.result_chunk_ids IS '召回结果 chunk ID 列表，按排序保存。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.trace_json IS 'RAG 检索链路 trace，保存 vectorCandidates、keywordCandidates、rrfCandidates、rerankCandidates、各阶段耗时和降级原因。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.latency_ms IS '检索耗时，单位毫秒。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.hit_status IS '命中状态：HIT、LOW_CONFIDENCE、NO_HIT。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.created_at IS '检索发生时间。';
COMMENT ON COLUMN cs_knowledge_retrieval_log.trace_id IS '检索链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retrieval_tenant_time ON cs_knowledge_retrieval_log(tenant_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_retrieval_tenant_space ON cs_knowledge_retrieval_log(tenant_id, knowledge_space_id, created_at);

CREATE TABLE IF NOT EXISTS cs_message_citation (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL REFERENCES cs_tenant(id),
    message_id          BIGINT NOT NULL REFERENCES cs_message(id) ON DELETE CASCADE,
    knowledge_space_id  BIGINT REFERENCES cs_knowledge_space(id),
    document_id         BIGINT REFERENCES cs_knowledge_document(id),
    document_version_id BIGINT REFERENCES cs_knowledge_document_version(id),
    chunk_id            BIGINT REFERENCES cs_knowledge_chunk(id),
    page_start          INT,
    page_end            INT,
    score               DOUBLE PRECISION,
    citation_text       TEXT,
    retrieval_query_id  VARCHAR(128),
    created_at          TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id            VARCHAR(128)
);

COMMENT ON TABLE cs_message_citation IS 'AI 回复引用来源表：记录答案来自哪份知识库文档、哪个 chunk、哪一页。';
COMMENT ON COLUMN cs_message_citation.id IS '引用主键。';
COMMENT ON COLUMN cs_message_citation.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_message_citation.message_id IS 'AI 消息 ID。';
COMMENT ON COLUMN cs_message_citation.knowledge_space_id IS '知识库空间 ID。';
COMMENT ON COLUMN cs_message_citation.document_id IS '文档 ID。';
COMMENT ON COLUMN cs_message_citation.document_version_id IS '文档版本 ID。';
COMMENT ON COLUMN cs_message_citation.chunk_id IS 'chunk ID。';
COMMENT ON COLUMN cs_message_citation.page_start IS '引用来源起始页。';
COMMENT ON COLUMN cs_message_citation.page_end IS '引用来源结束页。';
COMMENT ON COLUMN cs_message_citation.score IS '召回相似度或综合得分。';
COMMENT ON COLUMN cs_message_citation.citation_text IS '引用片段。';
COMMENT ON COLUMN cs_message_citation.retrieval_query_id IS '关联检索日志 query_id。';
COMMENT ON COLUMN cs_message_citation.created_at IS '引用记录创建时间。';
COMMENT ON COLUMN cs_message_citation.trace_id IS '引用链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_citation_tenant_message ON cs_message_citation(tenant_id, message_id);

-- ============================================================
-- 6. 风险 / 主动服务 / 通知 / 质检基础域
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_risk_event (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id BIGINT REFERENCES cs_conversation(id),
    ticket_id      BIGINT REFERENCES cs_ticket(id),
    message_id     BIGINT REFERENCES cs_message(id),
    risk_type      VARCHAR(64) NOT NULL,
    risk_level     VARCHAR(32) NOT NULL,
    risk_source    VARCHAR(32) NOT NULL,
    risk_summary   TEXT NOT NULL,
    risk_payload   JSONB NOT NULL DEFAULT '{}'::JSONB,
    handled_status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128)
);

COMMENT ON TABLE cs_risk_event IS '风险事件表：记录投诉、辱骂、监管威胁、法律风险、金融敏感动作等风险。';
COMMENT ON COLUMN cs_risk_event.id IS '风险事件主键。';
COMMENT ON COLUMN cs_risk_event.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_risk_event.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_risk_event.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_risk_event.message_id IS '触发风险的消息 ID。';
COMMENT ON COLUMN cs_risk_event.risk_type IS '风险类型：COMPLAINT、ABUSE、LEGAL_THREAT、REGULATORY、FINANCIAL、PRIVACY。';
COMMENT ON COLUMN cs_risk_event.risk_level IS '风险等级：LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_risk_event.risk_source IS '风险来源：RULE、LLM、MANUAL。';
COMMENT ON COLUMN cs_risk_event.risk_summary IS '风险摘要。';
COMMENT ON COLUMN cs_risk_event.risk_payload IS '风险判断详情 JSON。';
COMMENT ON COLUMN cs_risk_event.handled_status IS '处理状态：OPEN、ESCALATED、RESOLVED、IGNORED。';
COMMENT ON COLUMN cs_risk_event.created_at IS '风险事件创建时间。';
COMMENT ON COLUMN cs_risk_event.updated_at IS '风险事件最后更新时间。';
COMMENT ON COLUMN cs_risk_event.trace_id IS '风险事件链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_risk_tenant_level ON cs_risk_event(tenant_id, risk_level, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_risk_tenant_status ON cs_risk_event(tenant_id, handled_status, created_at);

CREATE TABLE IF NOT EXISTS cs_proactive_rule (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    rule_code      VARCHAR(64) NOT NULL,
    rule_name      VARCHAR(128) NOT NULL,
    rule_type      VARCHAR(64) NOT NULL,
    rule_status    VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    condition_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    action_json    JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by     BIGINT,
    updated_by     BIGINT,
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_proactive_rule UNIQUE (tenant_id, rule_code)
);

COMMENT ON TABLE cs_proactive_rule IS '主动服务规则表：例如物流延迟、材料缺失、服务到期、续费提醒。';
COMMENT ON COLUMN cs_proactive_rule.id IS '规则主键。';
COMMENT ON COLUMN cs_proactive_rule.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_proactive_rule.rule_code IS '租户内规则编码。';
COMMENT ON COLUMN cs_proactive_rule.rule_name IS '规则名称。';
COMMENT ON COLUMN cs_proactive_rule.rule_type IS '规则类型：LOGISTICS_DELAY、MATERIAL_MISSING、SERVICE_EXPIRE、PAYMENT_DUE。';
COMMENT ON COLUMN cs_proactive_rule.rule_status IS '规则状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_proactive_rule.condition_json IS '触发条件 JSON。';
COMMENT ON COLUMN cs_proactive_rule.action_json IS '触达动作配置 JSON。';
COMMENT ON COLUMN cs_proactive_rule.created_at IS '规则创建时间。';
COMMENT ON COLUMN cs_proactive_rule.updated_at IS '规则最后更新时间。';
COMMENT ON COLUMN cs_proactive_rule.created_by IS '创建规则的操作人 ID。';
COMMENT ON COLUMN cs_proactive_rule.updated_by IS '最后更新规则的操作人 ID。';
COMMENT ON COLUMN cs_proactive_rule.trace_id IS '规则链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_proactive_event (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    rule_id           BIGINT REFERENCES cs_proactive_rule(id),
    event_type        VARCHAR(64) NOT NULL,
    business_ref_type VARCHAR(64) NOT NULL,
    business_ref_id   BIGINT,
    event_status      VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    event_payload     JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128)
);

COMMENT ON TABLE cs_proactive_event IS '主动服务触发事件表：记录某条业务事件为什么触发了提醒。';
COMMENT ON COLUMN cs_proactive_event.id IS '事件主键。';
COMMENT ON COLUMN cs_proactive_event.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_proactive_event.rule_id IS '触发规则 ID。';
COMMENT ON COLUMN cs_proactive_event.event_type IS '事件类型。';
COMMENT ON COLUMN cs_proactive_event.business_ref_type IS '业务对象类型，例如 ORDER、CLAIM、APPOINTMENT。';
COMMENT ON COLUMN cs_proactive_event.business_ref_id IS '业务对象 ID。';
COMMENT ON COLUMN cs_proactive_event.event_status IS '事件状态：PENDING、PROCESSED、IGNORED、FAILED。';
COMMENT ON COLUMN cs_proactive_event.event_payload IS '事件内容 JSON。';
COMMENT ON COLUMN cs_proactive_event.created_at IS '事件创建时间。';
COMMENT ON COLUMN cs_proactive_event.updated_at IS '事件最后更新时间。';
COMMENT ON COLUMN cs_proactive_event.trace_id IS '事件链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_proactive_event_tenant_status ON cs_proactive_event(tenant_id, event_status, created_at);

CREATE TABLE IF NOT EXISTS cs_notification_task (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    task_no         VARCHAR(64) NOT NULL,
    customer_id     BIGINT REFERENCES cs_customer(id),
    conversation_id BIGINT REFERENCES cs_conversation(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    channel_type    VARCHAR(32) NOT NULL,
    template_code   VARCHAR(128),
    task_status     VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    content_text    TEXT,
    payload_json    JSONB NOT NULL DEFAULT '{}'::JSONB,
    scheduled_at    TIMESTAMP,
    sent_at         TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_notification_task_no UNIQUE (tenant_id, task_no)
);

COMMENT ON TABLE cs_notification_task IS '通知任务表：记录需要通过短信、站内信、邮件、微信等渠道发送的消息。';
COMMENT ON COLUMN cs_notification_task.id IS '通知任务主键。';
COMMENT ON COLUMN cs_notification_task.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_notification_task.task_no IS '租户内通知任务编号。';
COMMENT ON COLUMN cs_notification_task.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_notification_task.conversation_id IS '会话 ID。';
COMMENT ON COLUMN cs_notification_task.ticket_id IS '工单 ID。';
COMMENT ON COLUMN cs_notification_task.channel_type IS '发送渠道：SMS、EMAIL、WECHAT、IN_APP。';
COMMENT ON COLUMN cs_notification_task.template_code IS '通知模板编码。';
COMMENT ON COLUMN cs_notification_task.task_status IS '任务状态：PENDING、SENDING、SENT、FAILED、CANCELLED。';
COMMENT ON COLUMN cs_notification_task.content_text IS '通知文本内容。';
COMMENT ON COLUMN cs_notification_task.payload_json IS '通知参数和渠道 payload。';
COMMENT ON COLUMN cs_notification_task.scheduled_at IS '计划发送时间。';
COMMENT ON COLUMN cs_notification_task.sent_at IS '实际发送时间。';
COMMENT ON COLUMN cs_notification_task.created_at IS '任务创建时间。';
COMMENT ON COLUMN cs_notification_task.updated_at IS '任务最后更新时间。';
COMMENT ON COLUMN cs_notification_task.trace_id IS '通知任务链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_notification_tenant_status ON cs_notification_task(tenant_id, task_status, scheduled_at);

CREATE TABLE IF NOT EXISTS cs_notification_log (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            BIGINT NOT NULL REFERENCES cs_tenant(id),
    notification_task_id BIGINT NOT NULL REFERENCES cs_notification_task(id) ON DELETE CASCADE,
    send_status          VARCHAR(32) NOT NULL,
    provider             VARCHAR(64),
    provider_message_id  VARCHAR(128),
    request_json         JSONB,
    response_json        JSONB,
    error_message        TEXT,
    created_at           TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id             VARCHAR(128)
);

COMMENT ON TABLE cs_notification_log IS '通知发送日志表：记录通知任务每次实际发送的请求、响应和错误。';
COMMENT ON COLUMN cs_notification_log.id IS '通知日志主键。';
COMMENT ON COLUMN cs_notification_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_notification_log.notification_task_id IS '通知任务 ID。';
COMMENT ON COLUMN cs_notification_log.send_status IS '发送状态：SENT、FAILED、RETRYING。';
COMMENT ON COLUMN cs_notification_log.provider IS '通知服务提供商。';
COMMENT ON COLUMN cs_notification_log.provider_message_id IS '服务商返回的消息 ID。';
COMMENT ON COLUMN cs_notification_log.request_json IS '发送请求 JSON。';
COMMENT ON COLUMN cs_notification_log.response_json IS '发送响应 JSON。';
COMMENT ON COLUMN cs_notification_log.error_message IS '发送失败原因。';
COMMENT ON COLUMN cs_notification_log.created_at IS '发送日志创建时间。';
COMMENT ON COLUMN cs_notification_log.trace_id IS '发送链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_notification_log_tenant_task ON cs_notification_log(tenant_id, notification_task_id, created_at);

CREATE TABLE IF NOT EXISTS cs_quality_check_run (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    run_no          VARCHAR(64) NOT NULL,
    run_type        VARCHAR(32) NOT NULL,
    run_status      VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    target_start_at TIMESTAMP NOT NULL,
    target_end_at   TIMESTAMP NOT NULL,
    checked_count   INT NOT NULL DEFAULT 0,
    issue_count     INT NOT NULL DEFAULT 0,
    error_message   TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_quality_run_no UNIQUE (tenant_id, run_no)
);

COMMENT ON TABLE cs_quality_check_run IS '质检任务主表：表示一次批量会话或工单质检。';
COMMENT ON COLUMN cs_quality_check_run.id IS '质检任务主键。';
COMMENT ON COLUMN cs_quality_check_run.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_quality_check_run.run_no IS '租户内质检任务编号。';
COMMENT ON COLUMN cs_quality_check_run.run_type IS '质检类型：DAILY、MANUAL、SAMPLE、FULL。';
COMMENT ON COLUMN cs_quality_check_run.run_status IS '任务状态：RUNNING、DONE、FAILED。';
COMMENT ON COLUMN cs_quality_check_run.target_start_at IS '质检数据开始时间。';
COMMENT ON COLUMN cs_quality_check_run.target_end_at IS '质检数据结束时间。';
COMMENT ON COLUMN cs_quality_check_run.checked_count IS '已质检数量。';
COMMENT ON COLUMN cs_quality_check_run.issue_count IS '发现问题数量。';
COMMENT ON COLUMN cs_quality_check_run.error_message IS '任务失败原因。';
COMMENT ON COLUMN cs_quality_check_run.created_at IS '任务创建时间。';
COMMENT ON COLUMN cs_quality_check_run.updated_at IS '任务最后更新时间。';
COMMENT ON COLUMN cs_quality_check_run.trace_id IS '质检任务链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_quality_check_item (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    check_run_id    BIGINT NOT NULL REFERENCES cs_quality_check_run(id) ON DELETE CASCADE,
    conversation_id BIGINT REFERENCES cs_conversation(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    agent_id        BIGINT REFERENCES cs_user(id),
    quality_score   NUMERIC(5,2),
    issue_type      VARCHAR(64),
    issue_summary   TEXT,
    suggestion      TEXT,
    detail_json     JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_quality_check_item IS '质检明细表：记录某个会话或工单的质检结果。';
COMMENT ON COLUMN cs_quality_check_item.id IS '质检明细主键。';
COMMENT ON COLUMN cs_quality_check_item.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_quality_check_item.check_run_id IS '质检任务 ID。';
COMMENT ON COLUMN cs_quality_check_item.conversation_id IS '被质检会话 ID。';
COMMENT ON COLUMN cs_quality_check_item.ticket_id IS '被质检工单 ID。';
COMMENT ON COLUMN cs_quality_check_item.agent_id IS '被质检客服 ID。';
COMMENT ON COLUMN cs_quality_check_item.quality_score IS '质检分数，0-100。';
COMMENT ON COLUMN cs_quality_check_item.issue_type IS '问题类型：WRONG_ANSWER、NO_CITATION、BAD_ATTITUDE、UNRESOLVED、POLICY_VIOLATION。';
COMMENT ON COLUMN cs_quality_check_item.issue_summary IS '问题摘要。';
COMMENT ON COLUMN cs_quality_check_item.suggestion IS '改进建议。';
COMMENT ON COLUMN cs_quality_check_item.detail_json IS '质检明细 JSON，例如命中的规则、LLM 评估理由。';
COMMENT ON COLUMN cs_quality_check_item.created_at IS '质检明细创建时间。';
COMMENT ON COLUMN cs_quality_check_item.trace_id IS '质检明细链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_quality_item_tenant_run ON cs_quality_check_item(tenant_id, check_run_id);
CREATE INDEX IF NOT EXISTS idx_cs_quality_item_tenant_agent ON cs_quality_check_item(tenant_id, agent_id, created_at);

-- ============================================================
-- 第一版基础域 Schema 结束
-- ============================================================
