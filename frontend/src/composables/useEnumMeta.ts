/**
 * 枚举展示组合式函数
 * ====================================================================
 * 把“枚举值 -> 中文标签 + 标签颜色”的查表逻辑封装成 hook，
 * 让组件里不用每次都 import META 表。
 *
 * 用法：
 *   const { intentTag, riskTag, routeTag } = useEnumMeta()
 *   intentTag('REFUND') // { label: '退款退货', type: 'warning' }
 * ====================================================================
 */
import {
  INTENT_META,
  RISK_META,
  SENTIMENT_META,
  ROUTE_TARGET_META,
  HIT_STATUS_META,
  CONVERSATION_STATUS_META,
  TICKET_STATUS_META,
  TICKET_PRIORITY_META,
  ROUTING_STATUS_META,
  ASSIGNMENT_TYPE_META,
  SLA_TYPE_META,
  SLA_STATUS_META,
  ACTION_STATUS_META,
  APPROVAL_STATUS_META,
  ACTION_TYPE_META,
  AUDIT_TYPE_META,
  OPERATOR_TYPE_META,
  type IntentCode,
  type RiskLevel,
  type Sentiment,
  type RouteTarget,
  type HitStatus,
  type ConversationStatus,
  type TicketStatus,
  type TicketPriority,
  type RoutingStatus,
  type AssignmentType,
  type SlaType,
  type SlaStatus,
  type ActionStatus,
  type ApprovalStatus,
  type ActionType,
  type AuditType,
  type OperatorType,
} from '@/constants/enums'

/** 标签元数据的最小返回结构，配合 <el-tag :type> 使用。 */
export interface TagMeta {
  label: string
  /** Element Plus <el-tag> 的 type 属性值 */
  tagType: 'primary' | 'success' | 'warning' | 'danger' | 'info'
}

const FALLBACK: TagMeta = { label: '未知', tagType: 'info' }

export function useEnumMeta() {
  /** 意图 -> 标签元数据 */
  const intentTag = (code: IntentCode | string | null | undefined): TagMeta => {
    if (!code) return { label: '—', tagType: 'info' }
    return INTENT_META[code as IntentCode] ?? FALLBACK
  }

  /** 风险 -> 标签元数据 */
  const riskTag = (level: RiskLevel | string | null | undefined): TagMeta => {
    if (!level) return { label: '—', tagType: 'info' }
    return RISK_META[level as RiskLevel] ?? FALLBACK
  }

  /** 情绪 -> 标签元数据 */
  const sentimentTag = (s: Sentiment | string | null | undefined): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return SENTIMENT_META[s as Sentiment] ?? FALLBACK
  }

  /** 路由目标 -> 标签元数据 */
  const routeTag = (r: RouteTarget | string | null | undefined): TagMeta => {
    if (!r) return { label: '—', tagType: 'info' }
    return ROUTE_TARGET_META[r as RouteTarget] ?? FALLBACK
  }

  /** 命中状态 -> 标签元数据 */
  const hitStatusTag = (h: HitStatus | string | null | undefined): TagMeta => {
    if (!h) return { label: '—', tagType: 'info' }
    return HIT_STATUS_META[h as HitStatus] ?? FALLBACK
  }

  /** 会话状态 -> 标签元数据 */
  const conversationStatusTag = (
    s: ConversationStatus | string | null | undefined,
  ): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return CONVERSATION_STATUS_META[s as ConversationStatus] ?? FALLBACK
  }

  /** 工单状态 -> 标签 */
  const ticketStatusTag = (s: TicketStatus | string | null | undefined): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return TICKET_STATUS_META[s as TicketStatus] ?? { label: String(s), tagType: 'info' }
  }

  /** 工单优先级 -> 标签 */
  const ticketPriorityTag = (p: TicketPriority | string | null | undefined): TagMeta => {
    if (!p) return { label: '—', tagType: 'info' }
    return TICKET_PRIORITY_META[p as TicketPriority] ?? FALLBACK
  }

  /** 分流结果 -> 标签 */
  const routingStatusTag = (r: RoutingStatus | string | null | undefined): TagMeta => {
    if (!r) return { label: '—', tagType: 'info' }
    return ROUTING_STATUS_META[r as RoutingStatus] ?? FALLBACK
  }

  /** 分配类型 -> 标签 */
  const assignmentTypeTag = (a: AssignmentType | string | null | undefined): TagMeta => {
    if (!a) return { label: '—', tagType: 'info' }
    return ASSIGNMENT_TYPE_META[a as AssignmentType] ?? FALLBACK
  }

  /** SLA 类型 -> 中文（无颜色，纯文本） */
  const slaTypeLabel = (t: SlaType | string | null | undefined): string => {
    if (!t) return '—'
    return SLA_TYPE_META[t as SlaType]?.label ?? String(t)
  }

  /** SLA 状态 -> 标签 */
  const slaStatusTag = (s: SlaStatus | string | null | undefined): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return SLA_STATUS_META[s as SlaStatus] ?? FALLBACK
  }

  /** 动作状态 -> 标签 */
  const actionStatusTag = (s: ActionStatus | string | null | undefined): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return ACTION_STATUS_META[s as ActionStatus] ?? { label: String(s), tagType: 'info' }
  }

  /** 审批状态 -> 标签 */
  const approvalStatusTag = (s: ApprovalStatus | string | null | undefined): TagMeta => {
    if (!s) return { label: '—', tagType: 'info' }
    return APPROVAL_STATUS_META[s as ApprovalStatus] ?? FALLBACK
  }

  /** 动作类型 -> 中文 */
  const actionTypeLabel = (t: ActionType | string | null | undefined): string => {
    if (!t) return '—'
    return ACTION_TYPE_META[t as ActionType]?.label ?? String(t)
  }

  /** 审计类型 -> 中文 */
  const auditTypeLabel = (t: AuditType | string | null | undefined): string => {
    if (!t) return '—'
    return AUDIT_TYPE_META[t as AuditType]?.label ?? String(t)
  }

  /** 操作人类型 -> 中文 */
  const operatorTypeLabel = (t: OperatorType | string | null | undefined): string => {
    if (!t) return '—'
    return OPERATOR_TYPE_META[t as OperatorType]?.label ?? String(t)
  }

  return {
    intentTag,
    riskTag,
    sentimentTag,
    routeTag,
    hitStatusTag,
    conversationStatusTag,
    ticketStatusTag,
    ticketPriorityTag,
    routingStatusTag,
    assignmentTypeTag,
    slaTypeLabel,
    slaStatusTag,
    actionStatusTag,
    approvalStatusTag,
    actionTypeLabel,
    auditTypeLabel,
    operatorTypeLabel,
  }
}
