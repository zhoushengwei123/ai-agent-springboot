-- ============================================================
-- 客服长期记忆事件 seed（阶段 I 配套：Eval 数据集的"事件素材"）
-- ============================================================
--
-- 目的：
--   阶段 I 的 Eval Runner 需要"已沉淀的事件"做语义召回评测。原项目里 customer 4996 的
--   事件是运行时跑 chat-graph 才生成的，没有 seed，无法重复跑 Eval。
--   本文件造一批覆盖 4 种 event_type 的样本事件，挂在 RETAIL_MALL 租户的固定几个客户下，
--   让 LlmEvalCandidateGenerator 能基于它们的 content 批量生成评测 query。
--
-- 执行方式：
--   docker exec -i ai-pgvector psql -U aiagent -d ai_agent < docs/sql/customer-service-memory-seed.sql
--   或在 DBeaver / pgAdmin 里执行
--
-- 设计要点：
--   1. 不硬编码 customerId —— customer.id 是 BIGSERIAL 运行时分配，用 customer_no 子查询关联。
--   2. importance/confidence/source_type 严格对齐阶段 B 的写入规则：
--        ORDER_QUERIED              importance=0.3（< 0.4 阈值，不向量化，只走 SQL 召回）
--        RETURN_ELIGIBILITY_CHECKED importance=0.4（达阈值，向量化）
--        BUSINESS_ACTION_EXECUTED   importance=0.85（必向量化）
--        HIGH_RISK_COMPLAINT        importance=0.9（必向量化）
--   3. created_at 跨度 60 天，覆盖"近期"和"远期"，让 finalScore 的 recency 项有区分度。
--   4. content 含中英文混合、订单号、金额、时间，贴近真实客服场景。
--   5. pii_level 全 LOW（订单号属 LOW，不触发阶段 G 的脱敏）。
--   6. 幂等：用 ON CONFLICT 不适用（事件表无唯一键，append-only 语义），改用临时标记 +
--      DELETE WHERE trace_id='stage-i-mem-seed' 实现可重复执行。
-- ============================================================

-- 清理旧 seed（可重复执行）：通过 trace_id 标记识别本脚本写入的行
DELETE FROM cs_customer_memory_event WHERE trace_id = 'stage-i-mem-seed';

-- 取 RETAIL_MALL 租户的前 3 个客户做载体（不管他们的 BIGSERIAL id 是多少）。
-- 注意：PostgreSQL 的 WITH 只作用于紧跟的一条语句，所以下面 4 个 INSERT 各自带一份 CTE，
-- 而不是全局声明一次。CTE 内联到每个 INSERT 前面，避免"retail_customers does not exist"错误。

-- ============================================================
-- 1. ORDER_QUERIED（6 条，importance=0.3，不向量化）
-- ============================================================
-- 注意：每个 INSERT 都要重复声明 CTE（PostgreSQL 的 WITH 只作用于紧跟的一条语句）。
WITH retail_customers AS (
    SELECT c.id AS customer_id, c.tenant_id, c.customer_no
    FROM cs_customer c
    JOIN cs_tenant t ON t.id = c.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    WHERE c.customer_no IN ('CUST-RETAIL_MALL-00001', 'CUST-RETAIL_MALL-00002', 'CUST-RETAIL_MALL-00003')
),
cust_conv AS (
    SELECT DISTINCT ON (cv.customer_id) cv.customer_id, cv.id AS conversation_id
    FROM cs_conversation cv
    JOIN cs_tenant t ON t.id = cv.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    ORDER BY cv.customer_id, cv.created_at
)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, risk_level, pii_level,
    embedding_status, created_at, updated_at, trace_id
)
SELECT
    rc.tenant_id,
    rc.customer_id,
    cc.conversation_id,
    'TOOL_RESULT'::varchar,
    NULL,
    'ORDER_QUERIED'::varchar,
    'EPISODIC'::varchar,
    v.content,
    v.content_json::jsonb,
    0.95,
    0.30,
    NULL,
    'LOW'::varchar,
    NULL,  -- importance<0.4 不向量化，embedding_status 留 NULL
    v.created_at,
    v.created_at,
    'stage-i-mem-seed'
