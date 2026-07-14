-- ============================================================
-- 智能客服 Agent 平台行业功能域 Schema（PostgreSQL）
-- ============================================================
--
-- 前置依赖：
--   必须先执行 docs/sql/customer-service-schema.sql
--
-- 当前范围：
--   1. 电商售后
--   2. 工单自动分流
--   3. 客服 Copilot
--   4. 投诉与舆情升级
--   5. 预约 / 改约 / 取消
--   6. 金融 / 保险进度查询
--   7. SaaS / IT 故障排查
--   8. 政务 / 政策咨询
--   9. 主动服务提醒扩展
--   10. 质检与客服绩效分析扩展
--
-- 设计原则：
--   1. 不写 DROP TABLE，避免误执行导致数据丢失。
--   2. 所有行业表都带 tenant_id。
--   3. 所有表和字段都写 COMMENT。
--   4. 业务唯一约束默认使用 tenant_id + business_no/code。
--   5. 行业表通过 customer/conversation/ticket/business_action 等基础域表形成闭环。
-- ============================================================

-- ============================================================
-- 1. 电商售后：订单、物流、售后、退款、发票、优惠券
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_retail_order (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id     BIGINT REFERENCES cs_customer(id),
    order_no        VARCHAR(64) NOT NULL,
    order_status    VARCHAR(32) NOT NULL,
    payment_status  VARCHAR(32) NOT NULL,
    fulfillment_status VARCHAR(32) NOT NULL,
    order_amount    NUMERIC(14,2) NOT NULL,
    paid_amount     NUMERIC(14,2) NOT NULL DEFAULT 0,
    currency        VARCHAR(16) NOT NULL DEFAULT 'CNY',
    paid_at         TIMESTAMP,
    shipped_at      TIMESTAMP,
    delivered_at    TIMESTAMP,
    cancelled_at    TIMESTAMP,
    receiver_region VARCHAR(128),
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by      BIGINT,
    updated_by      BIGINT,
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_retail_order_no UNIQUE (tenant_id, order_no)
);

COMMENT ON TABLE cs_retail_order IS '电商订单主表：保存客户订单的金额、支付、履约和收货区域等信息。';
COMMENT ON COLUMN cs_retail_order.id IS '订单主键。';
COMMENT ON COLUMN cs_retail_order.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_order.customer_id IS '下单客户 ID。';
COMMENT ON COLUMN cs_retail_order.order_no IS '租户内订单号。';
COMMENT ON COLUMN cs_retail_order.order_status IS '订单状态：CREATED、PAID、SHIPPED、DELIVERED、CANCELLED、REFUNDED。';
COMMENT ON COLUMN cs_retail_order.payment_status IS '支付状态：UNPAID、PAID、PARTIAL_REFUNDED、REFUNDED、FAILED。';
COMMENT ON COLUMN cs_retail_order.fulfillment_status IS '履约状态：PENDING、PROCESSING、SHIPPED、DELIVERED、FAILED。';
COMMENT ON COLUMN cs_retail_order.order_amount IS '订单应付金额。';
COMMENT ON COLUMN cs_retail_order.paid_amount IS '订单实付金额。';
COMMENT ON COLUMN cs_retail_order.currency IS '币种，例如 CNY。';
COMMENT ON COLUMN cs_retail_order.paid_at IS '支付时间。';
COMMENT ON COLUMN cs_retail_order.shipped_at IS '发货时间。';
COMMENT ON COLUMN cs_retail_order.delivered_at IS '签收时间。';
COMMENT ON COLUMN cs_retail_order.cancelled_at IS '取消时间。';
COMMENT ON COLUMN cs_retail_order.receiver_region IS '脱敏后的收货区域，不保存详细地址。';
COMMENT ON COLUMN cs_retail_order.metadata IS '订单扩展信息，例如活动、渠道、商品品类统计。';
COMMENT ON COLUMN cs_retail_order.created_at IS '订单创建时间。';
COMMENT ON COLUMN cs_retail_order.updated_at IS '订单最后更新时间。';
COMMENT ON COLUMN cs_retail_order.created_by IS '创建人 ID，系统导入可为空。';
COMMENT ON COLUMN cs_retail_order.updated_by IS '最后更新人 ID。';
COMMENT ON COLUMN cs_retail_order.trace_id IS '订单链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_order_customer ON cs_retail_order(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_retail_order_status ON cs_retail_order(tenant_id, order_status, created_at);

