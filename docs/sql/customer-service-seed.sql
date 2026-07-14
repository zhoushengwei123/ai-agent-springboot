-- ============================================================
-- 智能客服 Agent 平台种子数据
-- ============================================================
-- 设计目标：
-- 1. 生成接近真实业务规模的数据，而不是每个功能几条 demo。
-- 2. 所有业务数据都带 tenant_id，验证后续多租户隔离查询。
-- 3. 使用稳定业务编号 + ON CONFLICT / NOT EXISTS，降低重复执行风险。
-- 4. 本文件只负责种子数据，不修改表结构，不删除正式数据。
-- ============================================================

BEGIN;

-- ============================================================
-- 1. 平台基础数据：租户、权限、角色、用户、渠道、队列
-- ============================================================

INSERT INTO cs_tenant (
    tenant_code, tenant_name, tenant_status, industry_type,
    contact_name, contact_email, metadata
)
VALUES
    ('RETAIL_MALL', '华东精品电商平台', 'ACTIVE', 'RETAIL', '张运营', 'ops@retail.example.com', '{"region":"华东","scale":"large"}'),
    ('FINANCE_INSURANCE', '安心保险服务中心', 'ACTIVE', 'FINANCE_INSURANCE', '李风控', 'risk@finance.example.com', '{"license":"insurance","audit":"strict"}'),
    ('GOV_SERVICE', '城市政务服务大厅', 'ACTIVE', 'GOV', '王政务', 'service@gov.example.com', '{"city":"示例市","windowCount":32}'),
    ('SAAS_SUPPORT', '云启 SaaS 技术支持', 'ACTIVE', 'SAAS_IT', '赵技术', 'support@saas.example.com', '{"productLine":"B2B SaaS","sla":"enterprise"}'),
    ('LOCAL_APPOINTMENT', '本地生活预约中心', 'ACTIVE', 'LOCAL_SERVICE', '陈排班', 'booking@local.example.com', '{"business":"medical_and_education"}')
ON CONFLICT (tenant_code) DO UPDATE
SET tenant_name = EXCLUDED.tenant_name,
    tenant_status = EXCLUDED.tenant_status,
    industry_type = EXCLUDED.industry_type,
    contact_name = EXCLUDED.contact_name,
    contact_email = EXCLUDED.contact_email,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_permission (permission_code, permission_name, permission_group, description)
VALUES
    ('ticket:read', '查看工单', 'ticket', '允许查看本租户工单。'),
    ('ticket:write', '处理工单', 'ticket', '允许更新本租户工单状态。'),
    ('action:approve', '审批高风险动作', 'agent_action', '允许审批退款、补偿、金融查询等高风险动作。'),
    ('knowledge:manage', '管理知识库', 'knowledge', '允许导入、发布、下线知识文档。'),
    ('quality:review', '查看质检结果', 'quality', '允许查看会话质检与绩效统计。')
ON CONFLICT (permission_code) DO UPDATE
SET permission_name = EXCLUDED.permission_name,
    permission_group = EXCLUDED.permission_group,
    description = EXCLUDED.description,
    updated_at = NOW();

INSERT INTO cs_role (tenant_id, role_code, role_name, role_type, description)
SELECT t.id, v.role_code, v.role_name, 'SYSTEM', v.description
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('ADMIN', '租户管理员', '拥有租户内配置和审计权限。'),
        ('SUPERVISOR', '客服主管', '负责工单分流、升级和质检复核。'),
        ('AGENT', '一线客服', '负责普通会话、工单处理和用户答复。')
) AS v(role_code, role_name, description)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, role_code) DO UPDATE
SET role_name = EXCLUDED.role_name,
    role_type = EXCLUDED.role_type,
    description = EXCLUDED.description,
    updated_at = NOW();

INSERT INTO cs_user (
    tenant_id, user_no, username, display_name, user_type,
    email, phone_masked, metadata
)
SELECT
    t.id,
    format('USER-%s-%s', t.tenant_code, lpad(gs::text, 3, '0')),
    lower(format('%s_agent_%s', t.tenant_code, lpad(gs::text, 3, '0'))),
    format('%s客服%s号', t.tenant_name, gs),
    CASE WHEN gs <= 2 THEN 'MANAGER' ELSE 'AGENT' END,
    lower(format('%s_agent_%s@example.com', t.tenant_code, lpad(gs::text, 3, '0'))),
    format('138****%s', lpad((1000 + gs)::text, 4, '0')),
    jsonb_build_object('skillGroup', CASE WHEN gs % 3 = 0 THEN 'VIP' WHEN gs % 3 = 1 THEN 'NORMAL' ELSE 'RISK' END)
FROM cs_tenant t
CROSS JOIN generate_series(1, 20) AS gs
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, user_no) DO UPDATE
SET username = EXCLUDED.username,
    display_name = EXCLUDED.display_name,
    user_type = EXCLUDED.user_type,
    email = EXCLUDED.email,
    phone_masked = EXCLUDED.phone_masked,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_user_role (tenant_id, user_id, role_id, assigned_by)
SELECT u.tenant_id, u.id, r.id, NULL
FROM cs_user u
JOIN cs_role r ON r.tenant_id = u.tenant_id
WHERE (
        (u.user_type = 'MANAGER' AND r.role_code IN ('ADMIN', 'SUPERVISOR'))
        OR (u.user_type = 'AGENT' AND r.role_code = 'AGENT')
    )
ON CONFLICT (tenant_id, user_id, role_id) DO NOTHING;

INSERT INTO cs_role_permission (tenant_id, role_id, permission_id, assigned_by)
SELECT r.tenant_id, r.id, p.id, NULL
FROM cs_role r
JOIN cs_permission p ON
    (r.role_code = 'ADMIN')
    OR (r.role_code = 'SUPERVISOR' AND p.permission_code IN ('ticket:read', 'ticket:write', 'action:approve', 'quality:review'))
    OR (r.role_code = 'AGENT' AND p.permission_code IN ('ticket:read', 'ticket:write'))
ON CONFLICT (tenant_id, role_id, permission_id) DO NOTHING;

INSERT INTO cs_channel_account (tenant_id, channel_code, channel_type, channel_name, config_json)
SELECT t.id, v.channel_code, v.channel_type, v.channel_name, v.config_json::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('WEBCHAT', 'WEB', '官网在线客服', '{"entry":"web"}'),
        ('APP', 'APP', '移动 App 客服', '{"entry":"app"}'),
        ('WECHAT', 'WECHAT', '微信公众号客服', '{"entry":"wechat"}'),
        ('PHONE', 'PHONE', '呼叫中心转写', '{"entry":"phone"}')
) AS v(channel_code, channel_type, channel_name, config_json)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, channel_code) DO UPDATE
SET channel_type = EXCLUDED.channel_type,
    channel_name = EXCLUDED.channel_name,
    config_json = EXCLUDED.config_json,
    updated_at = NOW();

INSERT INTO cs_support_queue (
    tenant_id, queue_code, queue_name, queue_type, sla_minutes, business_hours_json
)
SELECT
    t.id,
    v.queue_code,
    v.queue_name,
    v.queue_type,
    v.sla_minutes,
    jsonb_build_object(
        'workday', v.workday,
        'seedDescription', v.description
    )
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('GENERAL', '通用咨询队列', 'GENERAL', 1440, '处理普通咨询、政策问答和基础查询。', '09:00-18:00'),
        ('ORDER_AFTERSALE', '订单售后队列', 'RETAIL', 720, '处理退换货、退款、发票、优惠券补偿。', '09:00-22:00'),
        ('RISK_ESCALATION', '高风险升级队列', 'RISK', 120, '处理投诉、辱骂、监管投诉和退款威胁。', '00:00-24:00'),
        ('APPOINTMENT', '预约改约队列', 'APPOINTMENT', 480, '处理预约、改约、取消。', '08:00-20:00'),
        ('FINANCE_CLAIM', '金融保险队列', 'FINANCE', 240, '处理保单、理赔、材料缺失和审计查询。', '09:00-18:00'),
        ('TECH_INCIDENT', '技术故障队列', 'SAAS', 180, '处理 SaaS 故障、错误日志和技术工单。', '00:00-24:00')
) AS v(queue_code, queue_name, queue_type, sla_minutes, description, workday)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, queue_code) DO UPDATE
SET queue_name = EXCLUDED.queue_name,
    queue_type = EXCLUDED.queue_type,
    sla_minutes = EXCLUDED.sla_minutes,
    business_hours_json = EXCLUDED.business_hours_json,
    updated_at = NOW();

-- ============================================================
-- 2. 客户、会话、消息、工单：形成所有行业功能共用的业务底座
-- ============================================================

INSERT INTO cs_customer (
    tenant_id, customer_no, customer_name, customer_level,
    customer_status, phone_masked, email_masked, metadata
)
SELECT
    t.id,
    format('CUST-%s-%s', t.tenant_code, lpad(gs::text, 5, '0')),
    format('%s客户%s', t.tenant_name, gs),
    CASE WHEN gs % 20 = 0 THEN 'VIP' WHEN gs % 7 = 0 THEN 'HIGH_VALUE' ELSE 'NORMAL' END,
    'ACTIVE',
    format('139****%s', lpad((gs % 10000)::text, 4, '0')),
    format('user%s@masked.example.com', gs),
    jsonb_build_object('seedIndex', gs, 'province', CASE WHEN gs % 4 = 0 THEN '浙江' WHEN gs % 4 = 1 THEN '江苏' WHEN gs % 4 = 2 THEN '上海' ELSE '安徽' END)
FROM cs_tenant t
CROSS JOIN generate_series(1, 1000) AS gs
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, customer_no) DO UPDATE
SET customer_name = EXCLUDED.customer_name,
    customer_level = EXCLUDED.customer_level,
    customer_status = EXCLUDED.customer_status,
    phone_masked = EXCLUDED.phone_masked,
    email_masked = EXCLUDED.email_masked,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_customer_identity (
    tenant_id, customer_id, identity_type, identity_value_hash,
    identity_value_masked, verified
)
SELECT
    c.tenant_id,
    c.id,
    'PHONE',
    md5(c.customer_no || ':phone'),
    c.phone_masked,
    TRUE
FROM cs_customer c
WHERE c.customer_no LIKE 'CUST-%'
ON CONFLICT (tenant_id, identity_type, identity_value_hash) DO NOTHING;

INSERT INTO cs_conversation (
    tenant_id, conversation_no, customer_id, channel_account_id, channel_type,
    conversation_status, current_intent, sentiment, risk_level,
    assigned_queue_id, assigned_agent_id, last_message_at, metadata
)
SELECT
    t.id,
    format('CV-%s-%s', t.tenant_code, lpad(gs::text, 5, '0')),
    c.id,
    ca.id,
    ca.channel_type,
    CASE WHEN gs % 11 = 0 THEN 'CLOSED' WHEN gs % 7 = 0 THEN 'PENDING_HUMAN' ELSE 'OPEN' END,
    CASE
        WHEN gs % 10 = 0 THEN 'refund_progress'
        WHEN gs % 10 = 1 THEN 'logistics_query'
        WHEN gs % 10 = 2 THEN 'ticket_routing'
        WHEN gs % 10 = 3 THEN 'complaint_escalation'
        WHEN gs % 10 = 4 THEN 'appointment_change'
        WHEN gs % 10 = 5 THEN 'insurance_claim'
        WHEN gs % 10 = 6 THEN 'saas_error'
        WHEN gs % 10 = 7 THEN 'gov_policy'
        WHEN gs % 10 = 8 THEN 'proactive_notice'
        ELSE 'quality_review'
    END,
    CASE WHEN gs % 13 = 0 THEN 'NEGATIVE' WHEN gs % 5 = 0 THEN 'ANXIOUS' ELSE 'NEUTRAL' END,
    CASE WHEN gs % 17 = 0 THEN 'HIGH' WHEN gs % 9 = 0 THEN 'MEDIUM' ELSE 'NONE' END,
    q.id,
    u.id,
    NOW() - ((gs % 24) || ' minutes')::interval,
    jsonb_build_object('seedIndex', gs, 'source', 'customer-service-seed')
