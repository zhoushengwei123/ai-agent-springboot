/**
 * 客服平台业务枚举（前端展示用）
 * ====================================================================
 * 本文件集中定义后端 /api/v1/cs/* 接口里所有“字符串枚举”的前端版本。
 *
 * 为什么要单独维护一份枚举：
 *   后端这些字段（intentCode / riskLevel / sentiment / ...）都是普通 String，
 *   没有专门的 Java enum 类，取值散落在 RuleBasedIntentRouter 里。
 *   前端若不集中维护，会在多个组件里写魔法字符串，难以维护。
 *   这里提供：
 *     1. union type（类型安全，TS 编译期检查拼写）
 *     2. 元数据表（中文标签 + Element Plus 标签颜色 + 简短说明）
 *   组件渲染标签时用 META 表查中文和颜色，业务判断时用 union type。
 *
 * 来源：阶段 2 RuleBasedIntentRouter 的真实取值（已和后端代码核对）。
 * ====================================================================
 */

/* ------------------------------------------------------------------ *
 * 1. 意图码 intentCode —— 用户消息的主意图分类（共 11 个）
 * ------------------------------------------------------------------ */

/** 意图码联合类型，与后端 RuleBasedIntentRouter 完全对齐。 */
export type IntentCode =
  | 'LOGISTICS' // 物流查询
  | 'REFUND' // 退款/退货/售后
  | 'INVOICE' // 发票
  | 'COUPON' // 优惠券
  | 'COMPLAINT' // 投诉/举报
  | 'APPOINTMENT' // 预约/改约
  | 'INSURANCE_CLAIM' // 理赔/保单
  | 'TECH_SUPPORT' // 技术支持
  | 'POLICY_CONSULT' // 政策咨询
  | 'PROACTIVE_NOTICE' // 主动提醒
  | 'UNKNOWN' // 未命中规则（兜底）

/** 意图元数据：用于在列表/详情里显示中文标签和对应颜色。 */
export interface IntentMeta {
  label: string
  /** Element Plus <el-tag> 的 type 属性值 */
  tagType: 'primary' | 'success' | 'warning' | 'danger' | 'info'
  /** 所属业务域，用于按业务分组 */
  business: string
}

export const INTENT_META: Record<IntentCode, IntentMeta> = {
  LOGISTICS: { label: '物流查询', tagType: 'primary', business: '电商售后' },
  REFUND: { label: '退款退货', tagType: 'warning', business: '电商售后' },
  INVOICE: { label: '发票', tagType: 'info', business: '电商售后' },
  COUPON: { label: '优惠券', tagType: 'info', business: '电商售后' },
  COMPLAINT: { label: '投诉举报', tagType: 'danger', business: '投诉舆情' },
  APPOINTMENT: { label: '预约改约', tagType: 'primary', business: '预约业务' },
  INSURANCE_CLAIM: { label: '理赔保单', tagType: 'warning', business: '金融保险' },
  TECH_SUPPORT: { label: '技术支持', tagType: 'primary', business: 'SaaS/IT' },
  POLICY_CONSULT: { label: '政策咨询', tagType: 'primary', business: '政务' },
  PROACTIVE_NOTICE: { label: '主动提醒', tagType: 'info', business: '主动服务' },
  UNKNOWN: { label: '未识别', tagType: 'info', business: '通用' },
}

/* ------------------------------------------------------------------ *
 * 2. 业务类型 businessType（共 8 个）
 * ------------------------------------------------------------------ */
export type BusinessType =
  | 'RETAIL'
  | 'COMPLAINT'
  | 'APPOINTMENT'
  | 'FINANCE_INSURANCE'
  | 'SAAS_IT'
  | 'GOVERNMENT'
  | 'NOTIFICATION'
  | 'GENERAL'

/* ------------------------------------------------------------------ *
 * 3. 风险等级 riskLevel（共 5 档）
 *    后端 detectRiskLevel 实际只会产出 NONE/MEDIUM/HIGH/CRITICAL；
 *    LOW 已定义但当前不产出，前端保留以防未来扩展。
 * ------------------------------------------------------------------ */
export type RiskLevel = 'NONE' | 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL'

export interface RiskMeta {
  label: string
  tagType: 'success' | 'info' | 'warning' | 'danger'
}

export const RISK_META: Record<RiskLevel, RiskMeta> = {
  NONE: { label: '无风险', tagType: 'info' },
  LOW: { label: '低风险', tagType: 'success' },
  MEDIUM: { label: '中风险', tagType: 'warning' },
  HIGH: { label: '高风险', tagType: 'danger' },
  CRITICAL: { label: '紧急', tagType: 'danger' },
}

/* ------------------------------------------------------------------ *
 * 4. 情绪 sentiment
 *    后端 detectSentiment 实际只产出 NEUTRAL/NEGATIVE/ANGRY；
 *    POSITIVE 文档预留，当前不产出。
 * ------------------------------------------------------------------ */
export type Sentiment = 'POSITIVE' | 'NEUTRAL' | 'NEGATIVE' | 'ANGRY'