CREATE TABLE IF NOT EXISTS cs_retail_order_item (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    order_id        BIGINT NOT NULL REFERENCES cs_retail_order(id) ON DELETE CASCADE,
    order_no        VARCHAR(64) NOT NULL,
    sku_code        VARCHAR(128) NOT NULL,
    sku_name        VARCHAR(512) NOT NULL,
    category_code   VARCHAR(128),
    category_name   VARCHAR(256),
    quantity        INT NOT NULL,
    unit_price      NUMERIC(14,2) NOT NULL,
    item_amount     NUMERIC(14,2) NOT NULL,
    refundable_qty  INT NOT NULL DEFAULT 0,
    item_status     VARCHAR(32) NOT NULL,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_retail_order_item IS '电商订单商品明细表：保存订单中的 SKU、数量、金额和可退数量。';
COMMENT ON COLUMN cs_retail_order_item.id IS '订单商品明细主键。';
COMMENT ON COLUMN cs_retail_order_item.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_order_item.order_id IS '订单 ID。';
COMMENT ON COLUMN cs_retail_order_item.order_no IS '冗余订单号，便于排查和数据生成。';
COMMENT ON COLUMN cs_retail_order_item.sku_code IS 'SKU 编码。';
COMMENT ON COLUMN cs_retail_order_item.sku_name IS 'SKU 名称。';
COMMENT ON COLUMN cs_retail_order_item.category_code IS '商品类目编码。';
COMMENT ON COLUMN cs_retail_order_item.category_name IS '商品类目名称。';
COMMENT ON COLUMN cs_retail_order_item.quantity IS '购买数量。';
COMMENT ON COLUMN cs_retail_order_item.unit_price IS '商品单价。';
COMMENT ON COLUMN cs_retail_order_item.item_amount IS '商品行总金额。';
COMMENT ON COLUMN cs_retail_order_item.refundable_qty IS '当前可退数量。';
COMMENT ON COLUMN cs_retail_order_item.item_status IS '明细状态：NORMAL、RETURNING、RETURNED、EXCHANGED、CANCELLED。';
COMMENT ON COLUMN cs_retail_order_item.metadata IS '商品明细扩展信息。';
COMMENT ON COLUMN cs_retail_order_item.created_at IS '明细创建时间。';
COMMENT ON COLUMN cs_retail_order_item.updated_at IS '明细最后更新时间。';
COMMENT ON COLUMN cs_retail_order_item.trace_id IS '明细链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_item_order ON cs_retail_order_item(tenant_id, order_id);
CREATE INDEX IF NOT EXISTS idx_cs_retail_item_sku ON cs_retail_order_item(tenant_id, sku_code);

CREATE TABLE IF NOT EXISTS cs_retail_logistics (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    order_id        BIGINT NOT NULL REFERENCES cs_retail_order(id) ON DELETE CASCADE,
    logistics_no    VARCHAR(128) NOT NULL,
    carrier_code    VARCHAR(64) NOT NULL,
    carrier_name    VARCHAR(128) NOT NULL,
    logistics_status VARCHAR(32) NOT NULL,
    latest_node     VARCHAR(512),
    latest_event_at TIMESTAMP,
    estimated_arrival_at TIMESTAMP,
    delay_minutes   INT,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_retail_logistics_no UNIQUE (tenant_id, logistics_no)
);

COMMENT ON TABLE cs_retail_logistics IS '电商物流记录表：保存订单物流单号、承运商、最新轨迹和延迟情况。';
COMMENT ON COLUMN cs_retail_logistics.id IS '物流记录主键。';
COMMENT ON COLUMN cs_retail_logistics.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_logistics.order_id IS '订单 ID。';
COMMENT ON COLUMN cs_retail_logistics.logistics_no IS '租户内物流单号。';
COMMENT ON COLUMN cs_retail_logistics.carrier_code IS '承运商编码。';
COMMENT ON COLUMN cs_retail_logistics.carrier_name IS '承运商名称。';
COMMENT ON COLUMN cs_retail_logistics.logistics_status IS '物流状态：CREATED、IN_TRANSIT、DELAYED、DELIVERED、FAILED、RETURNED。';
COMMENT ON COLUMN cs_retail_logistics.latest_node IS '最新物流节点摘要。';
COMMENT ON COLUMN cs_retail_logistics.latest_event_at IS '最新物流事件时间。';
COMMENT ON COLUMN cs_retail_logistics.estimated_arrival_at IS '预计送达时间。';
COMMENT ON COLUMN cs_retail_logistics.delay_minutes IS '延迟分钟数，用于主动提醒。';
COMMENT ON COLUMN cs_retail_logistics.metadata IS '物流扩展信息，例如轨迹数组、异常原因。';
COMMENT ON COLUMN cs_retail_logistics.created_at IS '物流记录创建时间。';
COMMENT ON COLUMN cs_retail_logistics.updated_at IS '物流记录最后更新时间。';
COMMENT ON COLUMN cs_retail_logistics.trace_id IS '物流链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_logistics_order ON cs_retail_logistics(tenant_id, order_id);
CREATE INDEX IF NOT EXISTS idx_cs_retail_logistics_status ON cs_retail_logistics(tenant_id, logistics_status, latest_event_at);

CREATE TABLE IF NOT EXISTS cs_retail_after_sales_case (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    after_sales_no    VARCHAR(64) NOT NULL,
    order_id          BIGINT NOT NULL REFERENCES cs_retail_order(id),
    customer_id       BIGINT REFERENCES cs_customer(id),
    ticket_id         BIGINT REFERENCES cs_ticket(id),
    case_type         VARCHAR(32) NOT NULL,
    case_status       VARCHAR(32) NOT NULL,
    reason_code       VARCHAR(64),
    reason_text       TEXT,
    requested_amount  NUMERIC(14,2),
    approved_amount   NUMERIC(14,2),
    requested_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    reviewed_at       TIMESTAMP,
    completed_at      TIMESTAMP,
    metadata          JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by        BIGINT,
    updated_by        BIGINT,
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_retail_after_sales_no UNIQUE (tenant_id, after_sales_no)
);

COMMENT ON TABLE cs_retail_after_sales_case IS '电商售后单表：记录退货、换货、退款等售后申请。';
COMMENT ON COLUMN cs_retail_after_sales_case.id IS '售后单主键。';
COMMENT ON COLUMN cs_retail_after_sales_case.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.after_sales_no IS '租户内售后单号。';
COMMENT ON COLUMN cs_retail_after_sales_case.order_id IS '关联订单 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.case_type IS '售后类型：RETURN、EXCHANGE、REFUND、REPAIR。';
COMMENT ON COLUMN cs_retail_after_sales_case.case_status IS '售后状态：REQUESTED、REVIEWING、APPROVED、REJECTED、PROCESSING、COMPLETED、CANCELLED。';
COMMENT ON COLUMN cs_retail_after_sales_case.reason_code IS '售后原因编码。';
COMMENT ON COLUMN cs_retail_after_sales_case.reason_text IS '售后原因描述。';
COMMENT ON COLUMN cs_retail_after_sales_case.requested_amount IS '申请金额。';
COMMENT ON COLUMN cs_retail_after_sales_case.approved_amount IS '审批通过金额。';
COMMENT ON COLUMN cs_retail_after_sales_case.requested_at IS '售后申请时间。';
COMMENT ON COLUMN cs_retail_after_sales_case.reviewed_at IS '审核时间。';
COMMENT ON COLUMN cs_retail_after_sales_case.completed_at IS '完成时间。';
COMMENT ON COLUMN cs_retail_after_sales_case.metadata IS '售后扩展信息，例如凭证、退货物流、规则判断。';
COMMENT ON COLUMN cs_retail_after_sales_case.created_at IS '售后记录创建时间。';
COMMENT ON COLUMN cs_retail_after_sales_case.updated_at IS '售后记录最后更新时间。';
COMMENT ON COLUMN cs_retail_after_sales_case.created_by IS '创建人 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.updated_by IS '最后更新人 ID。';
COMMENT ON COLUMN cs_retail_after_sales_case.trace_id IS '售后链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_after_sales_order ON cs_retail_after_sales_case(tenant_id, order_id);
CREATE INDEX IF NOT EXISTS idx_cs_retail_after_sales_status ON cs_retail_after_sales_case(tenant_id, case_status, requested_at);

CREATE TABLE IF NOT EXISTS cs_retail_refund (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    refund_no         VARCHAR(64) NOT NULL,
    after_sales_id    BIGINT REFERENCES cs_retail_after_sales_case(id),
    order_id          BIGINT NOT NULL REFERENCES cs_retail_order(id),
    business_action_id BIGINT REFERENCES cs_business_action(id),
    refund_status     VARCHAR(32) NOT NULL,
    refund_amount     NUMERIC(14,2) NOT NULL,
    refund_channel    VARCHAR(64),
    approved_by       BIGINT,
    approved_at       TIMESTAMP,
    paid_at           TIMESTAMP,
    failed_reason     TEXT,
    metadata          JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_retail_refund_no UNIQUE (tenant_id, refund_no)
);

COMMENT ON TABLE cs_retail_refund IS '电商退款记录表：记录退款审批、支付、失败原因和动作关联。';
COMMENT ON COLUMN cs_retail_refund.id IS '退款主键。';
COMMENT ON COLUMN cs_retail_refund.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_refund.refund_no IS '租户内退款单号。';
COMMENT ON COLUMN cs_retail_refund.after_sales_id IS '关联售后单 ID。';
COMMENT ON COLUMN cs_retail_refund.order_id IS '关联订单 ID。';
COMMENT ON COLUMN cs_retail_refund.business_action_id IS '关联业务动作 ID。';
COMMENT ON COLUMN cs_retail_refund.refund_status IS '退款状态：PENDING、APPROVED、PAYING、PAID、FAILED、CANCELLED。';
COMMENT ON COLUMN cs_retail_refund.refund_amount IS '退款金额。';
COMMENT ON COLUMN cs_retail_refund.refund_channel IS '退款渠道，例如 ORIGINAL_ROUTE、COUPON、MANUAL。';
COMMENT ON COLUMN cs_retail_refund.approved_by IS '退款审批人 ID。';
COMMENT ON COLUMN cs_retail_refund.approved_at IS '退款审批时间。';
COMMENT ON COLUMN cs_retail_refund.paid_at IS '退款支付完成时间。';
COMMENT ON COLUMN cs_retail_refund.failed_reason IS '退款失败原因。';
COMMENT ON COLUMN cs_retail_refund.metadata IS '退款扩展信息，例如支付网关响应摘要。';
COMMENT ON COLUMN cs_retail_refund.created_at IS '退款记录创建时间。';
COMMENT ON COLUMN cs_retail_refund.updated_at IS '退款记录最后更新时间。';
COMMENT ON COLUMN cs_retail_refund.trace_id IS '退款链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_refund_order ON cs_retail_refund(tenant_id, order_id);
CREATE INDEX IF NOT EXISTS idx_cs_retail_refund_status ON cs_retail_refund(tenant_id, refund_status, created_at);

CREATE TABLE IF NOT EXISTS cs_retail_invoice_request (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NOT NULL REFERENCES cs_tenant(id),
    invoice_no       VARCHAR(64) NOT NULL,
    order_id         BIGINT NOT NULL REFERENCES cs_retail_order(id),
    customer_id      BIGINT REFERENCES cs_customer(id),
    ticket_id        BIGINT REFERENCES cs_ticket(id),
    invoice_type     VARCHAR(32) NOT NULL,
    invoice_status   VARCHAR(32) NOT NULL,
    title_masked     VARCHAR(256),
    tax_no_masked    VARCHAR(128),
    amount           NUMERIC(14,2) NOT NULL,
    requested_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    issued_at        TIMESTAMP,
    failed_reason    TEXT,
    metadata         JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at       TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id         VARCHAR(128),
    CONSTRAINT uk_cs_retail_invoice_no UNIQUE (tenant_id, invoice_no)
);

COMMENT ON TABLE cs_retail_invoice_request IS '电商发票补开申请表：记录发票类型、金额、状态和脱敏抬头信息。';
COMMENT ON COLUMN cs_retail_invoice_request.id IS '发票申请主键。';
COMMENT ON COLUMN cs_retail_invoice_request.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_invoice_request.invoice_no IS '租户内发票申请号。';
COMMENT ON COLUMN cs_retail_invoice_request.order_id IS '关联订单 ID。';
COMMENT ON COLUMN cs_retail_invoice_request.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_retail_invoice_request.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_retail_invoice_request.invoice_type IS '发票类型：PERSONAL、COMPANY、VAT_SPECIAL。';
COMMENT ON COLUMN cs_retail_invoice_request.invoice_status IS '发票状态：REQUESTED、ISSUING、ISSUED、FAILED、CANCELLED。';
COMMENT ON COLUMN cs_retail_invoice_request.title_masked IS '脱敏发票抬头。';
COMMENT ON COLUMN cs_retail_invoice_request.tax_no_masked IS '脱敏税号。';
COMMENT ON COLUMN cs_retail_invoice_request.amount IS '发票金额。';
COMMENT ON COLUMN cs_retail_invoice_request.requested_at IS '申请时间。';
COMMENT ON COLUMN cs_retail_invoice_request.issued_at IS '开票完成时间。';
COMMENT ON COLUMN cs_retail_invoice_request.failed_reason IS '开票失败原因。';
COMMENT ON COLUMN cs_retail_invoice_request.metadata IS '发票扩展信息。';
COMMENT ON COLUMN cs_retail_invoice_request.created_at IS '记录创建时间。';
COMMENT ON COLUMN cs_retail_invoice_request.updated_at IS '记录最后更新时间。';
COMMENT ON COLUMN cs_retail_invoice_request.trace_id IS '发票申请链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_invoice_status ON cs_retail_invoice_request(tenant_id, invoice_status, requested_at);

CREATE TABLE IF NOT EXISTS cs_retail_coupon_compensation (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    compensation_no   VARCHAR(64) NOT NULL,
    customer_id       BIGINT NOT NULL REFERENCES cs_customer(id),
    ticket_id         BIGINT REFERENCES cs_ticket(id),
    business_action_id BIGINT REFERENCES cs_business_action(id),
    coupon_code       VARCHAR(128) NOT NULL,
    coupon_name       VARCHAR(256) NOT NULL,
    coupon_amount     NUMERIC(14,2) NOT NULL,
    compensation_status VARCHAR(32) NOT NULL,
    reason_code       VARCHAR(64),
    issued_at         TIMESTAMP,
    expires_at        TIMESTAMP,
    metadata          JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_retail_compensation_no UNIQUE (tenant_id, compensation_no)
);

COMMENT ON TABLE cs_retail_coupon_compensation IS '电商优惠券补偿表：记录客服补偿用户的优惠券发放情况。';
COMMENT ON COLUMN cs_retail_coupon_compensation.id IS '优惠券补偿主键。';
COMMENT ON COLUMN cs_retail_coupon_compensation.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_retail_coupon_compensation.compensation_no IS '租户内补偿单号。';
COMMENT ON COLUMN cs_retail_coupon_compensation.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_retail_coupon_compensation.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_retail_coupon_compensation.business_action_id IS '关联业务动作 ID。';
COMMENT ON COLUMN cs_retail_coupon_compensation.coupon_code IS '优惠券编码。';
COMMENT ON COLUMN cs_retail_coupon_compensation.coupon_name IS '优惠券名称。';
COMMENT ON COLUMN cs_retail_coupon_compensation.coupon_amount IS '优惠券面额。';
COMMENT ON COLUMN cs_retail_coupon_compensation.compensation_status IS '补偿状态：PENDING、ISSUED、FAILED、CANCELLED、EXPIRED。';
COMMENT ON COLUMN cs_retail_coupon_compensation.reason_code IS '补偿原因编码。';
COMMENT ON COLUMN cs_retail_coupon_compensation.issued_at IS '发放时间。';
COMMENT ON COLUMN cs_retail_coupon_compensation.expires_at IS '优惠券过期时间。';
COMMENT ON COLUMN cs_retail_coupon_compensation.metadata IS '补偿扩展信息。';
COMMENT ON COLUMN cs_retail_coupon_compensation.created_at IS '记录创建时间。';
COMMENT ON COLUMN cs_retail_coupon_compensation.updated_at IS '记录最后更新时间。';
COMMENT ON COLUMN cs_retail_coupon_compensation.trace_id IS '补偿链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_retail_coupon_customer ON cs_retail_coupon_compensation(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_retail_coupon_status ON cs_retail_coupon_compensation(tenant_id, compensation_status, created_at);

-- ============================================================
-- 2. 工单自动分流
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_ticket_routing_rule (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    rule_code       VARCHAR(64) NOT NULL,
    rule_name       VARCHAR(128) NOT NULL,
    rule_status     VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    priority        INT NOT NULL DEFAULT 100,
    match_condition JSONB NOT NULL DEFAULT '{}'::JSONB,
    target_queue_id BIGINT REFERENCES cs_support_queue(id),
    target_priority VARCHAR(32),
    target_risk_level VARCHAR(32),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    created_by      BIGINT,
    updated_by      BIGINT,
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_ticket_routing_rule UNIQUE (tenant_id, rule_code)
);

COMMENT ON TABLE cs_ticket_routing_rule IS '工单分流规则表：按意图、风险、情绪、渠道、业务类型等条件自动分配队列和优先级。';
COMMENT ON COLUMN cs_ticket_routing_rule.id IS '分流规则主键。';
COMMENT ON COLUMN cs_ticket_routing_rule.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_routing_rule.rule_code IS '租户内规则编码。';
COMMENT ON COLUMN cs_ticket_routing_rule.rule_name IS '规则名称。';
COMMENT ON COLUMN cs_ticket_routing_rule.rule_status IS '规则状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_ticket_routing_rule.priority IS '规则优先级，数值越小优先级越高。';
COMMENT ON COLUMN cs_ticket_routing_rule.match_condition IS '匹配条件 JSON，例如 intent、risk_level、sentiment、channel。';
COMMENT ON COLUMN cs_ticket_routing_rule.target_queue_id IS '命中规则后的目标队列 ID。';
COMMENT ON COLUMN cs_ticket_routing_rule.target_priority IS '命中规则后的工单优先级。';
COMMENT ON COLUMN cs_ticket_routing_rule.target_risk_level IS '命中规则后的风险等级。';
COMMENT ON COLUMN cs_ticket_routing_rule.created_at IS '规则创建时间。';
COMMENT ON COLUMN cs_ticket_routing_rule.updated_at IS '规则最后更新时间。';
COMMENT ON COLUMN cs_ticket_routing_rule.created_by IS '创建规则的操作人 ID。';
COMMENT ON COLUMN cs_ticket_routing_rule.updated_by IS '最后更新规则的操作人 ID。';
COMMENT ON COLUMN cs_ticket_routing_rule.trace_id IS '分流规则链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_routing_rule_tenant_status ON cs_ticket_routing_rule(tenant_id, rule_status, priority);

CREATE TABLE IF NOT EXISTS cs_ticket_routing_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    conversation_id BIGINT REFERENCES cs_conversation(id),
    matched_rule_id BIGINT REFERENCES cs_ticket_routing_rule(id),
    input_json      JSONB NOT NULL DEFAULT '{}'::JSONB,
    routing_result  JSONB NOT NULL DEFAULT '{}'::JSONB,
    routed_queue_id BIGINT REFERENCES cs_support_queue(id),
    routed_agent_id BIGINT REFERENCES cs_user(id),
    routing_status  VARCHAR(32) NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_ticket_routing_log IS '工单分流日志表：记录每次自动分流的输入、命中规则和分流结果。';
COMMENT ON COLUMN cs_ticket_routing_log.id IS '分流日志主键。';
COMMENT ON COLUMN cs_ticket_routing_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.ticket_id IS '被分流工单 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.matched_rule_id IS '命中的分流规则 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.input_json IS '分流输入 JSON，例如 intent、sentiment、risk、channel。';
COMMENT ON COLUMN cs_ticket_routing_log.routing_result IS '分流结果 JSON。';
COMMENT ON COLUMN cs_ticket_routing_log.routed_queue_id IS '分流目标队列 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.routed_agent_id IS '分流目标客服 ID。';
COMMENT ON COLUMN cs_ticket_routing_log.routing_status IS '分流状态：MATCHED、NO_MATCH、FAILED。';
COMMENT ON COLUMN cs_ticket_routing_log.created_at IS '分流发生时间。';
COMMENT ON COLUMN cs_ticket_routing_log.trace_id IS '分流链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_ticket_routing_log_tenant_ticket ON cs_ticket_routing_log(tenant_id, ticket_id, created_at);

-- ============================================================
-- 3. 客服 Copilot
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_copilot_suggestion (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    conversation_id BIGINT REFERENCES cs_conversation(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    agent_id        BIGINT REFERENCES cs_user(id),
    suggestion_type VARCHAR(64) NOT NULL,
    suggestion_text TEXT NOT NULL,
    citation_json   JSONB NOT NULL DEFAULT '[]'::JSONB,
    confidence      NUMERIC(5,4),
    suggestion_status VARCHAR(32) NOT NULL DEFAULT 'GENERATED',
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_copilot_suggestion IS '客服 Copilot 建议表：保存推荐回复、下一步动作、会话摘要等建议。';
COMMENT ON COLUMN cs_copilot_suggestion.id IS 'Copilot 建议主键。';
COMMENT ON COLUMN cs_copilot_suggestion.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_copilot_suggestion.conversation_id IS '关联会话 ID。';
COMMENT ON COLUMN cs_copilot_suggestion.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_copilot_suggestion.agent_id IS '接收建议的客服 ID。';
COMMENT ON COLUMN cs_copilot_suggestion.suggestion_type IS '建议类型：REPLY、SUMMARY、NEXT_ACTION、REWRITE、KNOWLEDGE_REFERENCE。';
COMMENT ON COLUMN cs_copilot_suggestion.suggestion_text IS '建议正文。';
COMMENT ON COLUMN cs_copilot_suggestion.citation_json IS '建议引用来源 JSON。';
COMMENT ON COLUMN cs_copilot_suggestion.confidence IS '建议置信度，0-1。';
COMMENT ON COLUMN cs_copilot_suggestion.suggestion_status IS '建议状态：GENERATED、ACCEPTED、EDITED、REJECTED、EXPIRED。';
COMMENT ON COLUMN cs_copilot_suggestion.created_at IS '建议生成时间。';
COMMENT ON COLUMN cs_copilot_suggestion.trace_id IS '建议生成链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_copilot_suggestion_tenant_ticket ON cs_copilot_suggestion(tenant_id, ticket_id, created_at);

CREATE TABLE IF NOT EXISTS cs_copilot_feedback (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    suggestion_id  BIGINT NOT NULL REFERENCES cs_copilot_suggestion(id) ON DELETE CASCADE,
    agent_id       BIGINT REFERENCES cs_user(id),
    feedback_type  VARCHAR(32) NOT NULL,
    edited_text    TEXT,
    feedback_reason TEXT,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128)
);

COMMENT ON TABLE cs_copilot_feedback IS '客服 Copilot 反馈表：记录客服对建议的采纳、编辑、拒绝和原因。';
COMMENT ON COLUMN cs_copilot_feedback.id IS '反馈主键。';
COMMENT ON COLUMN cs_copilot_feedback.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_copilot_feedback.suggestion_id IS 'Copilot 建议 ID。';
COMMENT ON COLUMN cs_copilot_feedback.agent_id IS '反馈客服 ID。';
COMMENT ON COLUMN cs_copilot_feedback.feedback_type IS '反馈类型：ACCEPTED、EDITED、REJECTED。';
COMMENT ON COLUMN cs_copilot_feedback.edited_text IS '客服编辑后的文本。';
COMMENT ON COLUMN cs_copilot_feedback.feedback_reason IS '拒绝或修改原因。';
COMMENT ON COLUMN cs_copilot_feedback.created_at IS '反馈时间。';
COMMENT ON COLUMN cs_copilot_feedback.trace_id IS '反馈链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_similar_ticket_match (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    source_ticket_id BIGINT NOT NULL REFERENCES cs_ticket(id),
    matched_ticket_id BIGINT NOT NULL REFERENCES cs_ticket(id),
    match_score     NUMERIC(8,6) NOT NULL,
    match_reason    TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_similar_ticket_match IS '相似工单匹配表：记录 Copilot 为当前工单找到的历史相似工单。';
COMMENT ON COLUMN cs_similar_ticket_match.id IS '匹配记录主键。';
COMMENT ON COLUMN cs_similar_ticket_match.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_similar_ticket_match.source_ticket_id IS '当前工单 ID。';
COMMENT ON COLUMN cs_similar_ticket_match.matched_ticket_id IS '匹配到的历史工单 ID。';
COMMENT ON COLUMN cs_similar_ticket_match.match_score IS '相似度分数。';
COMMENT ON COLUMN cs_similar_ticket_match.match_reason IS '匹配原因说明。';
COMMENT ON COLUMN cs_similar_ticket_match.created_at IS '匹配时间。';
COMMENT ON COLUMN cs_similar_ticket_match.trace_id IS '匹配链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_similar_ticket_source ON cs_similar_ticket_match(tenant_id, source_ticket_id, match_score DESC);

-- ============================================================
-- 4. 投诉与舆情升级
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_complaint_case (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL REFERENCES cs_tenant(id),
    complaint_no      VARCHAR(64) NOT NULL,
    customer_id       BIGINT REFERENCES cs_customer(id),
    conversation_id   BIGINT REFERENCES cs_conversation(id),
    ticket_id         BIGINT REFERENCES cs_ticket(id),
    complaint_channel VARCHAR(64) NOT NULL,
    complaint_type    VARCHAR(64) NOT NULL,
    complaint_status  VARCHAR(32) NOT NULL,
    risk_level        VARCHAR(32) NOT NULL,
    complaint_summary TEXT NOT NULL,
    resolution_summary TEXT,
    escalated_to      BIGINT REFERENCES cs_user(id),
    escalated_at      TIMESTAMP,
    resolved_at       TIMESTAMP,
    metadata          JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id          VARCHAR(128),
    CONSTRAINT uk_cs_complaint_no UNIQUE (tenant_id, complaint_no)
);

COMMENT ON TABLE cs_complaint_case IS '投诉案件表：记录监管投诉、媒体曝光、法律威胁、严重不满等投诉案件。';
COMMENT ON COLUMN cs_complaint_case.id IS '投诉案件主键。';
COMMENT ON COLUMN cs_complaint_case.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_complaint_case.complaint_no IS '租户内投诉案件号。';
COMMENT ON COLUMN cs_complaint_case.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_complaint_case.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_complaint_case.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_complaint_case.complaint_channel IS '投诉渠道：CHAT、PHONE、REGULATOR、SOCIAL_MEDIA、LEGAL。';
COMMENT ON COLUMN cs_complaint_case.complaint_type IS '投诉类型：SERVICE、REFUND、QUALITY、PRIVACY、LEGAL_THREAT、REGULATORY。';
COMMENT ON COLUMN cs_complaint_case.complaint_status IS '投诉状态：OPEN、INVESTIGATING、ESCALATED、RESOLVED、CLOSED。';
COMMENT ON COLUMN cs_complaint_case.risk_level IS '风险等级：LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_complaint_case.complaint_summary IS '投诉摘要。';
COMMENT ON COLUMN cs_complaint_case.resolution_summary IS '处理结果摘要。';
COMMENT ON COLUMN cs_complaint_case.escalated_to IS '升级处理人 ID。';
COMMENT ON COLUMN cs_complaint_case.escalated_at IS '升级时间。';
COMMENT ON COLUMN cs_complaint_case.resolved_at IS '解决时间。';
COMMENT ON COLUMN cs_complaint_case.metadata IS '投诉扩展信息，例如证据、平台链接、监管编号。';
COMMENT ON COLUMN cs_complaint_case.created_at IS '投诉创建时间。';
COMMENT ON COLUMN cs_complaint_case.updated_at IS '投诉最后更新时间。';
COMMENT ON COLUMN cs_complaint_case.trace_id IS '投诉链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_complaint_status ON cs_complaint_case(tenant_id, complaint_status, risk_level);

CREATE TABLE IF NOT EXISTS cs_risk_rule (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    rule_code      VARCHAR(64) NOT NULL,
    rule_name      VARCHAR(128) NOT NULL,
    rule_status    VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    risk_type      VARCHAR(64) NOT NULL,
    risk_level     VARCHAR(32) NOT NULL,
    match_pattern  TEXT,
    match_json     JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_risk_rule UNIQUE (tenant_id, rule_code)
);

COMMENT ON TABLE cs_risk_rule IS '风险规则表：定义投诉、辱骂、曝光、法律威胁等风险识别规则。';
COMMENT ON COLUMN cs_risk_rule.id IS '风险规则主键。';
COMMENT ON COLUMN cs_risk_rule.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_risk_rule.rule_code IS '租户内风险规则编码。';
COMMENT ON COLUMN cs_risk_rule.rule_name IS '风险规则名称。';
COMMENT ON COLUMN cs_risk_rule.rule_status IS '规则状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_risk_rule.risk_type IS '风险类型。';
COMMENT ON COLUMN cs_risk_rule.risk_level IS '命中后的风险等级。';
COMMENT ON COLUMN cs_risk_rule.match_pattern IS '文本匹配模式，例如关键词或正则。';
COMMENT ON COLUMN cs_risk_rule.match_json IS '结构化匹配条件 JSON。';
COMMENT ON COLUMN cs_risk_rule.created_at IS '规则创建时间。';
COMMENT ON COLUMN cs_risk_rule.updated_at IS '规则最后更新时间。';
COMMENT ON COLUMN cs_risk_rule.trace_id IS '风险规则链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_risk_rule_status ON cs_risk_rule(tenant_id, rule_status, risk_level);

CREATE TABLE IF NOT EXISTS cs_risk_escalation (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    risk_event_id   BIGINT REFERENCES cs_risk_event(id),
    complaint_id    BIGINT REFERENCES cs_complaint_case(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    escalation_level VARCHAR(32) NOT NULL,
    escalated_to    BIGINT REFERENCES cs_user(id),
    escalation_status VARCHAR(32) NOT NULL,
    escalation_reason TEXT NOT NULL,
    resolved_at     TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_risk_escalation IS '风险升级记录表：记录高风险会话、投诉或工单升级给主管/专家的过程。';
COMMENT ON COLUMN cs_risk_escalation.id IS '风险升级主键。';
COMMENT ON COLUMN cs_risk_escalation.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_risk_escalation.risk_event_id IS '关联风险事件 ID。';
COMMENT ON COLUMN cs_risk_escalation.complaint_id IS '关联投诉案件 ID。';
COMMENT ON COLUMN cs_risk_escalation.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_risk_escalation.escalation_level IS '升级级别：SUPERVISOR、MANAGER、LEGAL、REGULATORY。';
COMMENT ON COLUMN cs_risk_escalation.escalated_to IS '升级处理人 ID。';
COMMENT ON COLUMN cs_risk_escalation.escalation_status IS '升级状态：OPEN、ACCEPTED、RESOLVED、CANCELLED。';
COMMENT ON COLUMN cs_risk_escalation.escalation_reason IS '升级原因。';
COMMENT ON COLUMN cs_risk_escalation.resolved_at IS '升级处理完成时间。';
COMMENT ON COLUMN cs_risk_escalation.created_at IS '升级创建时间。';
COMMENT ON COLUMN cs_risk_escalation.updated_at IS '升级最后更新时间。';
COMMENT ON COLUMN cs_risk_escalation.trace_id IS '升级链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_risk_escalation_status ON cs_risk_escalation(tenant_id, escalation_status, created_at);

-- ============================================================
-- 5. 预约 / 改约 / 取消
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_appointment_service (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    service_code   VARCHAR(64) NOT NULL,
    service_name   VARCHAR(256) NOT NULL,
    service_type   VARCHAR(64) NOT NULL,
    service_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    duration_minutes INT NOT NULL,
    location_name  VARCHAR(256),
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_appointment_service UNIQUE (tenant_id, service_code)
);

COMMENT ON TABLE cs_appointment_service IS '可预约服务表：定义医疗、本地生活、教育、政务窗口等可预约服务。';
COMMENT ON COLUMN cs_appointment_service.id IS '服务主键。';
COMMENT ON COLUMN cs_appointment_service.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_appointment_service.service_code IS '租户内服务编码。';
COMMENT ON COLUMN cs_appointment_service.service_name IS '服务名称。';
COMMENT ON COLUMN cs_appointment_service.service_type IS '服务类型：MEDICAL、LOCAL_SERVICE、EDUCATION、GOV_WINDOW、REPAIR。';
COMMENT ON COLUMN cs_appointment_service.service_status IS '服务状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_appointment_service.duration_minutes IS '单次服务预计时长，单位分钟。';
COMMENT ON COLUMN cs_appointment_service.location_name IS '服务地点名称。';
COMMENT ON COLUMN cs_appointment_service.metadata IS '服务扩展信息。';
COMMENT ON COLUMN cs_appointment_service.created_at IS '服务创建时间。';
COMMENT ON COLUMN cs_appointment_service.updated_at IS '服务最后更新时间。';
COMMENT ON COLUMN cs_appointment_service.trace_id IS '服务链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_appointment_slot (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    service_id     BIGINT NOT NULL REFERENCES cs_appointment_service(id) ON DELETE CASCADE,
    slot_no        VARCHAR(64) NOT NULL,
    slot_status    VARCHAR(32) NOT NULL,
    start_at       TIMESTAMP NOT NULL,
    end_at         TIMESTAMP NOT NULL,
    capacity       INT NOT NULL DEFAULT 1,
    booked_count   INT NOT NULL DEFAULT 0,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_appointment_slot UNIQUE (tenant_id, slot_no)
);

COMMENT ON TABLE cs_appointment_slot IS '可预约时段表：记录某服务在某时间段的容量和预约情况。';
COMMENT ON COLUMN cs_appointment_slot.id IS '时段主键。';
COMMENT ON COLUMN cs_appointment_slot.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_appointment_slot.service_id IS '预约服务 ID。';
COMMENT ON COLUMN cs_appointment_slot.slot_no IS '租户内时段编号。';
COMMENT ON COLUMN cs_appointment_slot.slot_status IS '时段状态：AVAILABLE、FULL、CLOSED、CANCELLED。';
COMMENT ON COLUMN cs_appointment_slot.start_at IS '时段开始时间。';
COMMENT ON COLUMN cs_appointment_slot.end_at IS '时段结束时间。';
COMMENT ON COLUMN cs_appointment_slot.capacity IS '时段容量。';
COMMENT ON COLUMN cs_appointment_slot.booked_count IS '已预约数量。';
COMMENT ON COLUMN cs_appointment_slot.metadata IS '时段扩展信息。';
COMMENT ON COLUMN cs_appointment_slot.created_at IS '时段创建时间。';
COMMENT ON COLUMN cs_appointment_slot.updated_at IS '时段最后更新时间。';
COMMENT ON COLUMN cs_appointment_slot.trace_id IS '时段链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_appointment_slot_service_time ON cs_appointment_slot(tenant_id, service_id, start_at, slot_status);

CREATE TABLE IF NOT EXISTS cs_appointment_booking (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    booking_no     VARCHAR(64) NOT NULL,
    service_id     BIGINT NOT NULL REFERENCES cs_appointment_service(id),
    slot_id        BIGINT REFERENCES cs_appointment_slot(id),
    customer_id    BIGINT REFERENCES cs_customer(id),
    ticket_id      BIGINT REFERENCES cs_ticket(id),
    booking_status VARCHAR(32) NOT NULL,
    booked_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    confirmed_at   TIMESTAMP,
    cancelled_at   TIMESTAMP,
    cancel_reason  TEXT,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_appointment_booking UNIQUE (tenant_id, booking_no)
);

COMMENT ON TABLE cs_appointment_booking IS '预约单表：记录客户创建、确认、改约、取消的预约。';
COMMENT ON COLUMN cs_appointment_booking.id IS '预约单主键。';
COMMENT ON COLUMN cs_appointment_booking.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_appointment_booking.booking_no IS '租户内预约单号。';
COMMENT ON COLUMN cs_appointment_booking.service_id IS '预约服务 ID。';
COMMENT ON COLUMN cs_appointment_booking.slot_id IS '预约时段 ID。';
COMMENT ON COLUMN cs_appointment_booking.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_appointment_booking.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_appointment_booking.booking_status IS '预约状态：BOOKED、CONFIRMED、RESCHEDULED、CANCELLED、COMPLETED、NO_SHOW。';
COMMENT ON COLUMN cs_appointment_booking.booked_at IS '预约创建时间。';
COMMENT ON COLUMN cs_appointment_booking.confirmed_at IS '预约确认时间。';
COMMENT ON COLUMN cs_appointment_booking.cancelled_at IS '预约取消时间。';
COMMENT ON COLUMN cs_appointment_booking.cancel_reason IS '取消原因。';
COMMENT ON COLUMN cs_appointment_booking.metadata IS '预约扩展信息。';
COMMENT ON COLUMN cs_appointment_booking.created_at IS '记录创建时间。';
COMMENT ON COLUMN cs_appointment_booking.updated_at IS '记录最后更新时间。';
COMMENT ON COLUMN cs_appointment_booking.trace_id IS '预约链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_appointment_booking_customer ON cs_appointment_booking(tenant_id, customer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_cs_appointment_booking_status ON cs_appointment_booking(tenant_id, booking_status, booked_at);

CREATE TABLE IF NOT EXISTS cs_appointment_change_log (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    booking_id     BIGINT NOT NULL REFERENCES cs_appointment_booking(id) ON DELETE CASCADE,
    change_type    VARCHAR(32) NOT NULL,
    from_slot_id   BIGINT REFERENCES cs_appointment_slot(id),
    to_slot_id     BIGINT REFERENCES cs_appointment_slot(id),
    change_reason  TEXT,
    changed_by_type VARCHAR(32) NOT NULL,
    changed_by     BIGINT,
    changed_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128)
);

COMMENT ON TABLE cs_appointment_change_log IS '预约变更日志表：记录改约、取消、爽约等变更历史。';
COMMENT ON COLUMN cs_appointment_change_log.id IS '变更日志主键。';
COMMENT ON COLUMN cs_appointment_change_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_appointment_change_log.booking_id IS '预约单 ID。';
COMMENT ON COLUMN cs_appointment_change_log.change_type IS '变更类型：RESCHEDULE、CANCEL、NO_SHOW、COMPLETE。';
COMMENT ON COLUMN cs_appointment_change_log.from_slot_id IS '变更前时段 ID。';
COMMENT ON COLUMN cs_appointment_change_log.to_slot_id IS '变更后时段 ID。';
COMMENT ON COLUMN cs_appointment_change_log.change_reason IS '变更原因。';
COMMENT ON COLUMN cs_appointment_change_log.changed_by_type IS '变更发起方：CUSTOMER、AGENT、AI、SYSTEM。';
COMMENT ON COLUMN cs_appointment_change_log.changed_by IS '变更操作人 ID。';
COMMENT ON COLUMN cs_appointment_change_log.changed_at IS '变更时间。';
COMMENT ON COLUMN cs_appointment_change_log.trace_id IS '变更链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_appointment_change_booking ON cs_appointment_change_log(tenant_id, booking_id, changed_at);

-- ============================================================
-- 6. 金融 / 保险进度查询
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_insurance_policy (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id     BIGINT REFERENCES cs_customer(id),
    policy_no       VARCHAR(64) NOT NULL,
    policy_type     VARCHAR(64) NOT NULL,
    policy_status   VARCHAR(32) NOT NULL,
    insured_name_masked VARCHAR(128),
    premium_amount  NUMERIC(14,2),
    coverage_amount NUMERIC(14,2),
    effective_at    TIMESTAMP,
    expired_at      TIMESTAMP,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_insurance_policy_no UNIQUE (tenant_id, policy_no)
);

COMMENT ON TABLE cs_insurance_policy IS '保险保单表：保存脱敏保单信息、保费、保额和有效期。';
COMMENT ON COLUMN cs_insurance_policy.id IS '保单主键。';
COMMENT ON COLUMN cs_insurance_policy.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_insurance_policy.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_insurance_policy.policy_no IS '租户内保单号。';
COMMENT ON COLUMN cs_insurance_policy.policy_type IS '保单类型：HEALTH、AUTO、LIFE、PROPERTY、TRAVEL。';
COMMENT ON COLUMN cs_insurance_policy.policy_status IS '保单状态：ACTIVE、EXPIRED、SUSPENDED、CANCELLED。';
COMMENT ON COLUMN cs_insurance_policy.insured_name_masked IS '脱敏被保人姓名。';
COMMENT ON COLUMN cs_insurance_policy.premium_amount IS '保费金额。';
COMMENT ON COLUMN cs_insurance_policy.coverage_amount IS '保额。';
COMMENT ON COLUMN cs_insurance_policy.effective_at IS '保单生效时间。';
COMMENT ON COLUMN cs_insurance_policy.expired_at IS '保单到期时间。';
COMMENT ON COLUMN cs_insurance_policy.metadata IS '保单扩展信息，敏感信息必须脱敏。';
COMMENT ON COLUMN cs_insurance_policy.created_at IS '保单创建时间。';
COMMENT ON COLUMN cs_insurance_policy.updated_at IS '保单最后更新时间。';
COMMENT ON COLUMN cs_insurance_policy.trace_id IS '保单链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_policy_customer ON cs_insurance_policy(tenant_id, customer_id, policy_status);

CREATE TABLE IF NOT EXISTS cs_insurance_claim (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    claim_no        VARCHAR(64) NOT NULL,
    policy_id       BIGINT NOT NULL REFERENCES cs_insurance_policy(id),
    customer_id     BIGINT REFERENCES cs_customer(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    claim_type      VARCHAR(64) NOT NULL,
    claim_status    VARCHAR(32) NOT NULL,
    claim_amount    NUMERIC(14,2),
    approved_amount NUMERIC(14,2),
    submitted_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    reviewed_at     TIMESTAMP,
    paid_at         TIMESTAMP,
    missing_material_count INT NOT NULL DEFAULT 0,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_insurance_claim_no UNIQUE (tenant_id, claim_no)
);

COMMENT ON TABLE cs_insurance_claim IS '保险理赔单表：保存理赔进度、金额、材料缺失和支付状态。';
COMMENT ON COLUMN cs_insurance_claim.id IS '理赔单主键。';
COMMENT ON COLUMN cs_insurance_claim.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_insurance_claim.claim_no IS '租户内理赔号。';
COMMENT ON COLUMN cs_insurance_claim.policy_id IS '关联保单 ID。';
COMMENT ON COLUMN cs_insurance_claim.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_insurance_claim.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_insurance_claim.claim_type IS '理赔类型。';
COMMENT ON COLUMN cs_insurance_claim.claim_status IS '理赔状态：SUBMITTED、MATERIAL_MISSING、REVIEWING、APPROVED、REJECTED、PAID、CLOSED。';
COMMENT ON COLUMN cs_insurance_claim.claim_amount IS '申请理赔金额。';
COMMENT ON COLUMN cs_insurance_claim.approved_amount IS '审批通过金额。';
COMMENT ON COLUMN cs_insurance_claim.submitted_at IS '提交时间。';
COMMENT ON COLUMN cs_insurance_claim.reviewed_at IS '审核时间。';
COMMENT ON COLUMN cs_insurance_claim.paid_at IS '赔付时间。';
COMMENT ON COLUMN cs_insurance_claim.missing_material_count IS '缺失材料数量。';
COMMENT ON COLUMN cs_insurance_claim.metadata IS '理赔扩展信息，敏感信息必须脱敏。';
COMMENT ON COLUMN cs_insurance_claim.created_at IS '理赔记录创建时间。';
COMMENT ON COLUMN cs_insurance_claim.updated_at IS '理赔记录最后更新时间。';
COMMENT ON COLUMN cs_insurance_claim.trace_id IS '理赔链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_claim_customer ON cs_insurance_claim(tenant_id, customer_id, claim_status);
CREATE INDEX IF NOT EXISTS idx_cs_claim_policy ON cs_insurance_claim(tenant_id, policy_id, created_at);

CREATE TABLE IF NOT EXISTS cs_insurance_claim_material (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    claim_id        BIGINT NOT NULL REFERENCES cs_insurance_claim(id) ON DELETE CASCADE,
    material_code   VARCHAR(64) NOT NULL,
    material_name   VARCHAR(256) NOT NULL,
    material_status VARCHAR(32) NOT NULL,
    required        BOOLEAN NOT NULL DEFAULT TRUE,
    received_at     TIMESTAMP,
    rejected_reason TEXT,
    metadata        JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_insurance_claim_material IS '保险理赔材料表：记录理赔所需材料是否提交、是否通过。';
COMMENT ON COLUMN cs_insurance_claim_material.id IS '材料记录主键。';
COMMENT ON COLUMN cs_insurance_claim_material.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_insurance_claim_material.claim_id IS '理赔单 ID。';
COMMENT ON COLUMN cs_insurance_claim_material.material_code IS '材料编码。';
COMMENT ON COLUMN cs_insurance_claim_material.material_name IS '材料名称。';
COMMENT ON COLUMN cs_insurance_claim_material.material_status IS '材料状态：MISSING、RECEIVED、REJECTED、APPROVED。';
COMMENT ON COLUMN cs_insurance_claim_material.required IS '是否必需材料。';
COMMENT ON COLUMN cs_insurance_claim_material.received_at IS '材料收到时间。';
COMMENT ON COLUMN cs_insurance_claim_material.rejected_reason IS '材料驳回原因。';
COMMENT ON COLUMN cs_insurance_claim_material.metadata IS '材料扩展信息，附件路径和敏感信息必须脱敏或对象存储化。';
COMMENT ON COLUMN cs_insurance_claim_material.created_at IS '材料记录创建时间。';
COMMENT ON COLUMN cs_insurance_claim_material.updated_at IS '材料记录最后更新时间。';
COMMENT ON COLUMN cs_insurance_claim_material.trace_id IS '材料链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_claim_material_status ON cs_insurance_claim_material(tenant_id, claim_id, material_status);

CREATE TABLE IF NOT EXISTS cs_finance_audit_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    customer_id     BIGINT REFERENCES cs_customer(id),
    business_ref_type VARCHAR(64) NOT NULL,
    business_ref_id BIGINT,
    operation_type  VARCHAR(64) NOT NULL,
    operator_type   VARCHAR(32) NOT NULL,
    operator_id     BIGINT,
    audit_summary   TEXT NOT NULL,
    audit_payload   JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128)
);

COMMENT ON TABLE cs_finance_audit_log IS '金融/保险敏感操作审计表：记录保单、理赔、身份校验等敏感操作。';
COMMENT ON COLUMN cs_finance_audit_log.id IS '审计日志主键。';
COMMENT ON COLUMN cs_finance_audit_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_finance_audit_log.customer_id IS '客户 ID。';
COMMENT ON COLUMN cs_finance_audit_log.business_ref_type IS '业务对象类型，例如 POLICY、CLAIM、MATERIAL。';
COMMENT ON COLUMN cs_finance_audit_log.business_ref_id IS '业务对象 ID。';
COMMENT ON COLUMN cs_finance_audit_log.operation_type IS '操作类型：QUERY、SUBMIT、UPDATE、APPROVE、MASK_VIEW。';
COMMENT ON COLUMN cs_finance_audit_log.operator_type IS '操作人类型：CUSTOMER、AI、AGENT、SYSTEM。';
COMMENT ON COLUMN cs_finance_audit_log.operator_id IS '操作人 ID。';
COMMENT ON COLUMN cs_finance_audit_log.audit_summary IS '审计摘要。';
COMMENT ON COLUMN cs_finance_audit_log.audit_payload IS '审计 JSON 快照，敏感字段必须脱敏。';
COMMENT ON COLUMN cs_finance_audit_log.created_at IS '审计时间。';
COMMENT ON COLUMN cs_finance_audit_log.trace_id IS '审计链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_finance_audit_customer ON cs_finance_audit_log(tenant_id, customer_id, created_at);

-- ============================================================
-- 7. SaaS / IT 故障排查
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_saas_product (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    product_code   VARCHAR(64) NOT NULL,
    product_name   VARCHAR(256) NOT NULL,
    product_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    version_name   VARCHAR(128),
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_saas_product UNIQUE (tenant_id, product_code)
);

COMMENT ON TABLE cs_saas_product IS 'SaaS 产品表：记录需要支持的产品、模块和版本。';
COMMENT ON COLUMN cs_saas_product.id IS '产品主键。';
COMMENT ON COLUMN cs_saas_product.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_saas_product.product_code IS '租户内产品编码。';
COMMENT ON COLUMN cs_saas_product.product_name IS '产品名称。';
COMMENT ON COLUMN cs_saas_product.product_status IS '产品状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_saas_product.version_name IS '产品版本名称。';
COMMENT ON COLUMN cs_saas_product.metadata IS '产品扩展信息。';
COMMENT ON COLUMN cs_saas_product.created_at IS '产品创建时间。';
COMMENT ON COLUMN cs_saas_product.updated_at IS '产品最后更新时间。';
COMMENT ON COLUMN cs_saas_product.trace_id IS '产品链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_saas_error_log (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    product_id     BIGINT REFERENCES cs_saas_product(id),
    ticket_id      BIGINT REFERENCES cs_ticket(id),
    error_code     VARCHAR(128),
    error_level    VARCHAR(32) NOT NULL,
    error_message  TEXT NOT NULL,
    stack_trace    TEXT,
    environment    VARCHAR(128),
    occurred_at    TIMESTAMP,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128)
);