FROM cs_tenant t
JOIN generate_series(1, 700) AS gs ON TRUE
JOIN cs_customer c ON c.tenant_id = t.id AND c.customer_no = format('CUST-%s-%s', t.tenant_code, lpad(((gs - 1) % 1000 + 1)::text, 5, '0'))
JOIN cs_channel_account ca ON ca.tenant_id = t.id AND ca.channel_code = CASE WHEN gs % 4 = 0 THEN 'WEBCHAT' WHEN gs % 4 = 1 THEN 'APP' WHEN gs % 4 = 2 THEN 'WECHAT' ELSE 'PHONE' END
JOIN cs_support_queue q ON q.tenant_id = t.id AND q.queue_code = CASE WHEN gs % 10 = 3 THEN 'RISK_ESCALATION' WHEN gs % 10 = 4 THEN 'APPOINTMENT' WHEN gs % 10 = 5 THEN 'FINANCE_CLAIM' WHEN gs % 10 = 6 THEN 'TECH_INCIDENT' WHEN gs % 10 IN (0,1) THEN 'ORDER_AFTERSALE' ELSE 'GENERAL' END
JOIN cs_user u ON u.tenant_id = t.id AND u.user_no = format('USER-%s-%s', t.tenant_code, lpad((((gs - 1) % 18) + 3)::text, 3, '0'))
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, conversation_no) DO UPDATE
SET conversation_status = EXCLUDED.conversation_status,
    current_intent = EXCLUDED.current_intent,
    sentiment = EXCLUDED.sentiment,
    risk_level = EXCLUDED.risk_level,
    assigned_queue_id = EXCLUDED.assigned_queue_id,
    assigned_agent_id = EXCLUDED.assigned_agent_id,
    last_message_at = EXCLUDED.last_message_at,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_message (
    tenant_id, conversation_id, sender_type, sender_id, message_type,
    content_text, content_json, llm_generated, risk_level, metadata, created_at
)
SELECT
    cv.tenant_id,
    cv.id,
    v.sender_type,
    CASE WHEN v.sender_type = 'AGENT' THEN cv.assigned_agent_id ELSE NULL END,
    'TEXT',
    format('seed:%s:%s:%s', cv.conversation_no, v.seq, v.message_text),
    jsonb_build_object('text', v.message_text, 'seedSeq', v.seq),
    v.sender_type IN ('AGENT', 'ASSISTANT'),
    cv.risk_level,
    jsonb_build_object('seed', true),
    cv.created_at + (v.seq || ' minutes')::interval
FROM cs_conversation cv
CROSS JOIN (
    VALUES
        (1, 'CUSTOMER', '用户发起咨询，包含订单、预约、理赔、政策或故障信息。'),
        (2, 'AGENT', '客服根据知识库、历史工单和业务系统给出初步答复。')
) AS v(seq, sender_type, message_text)
WHERE cv.conversation_no LIKE 'CV-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_message m
      WHERE m.conversation_id = cv.id
        AND m.content_text = format('seed:%s:%s:%s', cv.conversation_no, v.seq, v.message_text)
  );

INSERT INTO cs_conversation_summary (
    tenant_id, conversation_id, summary_type, summary_text,
    key_intents, risk_summary, created_by_type, created_by
)
SELECT
    cv.tenant_id,
    cv.id,
    'AUTO',
    format('seed:%s:用户咨询意图为 %s，风险等级为 %s。', cv.conversation_no, cv.current_intent, cv.risk_level),
    jsonb_build_array(cv.current_intent),
    format('seed:%s:风险等级为 %s。', cv.conversation_no, cv.risk_level),
    'AI',
    NULL
FROM cs_conversation cv
WHERE cv.conversation_no LIKE 'CV-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_conversation_summary s
      WHERE s.conversation_id = cv.id
        AND s.summary_text LIKE format('seed:%s:%%', cv.conversation_no)
  );

INSERT INTO cs_ticket (
    tenant_id, ticket_no, customer_id, conversation_id, ticket_type,
    ticket_status, priority, risk_level, sentiment, assigned_queue_id,
    assigned_agent_id, title, description,
    escalated, metadata
)
SELECT
    t.id,
    format('TK-%s-%s', t.tenant_code, lpad(gs::text, 5, '0')),
    c.id,
    cv.id,
    CASE
        WHEN gs % 10 IN (0,1) THEN 'ORDER_AFTERSALE'
        WHEN gs % 10 = 2 THEN 'ROUTING'
        WHEN gs % 10 = 3 THEN 'COMPLAINT'
        WHEN gs % 10 = 4 THEN 'APPOINTMENT'
        WHEN gs % 10 = 5 THEN 'FINANCE_CLAIM'
        WHEN gs % 10 = 6 THEN 'SAAS_INCIDENT'
        WHEN gs % 10 = 7 THEN 'GOV_POLICY'
        WHEN gs % 10 = 8 THEN 'PROACTIVE'
        ELSE 'QUALITY_REVIEW'
    END,
    CASE WHEN gs % 13 = 0 THEN 'ESCALATED' WHEN gs % 7 = 0 THEN 'PENDING' WHEN gs % 5 = 0 THEN 'RESOLVED' ELSE 'OPEN' END,
    CASE WHEN gs % 17 = 0 THEN 'URGENT' WHEN gs % 9 = 0 THEN 'HIGH' ELSE 'NORMAL' END,
    CASE WHEN gs % 17 = 0 THEN 'HIGH' WHEN gs % 9 = 0 THEN 'MEDIUM' ELSE 'NONE' END,
    CASE WHEN gs % 13 = 0 THEN 'NEGATIVE' WHEN gs % 5 = 0 THEN 'ANXIOUS' ELSE 'NEUTRAL' END,
    q.id,
    u.id,
    format('seed:%s:智能客服业务工单%s', t.tenant_code, gs),
    '用于验证智能客服工单分流、状态流转、升级、质检和 Copilot 推荐的种子工单。',
    gs % 13 = 0,
    jsonb_build_object(
        'seedIndex', gs,
        'scenario', 'customer-service',
        'sourceChannel', CASE WHEN gs % 4 = 0 THEN 'WEB' WHEN gs % 4 = 1 THEN 'APP' WHEN gs % 4 = 2 THEN 'WECHAT' ELSE 'PHONE' END
    )
FROM cs_tenant t
JOIN generate_series(1, 600) AS gs ON TRUE
JOIN cs_customer c ON c.tenant_id = t.id AND c.customer_no = format('CUST-%s-%s', t.tenant_code, lpad(((gs - 1) % 1000 + 1)::text, 5, '0'))
JOIN cs_conversation cv ON cv.tenant_id = t.id AND cv.conversation_no = format('CV-%s-%s', t.tenant_code, lpad(((gs - 1) % 700 + 1)::text, 5, '0'))
JOIN cs_support_queue q ON q.tenant_id = t.id AND q.queue_code = CASE WHEN gs % 10 = 3 THEN 'RISK_ESCALATION' WHEN gs % 10 = 4 THEN 'APPOINTMENT' WHEN gs % 10 = 5 THEN 'FINANCE_CLAIM' WHEN gs % 10 = 6 THEN 'TECH_INCIDENT' WHEN gs % 10 IN (0,1) THEN 'ORDER_AFTERSALE' ELSE 'GENERAL' END
JOIN cs_user u ON u.tenant_id = t.id AND u.user_no = format('USER-%s-%s', t.tenant_code, lpad((((gs - 1) % 18) + 3)::text, 3, '0'))
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, ticket_no) DO UPDATE
SET ticket_status = EXCLUDED.ticket_status,
    priority = EXCLUDED.priority,
    risk_level = EXCLUDED.risk_level,
    sentiment = EXCLUDED.sentiment,
    assigned_queue_id = EXCLUDED.assigned_queue_id,
    assigned_agent_id = EXCLUDED.assigned_agent_id,
    escalated = EXCLUDED.escalated,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_ticket_event (
    tenant_id, ticket_id, event_type, from_status, to_status,
    operator_type, operator_id, event_summary, event_payload
)
SELECT
    tk.tenant_id,
    tk.id,
    v.event_type,
    v.from_status,
    v.to_status,
    v.operator_type,
    tk.assigned_agent_id,
    format('seed:%s:%s:%s', tk.ticket_no, v.seq, v.summary),
    jsonb_build_object('seq', v.seq, 'ticketNo', tk.ticket_no)
FROM cs_ticket tk
CROSS JOIN (
    VALUES
        (1, 'CREATED', NULL, 'OPEN', 'SYSTEM', '工单由会话或业务事件自动创建。'),
        (2, 'ASSIGNED', 'OPEN', 'PENDING', 'AI', '工单根据意图、风险和业务类型自动分流。'),
        (3, 'FOLLOWED_UP', 'PENDING', 'RESOLVED', 'AGENT', '客服完成处理并记录结果。')
) AS v(seq, event_type, from_status, to_status, operator_type, summary)
WHERE tk.ticket_no LIKE 'TK-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_ticket_event e
      WHERE e.ticket_id = tk.id
        AND e.event_summary = format('seed:%s:%s:%s', tk.ticket_no, v.seq, v.summary)
  );

INSERT INTO cs_ticket_assignment (
    tenant_id, ticket_id, from_queue_id, to_queue_id, from_agent_id,
    to_agent_id, assignment_type, assignment_reason
)
SELECT
    tk.tenant_id,
    tk.id,
    NULL,
    tk.assigned_queue_id,
    NULL,
    tk.assigned_agent_id,
    'AUTO',
    'seed:根据用户意图、风险等级和业务类型自动分配。'
FROM cs_ticket tk
WHERE tk.ticket_no LIKE 'TK-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_ticket_assignment a
      WHERE a.ticket_id = tk.id
        AND a.assignment_reason = 'seed:根据用户意图、风险等级和业务类型自动分配。'
  );

INSERT INTO cs_ticket_sla (tenant_id, ticket_id, sla_type, sla_status, due_at, breached_at, created_at)
SELECT
    tk.tenant_id,
    tk.id,
    'FIRST_RESPONSE',
    CASE WHEN tk.priority = 'URGENT' THEN 'BREACHED' ELSE 'RUNNING' END,
    tk.created_at + interval '2 hours',
    CASE WHEN tk.priority = 'URGENT' THEN tk.created_at + interval '3 hours' ELSE NULL END,
    tk.created_at
FROM cs_ticket tk
WHERE tk.ticket_no LIKE 'TK-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_ticket_sla s
      WHERE s.ticket_id = tk.id
        AND s.sla_type = 'FIRST_RESPONSE'
  );

-- ============================================================
-- 3. Agent 运行、业务动作、审批、工具调用和审计
-- ============================================================

INSERT INTO cs_agent_run (
    tenant_id, run_no, conversation_id, ticket_id, run_type,
    run_status, input_summary, output_summary, messages_snapshot,
    stop_reason, started_at, finished_at
)
SELECT
    tk.tenant_id,
    format('RUN-%s', tk.ticket_no),
    tk.conversation_id,
    tk.id,
    'CUSTOMER_SERVICE',
    CASE WHEN tk.risk_level = 'HIGH' THEN 'WAITING_APPROVAL' ELSE 'COMPLETED' END,
    format('seed:%s:用户输入摘要。', tk.ticket_no),
    CASE WHEN tk.risk_level = 'HIGH' THEN NULL ELSE format('seed:%s:Agent 已生成回复。', tk.ticket_no) END,
    jsonb_build_array(
        jsonb_build_object('role', 'system', 'content', '你是智能客服 Agent，需要引用知识库并遵守审批规则。', 'model', 'seed-model'),
        jsonb_build_object('role', 'user', 'content', tk.title)
    ),
    CASE WHEN tk.risk_level = 'HIGH' THEN 'PENDING_ACTION' ELSE 'COMPLETED' END,
    tk.created_at,
    CASE WHEN tk.risk_level = 'HIGH' THEN NULL ELSE tk.created_at + interval '5 minutes' END
FROM cs_ticket tk
WHERE tk.ticket_no LIKE 'TK-%'
  AND (split_part(tk.ticket_no, '-', 3))::int <= 400
ON CONFLICT (tenant_id, run_no) DO UPDATE
SET run_status = EXCLUDED.run_status,
    stop_reason = EXCLUDED.stop_reason,
    messages_snapshot = EXCLUDED.messages_snapshot,
    updated_at = NOW();