FROM retail_customers rc
LEFT JOIN cust_conv cc ON cc.customer_id = rc.customer_id
CROSS JOIN (
    VALUES
        -- customer 1：查 3 个不同订单
        ('CUST-RETAIL_MALL-00001',
         '客户查询了订单 RO-20260601-001 的详情，订单金额 1299.00 元，已签收。',
         '{"orderNo":"RO-20260601-001","amount":1299.00,"status":"DELIVERED"}'::text,
         NOW() - INTERVAL '55 days'),
        ('CUST-RETAIL_MALL-00001',
         '客户查询了订单 RO-20260610-014 的物流状态，当前在途，预计 2 天内送达。',
         '{"orderNo":"RO-20260610-014","logisticsStatus":"IN_TRANSIT","etaDays":2}'::text,
         NOW() - INTERVAL '40 days'),
        ('CUST-RETAIL_MALL-00001',
         '客户查询了订单 RO-20260620-007 的详情，订单含 3 件商品，总金额 456.80 元。',
         '{"orderNo":"RO-20260620-007","itemCount":3,"amount":456.80,"status":"PAID"}'::text,
         NOW() - INTERVAL '20 days'),
        -- customer 2：查 2 个订单
        ('CUST-RETAIL_MALL-00002',
         '客户查询了订单 RO-20260605-099 的详情，订单已取消。',
         '{"orderNo":"RO-20260605-099","amount":899.00,"status":"CANCELLED"}'::text,
         NOW() - INTERVAL '35 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户查询了订单 RO-20260625-031 的详情，订单金额 2499.00 元，含家电。',
         '{"orderNo":"RO-20260625-031","amount":2499.00,"category":"APPLIANCE","status":"DELIVERED"}'::text,
         NOW() - INTERVAL '10 days'),
        -- customer 3：查 1 个订单
        ('CUST-RETAIL_MALL-00003',
         '客户查询了订单 RO-20260628-002 的详情，订单金额 159.00 元，小程序下单。',
         '{"orderNo":"RO-20260628-002","amount":159.00,"channel":"MINI_PROGRAM","status":"DELIVERED"}'::text,
         NOW() - INTERVAL '5 days')
) AS v(target_customer_no, content, content_json, created_at)
WHERE rc.customer_no = v.target_customer_no;

-- ============================================================
-- 2. RETURN_ELIGIBILITY_CHECKED（6 条，importance=0.4，向量化）
-- ============================================================
WITH retail_customers AS (
    SELECT c.id AS customer_id, c.tenant_id, c.customer_no
    FROM cs_customer c
    JOIN cs_tenant t ON t.id = c.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    WHERE c.customer_no IN ('CUST-RETAIL_MALL-00001', 'CUST-RETAIL_MALL-00002', 'CUST-RETAIL_MALL-00003')
),
cust_conv AS (
    SELECT DISTINCT ON (cv.customer_id) cv.customer_id, cv.id AS conversation_id
    FROM cs_conversation cv
    JOIN cs_tenant t ON t.id = cv.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    ORDER BY cv.customer_id, cv.created_at
)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, risk_level, pii_level,
    embedding_status, created_at, updated_at, trace_id
)
SELECT
    rc.tenant_id,
    rc.customer_id,
    cc.conversation_id,
    'TOOL_RESULT'::varchar,
    NULL,
    'RETURN_ELIGIBILITY_CHECKED'::varchar,
    'EPISODIC'::varchar,
    v.content,
    v.content_json::jsonb,
    0.95,
    0.40,
    NULL,
    'LOW'::varchar,
    'PENDING'::varchar,  -- 标 PENDING 让阶段 H 的 outbox worker 能补 embedding；seed 不直接生成向量
    v.created_at,
    v.created_at,
    'stage-i-mem-seed'
FROM retail_customers rc
LEFT JOIN cust_conv cc ON cc.customer_id = rc.customer_id
CROSS JOIN (
    VALUES
        ('CUST-RETAIL_MALL-00001',
         '客户检查了订单 RO-20260601-001 的退款资格，结果：符合 7 天无理由退货条件，可退 1299.00 元。',
         '{"orderNo":"RO-20260601-001","eligible":true,"reason":"WITHIN_7_DAYS","refundAmount":1299.00}'::text,
         NOW() - INTERVAL '54 days'),
        ('CUST-RETAIL_MALL-00001',
         '客户检查了订单 RO-20260620-007 的退款资格，结果：超过 7 天但符合质量问题退货，需提供凭证。',
         '{"orderNo":"RO-20260620-007","eligible":true,"reason":"QUALITY_ISSUE","requiresEvidence":true}'::text,
         NOW() - INTERVAL '19 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户检查了订单 RO-20260605-099 的退款资格，结果：订单已取消，无需退款。',
         '{"orderNo":"RO-20260605-099","eligible":false,"reason":"ALREADY_CANCELLED"}'::text,
         NOW() - INTERVAL '34 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户检查了订单 RO-20260625-031 的退款资格，结果：家电类不支持无理由退货，仅支持质量问题。',
         '{"orderNo":"RO-20260625-031","eligible":false,"reason":"CATEGORY_NOT_SUPPORTED","category":"APPLIANCE"}'::text,
         NOW() - INTERVAL '9 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户检查了订单 RO-20260628-002 的退款资格，结果：符合退货条件，可退 159.00 元。',
         '{"orderNo":"RO-20260628-002","eligible":true,"reason":"WITHIN_7_DAYS","refundAmount":159.00}'::text,
         NOW() - INTERVAL '4 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户检查了订单 RO-20260622-088 的退款资格，结果：部分商品符合退货条件。',
         '{"orderNo":"RO-20260622-088","eligible":true,"reason":"PARTIAL_RETURN","refundAmount":79.50}'::text,
         NOW() - INTERVAL '12 days')
) AS v(target_customer_no, content, content_json, created_at)
WHERE rc.customer_no = v.target_customer_no;