COMMENT ON TABLE cs_saas_error_log IS 'SaaS 错误日志表：保存用户提交的错误码、堆栈、环境和关联工单。';
COMMENT ON COLUMN cs_saas_error_log.id IS '错误日志主键。';
COMMENT ON COLUMN cs_saas_error_log.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_saas_error_log.product_id IS '产品 ID。';
COMMENT ON COLUMN cs_saas_error_log.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_saas_error_log.error_code IS '错误码。';
COMMENT ON COLUMN cs_saas_error_log.error_level IS '错误级别：INFO、WARN、ERROR、FATAL。';
COMMENT ON COLUMN cs_saas_error_log.error_message IS '错误信息。';
COMMENT ON COLUMN cs_saas_error_log.stack_trace IS '错误堆栈，必须避免写入敏感信息。';
COMMENT ON COLUMN cs_saas_error_log.environment IS '运行环境，例如 prod、staging、browser、os。';
COMMENT ON COLUMN cs_saas_error_log.occurred_at IS '错误发生时间。';
COMMENT ON COLUMN cs_saas_error_log.metadata IS '错误扩展信息。';
COMMENT ON COLUMN cs_saas_error_log.created_at IS '日志入库时间。';
COMMENT ON COLUMN cs_saas_error_log.trace_id IS '错误日志链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_saas_error_tenant_code ON cs_saas_error_log(tenant_id, error_code, created_at);