INSERT INTO cs_agent_step (
    tenant_id, agent_run_id, step_no, step_type,
    tool_name, tool_call_id, input_json, output_json,
    step_status, latency_ms, error_message
)
SELECT
    ar.tenant_id,
    ar.id,
    v.step_no,
    v.step_type,
    v.tool_name,
    CASE WHEN v.tool_name IS NULL THEN NULL ELSE format('seed-tool-call-%s-%s', ar.id, v.step_no) END,
    jsonb_build_object('thought', v.thought_text, 'input', v.tool_input::jsonb),
    v.tool_output::jsonb,
    CASE WHEN ar.run_status = 'WAITING_APPROVAL' AND v.step_no = 3 THEN 'BLOCKED' ELSE 'SUCCEEDED' END,
    40 + v.step_no * 15,
    NULL
FROM cs_agent_run ar
CROSS JOIN (
    VALUES
        (1, 'THOUGHT', '识别用户意图和风险等级，决定是否需要业务系统查询。', NULL, '{}', '{}'),
        (2, 'TOOL_CALL', '调用业务查询工具获取订单、理赔、预约或故障上下文。', 'businessLookupTool', '{"lookup":"business_context"}', '{"status":"OK"}'),
        (3, 'FINAL_OR_APPROVAL', '低风险直接回复，高风险生成 pending_action 等待人工审批。', NULL, '{}', '{}')
) AS v(step_no, step_type, thought_text, tool_name, tool_input, tool_output)
WHERE ar.run_no LIKE 'RUN-TK-%'
ON CONFLICT (tenant_id, agent_run_id, step_no) DO UPDATE
SET step_type = EXCLUDED.step_type,
    tool_name = EXCLUDED.tool_name,
    tool_call_id = EXCLUDED.tool_call_id,
    input_json = EXCLUDED.input_json,
    output_json = EXCLUDED.output_json,
    step_status = EXCLUDED.step_status,
    latency_ms = EXCLUDED.latency_ms,
    error_message = EXCLUDED.error_message;

INSERT INTO cs_business_action (
    tenant_id, action_no, conversation_id, ticket_id, agent_run_id,
    action_type, action_status, risk_level, requires_approval,
    request_payload, response_payload, error_message
)
SELECT
    ar.tenant_id,
    format('ACT-%s', ar.run_no),
    ar.conversation_id,
    ar.ticket_id,
    ar.id,
    CASE WHEN tk.ticket_type = 'ORDER_AFTERSALE' THEN 'REFUND_OR_COMPENSATION' WHEN tk.ticket_type = 'FINANCE_CLAIM' THEN 'CLAIM_QUERY' ELSE 'CUSTOMER_REPLY' END,
    CASE WHEN ar.run_status = 'WAITING_APPROVAL' THEN 'PENDING_APPROVAL' ELSE 'SUCCEEDED' END,
    tk.risk_level,
    ar.run_status = 'WAITING_APPROVAL',
    jsonb_build_object('ticketNo', tk.ticket_no, 'actionSource', 'seed'),
    CASE WHEN ar.run_status = 'WAITING_APPROVAL' THEN '{}'::jsonb ELSE jsonb_build_object('result', 'business action completed') END,
    NULL
FROM cs_agent_run ar
JOIN cs_ticket tk ON tk.id = ar.ticket_id
ON CONFLICT (tenant_id, action_no) DO UPDATE
SET action_status = EXCLUDED.action_status,
    risk_level = EXCLUDED.risk_level,
    requires_approval = EXCLUDED.requires_approval,
    request_payload = EXCLUDED.request_payload,
    response_payload = EXCLUDED.response_payload,
    updated_at = NOW();

INSERT INTO cs_pending_action (
    tenant_id, business_action_id, agent_run_id, approval_status,
    approval_reason, requested_by, expires_at
)
SELECT
    ba.tenant_id,
    ba.id,
    ba.agent_run_id,
    'PENDING',
    'seed:高风险退款、投诉升级或金融查询需要人工审批。',
    NULL,
    NOW() + interval '24 hours'
FROM cs_business_action ba
WHERE ba.action_no LIKE 'ACT-RUN-TK-%'
  AND ba.requires_approval = TRUE
  AND NOT EXISTS (
      SELECT 1
      FROM cs_pending_action pa
      WHERE pa.business_action_id = ba.id
        AND pa.approval_reason = 'seed:高风险退款、投诉升级或金融查询需要人工审批。'
  );

INSERT INTO cs_tool_call_log (
    tenant_id, agent_run_id, business_action_id, tool_name, tool_type,
    risk_level, request_json, response_json, tool_status, error_message, latency_ms
)
SELECT
    ar.tenant_id,
    ar.id,
    ba.id,
    'businessLookupTool',
    'INTERNAL_API',
    tk.risk_level,
    jsonb_build_object('ticketNo', tk.ticket_no),
    jsonb_build_object('found', true, 'source', 'seed-business-system'),
    'SUCCEEDED',
    NULL,
    80 + ((tk.id % 120)::int)
FROM cs_agent_run ar
JOIN cs_ticket tk ON tk.id = ar.ticket_id
LEFT JOIN cs_business_action ba ON ba.agent_run_id = ar.id
WHERE ar.run_no LIKE 'RUN-TK-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_tool_call_log l
      WHERE l.agent_run_id = ar.id
        AND l.tool_name = 'businessLookupTool'
  );

INSERT INTO cs_action_audit (
    tenant_id, business_action_id, audit_type, operator_type,
    operator_id, audit_summary, audit_payload
)
SELECT
    ba.tenant_id,
    ba.id,
    'ACTION_CREATED',
    'AI',
    NULL,
    format('seed:%s:业务动作由 Agent 生成。', ba.action_no),
    jsonb_build_object('actionNo', ba.action_no, 'status', ba.action_status)
FROM cs_business_action ba
WHERE ba.action_no LIKE 'ACT-RUN-TK-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_action_audit aa
      WHERE aa.business_action_id = ba.id
        AND aa.audit_summary = format('seed:%s:业务动作由 Agent 生成。', ba.action_no)
  );

-- ============================================================
-- 4. RAG 知识库、召回日志、引用、知识缺口
-- ============================================================

INSERT INTO cs_knowledge_space (tenant_id, space_code, space_name, space_type, metadata)
SELECT t.id, v.space_code, v.space_name, v.space_type, v.metadata::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('FAQ', '客服 FAQ 知识库', 'FAQ', '{"owner":"service"}'),
        ('POLICY', '政策与业务规则知识库', 'POLICY', '{"owner":"operation"}')
) AS v(space_code, space_name, space_type, metadata)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, space_code) DO UPDATE
SET space_name = EXCLUDED.space_name,
    space_type = EXCLUDED.space_type,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_knowledge_document (
    tenant_id, knowledge_space_id, document_key, title,
    source_type, source_uri, document_status, metadata
)
SELECT
    ks.tenant_id,
    ks.id,
    format('DOC-%s-%s', ks.space_code, lpad(gs::text, 3, '0')),
    format('%s业务知识文档%s', ks.space_name, gs),
    CASE WHEN gs % 3 = 0 THEN 'OCR_JSON' WHEN gs % 3 = 1 THEN 'MARKDOWN' ELSE 'PDF' END,
    format('seed://knowledge/%s/%s', ks.space_code, gs),
    'ACTIVE',
    jsonb_build_object('seedIndex', gs, 'sourceHash', md5(ks.space_code || ':' || gs))
FROM cs_knowledge_space ks
CROSS JOIN generate_series(1, 12) AS gs
ON CONFLICT (tenant_id, knowledge_space_id, document_key) DO UPDATE
SET title = EXCLUDED.title,
    source_type = EXCLUDED.source_type,
    source_uri = EXCLUDED.source_uri,
    document_status = EXCLUDED.document_status,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_knowledge_document_version (
    tenant_id, document_id, version_no, source_hash, parser_name,
    parser_version, version_status, chunk_count, embedding_count, activated_at
)
SELECT
    d.tenant_id,
    d.id,
    1,
    COALESCE(d.metadata->>'sourceHash', md5(d.document_key)),
    'seed-parser',
    '1.0.0',
    'ACTIVE',
    8,
    0,
    NOW()
FROM cs_knowledge_document d
WHERE d.document_key LIKE 'DOC-%'
ON CONFLICT (tenant_id, document_id, version_no) DO UPDATE
SET source_hash = EXCLUDED.source_hash,
    parser_name = EXCLUDED.parser_name,
    parser_version = EXCLUDED.parser_version,
    version_status = EXCLUDED.version_status,
    chunk_count = EXCLUDED.chunk_count,
    embedding_count = EXCLUDED.embedding_count,
    activated_at = EXCLUDED.activated_at,
    updated_at = NOW();

INSERT INTO cs_knowledge_chunk (
    tenant_id, document_id, document_version_id, stable_chunk_key,
    chunk_type, section_no, section_title, section_path, page_start,
    page_end, content_text, content_raw, content_hash, chunk_status, metadata
)
SELECT
    dv.tenant_id,
    dv.document_id,
    dv.id,
    format('chunk-%s', gs),
    CASE WHEN gs % 4 = 0 THEN 'table_schema' WHEN gs % 4 = 1 THEN 'section_text' WHEN gs % 4 = 2 THEN 'interface_spec' ELSE 'code_reference' END,
    format('%s', gs),
    format('第%s节', gs),
    format('第%s章 > 第%s节', ((gs - 1) / 4 + 1), gs),
    gs,
    gs,
    format('seed:%s:这是用于 RAG 召回、引用和知识缺口分析的生产级业务知识切片 %s。', d.document_key, gs),
    jsonb_build_object('blockNo', gs, 'parser', 'seed-parser'),
    md5(d.document_key || ':' || gs),
    'ACTIVE',
    jsonb_build_object('seedIndex', gs, 'estimatedTokenCount', 120 + gs)
FROM cs_knowledge_document_version dv
JOIN cs_knowledge_document d ON d.id = dv.document_id
CROSS JOIN generate_series(1, 8) AS gs
ON CONFLICT (tenant_id, document_version_id, stable_chunk_key) DO UPDATE
SET chunk_type = EXCLUDED.chunk_type,
    section_no = EXCLUDED.section_no,
    section_title = EXCLUDED.section_title,
    section_path = EXCLUDED.section_path,
    page_start = EXCLUDED.page_start,
    page_end = EXCLUDED.page_end,
    content_text = EXCLUDED.content_text,
    content_raw = EXCLUDED.content_raw,
    content_hash = EXCLUDED.content_hash,
    chunk_status = EXCLUDED.chunk_status,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_knowledge_retrieval_log (
    tenant_id, query_id, conversation_id, message_id, knowledge_space_id,
    user_query, rewritten_query, retrieval_strategy, filter_json,
    top_k, result_chunk_ids, latency_ms, hit_status
)
SELECT
    cv.tenant_id,
    format('Q-%s', cv.conversation_no),
    cv.id,
    m.id,
    ks.id,
    format('seed:%s:用户查询业务规则和办理进度。', cv.conversation_no),
    '用户查询业务规则和办理进度',
    CASE WHEN cv.risk_level = 'HIGH' THEN 'HYBRID_WITH_RERANK' ELSE 'VECTOR_TOPK' END,
    jsonb_build_object('tenantId', cv.tenant_id),
    5,
    jsonb_build_array(kc.id),
    60 + ((cv.id % 90)::int),
    CASE WHEN cv.risk_level = 'HIGH' THEN 'LOW_CONFIDENCE' ELSE 'HIT' END
FROM cs_conversation cv
JOIN cs_message m ON m.conversation_id = cv.id AND m.sender_type = 'CUSTOMER'
JOIN cs_knowledge_space ks ON ks.tenant_id = cv.tenant_id AND ks.space_code = 'FAQ'
JOIN LATERAL (
    SELECT c.id
    FROM cs_knowledge_chunk c
    JOIN cs_knowledge_document d ON d.id = c.document_id
    WHERE c.tenant_id = cv.tenant_id
      AND d.knowledge_space_id = ks.id
    ORDER BY c.id
    LIMIT 1
) kc ON TRUE
WHERE cv.conversation_no LIKE 'CV-%'
  AND (split_part(cv.conversation_no, '-', 3))::int <= 300
