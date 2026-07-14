/**
 * 阶段 5.6：业务动作与人工审批 DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.approval.dto 包下的 record 类。
 * 覆盖：待审批动作列表、详情（含审计）、确认/审批/拒绝/取消请求与执行结果。
 *
 * 业务背景：
 *   动作型工具（创建售后/发券/开票）若被判为高风险（金额≥500），
 *   不会立即执行，而是创建一条 pending_action 等待人工审批。
 *   这个模块就是审批中心的全部数据结构。
 * ====================================================================
 */
import type {
  ActionStatus,
  ApprovalStatus,
  ActionType,
  AuditType,
  RiskLevel,
} from '@/constants/enums'

/* ----------------------------- 请求体 ----------------------------- */

/** 用户自助确认请求（低风险）。对应 POST /pending-actions/{id}/confirm body。 */
export interface ConfirmActionRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotBlank，防重放令牌（来自创建动作时返回的 confirmToken） */
  confirmToken: string
  /** 可空，操作人 ID */
  operatorId?: number | null
}

/** 主管审批通过请求（高风险必走）。对应 POST /pending-actions/{id}/approve body。 */
export interface ApproveActionRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull，主管 ID */
  supervisorId: number
  /** 可空，审批意见 */
  comment?: string | null
}

/** 拒绝请求。对应 POST /pending-actions/{id}/reject body。 */
export interface RejectActionRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 可空 */
  operatorId?: number | null
  /** 必填，@NotBlank，拒绝原因 */
  reason: string
}

/** 取消请求。对应 POST /pending-actions/{id}/cancel body。 */
export interface CancelActionRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 可空 */
  operatorId?: number | null
  /** 可空，取消原因 */
  reason?: string | null
}

/* ----------------------------- 响应体 ----------------------------- */

/** 动作执行结果（确认/审批/拒绝/取消 后返回）。 */
export interface ExecuteActionResult {
  businessActionId: number
  actionNo: string
  /** 动作类型 */
  actionType: ActionType | string
  /** 动作状态 */
  actionStatus: ActionStatus | string
  /** 错误信息（FAILED 时有值） */
  errorMessage: string | null
  /** 执行结果载荷（如售后单号、券码等） */
  result: Record<string, unknown> | null
}

/** 待审批动作列表项。对应 GET /pending-actions 返回元素。 */
export interface PendingActionItem {
  pendingActionId: number
  businessActionId: number
  conversationId: number | null
  ticketId: number | null
  actionNo: string
  actionType: ActionType | string
  actionStatus: ActionStatus | string
  /** 审批状态：PENDING/APPROVED/REJECTED/EXPIRED/CANCELLED */
  approvalStatus: ApprovalStatus | string
  riskLevel: RiskLevel | string
  approvalReason: string | null
  expiresAt: string | null
  createdAt: string
  requiresApproval: boolean
}

/** 单条审计记录（嵌套在详情里）。 */
export interface AuditEntry {
  /** 审计类型：CREATED/APPROVAL_REQUESTED/APPROVED/... */
  auditType: AuditType | string
  /** 操作人类型：AI/AGENT/SUPERVISOR/SYSTEM */
  operatorType: string | null
  operatorId: number | null
  auditSummary: string | null
  createdAt: string
}

/** 待审批动作详情。对应 GET /pending-actions/{id}。 */
export interface PendingActionDetail {
  pendingActionId: number
  businessActionId: number
  conversationId: number | null
  ticketId: number | null
  customerId: number | null
  tenantId: number
  actionNo: string
  actionType: ActionType | string
  actionStatus: ActionStatus | string
  approvalStatus: ApprovalStatus | string
  riskLevel: RiskLevel | string
  approvalReason: string | null
  errorMessage: string | null
  expiresAt: string | null
  createdAt: string
  requiresApproval: boolean
  /** 请求载荷（创建动作时的参数，如订单号/金额） */
  requestPayload: Record<string, unknown> | null
  /** 响应载荷（执行后的业务结果） */
  responsePayload: Record<string, unknown> | null
  /** 审计流水（按时间正序展示操作链路） */
  audits: AuditEntry[]
}