CREATE TABLE IF NOT EXISTS cs_incident_case (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    incident_no     VARCHAR(64) NOT NULL,
    product_id      BIGINT REFERENCES cs_saas_product(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    incident_type   VARCHAR(64) NOT NULL,
    incident_status VARCHAR(32) NOT NULL,
    severity        VARCHAR(32) NOT NULL,
    title           VARCHAR(512) NOT NULL,
    root_cause      TEXT,
    resolution_summary TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    resolved_at     TIMESTAMP,
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_incident_no UNIQUE (tenant_id, incident_no)
);

COMMENT ON TABLE cs_incident_case IS '技术故障单表：记录 SaaS/IT 支持中的故障类型、严重级别、原因和解决结果。';
COMMENT ON COLUMN cs_incident_case.id IS '故障单主键。';
COMMENT ON COLUMN cs_incident_case.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_incident_case.incident_no IS '租户内故障单号。';
COMMENT ON COLUMN cs_incident_case.product_id IS '产品 ID。';
COMMENT ON COLUMN cs_incident_case.ticket_id IS '关联工单 ID。';
COMMENT ON COLUMN cs_incident_case.incident_type IS '故障类型：BUG、CONFIG、USAGE、PERFORMANCE、INTEGRATION。';
COMMENT ON COLUMN cs_incident_case.incident_status IS '故障状态：OPEN、INVESTIGATING、WORKAROUND_PROVIDED、RESOLVED、CLOSED。';
COMMENT ON COLUMN cs_incident_case.severity IS '严重级别：LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_incident_case.title IS '故障标题。';
COMMENT ON COLUMN cs_incident_case.root_cause IS '根因分析。';
COMMENT ON COLUMN cs_incident_case.resolution_summary IS '解决方案摘要。';
COMMENT ON COLUMN cs_incident_case.created_at IS '故障单创建时间。';
COMMENT ON COLUMN cs_incident_case.updated_at IS '故障单最后更新时间。';
COMMENT ON COLUMN cs_incident_case.resolved_at IS '故障解决时间。';
COMMENT ON COLUMN cs_incident_case.trace_id IS '故障链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_incident_status ON cs_incident_case(tenant_id, incident_status, severity);

CREATE TABLE IF NOT EXISTS cs_incident_resolution_step (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    incident_id     BIGINT NOT NULL REFERENCES cs_incident_case(id) ON DELETE CASCADE,
    step_no         INT NOT NULL,
    step_type       VARCHAR(64) NOT NULL,
    instruction     TEXT NOT NULL,
    expected_result TEXT,
    step_status     VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_incident_step_no UNIQUE (tenant_id, incident_id, step_no)
);

COMMENT ON TABLE cs_incident_resolution_step IS '故障排查步骤表：记录技术支持给出的排查步骤、预期结果和执行状态。';
COMMENT ON COLUMN cs_incident_resolution_step.id IS '排查步骤主键。';
COMMENT ON COLUMN cs_incident_resolution_step.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_incident_resolution_step.incident_id IS '故障单 ID。';
COMMENT ON COLUMN cs_incident_resolution_step.step_no IS '步骤序号。';
COMMENT ON COLUMN cs_incident_resolution_step.step_type IS '步骤类型：CHECK、CONFIG_CHANGE、RESTART、COLLECT_LOG、ESCALATE。';
COMMENT ON COLUMN cs_incident_resolution_step.instruction IS '排查指令。';
COMMENT ON COLUMN cs_incident_resolution_step.expected_result IS '预期结果。';
COMMENT ON COLUMN cs_incident_resolution_step.step_status IS '步骤状态：PENDING、DONE、FAILED、SKIPPED。';
COMMENT ON COLUMN cs_incident_resolution_step.created_at IS '步骤创建时间。';
COMMENT ON COLUMN cs_incident_resolution_step.trace_id IS '步骤链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_incident_similar_case (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL REFERENCES cs_tenant(id),
    source_incident_id BIGINT NOT NULL REFERENCES cs_incident_case(id),
    matched_incident_id BIGINT NOT NULL REFERENCES cs_incident_case(id),
    match_score        NUMERIC(8,6) NOT NULL,
    match_reason       TEXT,
    created_at         TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id           VARCHAR(128)
);