ON CONFLICT (tenant_id, query_id) DO UPDATE
SET user_query = EXCLUDED.user_query,
    retrieval_strategy = EXCLUDED.retrieval_strategy,
    result_chunk_ids = EXCLUDED.result_chunk_ids,
    latency_ms = EXCLUDED.latency_ms,
    hit_status = EXCLUDED.hit_status;

INSERT INTO cs_message_citation (
    tenant_id, message_id, knowledge_space_id, document_id,
    document_version_id, chunk_id, citation_text, score
)
SELECT
    m.tenant_id,
    m.id,
    ks.id,
    kc.document_id,
    kc.document_version_id,
    kc.id,
    format('seed:%s:回答引用了知识库切片。', m.id),
    0.82
FROM cs_message m
JOIN cs_conversation cv ON cv.id = m.conversation_id
JOIN cs_knowledge_space ks ON ks.tenant_id = m.tenant_id AND ks.space_code = 'FAQ'
JOIN LATERAL (
    SELECT c.id, c.document_id, c.document_version_id
    FROM cs_knowledge_chunk c
    JOIN cs_knowledge_document d ON d.id = c.document_id
    WHERE c.tenant_id = m.tenant_id
      AND d.knowledge_space_id = ks.id
    ORDER BY c.id
    LIMIT 1
) kc ON TRUE
WHERE m.sender_type = 'AGENT'
  AND cv.conversation_no LIKE 'CV-%'
  AND (split_part(cv.conversation_no, '-', 3))::int <= 300
  AND NOT EXISTS (
      SELECT 1
      FROM cs_message_citation mc
      WHERE mc.message_id = m.id
        AND mc.citation_text = format('seed:%s:回答引用了知识库切片。', m.id)
  );

-- ============================================================
-- 5. 电商售后：订单、明细、物流、退换货、退款、发票、补偿
-- ============================================================

INSERT INTO cs_retail_order (
    tenant_id, customer_id, order_no, order_status, payment_status,
    fulfillment_status, order_amount, paid_amount, currency,
    paid_at, shipped_at, delivered_at, cancelled_at, receiver_region, metadata, created_at
)
SELECT
    t.id,
    c.id,
    format('RO-%s', lpad(gs::text, 6, '0')),
    CASE WHEN gs % 23 = 0 THEN 'CANCELLED' WHEN gs % 11 = 0 THEN 'REFUNDING' WHEN gs % 7 = 0 THEN 'AFTER_SALES' ELSE 'COMPLETED' END,
    CASE WHEN gs % 23 = 0 THEN 'UNPAID' ELSE 'PAID' END,
    CASE WHEN gs % 13 = 0 THEN 'DELAYED' ELSE 'DELIVERED' END,
    (80 + (gs % 900))::numeric,
    CASE WHEN gs % 23 = 0 THEN 0 ELSE (80 + (gs % 900))::numeric END,
    'CNY',
    CASE WHEN gs % 23 = 0 THEN NULL ELSE NOW() - ((gs - 1) || ' hours')::interval END,
    CASE WHEN gs % 23 = 0 THEN NULL ELSE NOW() - ((gs - 2) || ' hours')::interval END,
    CASE WHEN gs % 23 = 0 OR gs % 13 = 0 THEN NULL ELSE NOW() - ((gs - 3) || ' hours')::interval END,
    CASE WHEN gs % 23 = 0 THEN NOW() - ((gs - 1) || ' hours')::interval ELSE NULL END,
    CASE WHEN gs % 4 = 0 THEN '浙江杭州' WHEN gs % 4 = 1 THEN '江苏南京' WHEN gs % 4 = 2 THEN '上海浦东' ELSE '安徽合肥' END,
    jsonb_build_object('seedIndex', gs, 'campaign', CASE WHEN gs % 5 = 0 THEN '618' ELSE 'daily' END),
    NOW() - (gs || ' hours')::interval
FROM cs_tenant t
JOIN generate_series(1, 1200) AS gs ON TRUE
JOIN cs_customer c ON c.tenant_id = t.id AND c.customer_no = format('CUST-%s-%s', t.tenant_code, lpad(((gs - 1) % 1000 + 1)::text, 5, '0'))
WHERE t.tenant_code = 'RETAIL_MALL'
ON CONFLICT (tenant_id, order_no) DO UPDATE
SET order_status = EXCLUDED.order_status,
    payment_status = EXCLUDED.payment_status,
    fulfillment_status = EXCLUDED.fulfillment_status,
    order_amount = EXCLUDED.order_amount,
    paid_amount = EXCLUDED.paid_amount,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_retail_order_item (
    tenant_id, order_id, order_no, sku_code, sku_name, category_code,
    category_name, quantity, unit_price, item_amount, refundable_qty,
    item_status, metadata
)
SELECT
    ro.tenant_id,
    ro.id,
    ro.order_no,
    format('SKU-%s', lpad(v.item_no::text, 4, '0')),
    format('生产级样本商品%s', v.item_no),
    CASE WHEN v.item_no % 4 = 0 THEN 'CAT-HOME' WHEN v.item_no % 4 = 1 THEN 'CAT-FASHION' WHEN v.item_no % 4 = 2 THEN 'CAT-BEAUTY' ELSE 'CAT-DIGITAL' END,
    CASE WHEN v.item_no % 4 = 0 THEN '家电' WHEN v.item_no % 4 = 1 THEN '服饰' WHEN v.item_no % 4 = 2 THEN '美妆' ELSE '数码' END,
    v.quantity,
    v.unit_price,
    v.quantity * v.unit_price,
    CASE WHEN ro.order_status IN ('COMPLETED', 'AFTER_SALES', 'REFUNDING') THEN v.quantity ELSE 0 END,
    CASE WHEN ro.order_status = 'CANCELLED' THEN 'CANCELLED' ELSE 'DELIVERED' END,
    jsonb_build_object('seed', true, 'brandName', CASE WHEN v.item_no % 3 = 0 THEN '北辰' WHEN v.item_no % 3 = 1 THEN '星河' ELSE '云造' END)
FROM cs_retail_order ro
CROSS JOIN LATERAL (
    SELECT
        item_no,
        ((item_no % 2) + 1) AS quantity,
        (30 + item_no * 12)::numeric AS unit_price
    FROM generate_series(1, 2) AS item_no
) v
WHERE ro.order_no LIKE 'RO-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_retail_order_item oi
      WHERE oi.order_id = ro.id
        AND oi.sku_code = format('SKU-%s', lpad(v.item_no::text, 4, '0'))
  );

INSERT INTO cs_retail_logistics (
    tenant_id, order_id, logistics_no, carrier_code, carrier_name,
    logistics_status, latest_node, latest_event_at, estimated_arrival_at, delay_minutes, metadata
)
SELECT
    ro.tenant_id,
    ro.id,
    format('LG-%s', ro.order_no),
    CASE WHEN ro.id % 3 = 0 THEN 'SF' WHEN ro.id % 3 = 1 THEN 'JD' ELSE 'YTO' END,
    CASE WHEN ro.id % 3 = 0 THEN '顺丰速运' WHEN ro.id % 3 = 1 THEN '京东物流' ELSE '圆通速递' END,
    CASE WHEN ro.fulfillment_status = 'DELAYED' THEN 'DELAYED' ELSE 'DELIVERED' END,
    CASE WHEN ro.fulfillment_status = 'DELAYED' THEN '运输中出现延迟，已触发主动提醒。' ELSE '用户已签收。' END,
    COALESCE(ro.shipped_at, ro.created_at + interval '8 hours'),
    COALESCE(ro.delivered_at, ro.created_at + interval '48 hours'),
    CASE WHEN ro.fulfillment_status = 'DELAYED' THEN 360 ELSE 0 END,
    jsonb_build_object('seed', true)
FROM cs_retail_order ro
WHERE ro.order_no LIKE 'RO-%'
ON CONFLICT (tenant_id, logistics_no) DO UPDATE
SET logistics_status = EXCLUDED.logistics_status,
    latest_node = EXCLUDED.latest_node,
    latest_event_at = EXCLUDED.latest_event_at,
    estimated_arrival_at = EXCLUDED.estimated_arrival_at,
    delay_minutes = EXCLUDED.delay_minutes,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_retail_after_sales_case (
    tenant_id, after_sales_no, order_id, customer_id, ticket_id,
    case_type, case_status, reason_code, reason_text, requested_amount,
    approved_amount, requested_at, completed_at, metadata
)
SELECT
    ro.tenant_id,
    format('AS-%s', ro.order_no),
    ro.id,
    ro.customer_id,
    tk.id,
    CASE WHEN ro.id % 3 = 0 THEN 'REFUND_ONLY' WHEN ro.id % 3 = 1 THEN 'RETURN_REFUND' ELSE 'EXCHANGE' END,
    CASE WHEN ro.id % 5 = 0 THEN 'APPROVED' WHEN ro.id % 7 = 0 THEN 'REJECTED' ELSE 'PROCESSING' END,
    CASE WHEN ro.id % 4 = 0 THEN 'QUALITY_ISSUE' ELSE 'NO_REASON' END,
    'seed:用户发起售后申请，用于验证退换货、退款和补偿流程。',
    LEAST(ro.paid_amount, 100 + (ro.id % 300))::numeric,
    CASE WHEN ro.id % 5 = 0 THEN LEAST(ro.paid_amount, 100 + (ro.id % 300))::numeric ELSE NULL END,
    ro.created_at + interval '72 hours',
    CASE WHEN ro.id % 5 = 0 THEN ro.created_at + interval '96 hours' ELSE NULL END,
    jsonb_build_object('seed', true)
FROM cs_retail_order ro
LEFT JOIN LATERAL (
    SELECT tk.id
    FROM cs_ticket tk
    WHERE tk.tenant_id = ro.tenant_id
      AND tk.ticket_type = 'ORDER_AFTERSALE'
    ORDER BY tk.id
    OFFSET ((ro.id % 120)::int)
    LIMIT 1
) tk ON TRUE
WHERE ro.order_no LIKE 'RO-%'
  AND (right(ro.order_no, 6))::int <= 420
ON CONFLICT (tenant_id, after_sales_no) DO UPDATE
SET case_status = EXCLUDED.case_status,
    ticket_id = EXCLUDED.ticket_id,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_retail_refund (
    tenant_id, refund_no, after_sales_id, order_id, business_action_id,
    refund_status, refund_amount, refund_channel, approved_at,
    paid_at, metadata
)
SELECT
    asc1.tenant_id,
    format('RF-%s', asc1.after_sales_no),
    asc1.id,
    asc1.order_id,
    ba.id,
    CASE WHEN asc1.case_status = 'APPROVED' THEN 'SUCCEEDED' WHEN asc1.case_status = 'REJECTED' THEN 'FAILED' ELSE 'PROCESSING' END,
    LEAST(ro.paid_amount, 100 + (ro.id % 300))::numeric,
    CASE WHEN ro.id % 2 = 0 THEN 'WECHAT_PAY' ELSE 'ALIPAY' END,
    asc1.reviewed_at,
    asc1.completed_at,
    jsonb_build_object('seed', true)
FROM cs_retail_after_sales_case asc1
JOIN cs_retail_order ro ON ro.id = asc1.order_id
LEFT JOIN cs_business_action ba ON ba.ticket_id = asc1.ticket_id
WHERE asc1.after_sales_no LIKE 'AS-%'
ON CONFLICT (tenant_id, refund_no) DO UPDATE
SET refund_status = EXCLUDED.refund_status,
    refund_amount = EXCLUDED.refund_amount,
    business_action_id = EXCLUDED.business_action_id,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_retail_invoice_request (
    tenant_id, invoice_no, order_id, customer_id, ticket_id,
    invoice_type, invoice_status, title_masked, tax_no_masked,
    amount, requested_at, issued_at, metadata
)
SELECT
    ro.tenant_id,
    format('INV-%s', ro.order_no),
    ro.id,
    ro.customer_id,
    tk.id,
    CASE WHEN ro.id % 2 = 0 THEN 'PERSONAL' ELSE 'COMPANY' END,
    CASE WHEN ro.id % 6 = 0 THEN 'ISSUED' ELSE 'REQUESTED' END,
    CASE WHEN ro.id % 2 = 0 THEN '个人' ELSE '示例企业有限公司' END,
    CASE WHEN ro.id % 2 = 0 THEN NULL ELSE format('91310000%s', lpad((ro.id % 1000000)::text, 6, '0')) END,
    ro.paid_amount,
    ro.created_at + interval '12 hours',
    CASE WHEN ro.id % 6 = 0 THEN ro.created_at + interval '24 hours' ELSE NULL END,
    jsonb_build_object('seed', true)