-- ============================================================
-- 3. BUSINESS_ACTION_EXECUTED（6 条，importance=0.85，向量化，最可信）
-- ============================================================
WITH retail_customers AS (
    SELECT c.id AS customer_id, c.tenant_id, c.customer_no
    FROM cs_customer c
    JOIN cs_tenant t ON t.id = c.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    WHERE c.customer_no IN ('CUST-RETAIL_MALL-00001', 'CUST-RETAIL_MALL-00002', 'CUST-RETAIL_MALL-00003')
),
cust_conv AS (
    SELECT DISTINCT ON (cv.customer_id) cv.customer_id, cv.id AS conversation_id
    FROM cs_conversation cv
    JOIN cs_tenant t ON t.id = cv.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    ORDER BY cv.customer_id, cv.created_at
)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, risk_level, pii_level,
    embedding_status, created_at, updated_at, trace_id
)
SELECT
    rc.tenant_id,
    NULL,  -- BUSINESS_ACTION 的 CsBusinessActionEntity 无 customerId（阶段 B 设计），seed 也按此保持
    cc.conversation_id,
    'BUSINESS_ACTION'::varchar,
    NULL,
    'BUSINESS_ACTION_EXECUTED'::varchar,
    'EPISODIC'::varchar,
    v.content,
    v.content_json::jsonb,
    1.00,
    0.85,
    NULL,
    'LOW'::varchar,
    'PENDING'::varchar,
    v.created_at,
    v.created_at,
    'stage-i-mem-seed'
FROM retail_customers rc
LEFT JOIN cust_conv cc ON cc.customer_id = rc.customer_id
CROSS JOIN (
    VALUES
        ('CUST-RETAIL_MALL-00001',
         '客户订单 RO-20260601-001 的售后单已创建，售后单号 AS-20260611-001，退款 1299.00 元。',
         '{"orderNo":"RO-20260601-001","actionType":"CREATE_AFTER_SALES","afterSalesNo":"AS-20260611-001","amount":1299.00,"success":true}'::text,
         NOW() - INTERVAL '50 days'),
        ('CUST-RETAIL_MALL-00001',
         '客户订单 RO-20260620-007 的售后退款已执行成功，退款 456.80 元。',
         '{"orderNo":"RO-20260620-007","actionType":"EXECUTE_REFUND","amount":456.80,"success":true}'::text,
         NOW() - INTERVAL '15 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户订单 RO-20260625-031 已发放补偿优惠券，券号 COUPON-20260626-005，面值 200 元。',
         '{"orderNo":"RO-20260625-031","actionType":"ISSUE_COUPON","couponNo":"COUPON-20260626-005","faceValue":200.00,"success":true}'::text,
         NOW() - INTERVAL '8 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户订单 RO-20260605-099 的退货物流单已生成，物流单号 RL-20260701-012。',
         '{"orderNo":"RO-20260605-099","actionType":"CREATE_RETURN_LOGISTICS","logisticsNo":"RL-20260701-012","success":true}'::text,
         NOW() - INTERVAL '3 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户订单 RO-20260628-002 的售后单已创建，售后单号 AS-20260702-007，退款 159.00 元。',
         '{"orderNo":"RO-20260628-002","actionType":"CREATE_AFTER_SALES","afterSalesNo":"AS-20260702-007","amount":159.00,"success":true}'::text,
         NOW() - INTERVAL '2 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户订单 RO-20260622-088 的部分退货已执行，退款 79.50 元。',
         '{"orderNo":"RO-20260622-088","actionType":"EXECUTE_REFUND","amount":79.50,"success":true}'::text,
         NOW() - INTERVAL '11 days')
) AS v(target_customer_no, content, content_json, created_at)
WHERE rc.customer_no = v.target_customer_no;