COMMENT ON TABLE cs_incident_similar_case IS '相似故障匹配表：记录当前故障与历史故障的相似度和匹配原因。';
COMMENT ON COLUMN cs_incident_similar_case.id IS '相似故障记录主键。';
COMMENT ON COLUMN cs_incident_similar_case.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_incident_similar_case.source_incident_id IS '当前故障单 ID。';
COMMENT ON COLUMN cs_incident_similar_case.matched_incident_id IS '匹配到的历史故障单 ID。';
COMMENT ON COLUMN cs_incident_similar_case.match_score IS '相似度分数。';
COMMENT ON COLUMN cs_incident_similar_case.match_reason IS '匹配原因说明。';
COMMENT ON COLUMN cs_incident_similar_case.created_at IS '匹配时间。';
COMMENT ON COLUMN cs_incident_similar_case.trace_id IS '匹配链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_incident_similar_source ON cs_incident_similar_case(tenant_id, source_incident_id, match_score DESC);

-- ============================================================
-- 8. 政务 / 政策咨询
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_gov_policy (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    policy_no      VARCHAR(64) NOT NULL,
    policy_title   VARCHAR(512) NOT NULL,
    policy_level   VARCHAR(64),
    issuing_agency VARCHAR(256),
    effective_at   TIMESTAMP,
    expired_at     TIMESTAMP,
    policy_status  VARCHAR(32) NOT NULL,
    source_uri     TEXT,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_gov_policy_no UNIQUE (tenant_id, policy_no)
);