FROM cs_retail_order ro
LEFT JOIN LATERAL (
    SELECT tk.id
    FROM cs_ticket tk
    WHERE tk.tenant_id = ro.tenant_id
      AND tk.ticket_type = 'ORDER_AFTERSALE'
    ORDER BY tk.id
    OFFSET ((ro.id % 120)::int)
    LIMIT 1
) tk ON TRUE
WHERE ro.order_no LIKE 'RO-%'
  AND (right(ro.order_no, 6))::int <= 360
ON CONFLICT (tenant_id, invoice_no) DO UPDATE
SET invoice_status = EXCLUDED.invoice_status,
    ticket_id = EXCLUDED.ticket_id,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_retail_coupon_compensation (
    tenant_id, compensation_no, customer_id, ticket_id, business_action_id,
    coupon_code, coupon_name, coupon_amount, compensation_status,
    reason_code, issued_at, expires_at, metadata
)
SELECT
    tk.tenant_id,
    format('CP-%s', tk.ticket_no),
    tk.customer_id,
    tk.id,
    ba.id,
    format('COUPON-%s', right(tk.ticket_no, 5)),
    '售后体验补偿券',
    CASE WHEN tk.priority = 'URGENT' THEN 50 ELSE 20 END,
    CASE WHEN tk.risk_level = 'HIGH' THEN 'PENDING_APPROVAL' ELSE 'ISSUED' END,
    'AFTER_SALES_EXPERIENCE',
    CASE WHEN tk.risk_level = 'HIGH' THEN NULL ELSE NOW() END,
    NOW() + interval '30 days',
    jsonb_build_object('seed', true)
FROM cs_ticket tk
LEFT JOIN cs_business_action ba ON ba.ticket_id = tk.id
WHERE tk.ticket_no LIKE 'TK-RETAIL_MALL-%'
  AND tk.ticket_type = 'ORDER_AFTERSALE'
ON CONFLICT (tenant_id, compensation_no) DO UPDATE
SET compensation_status = EXCLUDED.compensation_status,
    business_action_id = EXCLUDED.business_action_id,
    coupon_amount = EXCLUDED.coupon_amount,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

-- ============================================================
-- 6. 工单分流、Copilot、投诉舆情
-- ============================================================

INSERT INTO cs_ticket_routing_rule (
    tenant_id, rule_code, rule_name, rule_status, priority,
    match_condition, target_queue_id, target_priority, target_risk_level
)
SELECT
    q.tenant_id,
    format('ROUTE-%s', q.queue_code),
    format('%s自动分流规则', q.queue_name),
    'ACTIVE',
    CASE WHEN q.queue_code = 'RISK_ESCALATION' THEN 1 ELSE 100 END,
    jsonb_build_object('queueType', q.queue_type, 'queueCode', q.queue_code, 'riskAware', q.queue_code = 'RISK_ESCALATION'),
    q.id,
    CASE WHEN q.queue_code = 'RISK_ESCALATION' THEN 'URGENT' ELSE 'NORMAL' END,
    CASE WHEN q.queue_code = 'RISK_ESCALATION' THEN 'HIGH' ELSE 'NONE' END
FROM cs_support_queue q
ON CONFLICT (tenant_id, rule_code) DO UPDATE
SET rule_name = EXCLUDED.rule_name,
    priority = EXCLUDED.priority,
    match_condition = EXCLUDED.match_condition,
    target_queue_id = EXCLUDED.target_queue_id,
    target_priority = EXCLUDED.target_priority,
    target_risk_level = EXCLUDED.target_risk_level,
    updated_at = NOW();

INSERT INTO cs_ticket_routing_log (
    tenant_id, ticket_id, conversation_id, matched_rule_id,
    input_json, routing_result, routed_queue_id, routed_agent_id, routing_status
)
SELECT
    tk.tenant_id,
    tk.id,
    tk.conversation_id,
    rr.id,
    jsonb_build_object('intent', tk.ticket_type, 'riskLevel', tk.risk_level, 'priority', tk.priority),
    jsonb_build_object('queueId', tk.assigned_queue_id, 'agentId', tk.assigned_agent_id),
    tk.assigned_queue_id,
    tk.assigned_agent_id,
    'ROUTED'
FROM cs_ticket tk
JOIN cs_support_queue q ON q.id = tk.assigned_queue_id
JOIN cs_ticket_routing_rule rr ON rr.tenant_id = tk.tenant_id AND rr.rule_code = format('ROUTE-%s', q.queue_code)
WHERE tk.ticket_no LIKE 'TK-%'
  AND (split_part(tk.ticket_no, '-', 3))::int <= 300
  AND NOT EXISTS (
      SELECT 1
      FROM cs_ticket_routing_log rl
      WHERE rl.ticket_id = tk.id
  );

INSERT INTO cs_copilot_suggestion (
    tenant_id, conversation_id, ticket_id, agent_id, suggestion_type,
    suggestion_text, citation_json, confidence, suggestion_status
)
SELECT
    tk.tenant_id,
    tk.conversation_id,
    tk.id,
    tk.assigned_agent_id,
    CASE WHEN tk.ticket_type = 'SAAS_INCIDENT' THEN 'TROUBLESHOOTING' WHEN tk.risk_level = 'HIGH' THEN 'ESCALATION_REPLY' ELSE 'ANSWER_DRAFT' END,
    format('seed:%s:建议客服先确认用户诉求，再引用知识库并给出可执行下一步。', tk.ticket_no),
    jsonb_build_array(jsonb_build_object('source', 'seed-knowledge', 'ticketNo', tk.ticket_no)),
    CASE WHEN tk.risk_level = 'HIGH' THEN 0.68 ELSE 0.86 END,
    CASE WHEN tk.risk_level = 'HIGH' THEN 'NEEDS_REVIEW' ELSE 'GENERATED' END
FROM cs_ticket tk
WHERE tk.ticket_no LIKE 'TK-%'
  AND (split_part(tk.ticket_no, '-', 3))::int <= 600
  AND NOT EXISTS (
      SELECT 1
      FROM cs_copilot_suggestion cs
      WHERE cs.ticket_id = tk.id
        AND cs.suggestion_text = format('seed:%s:建议客服先确认用户诉求，再引用知识库并给出可执行下一步。', tk.ticket_no)
  );

INSERT INTO cs_copilot_feedback (
    tenant_id, suggestion_id, agent_id, feedback_type, feedback_reason
)
SELECT
    s.tenant_id,
    s.id,
    s.agent_id,
    CASE WHEN s.confidence >= 0.8 THEN 'ACCEPTED' ELSE 'EDITED' END,
    'seed:客服对 Copilot 建议进行采纳或编辑。'
FROM cs_copilot_suggestion s
WHERE s.suggestion_text LIKE 'seed:%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_copilot_feedback f
      WHERE f.suggestion_id = s.id
  );

INSERT INTO cs_similar_ticket_match (
    tenant_id, source_ticket_id, matched_ticket_id, match_score, match_reason
)
SELECT
    tk.tenant_id,
    tk.id,
    tk2.id,
    0.700000 + ((tk.id % 25)::numeric / 100),
    'seed:同类型历史工单可复用处理方案。'
FROM cs_ticket tk
JOIN cs_ticket tk2 ON tk2.tenant_id = tk.tenant_id
    AND tk2.ticket_type = tk.ticket_type
    AND tk2.id <> tk.id
    AND tk2.id = (
        SELECT min(inner_tk.id)
        FROM cs_ticket inner_tk
        WHERE inner_tk.tenant_id = tk.tenant_id
          AND inner_tk.ticket_type = tk.ticket_type
          AND inner_tk.id <> tk.id
    )
WHERE tk.ticket_no LIKE 'TK-%'
  AND (split_part(tk.ticket_no, '-', 3))::int <= 300
  AND NOT EXISTS (
      SELECT 1
      FROM cs_similar_ticket_match stm
      WHERE stm.source_ticket_id = tk.id
        AND stm.matched_ticket_id = tk2.id
  );

INSERT INTO cs_complaint_case (
    tenant_id, complaint_no, customer_id, conversation_id, ticket_id,
    complaint_channel, complaint_type, complaint_status, risk_level,
    complaint_summary, escalated_to, escalated_at, metadata
)
SELECT
    tk.tenant_id,
    format('CM-%s', tk.ticket_no),
    tk.customer_id,
    tk.conversation_id,
    tk.id,
    CASE WHEN tk.id % 3 = 0 THEN 'BLACKCAT' WHEN tk.id % 3 = 1 THEN 'HOTLINE_12345' ELSE 'SOCIAL_MEDIA' END,
    CASE WHEN tk.id % 2 = 0 THEN 'REFUND_THREAT' ELSE 'REGULATOR_COMPLAINT' END,
    CASE WHEN tk.ticket_status = 'ESCALATED' THEN 'ESCALATED' ELSE 'OPEN' END,
    CASE WHEN tk.risk_level = 'NONE' THEN 'MEDIUM' ELSE tk.risk_level END,
    format('seed:%s:用户表达强烈不满，需要主管介入。', tk.ticket_no),
    tk.assigned_agent_id,
    CASE WHEN tk.ticket_status = 'ESCALATED' THEN NOW() ELSE NULL END,
    jsonb_build_object('seed', true, 'regulatorKeyword', CASE WHEN tk.id % 2 = 0 THEN '监管投诉' ELSE '退款威胁' END)
FROM cs_ticket tk
WHERE tk.ticket_no LIKE 'TK-%'
  AND tk.risk_level IN ('HIGH', 'MEDIUM')
  AND (split_part(tk.ticket_no, '-', 3))::int <= 350
ON CONFLICT (tenant_id, complaint_no) DO UPDATE
SET complaint_status = EXCLUDED.complaint_status,
    risk_level = EXCLUDED.risk_level,
    escalated_to = EXCLUDED.escalated_to,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_risk_rule (
    tenant_id, rule_code, rule_name, rule_status,
    risk_type, risk_level, match_pattern, match_json
)
SELECT
    t.id,
    v.rule_code,
    v.rule_name,
    'ACTIVE',
    v.risk_type,
    v.risk_level,
    v.keyword_pattern,
    v.match_json::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('RISK-REFUND-THREAT', '退款威胁识别', 'REFUND_THREAT', 'HIGH', '退款|赔偿|投诉到底', '{"channel":["WEB","APP","PHONE"]}'),
        ('RISK-REGULATOR', '监管投诉识别', 'REGULATOR_COMPLAINT', 'HIGH', '12345|消协|银保监|市场监管', '{"needEscalation":true}'),
        ('RISK-ABUSE', '辱骂攻击识别', 'ABUSE', 'MEDIUM', '垃圾|骗子|投诉你们', '{"sentiment":"NEGATIVE"}')
) AS v(rule_code, rule_name, risk_type, risk_level, keyword_pattern, match_json)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, rule_code) DO UPDATE
SET rule_name = EXCLUDED.rule_name,
    risk_level = EXCLUDED.risk_level,
    match_pattern = EXCLUDED.match_pattern,
    match_json = EXCLUDED.match_json,
    updated_at = NOW();

INSERT INTO cs_risk_event (
    tenant_id, conversation_id, ticket_id, message_id, risk_type,
    risk_level, risk_source, risk_summary, risk_payload, handled_status
)
SELECT
    cc.tenant_id,
    cc.conversation_id,
    cc.ticket_id,
    m.id,
    cc.complaint_type,
    cc.risk_level,
    'RULE',
    format('seed:%s:命中投诉与舆情升级风险。', cc.complaint_no),
    jsonb_build_object('complaintNo', cc.complaint_no),
    CASE WHEN cc.complaint_status = 'ESCALATED' THEN 'ESCALATED' ELSE 'OPEN' END