export const SENTIMENT_META: Record<Sentiment, { label: string; tagType: 'success' | 'info' | 'warning' | 'danger' }> = {
  POSITIVE: { label: '积极', tagType: 'success' },
  NEUTRAL: { label: '中性', tagType: 'info' },
  NEGATIVE: { label: '消极', tagType: 'warning' },
  ANGRY: { label: '愤怒', tagType: 'danger' },
}

/* ------------------------------------------------------------------ *
 * 5. 路由目标 routeTarget —— 意图识别后建议的处理路径
 * ------------------------------------------------------------------ */
export type RouteTarget = 'SELF_SERVICE' | 'HUMAN_QUEUE' | 'ESCALATION_QUEUE'

export const ROUTE_TARGET_META: Record<
  RouteTarget,
  { label: string; tagType: 'success' | 'warning' | 'danger' }
> = {
  SELF_SERVICE: { label: '自助服务', tagType: 'success' },
  HUMAN_QUEUE: { label: '转人工队列', tagType: 'warning' },
  ESCALATION_QUEUE: { label: '升级主管', tagType: 'danger' },
}

/* ------------------------------------------------------------------ *
 * 6. 会话状态 conversationStatus
 * ------------------------------------------------------------------ */
export type ConversationStatus =
  | 'OPEN' // 进行中
  | 'PENDING_CUSTOMER' // 等待客户回复
  | 'PENDING_INTERNAL' // 等待内部处理
  | 'RESOLVED' // 已解决
  | 'CLOSED' // 已关闭
  | 'CANCELLED' // 已取消

export const CONVERSATION_STATUS_META: Record<
  ConversationStatus,
  { label: string; tagType: 'success' | 'info' | 'warning' | 'danger' | 'primary' }
> = {
  OPEN: { label: '进行中', tagType: 'primary' },
  PENDING_CUSTOMER: { label: '待客户回复', tagType: 'warning' },
  PENDING_INTERNAL: { label: '待内部处理', tagType: 'warning' },
  RESOLVED: { label: '已解决', tagType: 'success' },
  CLOSED: { label: '已关闭', tagType: 'info' },
  CANCELLED: { label: '已取消', tagType: 'info' },
}

/* ------------------------------------------------------------------ *
 * 7. 消息发送方 senderType（用于气泡左右布局区分）
 * ------------------------------------------------------------------ */
export type SenderType = 'CUSTOMER' | 'AGENT' | 'BOT' | 'SYSTEM'

/* ------------------------------------------------------------------ *
 * 8. RAG 命中状态 hitStatus
 * ------------------------------------------------------------------ */
export type HitStatus = 'HIT' | 'LOW_CONFIDENCE' | 'NO_HIT'

export const HIT_STATUS_META: Record<HitStatus, { label: string; tagType: 'success' | 'warning' | 'danger' }> = {
  HIT: { label: '命中', tagType: 'success' },
  LOW_CONFIDENCE: { label: '低置信度', tagType: 'warning' },
  NO_HIT: { label: '未命中', tagType: 'danger' },
}

/* ================================================================== *
 * 9. 工单状态 ticketStatus（cs_ticket）
 *    来源 TicketRoutingService 白名单集合
 * ================================================================== */
export type TicketStatus = 'OPEN' | 'ASSIGNED' | 'PENDING_CUSTOMER' | 'PENDING_INTERNAL'

export const TICKET_STATUS_META: Record<
  TicketStatus,
  { label: string; tagType: 'primary' | 'success' | 'info' | 'warning' | 'danger' }
> = {
  OPEN: { label: '待分配', tagType: 'info' },
  ASSIGNED: { label: '已分配', tagType: 'primary' },
  PENDING_CUSTOMER: { label: '待客户回复', tagType: 'warning' },
  PENDING_INTERNAL: { label: '待内部处理', tagType: 'warning' },
}

/** 工单优先级 */
export type TicketPriority = 'NORMAL' | 'HIGH' | 'URGENT'
export const TICKET_PRIORITY_META: Record<
  TicketPriority,
  { label: string; tagType: 'info' | 'warning' | 'danger' }
> = {
  NORMAL: { label: '普通', tagType: 'info' },
  HIGH: { label: '高', tagType: 'warning' },
  URGENT: { label: '紧急', tagType: 'danger' },
}

/** 工单分流结果 routingStatus */
export type RoutingStatus = 'ROUTED' | 'SKIPPED' | 'FAILED'
export const ROUTING_STATUS_META: Record<
  RoutingStatus,
  { label: string; tagType: 'success' | 'info' | 'danger' }
> = {
  ROUTED: { label: '已分流', tagType: 'success' },
  SKIPPED: { label: '已跳过', tagType: 'info' },
  FAILED: { label: '失败', tagType: 'danger' },
}

/** 工单分配类型 assignmentType */
export type AssignmentType = 'AUTO_ROUTED' | 'MANUAL_ASSIGN' | 'ESCALATION'
export const ASSIGNMENT_TYPE_META: Record<
  AssignmentType,
  { label: string; tagType: 'primary' | 'success' | 'warning' | 'danger' }