COMMENT ON TABLE cs_gov_policy IS '政务政策条目表：保存政策标题、发布机构、有效期和来源地址。';
COMMENT ON COLUMN cs_gov_policy.id IS '政策主键。';
COMMENT ON COLUMN cs_gov_policy.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_gov_policy.policy_no IS '租户内政策编号。';
COMMENT ON COLUMN cs_gov_policy.policy_title IS '政策标题。';
COMMENT ON COLUMN cs_gov_policy.policy_level IS '政策层级：NATIONAL、PROVINCIAL、CITY、DISTRICT。';
COMMENT ON COLUMN cs_gov_policy.issuing_agency IS '发布机构。';
COMMENT ON COLUMN cs_gov_policy.effective_at IS '政策生效时间。';
COMMENT ON COLUMN cs_gov_policy.expired_at IS '政策失效时间。';
COMMENT ON COLUMN cs_gov_policy.policy_status IS '政策状态：ACTIVE、EXPIRED、DRAFT、DISABLED。';
COMMENT ON COLUMN cs_gov_policy.source_uri IS '政策来源地址。';
COMMENT ON COLUMN cs_gov_policy.metadata IS '政策扩展信息。';
COMMENT ON COLUMN cs_gov_policy.created_at IS '政策记录创建时间。';
COMMENT ON COLUMN cs_gov_policy.updated_at IS '政策记录最后更新时间。';
COMMENT ON COLUMN cs_gov_policy.trace_id IS '政策链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_gov_policy_status ON cs_gov_policy(tenant_id, policy_status, effective_at);