FROM cs_complaint_case cc
LEFT JOIN LATERAL (
    SELECT id
    FROM cs_message
    WHERE conversation_id = cc.conversation_id
    ORDER BY id
    LIMIT 1
) m ON TRUE
WHERE cc.complaint_no LIKE 'CM-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_risk_event re
      WHERE re.ticket_id = cc.ticket_id
        AND re.risk_summary = format('seed:%s:命中投诉与舆情升级风险。', cc.complaint_no)
  );

INSERT INTO cs_risk_escalation (
    tenant_id, risk_event_id, complaint_id, ticket_id, escalation_level,
    escalated_to, escalation_status, escalation_reason, resolved_at
)
SELECT
    re.tenant_id,
    re.id,
    cc.id,
    cc.ticket_id,
    CASE WHEN re.risk_level = 'HIGH' THEN 'SUPERVISOR' ELSE 'QUEUE' END,
    cc.escalated_to,
    CASE WHEN cc.complaint_status = 'ESCALATED' THEN 'PROCESSING' ELSE 'PENDING' END,
    'seed:高风险投诉自动升级。',
    NULL
FROM cs_risk_event re
JOIN cs_complaint_case cc ON cc.ticket_id = re.ticket_id
WHERE re.risk_summary LIKE 'seed:%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_risk_escalation esc
      WHERE esc.risk_event_id = re.id
  );

-- ============================================================
-- 7. 预约、金融保险、SaaS/IT、政务政策
-- ============================================================

INSERT INTO cs_appointment_service (
    tenant_id, service_code, service_name, service_type,
    duration_minutes, location_name, metadata
)
SELECT t.id, v.service_code, v.service_name, v.service_type, v.duration_minutes, v.location_text, v.metadata::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('MEDICAL-GP', '全科门诊预约', 'MEDICAL', 20, '门诊楼 2 层', '{"window":"M01"}'),
        ('EDU-TRIAL', '课程试听预约', 'EDUCATION', 45, '教学楼 A 区', '{"classroom":"A201"}'),
        ('GOV-WINDOW', '政务窗口预约', 'GOV', 30, '政务大厅 1 号窗口', '{"window":"G01"}')
) AS v(service_code, service_name, service_type, duration_minutes, location_text, metadata)
WHERE t.tenant_code = 'LOCAL_APPOINTMENT'
ON CONFLICT (tenant_id, service_code) DO UPDATE
SET service_name = EXCLUDED.service_name,
    service_type = EXCLUDED.service_type,
    duration_minutes = EXCLUDED.duration_minutes,
    location_name = EXCLUDED.location_name,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_appointment_slot (
    tenant_id, service_id, slot_no, slot_status, start_at,
    end_at, capacity, booked_count, metadata
)
SELECT
    s.tenant_id,
    s.id,
    format('SLOT-%s-%s', s.service_code, lpad(gs::text, 5, '0')),
    CASE WHEN gs % 19 = 0 THEN 'CLOSED' WHEN gs % 5 = 0 THEN 'FULL' ELSE 'AVAILABLE' END,
    date_trunc('day', NOW()) + ((gs % 60) || ' days')::interval + (((8 + (gs % 9)) || ' hours')::interval),
    date_trunc('day', NOW()) + ((gs % 60) || ' days')::interval + (((8 + (gs % 9)) || ' hours')::interval) + (s.duration_minutes || ' minutes')::interval,
    CASE WHEN gs % 5 = 0 THEN 1 ELSE 3 END,
    CASE WHEN gs % 5 = 0 THEN 1 ELSE gs % 3 END,
    jsonb_build_object('seedIndex', gs)
FROM cs_appointment_service s
CROSS JOIN generate_series(1, 420) AS gs
ON CONFLICT (tenant_id, slot_no) DO UPDATE
SET slot_status = EXCLUDED.slot_status,
    start_at = EXCLUDED.start_at,
    end_at = EXCLUDED.end_at,
    capacity = EXCLUDED.capacity,
    booked_count = EXCLUDED.booked_count,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_appointment_booking (
    tenant_id, booking_no, service_id, slot_id, customer_id,
    ticket_id, booking_status, booked_at, cancelled_at,
    metadata
)
SELECT
    t.id,
    format('BK-%s', lpad(gs::text, 6, '0')),
    s.id,
    sl.id,
    c.id,
    tk.id,
    CASE WHEN gs % 17 = 0 THEN 'CANCELLED' WHEN gs % 11 = 0 THEN 'RESCHEDULED' ELSE 'BOOKED' END,
    NOW() - (gs || ' hours')::interval,
    CASE WHEN gs % 17 = 0 THEN NOW() - ((gs - 1) || ' hours')::interval ELSE NULL END,
    jsonb_build_object('seedIndex', gs, 'contactPhoneMasked', c.phone_masked)
FROM cs_tenant t
JOIN generate_series(1, 600) AS gs ON TRUE
JOIN cs_customer c ON c.tenant_id = t.id AND c.customer_no = format('CUST-%s-%s', t.tenant_code, lpad(((gs - 1) % 1000 + 1)::text, 5, '0'))
JOIN LATERAL (SELECT id FROM cs_appointment_service WHERE tenant_id = t.id ORDER BY id OFFSET ((gs % 3)::int) LIMIT 1) s ON TRUE
JOIN LATERAL (SELECT id FROM cs_appointment_slot WHERE tenant_id = t.id AND service_id = s.id ORDER BY id OFFSET ((gs % 300)::int) LIMIT 1) sl ON TRUE
LEFT JOIN cs_ticket tk ON tk.tenant_id = t.id AND tk.ticket_no = format('TK-%s-%s', t.tenant_code, lpad(((gs - 1) % 600 + 1)::text, 5, '0'))
WHERE t.tenant_code = 'LOCAL_APPOINTMENT'
ON CONFLICT (tenant_id, booking_no) DO UPDATE
SET booking_status = EXCLUDED.booking_status,
    slot_id = EXCLUDED.slot_id,
    ticket_id = EXCLUDED.ticket_id,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_appointment_change_log (
    tenant_id, booking_id, change_type, from_slot_id, to_slot_id,
    change_reason, changed_by_type, changed_by
)
SELECT
    b.tenant_id,
    b.id,
    CASE WHEN b.booking_status = 'CANCELLED' THEN 'CANCEL' ELSE 'RESCHEDULE' END,
    b.slot_id,
    b.slot_id,
    'seed:用户通过智能客服进行改约或取消。',
    'CUSTOMER',
    b.customer_id
FROM cs_appointment_booking b
WHERE b.booking_no LIKE 'BK-%'
  AND b.booking_status IN ('CANCELLED', 'RESCHEDULED')
  AND NOT EXISTS (
      SELECT 1
      FROM cs_appointment_change_log cl
      WHERE cl.booking_id = b.id
  );

INSERT INTO cs_insurance_policy (
    tenant_id, customer_id, policy_no, policy_type, policy_status,
    insured_name_masked, premium_amount, coverage_amount, effective_at, expired_at, metadata
)
SELECT
    t.id,
    c.id,
    format('POL-%s', lpad(gs::text, 6, '0')),
    CASE WHEN gs % 3 = 0 THEN 'HEALTH' WHEN gs % 3 = 1 THEN 'AUTO' ELSE 'LIFE' END,
    CASE WHEN gs % 29 = 0 THEN 'EXPIRED' ELSE 'ACTIVE' END,
    c.customer_name,
    (600 + (gs % 5000))::numeric,
    (50000 + (gs % 200000))::numeric,
    NOW() - ((gs % 365) || ' days')::interval,
    NOW() + (((365 - gs % 365)) || ' days')::interval,
    jsonb_build_object('seedIndex', gs)
FROM cs_tenant t
JOIN generate_series(1, 600) AS gs ON TRUE
JOIN cs_customer c ON c.tenant_id = t.id AND c.customer_no = format('CUST-%s-%s', t.tenant_code, lpad(((gs - 1) % 1000 + 1)::text, 5, '0'))
WHERE t.tenant_code = 'FINANCE_INSURANCE'
ON CONFLICT (tenant_id, policy_no) DO UPDATE
SET policy_status = EXCLUDED.policy_status,
    insured_name_masked = EXCLUDED.insured_name_masked,
    premium_amount = EXCLUDED.premium_amount,
    coverage_amount = EXCLUDED.coverage_amount,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_insurance_claim (
    tenant_id, claim_no, policy_id, customer_id, ticket_id,
    claim_type, claim_status, claim_amount, approved_amount,
    submitted_at, reviewed_at, paid_at, missing_material_count, metadata
)
SELECT
    p.tenant_id,
    format('CLM-%s', lpad(gs::text, 6, '0')),
    p.id,
    p.customer_id,
    tk.id,
    CASE WHEN gs % 3 = 0 THEN 'MEDICAL' WHEN gs % 3 = 1 THEN 'AUTO_DAMAGE' ELSE 'LIFE_SERVICE' END,
    CASE WHEN gs % 13 = 0 THEN 'MATERIAL_MISSING' WHEN gs % 7 = 0 THEN 'APPROVED' ELSE 'PROCESSING' END,
    (1000 + (gs % 20000))::numeric,
    CASE WHEN gs % 7 = 0 THEN (800 + (gs % 15000))::numeric ELSE NULL END,
    NOW() - (gs || ' hours')::interval,
    CASE WHEN gs % 7 = 0 THEN NOW() - ((gs - 1) || ' hours')::interval ELSE NULL END,
    CASE WHEN gs % 7 = 0 THEN NOW() - ((gs - 1) || ' hours')::interval ELSE NULL END,
    CASE WHEN gs % 13 = 0 THEN 2 ELSE 0 END,
    jsonb_build_object('seedIndex', gs)
FROM generate_series(1, 350) AS gs
JOIN cs_tenant t ON t.tenant_code = 'FINANCE_INSURANCE'
JOIN cs_insurance_policy p ON p.tenant_id = t.id AND p.policy_no = format('POL-%s', lpad(((gs - 1) % 600 + 1)::text, 6, '0'))
LEFT JOIN cs_ticket tk ON tk.tenant_id = t.id AND tk.ticket_no = format('TK-%s-%s', t.tenant_code, lpad(((gs - 1) % 600 + 1)::text, 5, '0'))
ON CONFLICT (tenant_id, claim_no) DO UPDATE
SET claim_status = EXCLUDED.claim_status,
    claim_amount = EXCLUDED.claim_amount,
    approved_amount = EXCLUDED.approved_amount,
    missing_material_count = EXCLUDED.missing_material_count,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_insurance_claim_material (
    tenant_id, claim_id, material_code, material_name,
    material_status, required, received_at, metadata
)
SELECT
    cl.tenant_id,
    cl.id,
    v.material_code,
    v.material_name,
    CASE WHEN cl.claim_status = 'MATERIAL_MISSING' AND v.material_code = 'INVOICE' THEN 'MISSING' ELSE 'SUBMITTED' END,
    TRUE,
    CASE WHEN cl.claim_status = 'MATERIAL_MISSING' AND v.material_code = 'INVOICE' THEN NULL ELSE cl.submitted_at + interval '1 hour' END,
    jsonb_build_object('seed', true)
FROM cs_insurance_claim cl
CROSS JOIN (
    VALUES
        ('ID_CARD', '身份证明'),
        ('INVOICE', '费用发票'),
        ('REPORT', '诊断或事故报告')
) AS v(material_code, material_name)
WHERE cl.claim_no LIKE 'CLM-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_insurance_claim_material m
      WHERE m.claim_id = cl.id
        AND m.material_code = v.material_code
  );

INSERT INTO cs_finance_audit_log (
    tenant_id, customer_id, business_ref_type, business_ref_id,
    operation_type, operator_type, operator_id, audit_summary, audit_payload
)
SELECT
    cl.tenant_id,
    cl.customer_id,
    'INSURANCE_CLAIM',
    cl.id,
    'CLAIM_STATUS_QUERY',
    'AI',
    NULL,
    format('seed:%s:Agent 查询理赔进度并记录审计。', cl.claim_no),
    jsonb_build_object('claimNo', cl.claim_no, 'claimStatus', cl.claim_status)
