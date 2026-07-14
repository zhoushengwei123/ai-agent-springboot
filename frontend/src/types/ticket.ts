/**
 * 阶段 5：工单自动分流 DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.ticket.dto 包下的 record 类。
 * 覆盖：单个/批量分流、工单聚合详情（含分配历史、事件流、SLA）。
 * ====================================================================
 */
import type {
  TicketPriority,
  RoutingStatus,
  AssignmentType,
  SlaType,
  SlaStatus,
  RiskLevel,
} from '@/constants/enums'
import type { CsTicket } from './foundation'

/** 单个分流请求。对应 POST /api/v1/cs/tickets/route body。 */
export interface TicketRouteRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull，要分流的工单 ID */
  ticketId: number
  /** 可空，是否强制重新分流（已分配的工单默认跳过） */
  forceReroute?: boolean | null
  /** 可空，操作人 ID（审计用） */
  operatorId?: number | null
}

/** 分流结果。 */
export interface TicketRouteResponse {
  ticketId: number
  ticketNo: string
  /** 分流结果：ROUTED/SKIPPED/FAILED */
  routingStatus: RoutingStatus
  /** 分流前状态 */
  fromStatus: string
  /** 分流后状态 */
  toStatus: string
  /** 命中的分流规则 ID */
  matchedRuleId: number | null
  /** 命中的分流规则编码 */
  matchedRuleCode: string | null
  /** 分配到的队列 ID */
  queueId: number | null
  /** 队列编码 */
  queueCode: string | null
  /** 队列名称 */
  queueName: string | null
  /** 分配到的客服 ID */
  agentId: number | null
  /** 客服姓名 */
  agentName: string | null
  /** 优先级 */
  priority: TicketPriority | string | null
  /** 风险等级 */
  riskLevel: RiskLevel | string | null
  /** 首次响应截止时间 */
  firstResponseDueAt: string | null
  /** 解决截止时间 */
  resolutionDueAt: string | null
  /** 原因说明（如 SKIPPED 时解释为什么跳过） */
  reason: string | null
  /** 调试 trace */
  trace: Record<string, unknown> | null
}

/** 批量分流请求。对应 POST /api/v1/cs/tickets/route-open body。 */
export interface TicketBatchRouteRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 要批量分流的工单状态，默认 OPEN */
  status?: string
  /** 限制条数 */
  limit?: number | null
  /** 操作人 ID */
  operatorId?: number | null
}

/** 批量分流结果。 */
export interface TicketBatchRouteResponse {
  tenantId: number
  scannedCount: number
  routedCount: number
  skippedCount: number
  failedCount: number
  /** 每条工单的分流明细 */
  results: TicketRouteResponse[]
}

/** 工单分配历史（一条记录）。 */
export interface TicketAssignment {
  id: number
  fromQueueId: number | null
  toQueueId: number | null
  fromAgentId: number | null
  toAgentId: number | null
  /** 分配类型：AUTO_ROUTED/MANUAL_ASSIGN/ESCALATION */
  assignmentType: AssignmentType | string
  assignmentReason: string | null
  assignedAt: string
}

/** 工单事件流（一条记录）。 */
export interface TicketEvent {
  id: number
  /** 事件类型，如 ASSIGNED/ROUTING_SKIPPED */
  eventType: string
  fromStatus: string | null
  toStatus: string | null
  /** 操作人类型：AI/AGENT/SUPERVISOR/SYSTEM */
  operatorType: string | null
  operatorId: number | null
  eventSummary: string | null
  /** 事件载荷（JSON 字符串） */
  eventPayload: string | null
  createdAt: string
}

/** 工单 SLA（一条记录）。 */
export interface TicketSla {
  id: number
  /** SLA 类型：FIRST_RESPONSE/RESOLUTION/ESCALATION */
  slaType: SlaType | string
  /** SLA 状态：RUNNING/MET/BREACHED/CANCELLED */
  slaStatus: SlaStatus | string
  dueAt: string | null
  metAt: string | null
  breachedAt: string | null
  /** 超时分钟数 */
  breachMinutes: number | null
}

/** 工单聚合详情。对应 GET /api/v1/cs/tickets/{ticketId}。 */
export interface TicketDetail {
  /** 工单主信息（复用阶段1的 CsTicket） */
  ticket: CsTicket
  /** 分配历史列表 */
  assignments: TicketAssignment[]
  /** 事件流列表 */
  events: TicketEvent[]
  /** SLA 列表 */
  slas: TicketSla[]
}