CREATE TABLE IF NOT EXISTS cs_gov_service_item (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    service_item_no VARCHAR(64) NOT NULL,
    service_name   VARCHAR(512) NOT NULL,
    service_type   VARCHAR(64) NOT NULL,
    service_status VARCHAR(32) NOT NULL,
    responsible_agency VARCHAR(256),
    online_available BOOLEAN NOT NULL DEFAULT FALSE,
    appointment_required BOOLEAN NOT NULL DEFAULT FALSE,
    metadata       JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_gov_service_item_no UNIQUE (tenant_id, service_item_no)
);

COMMENT ON TABLE cs_gov_service_item IS '政务服务事项表：保存办理事项、责任机构、是否可在线办理和是否需要预约。';
COMMENT ON COLUMN cs_gov_service_item.id IS '服务事项主键。';
COMMENT ON COLUMN cs_gov_service_item.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_gov_service_item.service_item_no IS '租户内服务事项编号。';
COMMENT ON COLUMN cs_gov_service_item.service_name IS '服务事项名称。';
COMMENT ON COLUMN cs_gov_service_item.service_type IS '事项类型。';
COMMENT ON COLUMN cs_gov_service_item.service_status IS '事项状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_gov_service_item.responsible_agency IS '责任机构。';
COMMENT ON COLUMN cs_gov_service_item.online_available IS '是否支持在线办理。';
COMMENT ON COLUMN cs_gov_service_item.appointment_required IS '是否需要预约。';
COMMENT ON COLUMN cs_gov_service_item.metadata IS '事项扩展信息。';
COMMENT ON COLUMN cs_gov_service_item.created_at IS '事项创建时间。';
COMMENT ON COLUMN cs_gov_service_item.updated_at IS '事项最后更新时间。';
COMMENT ON COLUMN cs_gov_service_item.trace_id IS '事项链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_gov_required_material (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    service_item_id BIGINT NOT NULL REFERENCES cs_gov_service_item(id) ON DELETE CASCADE,
    material_code   VARCHAR(64) NOT NULL,
    material_name   VARCHAR(256) NOT NULL,
    required        BOOLEAN NOT NULL DEFAULT TRUE,
    material_desc   TEXT,
    sample_uri      TEXT,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_gov_material_code UNIQUE (tenant_id, service_item_id, material_code)
);