FROM cs_insurance_claim cl
WHERE cl.claim_no LIKE 'CLM-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_finance_audit_log al
      WHERE al.business_ref_type = 'INSURANCE_CLAIM'
        AND al.business_ref_id = cl.id
        AND al.operation_type = 'CLAIM_STATUS_QUERY'
  );

INSERT INTO cs_saas_product (tenant_id, product_code, product_name, product_status, version_name, metadata)
SELECT t.id, v.product_code, v.product_name, 'ACTIVE', v.version_text, v.metadata::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('CRM', '客户关系管理系统', 'v4.2.1', '{"module":"sales"}'),
        ('ERP', '企业资源计划系统', 'v8.5.0', '{"module":"finance"}'),
        ('OPENAPI', '开放平台 API', 'v2.7.3', '{"module":"developer"}')
) AS v(product_code, product_name, version_text, metadata)
WHERE t.tenant_code = 'SAAS_SUPPORT'
ON CONFLICT (tenant_id, product_code) DO UPDATE
SET product_name = EXCLUDED.product_name,
    version_name = EXCLUDED.version_name,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_saas_error_log (
    tenant_id, product_id, ticket_id, error_code, error_level,
    error_message, stack_trace, environment, occurred_at, metadata
)
SELECT
    t.id,
    p.id,
    tk.id,
    format('ERR-%s', lpad(gs::text, 5, '0')),
    CASE WHEN gs % 17 = 0 THEN 'CRITICAL' WHEN gs % 7 = 0 THEN 'ERROR' ELSE 'WARN' END,
    CASE WHEN gs % 3 = 0 THEN '接口鉴权失败' WHEN gs % 3 = 1 THEN '数据库连接池等待超时' ELSE 'Webhook 回调响应异常' END,
    md5('stack:' || gs),
    'prod',
    NOW() - (gs || ' minutes')::interval,
    jsonb_build_object('seedIndex', gs)
FROM cs_tenant t
JOIN generate_series(1, 700) AS gs ON TRUE
JOIN LATERAL (SELECT id FROM cs_saas_product WHERE tenant_id = t.id ORDER BY id OFFSET ((gs % 3)::int) LIMIT 1) p ON TRUE
LEFT JOIN cs_ticket tk ON tk.tenant_id = t.id AND tk.ticket_no = format('TK-%s-%s', t.tenant_code, lpad(((gs - 1) % 600 + 1)::text, 5, '0'))
WHERE t.tenant_code = 'SAAS_SUPPORT'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_saas_error_log el
      WHERE el.tenant_id = t.id
        AND el.error_code = format('ERR-%s', lpad(gs::text, 5, '0'))
  );

INSERT INTO cs_incident_case (
    tenant_id, incident_no, product_id, ticket_id, incident_type,
    incident_status, severity, title, root_cause, resolution_summary
)
SELECT
    t.id,
    format('INC-%s', lpad(gs::text, 6, '0')),
    p.id,
    tk.id,
    CASE WHEN gs % 3 = 0 THEN 'API_ERROR' WHEN gs % 3 = 1 THEN 'LOGIN_FAILURE' ELSE 'PERFORMANCE' END,
    CASE WHEN gs % 19 = 0 THEN 'ESCALATED' WHEN gs % 7 = 0 THEN 'RESOLVED' ELSE 'OPEN' END,
    CASE WHEN gs % 17 = 0 THEN 'P0' WHEN gs % 7 = 0 THEN 'P1' ELSE 'P2' END,
    format('seed:SaaS 故障排查案例 %s', gs),
    CASE WHEN gs % 7 = 0 THEN '配置错误或外部依赖超时' ELSE NULL END,
    '根据错误日志、产品文档和历史工单引导用户排查，必要时生成技术工单。'
FROM cs_tenant t
JOIN generate_series(1, 600) AS gs ON TRUE
JOIN LATERAL (SELECT id FROM cs_saas_product WHERE tenant_id = t.id ORDER BY id OFFSET ((gs % 3)::int) LIMIT 1) p ON TRUE
LEFT JOIN cs_ticket tk ON tk.tenant_id = t.id AND tk.ticket_no = format('TK-%s-%s', t.tenant_code, lpad(((gs - 1) % 600 + 1)::text, 5, '0'))
WHERE t.tenant_code = 'SAAS_SUPPORT'
ON CONFLICT (tenant_id, incident_no) DO UPDATE
SET incident_status = EXCLUDED.incident_status,
    severity = EXCLUDED.severity,
    root_cause = EXCLUDED.root_cause,
    resolution_summary = EXCLUDED.resolution_summary,
    updated_at = NOW();

INSERT INTO cs_incident_resolution_step (
    tenant_id, incident_id, step_no, step_type, instruction,
    expected_result, step_status
)
SELECT
    ic.tenant_id,
    ic.id,
    v.step_no,
    v.step_type,
    v.instruction,
    v.expected_result,
    CASE WHEN ic.incident_status = 'RESOLVED' THEN 'COMPLETED' ELSE 'PENDING' END
FROM cs_incident_case ic
CROSS JOIN (
    VALUES
        (1, 'CHECK_CONFIG', '检查租户配置和 API Key 是否有效。', '确认鉴权配置有效。'),
        (2, 'CHECK_LOG', '检查错误日志中的 traceId 和错误码。', '定位异常模块。'),
        (3, 'MITIGATION', '按知识库推荐方案执行临时绕行或升级技术工单。', '恢复用户业务。')
) AS v(step_no, step_type, instruction, expected_result)
WHERE ic.incident_no LIKE 'INC-%'
ON CONFLICT (tenant_id, incident_id, step_no) DO UPDATE
SET step_type = EXCLUDED.step_type,
    instruction = EXCLUDED.instruction,
    expected_result = EXCLUDED.expected_result,
    step_status = EXCLUDED.step_status;

INSERT INTO cs_incident_similar_case (
    tenant_id, source_incident_id, matched_incident_id, match_score, match_reason
)
SELECT
    ic.tenant_id,
    ic.id,
    ic2.id,
    0.740000 + ((ic.id % 20)::numeric / 100),
    'seed:相同产品和相同故障类型的历史案例。'
FROM cs_incident_case ic
JOIN cs_incident_case ic2 ON ic2.tenant_id = ic.tenant_id
    AND ic2.product_id = ic.product_id
    AND ic2.incident_type = ic.incident_type
    AND ic2.id <> ic.id
    AND ic2.id = (
        SELECT min(inner_ic.id)
        FROM cs_incident_case inner_ic
        WHERE inner_ic.tenant_id = ic.tenant_id
          AND inner_ic.product_id = ic.product_id
          AND inner_ic.incident_type = ic.incident_type
          AND inner_ic.id <> ic.id
    )
WHERE ic.incident_no LIKE 'INC-%'
  AND (right(ic.incident_no, 6))::int <= 500
  AND NOT EXISTS (
      SELECT 1
      FROM cs_incident_similar_case sc
      WHERE sc.source_incident_id = ic.id
        AND sc.matched_incident_id = ic2.id
  );

INSERT INTO cs_gov_policy (
    tenant_id, policy_no, policy_title, policy_level, issuing_agency,
    effective_at, expired_at, policy_status, source_uri, metadata
)
SELECT
    t.id,
    format('POLICY-%s', lpad(gs::text, 5, '0')),
    format('seed:政务政策条目 %s', gs),
    CASE WHEN gs % 4 = 0 THEN 'CITY' WHEN gs % 4 = 1 THEN 'DISTRICT' WHEN gs % 4 = 2 THEN 'PROVINCIAL' ELSE 'CITY' END,
    '示例市政务服务中心',
    NOW() - ((gs % 365) || ' days')::interval,
    NULL,
    CASE WHEN gs % 29 = 0 THEN 'ARCHIVED' ELSE 'ACTIVE' END,
    format('seed://gov/policy/%s', gs),
    jsonb_build_object('seedIndex', gs)
FROM cs_tenant t
JOIN generate_series(1, 260) AS gs ON TRUE
WHERE t.tenant_code = 'GOV_SERVICE'
ON CONFLICT (tenant_id, policy_no) DO UPDATE
SET policy_title = EXCLUDED.policy_title,
    policy_level = EXCLUDED.policy_level,
    issuing_agency = EXCLUDED.issuing_agency,
    policy_status = EXCLUDED.policy_status,
    source_uri = EXCLUDED.source_uri,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_gov_service_item (
    tenant_id, service_item_no, service_name, service_type,
    service_status, responsible_agency, online_available,
    appointment_required, metadata
)
SELECT
    t.id,
    format('GSI-%s', lpad(gs::text, 5, '0')),
    format('seed:政务事项 %s', gs),
    CASE WHEN gs % 4 = 0 THEN '社保' WHEN gs % 4 = 1 THEN '企业开办' WHEN gs % 4 = 2 THEN '人才服务' ELSE '教育入学' END,
    'ACTIVE',
    CASE WHEN gs % 3 = 0 THEN '示例市政务服务中心' ELSE '示例区行政审批局' END,
    gs % 2 = 0,
    gs % 5 = 0,
    jsonb_build_object('seedIndex', gs)
FROM cs_tenant t
JOIN generate_series(1, 180) AS gs ON TRUE
WHERE t.tenant_code = 'GOV_SERVICE'
ON CONFLICT (tenant_id, service_item_no) DO UPDATE
SET service_name = EXCLUDED.service_name,
    service_type = EXCLUDED.service_type,
    online_available = EXCLUDED.online_available,
    appointment_required = EXCLUDED.appointment_required,
    metadata = EXCLUDED.metadata,
    updated_at = NOW();

INSERT INTO cs_gov_required_material (
    tenant_id, service_item_id, material_code, material_name,
    required, material_desc
)
SELECT
    si.tenant_id,
    si.id,
    v.material_code,
    v.material_name,
    TRUE,
    v.material_desc
FROM cs_gov_service_item si
CROSS JOIN (
    VALUES
        ('ID_CARD', '身份证明', '申请人有效身份证件。'),
        ('APPLICATION_FORM', '申请表', '按事项要求填写的申请表。'),
        ('SUPPORT_DOC', '辅助材料', '按业务场景提交的证明材料。')
) AS v(material_code, material_name, material_desc)
WHERE si.service_item_no LIKE 'GSI-%'
ON CONFLICT (tenant_id, service_item_id, material_code) DO UPDATE
SET material_name = EXCLUDED.material_name,
    required = EXCLUDED.required,
    material_desc = EXCLUDED.material_desc,
    updated_at = NOW();

INSERT INTO cs_gov_process_step (
    tenant_id, service_item_id, step_no, step_name,
    step_desc, processing_time_desc
)
SELECT
    si.tenant_id,
    si.id,
    v.step_no,
    v.step_name,
    v.step_desc,
    v.expected_duration
FROM cs_gov_service_item si
CROSS JOIN (
    VALUES
        (1, '提交材料', '用户提交办理材料并完成身份校验。', '10 分钟'),
        (2, '窗口审核', '工作人员审核材料完整性和合规性。', '1-3 个工作日'),
        (3, '办结反馈', '系统发送办理结果和后续指引。', '即时')
) AS v(step_no, step_name, step_desc, expected_duration)
WHERE si.service_item_no LIKE 'GSI-%'
ON CONFLICT (tenant_id, service_item_id, step_no) DO UPDATE
SET step_name = EXCLUDED.step_name,
    step_desc = EXCLUDED.step_desc,
    processing_time_desc = EXCLUDED.processing_time_desc,
    updated_at = NOW();

-- ============================================================
-- 8. 主动服务、质检、绩效、知识缺口
-- ============================================================

