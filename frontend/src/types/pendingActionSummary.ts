/**
 * Agent 动作摘要（PendingActionSummary）
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.approval.dto.PendingActionSummary。
 * 在 Agent Chat 响应里随 answer 一起返回，表示 Agent 提议的业务动作。
 *
 * 与 PendingActionItem 的区别：
 *   - PendingActionItem：用于审批中心列表，字段全。
 *   - PendingActionSummary：用于 Agent 对话里展示动作卡片，字段精简。
 * ====================================================================
 */
import type { ActionType, ActionStatus, ApprovalStatus, RiskLevel } from '@/constants/enums'

export interface PendingActionSummary {
  pendingActionId: number
  businessActionId: number
  actionNo: string
  actionType: ActionType | string
  actionStatus: ActionStatus | string
  approvalStatus: ApprovalStatus | string
  riskLevel: RiskLevel | string
  /** 动作摘要（给用户看的可读说明） */
  summary: string
  requiresHumanApproval: boolean
}