COMMENT ON TABLE cs_gov_required_material IS '政务办理材料表：记录某服务事项需要提交的材料清单。';
COMMENT ON COLUMN cs_gov_required_material.id IS '材料主键。';
COMMENT ON COLUMN cs_gov_required_material.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_gov_required_material.service_item_id IS '服务事项 ID。';
COMMENT ON COLUMN cs_gov_required_material.material_code IS '材料编码。';
COMMENT ON COLUMN cs_gov_required_material.material_name IS '材料名称。';
COMMENT ON COLUMN cs_gov_required_material.required IS '是否必交材料。';
COMMENT ON COLUMN cs_gov_required_material.material_desc IS '材料说明。';
COMMENT ON COLUMN cs_gov_required_material.sample_uri IS '材料样例地址。';
COMMENT ON COLUMN cs_gov_required_material.created_at IS '材料记录创建时间。';
COMMENT ON COLUMN cs_gov_required_material.updated_at IS '材料记录最后更新时间。';
COMMENT ON COLUMN cs_gov_required_material.trace_id IS '材料链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_gov_process_step (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    service_item_id BIGINT NOT NULL REFERENCES cs_gov_service_item(id) ON DELETE CASCADE,
    step_no         INT NOT NULL,
    step_name       VARCHAR(256) NOT NULL,
    step_desc       TEXT,
    processing_time_desc VARCHAR(256),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_gov_process_step UNIQUE (tenant_id, service_item_id, step_no)
);

COMMENT ON TABLE cs_gov_process_step IS '政务办理流程节点表：记录某服务事项的办理步骤、说明和处理时限。';
COMMENT ON COLUMN cs_gov_process_step.id IS '流程节点主键。';
COMMENT ON COLUMN cs_gov_process_step.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_gov_process_step.service_item_id IS '服务事项 ID。';
COMMENT ON COLUMN cs_gov_process_step.step_no IS '流程步骤序号。';
COMMENT ON COLUMN cs_gov_process_step.step_name IS '流程步骤名称。';
COMMENT ON COLUMN cs_gov_process_step.step_desc IS '流程步骤说明。';
COMMENT ON COLUMN cs_gov_process_step.processing_time_desc IS '办理时限说明。';
COMMENT ON COLUMN cs_gov_process_step.created_at IS '流程节点创建时间。';
COMMENT ON COLUMN cs_gov_process_step.updated_at IS '流程节点最后更新时间。';
COMMENT ON COLUMN cs_gov_process_step.trace_id IS '流程节点链路追踪 ID。';

-- ============================================================
-- 9. 质检与客服绩效扩展
-- ============================================================

CREATE TABLE IF NOT EXISTS cs_quality_rule (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL REFERENCES cs_tenant(id),
    rule_code      VARCHAR(64) NOT NULL,
    rule_name      VARCHAR(128) NOT NULL,
    rule_type      VARCHAR(64) NOT NULL,
    rule_status    VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    severity       VARCHAR(32) NOT NULL DEFAULT 'MEDIUM',
    condition_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    score_penalty  NUMERIC(6,2) NOT NULL DEFAULT 0,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id       VARCHAR(128),
    CONSTRAINT uk_cs_quality_rule UNIQUE (tenant_id, rule_code)
);

COMMENT ON TABLE cs_quality_rule IS '质检规则表：定义违规话术、无引用、未解决、态度差等质检规则。';
COMMENT ON COLUMN cs_quality_rule.id IS '质检规则主键。';
COMMENT ON COLUMN cs_quality_rule.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_quality_rule.rule_code IS '租户内质检规则编码。';
COMMENT ON COLUMN cs_quality_rule.rule_name IS '质检规则名称。';
COMMENT ON COLUMN cs_quality_rule.rule_type IS '规则类型：WRONG_ANSWER、NO_CITATION、BAD_ATTITUDE、UNRESOLVED、POLICY_VIOLATION。';
COMMENT ON COLUMN cs_quality_rule.rule_status IS '规则状态：ACTIVE、DISABLED。';
COMMENT ON COLUMN cs_quality_rule.severity IS '严重程度：LOW、MEDIUM、HIGH、CRITICAL。';
COMMENT ON COLUMN cs_quality_rule.condition_json IS '规则条件 JSON。';
COMMENT ON COLUMN cs_quality_rule.score_penalty IS '命中规则时扣分。';
COMMENT ON COLUMN cs_quality_rule.created_at IS '规则创建时间。';
COMMENT ON COLUMN cs_quality_rule.updated_at IS '规则最后更新时间。';
COMMENT ON COLUMN cs_quality_rule.trace_id IS '质检规则链路追踪 ID。';

CREATE TABLE IF NOT EXISTS cs_agent_performance_daily (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    stat_date       DATE NOT NULL,
    agent_id        BIGINT NOT NULL REFERENCES cs_user(id),
    assigned_ticket_count INT NOT NULL DEFAULT 0,
    resolved_ticket_count INT NOT NULL DEFAULT 0,
    avg_first_response_seconds INT,
    avg_resolution_seconds INT,
    csat_score      NUMERIC(5,2),
    quality_score   NUMERIC(5,2),
    ai_assist_count INT NOT NULL DEFAULT 0,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_agent_perf_daily UNIQUE (tenant_id, stat_date, agent_id)
);

COMMENT ON TABLE cs_agent_performance_daily IS '客服绩效日统计表：按客服和日期统计工单、响应、解决、满意度、质检和 AI 辅助次数。';
COMMENT ON COLUMN cs_agent_performance_daily.id IS '绩效统计主键。';
COMMENT ON COLUMN cs_agent_performance_daily.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_agent_performance_daily.stat_date IS '统计日期。';
COMMENT ON COLUMN cs_agent_performance_daily.agent_id IS '客服用户 ID。';
COMMENT ON COLUMN cs_agent_performance_daily.assigned_ticket_count IS '分配工单数。';
COMMENT ON COLUMN cs_agent_performance_daily.resolved_ticket_count IS '解决工单数。';
COMMENT ON COLUMN cs_agent_performance_daily.avg_first_response_seconds IS '平均首响时间，单位秒。';
COMMENT ON COLUMN cs_agent_performance_daily.avg_resolution_seconds IS '平均解决时间，单位秒。';
COMMENT ON COLUMN cs_agent_performance_daily.csat_score IS '客户满意度分数。';
COMMENT ON COLUMN cs_agent_performance_daily.quality_score IS '质检平均分。';
COMMENT ON COLUMN cs_agent_performance_daily.ai_assist_count IS 'AI 辅助次数。';
COMMENT ON COLUMN cs_agent_performance_daily.created_at IS '统计记录创建时间。';
COMMENT ON COLUMN cs_agent_performance_daily.updated_at IS '统计记录最后更新时间。';
COMMENT ON COLUMN cs_agent_performance_daily.trace_id IS '统计链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_agent_perf_tenant_date ON cs_agent_performance_daily(tenant_id, stat_date);

CREATE TABLE IF NOT EXISTS cs_knowledge_gap (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL REFERENCES cs_tenant(id),
    gap_no          VARCHAR(64) NOT NULL,
    conversation_id BIGINT REFERENCES cs_conversation(id),
    ticket_id       BIGINT REFERENCES cs_ticket(id),
    user_query      TEXT NOT NULL,
    gap_type        VARCHAR(64) NOT NULL,
    gap_status      VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    suggested_topic VARCHAR(512),
    assigned_to     BIGINT REFERENCES cs_user(id),
    resolved_at     TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    trace_id        VARCHAR(128),
    CONSTRAINT uk_cs_knowledge_gap_no UNIQUE (tenant_id, gap_no)
);

COMMENT ON TABLE cs_knowledge_gap IS '知识库缺口表：记录 RAG 无答案、低置信度、答案错误等需要补知识的问题。';
COMMENT ON COLUMN cs_knowledge_gap.id IS '知识缺口主键。';
COMMENT ON COLUMN cs_knowledge_gap.tenant_id IS '所属租户 ID。';
COMMENT ON COLUMN cs_knowledge_gap.gap_no IS '租户内知识缺口编号。';
COMMENT ON COLUMN cs_knowledge_gap.conversation_id IS '来源会话 ID。';
COMMENT ON COLUMN cs_knowledge_gap.ticket_id IS '来源工单 ID。';
COMMENT ON COLUMN cs_knowledge_gap.user_query IS '用户原始问题。';
COMMENT ON COLUMN cs_knowledge_gap.gap_type IS '缺口类型：NO_HIT、LOW_CONFIDENCE、WRONG_ANSWER、NO_CITATION。';
COMMENT ON COLUMN cs_knowledge_gap.gap_status IS '缺口状态：OPEN、ASSIGNED、RESOLVED、IGNORED。';
COMMENT ON COLUMN cs_knowledge_gap.suggested_topic IS '建议补充的知识主题。';
COMMENT ON COLUMN cs_knowledge_gap.assigned_to IS '分配处理人 ID。';
COMMENT ON COLUMN cs_knowledge_gap.resolved_at IS '缺口解决时间。';
COMMENT ON COLUMN cs_knowledge_gap.created_at IS '缺口创建时间。';
COMMENT ON COLUMN cs_knowledge_gap.updated_at IS '缺口最后更新时间。';
COMMENT ON COLUMN cs_knowledge_gap.trace_id IS '知识缺口链路追踪 ID。';

CREATE INDEX IF NOT EXISTS idx_cs_knowledge_gap_status ON cs_knowledge_gap(tenant_id, gap_status, created_at);

-- ============================================================
-- 行业功能域 Schema 结束
-- ============================================================