INSERT INTO cs_proactive_rule (
    tenant_id, rule_code, rule_name, rule_type, condition_json, action_json
)
SELECT
    t.id,
    v.rule_code,
    v.rule_name,
    v.rule_type,
    v.condition_json::jsonb,
    v.action_json::jsonb
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('DELAY_NOTICE', '物流或服务延迟提醒', 'DELAY', '{"delayHours":24}', '{"channel":"APP","template":"delay_notice"}'),
        ('MATERIAL_MISSING', '材料缺失提醒', 'MATERIAL', '{"missingCount":1}', '{"channel":"SMS","template":"material_missing"}'),
        ('SERVICE_EXPIRE', '服务到期提醒', 'EXPIRE', '{"daysBefore":7}', '{"channel":"WECHAT","template":"expire_notice"}')
) AS v(rule_code, rule_name, rule_type, condition_json, action_json)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, rule_code) DO UPDATE
SET rule_name = EXCLUDED.rule_name,
    rule_type = EXCLUDED.rule_type,
    condition_json = EXCLUDED.condition_json,
    action_json = EXCLUDED.action_json,
    updated_at = NOW();

INSERT INTO cs_proactive_event (
    tenant_id, rule_id, event_type, business_ref_type,
    business_ref_id, event_status, event_payload
)
SELECT
    pr.tenant_id,
    pr.id,
    pr.rule_type,
    CASE WHEN pr.rule_type = 'DELAY' THEN 'RETAIL_LOGISTICS' WHEN pr.rule_type = 'MATERIAL' THEN 'INSURANCE_CLAIM' ELSE 'SERVICE_EXPIRE' END,
    gs,
    CASE WHEN gs % 9 = 0 THEN 'FAILED' WHEN gs % 5 = 0 THEN 'SENT' ELSE 'PENDING' END,
    jsonb_build_object('seedIndex', gs, 'ruleCode', pr.rule_code)
FROM cs_proactive_rule pr
CROSS JOIN generate_series(1, 90) AS gs
WHERE NOT EXISTS (
    SELECT 1
    FROM cs_proactive_event pe
    WHERE pe.rule_id = pr.id
      AND pe.business_ref_id = gs
      AND pe.event_payload->>'ruleCode' = pr.rule_code
);

INSERT INTO cs_notification_task (
    tenant_id, task_no, customer_id, conversation_id, ticket_id,
    channel_type, template_code, task_status, content_text,
    scheduled_at, sent_at, payload_json
)
SELECT
    pe.tenant_id,
    format('NT-%s-%s', pe.rule_id, pe.business_ref_id),
    c.id,
    cv.id,
    tk.id,
    CASE WHEN pe.event_type = 'MATERIAL' THEN 'SMS' WHEN pe.event_type = 'EXPIRE' THEN 'WECHAT' ELSE 'IN_APP' END,
    CASE WHEN pe.event_type = 'MATERIAL' THEN 'material_missing' WHEN pe.event_type = 'EXPIRE' THEN 'expire_notice' ELSE 'delay_notice' END,
    CASE WHEN pe.event_status = 'SENT' THEN 'SENT' WHEN pe.event_status = 'FAILED' THEN 'FAILED' ELSE 'PENDING' END,
    'seed:主动服务提醒内容。',
    NOW() + ((pe.business_ref_id % 48) || ' hours')::interval,
    CASE WHEN pe.event_status = 'SENT' THEN NOW() ELSE NULL END,
    jsonb_build_object('proactiveEventId', pe.id, 'eventType', pe.event_type, 'targetAddressMasked', c.phone_masked)
FROM cs_proactive_event pe
JOIN LATERAL (SELECT id, phone_masked FROM cs_customer WHERE tenant_id = pe.tenant_id ORDER BY id OFFSET ((pe.business_ref_id % 900)::int) LIMIT 1) c ON TRUE
LEFT JOIN LATERAL (SELECT id FROM cs_conversation WHERE tenant_id = pe.tenant_id ORDER BY id OFFSET ((pe.business_ref_id % 500)::int) LIMIT 1) cv ON TRUE
LEFT JOIN LATERAL (SELECT id FROM cs_ticket WHERE tenant_id = pe.tenant_id ORDER BY id OFFSET ((pe.business_ref_id % 500)::int) LIMIT 1) tk ON TRUE
ON CONFLICT (tenant_id, task_no) DO UPDATE
SET task_status = EXCLUDED.task_status,
    scheduled_at = EXCLUDED.scheduled_at,
    sent_at = EXCLUDED.sent_at,
    payload_json = EXCLUDED.payload_json,
    updated_at = NOW();

INSERT INTO cs_notification_log (
    tenant_id, notification_task_id, send_status, provider,
    provider_message_id, request_json, response_json, error_message
)
SELECT
    nt.tenant_id,
    nt.id,
    nt.task_status,
    'seed-provider',
    format('REQ-%s', nt.task_no),
    jsonb_build_object('taskNo', nt.task_no),
    jsonb_build_object('taskNo', nt.task_no),
    CASE WHEN nt.task_status = 'FAILED' THEN 'seed:模拟供应商发送失败。' ELSE NULL END
FROM cs_notification_task nt
WHERE nt.task_no LIKE 'NT-%'
  AND NOT EXISTS (
      SELECT 1
      FROM cs_notification_log nl
      WHERE nl.notification_task_id = nt.id
  );

INSERT INTO cs_quality_check_run (
    tenant_id, run_no, run_type, run_status, target_start_at,
    target_end_at, checked_count, issue_count
)
SELECT
    t.id,
    format('QC-RUN-%s', t.tenant_code),
    'DAILY_CONVERSATION',
    'COMPLETED',
    NOW() - interval '7 days',
    NOW(),
    220,
    30
FROM cs_tenant t
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, run_no) DO UPDATE
SET run_status = EXCLUDED.run_status,
    checked_count = EXCLUDED.checked_count,
    issue_count = EXCLUDED.issue_count,
    updated_at = NOW();

INSERT INTO cs_quality_rule (
    tenant_id, rule_code, rule_name, rule_type, severity,
    condition_json, score_penalty
)
SELECT
    t.id,
    v.rule_code,
    v.rule_name,
    v.rule_type,
    v.severity,
    v.condition_json::jsonb,
    v.score_penalty
FROM cs_tenant t
CROSS JOIN (
    VALUES
        ('QR-NO-CITATION', '回答缺少引用来源', 'RAG_CITATION', 'HIGH', '{"requireCitation":true}', 15.00),
        ('QR-NO-SOLUTION', '未给出解决方案', 'RESOLUTION', 'MEDIUM', '{"mustHaveNextStep":true}', 10.00),
        ('QR-RISK-NO-ESCALATION', '高风险未升级', 'RISK', 'HIGH', '{"riskLevel":"HIGH"}', 20.00)
) AS v(rule_code, rule_name, rule_type, severity, condition_json, score_penalty)
WHERE t.tenant_code IN ('RETAIL_MALL', 'FINANCE_INSURANCE', 'GOV_SERVICE', 'SAAS_SUPPORT', 'LOCAL_APPOINTMENT')
ON CONFLICT (tenant_id, rule_code) DO UPDATE
SET rule_name = EXCLUDED.rule_name,
    rule_type = EXCLUDED.rule_type,
    severity = EXCLUDED.severity,
    condition_json = EXCLUDED.condition_json,
    score_penalty = EXCLUDED.score_penalty,
    updated_at = NOW();

INSERT INTO cs_quality_check_item (
    tenant_id, check_run_id, conversation_id, ticket_id, agent_id,
    quality_score, issue_type, issue_summary, suggestion, detail_json
)
SELECT
    qr.tenant_id,
    qr.id,
    cv.id,
    tk.id,
    cv.assigned_agent_id,
    CASE WHEN cv.risk_level = 'HIGH' THEN 72.00 WHEN cv.sentiment = 'NEGATIVE' THEN 82.00 ELSE 94.00 END,
    CASE WHEN cv.risk_level = 'HIGH' THEN 'HIGH_RISK_NOT_ESCALATED' WHEN cv.sentiment = 'NEGATIVE' THEN 'NEGATIVE_SENTIMENT' ELSE NULL END,
    CASE WHEN cv.risk_level = 'HIGH' THEN '高风险会话需要检查是否升级和引用来源。' WHEN cv.sentiment = 'NEGATIVE' THEN '负向情绪会话需要检查安抚话术。' ELSE NULL END,
    CASE WHEN cv.risk_level = 'HIGH' THEN '建议主管复核。' WHEN cv.sentiment = 'NEGATIVE' THEN '建议补充安抚话术。' ELSE '无需处理。' END,
    jsonb_build_object('conversationNo', cv.conversation_no, 'riskLevel', cv.risk_level)
FROM cs_quality_check_run qr
JOIN cs_conversation cv ON cv.tenant_id = qr.tenant_id
LEFT JOIN cs_ticket tk ON tk.conversation_id = cv.id
WHERE cv.conversation_no LIKE 'CV-%'
  AND (split_part(cv.conversation_no, '-', 3))::int <= 220
  AND NOT EXISTS (
      SELECT 1
      FROM cs_quality_check_item qi
      WHERE qi.check_run_id = qr.id
        AND qi.conversation_id = cv.id
  );

INSERT INTO cs_agent_performance_daily (
    tenant_id, stat_date, agent_id, assigned_ticket_count,
    resolved_ticket_count, avg_first_response_seconds,
    avg_resolution_seconds, csat_score, quality_score, ai_assist_count
)
SELECT
    u.tenant_id,
    current_date - (gs || ' days')::interval,
    u.id,
    20 + ((u.id + gs) % 30),
    12 + ((u.id + gs) % 20),
    45 + ((u.id + gs) % 120),
    600 + ((u.id + gs) % 1800),
    4.20 + (((u.id + gs) % 8)::numeric / 10),
    82.00 + (((u.id + gs) % 15)::numeric),
    10 + ((u.id + gs) % 40)
FROM cs_user u
CROSS JOIN generate_series(0, 13) AS gs
WHERE u.user_type = 'AGENT'
ON CONFLICT (tenant_id, stat_date, agent_id) DO UPDATE
SET assigned_ticket_count = EXCLUDED.assigned_ticket_count,
    resolved_ticket_count = EXCLUDED.resolved_ticket_count,
    avg_first_response_seconds = EXCLUDED.avg_first_response_seconds,
    avg_resolution_seconds = EXCLUDED.avg_resolution_seconds,
    csat_score = EXCLUDED.csat_score,
    quality_score = EXCLUDED.quality_score,
    ai_assist_count = EXCLUDED.ai_assist_count,
    updated_at = NOW();

INSERT INTO cs_knowledge_gap (
    tenant_id, gap_no, conversation_id, ticket_id, user_query,
    gap_type, gap_status, suggested_topic, assigned_to
)
SELECT
    cv.tenant_id,
    format('KG-%s', cv.conversation_no),
    cv.id,
    tk.id,
    format('seed:%s:用户问题未能被现有知识库充分覆盖。', cv.conversation_no),
    CASE WHEN cv.risk_level = 'HIGH' THEN 'NO_CITATION' ELSE 'LOW_CONFIDENCE' END,
    CASE WHEN cv.risk_level = 'HIGH' THEN 'ASSIGNED' ELSE 'OPEN' END,
    cv.current_intent,
    cv.assigned_agent_id
FROM cs_conversation cv
LEFT JOIN cs_ticket tk ON tk.conversation_id = cv.id
WHERE cv.conversation_no LIKE 'CV-%'
  AND cv.risk_level IN ('HIGH', 'MEDIUM')
  AND (split_part(cv.conversation_no, '-', 3))::int <= 200
ON CONFLICT (tenant_id, gap_no) DO UPDATE
SET gap_type = EXCLUDED.gap_type,
    gap_status = EXCLUDED.gap_status,
    suggested_topic = EXCLUDED.suggested_topic,
    assigned_to = EXCLUDED.assigned_to,
    updated_at = NOW();

COMMIT;

-- ============================================================
-- 验收建议：
-- SELECT count(*) FROM cs_customer;
-- SELECT count(*) FROM cs_ticket;
-- SELECT count(*) FROM cs_ticket_event;
-- SELECT count(*) FROM cs_retail_order;
-- SELECT count(*) FROM cs_appointment_slot;
-- SELECT count(*) FROM cs_insurance_policy;
-- SELECT count(*) FROM cs_incident_case;
-- SELECT count(*) FROM cs_gov_policy;
-- SELECT count(*) FROM cs_notification_task;
-- SELECT count(*) FROM cs_quality_check_item;
-- ============================================================