-- ============================================================
-- 4. HIGH_RISK_COMPLAINT（6 条，importance=0.9，向量化，已转人工建单）
-- ============================================================
WITH retail_customers AS (
    SELECT c.id AS customer_id, c.tenant_id, c.customer_no
    FROM cs_customer c
    JOIN cs_tenant t ON t.id = c.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    WHERE c.customer_no IN ('CUST-RETAIL_MALL-00001', 'CUST-RETAIL_MALL-00002', 'CUST-RETAIL_MALL-00003')
),
cust_conv AS (
    SELECT DISTINCT ON (cv.customer_id) cv.customer_id, cv.id AS conversation_id
    FROM cs_conversation cv
    JOIN cs_tenant t ON t.id = cv.tenant_id AND t.tenant_code = 'RETAIL_MALL'
    ORDER BY cv.customer_id, cv.created_at
)
INSERT INTO cs_customer_memory_event (
    tenant_id, customer_id, conversation_id, source_type, source_id, event_type, memory_level,
    content, content_json, confidence, importance, risk_level, pii_level,
    embedding_status, created_at, updated_at, trace_id
)
SELECT
    rc.tenant_id,
    rc.customer_id,
    cc.conversation_id,
    'RISK_EVENT'::varchar,
    NULL,
    'HIGH_RISK_COMPLAINT'::varchar,
    'EPISODIC'::varchar,
    v.content,
    v.content_json::jsonb,
    0.90,
    0.90,
    'HIGH'::varchar,
    'LOW'::varchar,
    'PENDING'::varchar,
    v.created_at,
    v.created_at,
    'stage-i-mem-seed'
FROM retail_customers rc
LEFT JOIN cust_conv cc ON cc.customer_id = rc.customer_id
CROSS JOIN (
    VALUES
        ('CUST-RETAIL_MALL-00001',
         '客户投诉商品质量问题并威胁投诉 12315，已升级为高风险工单 TK-20260612-003。',
         '{"ticketNo":"TK-20260612-003","reason":"QUALITY_COMPLAINT_12315","escalationChannel":"PHONE","riskLevel":"HIGH"}'::text,
         NOW() - INTERVAL '48 days'),
        ('CUST-RETAIL_MALL-00001',
         '客户对售后处理进度强烈不满，要求主管介入，已升级工单 TK-20260621-008。',
         '{"ticketNo":"TK-20260621-008","reason":"AFTER_SALES_DELAY_ESCALATION","riskLevel":"HIGH"}'::text,
         NOW() - INTERVAL '14 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户反映物流破损严重并要求全额退款，已升级工单 TK-20260626-015。',
         '{"ticketNo":"TK-20260626-015","reason":"LOGISTICS_DAMAGE_FULL_REFUND","riskLevel":"HIGH"}'::text,
         NOW() - INTERVAL '7 days'),
        ('CUST-RETAIL_MALL-00002',
         '客户投诉客服态度问题，已升级工单 TK-20260702-021。',
         '{"ticketNo":"TK-20260702-021","reason":"AGENT_ATTITUDE_COMPLAINT","riskLevel":"MEDIUM"}'::text,
         NOW() - INTERVAL '2 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户威胁向消费者协会投诉商品描述不符，已升级工单 TK-20260630-019。',
         '{"ticketNo":"TK-20260630-019","reason":"DESCRIPTION_MISMATCH_COMPLAINT","escalationChannel":"ONLINE","riskLevel":"HIGH"}'::text,
         NOW() - INTERVAL '4 days'),
        ('CUST-RETAIL_MALL-00003',
         '客户多次投诉未解决，已升级为 VIP 客诉工单 TK-20260703-025。',
         '{"ticketNo":"TK-20260703-025","reason":"REPEATED_COMPLAINT_VIP","riskLevel":"HIGH"}'::text,
         NOW() - INTERVAL '1 day')
) AS v(target_customer_no, content, content_json, created_at)
WHERE rc.customer_no = v.target_customer_no;

-- ============================================================
-- 验证：按事件类型统计
-- ============================================================
SELECT
    event_type,
    COUNT(*) AS cnt,
    MIN(importance) AS min_importance,
    MAX(importance) AS max_importance,
    MIN(created_at) AS oldest,
    MAX(created_at) AS newest
FROM cs_customer_memory_event
WHERE trace_id = 'stage-i-mem-seed'
GROUP BY event_type
ORDER BY event_type;