> = {
  AUTO_ROUTED: { label: '自动分配', tagType: 'primary' },
  MANUAL_ASSIGN: { label: '手动分配', tagType: 'success' },
  ESCALATION: { label: '升级', tagType: 'danger' },
}

/** SLA 类型 */
export type SlaType = 'FIRST_RESPONSE' | 'RESOLUTION' | 'ESCALATION'
export const SLA_TYPE_META: Record<SlaType, { label: string }> = {
  FIRST_RESPONSE: { label: '首次响应' },
  RESOLUTION: { label: '解决时效' },
  ESCALATION: { label: '升级时效' },
}

/** SLA 状态 */
export type SlaStatus = 'RUNNING' | 'MET' | 'BREACHED' | 'CANCELLED'
export const SLA_STATUS_META: Record<
  SlaStatus,
  { label: string; tagType: 'success' | 'info' | 'warning' | 'danger' }
> = {
  RUNNING: { label: '进行中', tagType: 'warning' },
  MET: { label: '已达成', tagType: 'success' },
  BREACHED: { label: '已超时', tagType: 'danger' },
  CANCELLED: { label: '已取消', tagType: 'info' },
}

/* ================================================================== *
 * 10. 业务动作 / 审批（阶段 5.6）
 * ================================================================== */

/** 动作状态 actionStatus（cs_business_action） */
export type ActionStatus =
  | 'DRAFT'
  | 'PENDING_APPROVAL'
  | 'APPROVED'
  | 'EXECUTING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'REJECTED'
  | 'CANCELLED'
  | 'EXPIRED'

export const ACTION_STATUS_META: Record<
  ActionStatus,
  { label: string; tagType: 'primary' | 'success' | 'info' | 'warning' | 'danger' }
> = {
  DRAFT: { label: '草稿', tagType: 'info' },
  PENDING_APPROVAL: { label: '待审批', tagType: 'warning' },
  APPROVED: { label: '已批准', tagType: 'primary' },
  EXECUTING: { label: '执行中', tagType: 'primary' },
  SUCCEEDED: { label: '成功', tagType: 'success' },
  FAILED: { label: '失败', tagType: 'danger' },
  REJECTED: { label: '已拒绝', tagType: 'danger' },
  CANCELLED: { label: '已取消', tagType: 'info' },
  EXPIRED: { label: '已过期', tagType: 'info' },
}

/** 审批状态 approvalStatus（cs_pending_action） */
export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'CANCELLED'
export const APPROVAL_STATUS_META: Record<
  ApprovalStatus,
  { label: string; tagType: 'success' | 'info' | 'warning' | 'danger' }
> = {
  PENDING: { label: '待处理', tagType: 'warning' },
  APPROVED: { label: '已批准', tagType: 'success' },
  REJECTED: { label: '已拒绝', tagType: 'danger' },
  EXPIRED: { label: '已过期', tagType: 'info' },
  CANCELLED: { label: '已取消', tagType: 'info' },
}

/** 动作类型 actionType */
export type ActionType = 'CREATE_AFTER_SALES' | 'ISSUE_COUPON' | 'CREATE_INVOICE' | 'REFUND' | 'RETURN_REQUEST' | 'APPOINTMENT_CANCEL' | 'CLAIM_SUBMIT' | 'NOTIFICATION_SEND'
export const ACTION_TYPE_META: Record<ActionType, { label: string }> = {
  CREATE_AFTER_SALES: { label: '创建售后单' },
  ISSUE_COUPON: { label: '发放优惠券' },
  CREATE_INVOICE: { label: '补开发票' },
  REFUND: { label: '退款' },
  RETURN_REQUEST: { label: '退货申请' },
  APPOINTMENT_CANCEL: { label: '取消预约' },
  CLAIM_SUBMIT: { label: '提交理赔' },
  NOTIFICATION_SEND: { label: '发送通知' },
}

/** 审计类型 auditType（cs_action_audit） */
export type AuditType =
  | 'CREATED'
  | 'APPROVAL_REQUESTED'
  | 'APPROVED'
  | 'REJECTED'
  | 'EXECUTED'
  | 'FAILED'
  | 'CANCELLED'
  | 'EXPIRED'

export const AUDIT_TYPE_META: Record<AuditType, { label: string }> = {
  CREATED: { label: '创建' },
  APPROVAL_REQUESTED: { label: '请求审批' },
  APPROVED: { label: '审批通过' },
  REJECTED: { label: '审批拒绝' },
  EXECUTED: { label: '已执行' },
  FAILED: { label: '执行失败' },
  CANCELLED: { label: '已取消' },
  EXPIRED: { label: '已过期' },
}

/** 操作人类型 operatorType */
export type OperatorType = 'AI' | 'AGENT' | 'SUPERVISOR' | 'SYSTEM'
export const OPERATOR_TYPE_META: Record<OperatorType, { label: string }> = {
  AI: { label: 'AI' },
  AGENT: { label: '客服' },
  SUPERVISOR: { label: '主管' },
  SYSTEM: { label: '系统' },
}
