/**
 * 阶段 5.6：业务动作与人工审批 API
 * ====================================================================
 * 对应后端 PendingActionController（cs 版），路径前缀 /api/v1/cs/pending-actions。
 *
 * 业务背景：
 *   Agent 提议的动作（创建售后/发券/开票）若被判为高风险（金额≥500），
 *   会落一条 pending_action 等待审批。这套接口就是审批中心的全部操作。
 *   - 低风险：用户自助 confirm（需 confirmToken）。
 *   - 高风险：主管 approve（需 supervisorId）。
 * ====================================================================
 */
import { request } from './request'
import type {
  ConfirmActionRequest,
  ApproveActionRequest,
  RejectActionRequest,
  CancelActionRequest,
  ExecuteActionResult,
  PendingActionItem,
  PendingActionDetail,
} from '@/types/approval'
import type { ApprovalStatus } from '@/constants/enums'

const BASE = '/v1/cs/pending-actions'

/**
 * 查询待审批动作列表。
 * GET /api/v1/cs/pending-actions?tenantId=&status=
 * @param tenantId 必填
 * @param status 可选过滤：PENDING/APPROVED/REJECTED/EXPIRED/CANCELLED
 */
export function listPendingActions(
  tenantId: number,
  status?: ApprovalStatus,
): Promise<PendingActionItem[]> {
  return request<PendingActionItem[]>({
    url: BASE,
    method: 'get',
    params: { tenantId, status },
  })
}

/**
 * 查待审批动作详情（含审计流水）。
 * GET /api/v1/cs/pending-actions/{id}?tenantId=
 */
export function getPendingActionDetail(
  id: number,
  tenantId: number,
): Promise<PendingActionDetail> {
  return request<PendingActionDetail>({
    url: `${BASE}/${id}`,
    method: 'get',
    params: { tenantId },
  })
}

/**
 * 用户自助确认（低风险动作）。
 * POST /api/v1/cs/pending-actions/{id}/confirm
 * 高风险动作调这个会被后端拒绝（返回 400，提示走 approve）。
 */
export function confirmPendingAction(
  id: number,
  body: ConfirmActionRequest,
): Promise<ExecuteActionResult> {
  return request<ExecuteActionResult>({
    url: `${BASE}/${id}/confirm`,
    method: 'post',
    data: body,
  })
}

/**
 * 主管审批通过（高风险必走）。
 * POST /api/v1/cs/pending-actions/{id}/approve
 * 审批通过后立即执行业务（创建售后单/发券/开票）。
 */
export function approvePendingAction(
  id: number,
  body: ApproveActionRequest,
): Promise<ExecuteActionResult> {
  return request<ExecuteActionResult>({
    url: `${BASE}/${id}/approve`,
    method: 'post',
    data: body,
  })
}

/**
 * 拒绝审批。
 * POST /api/v1/cs/pending-actions/{id}/reject
 * 终态 REJECTED，不执行业务。
 */
export function rejectPendingAction(
  id: number,
  body: RejectActionRequest,
): Promise<ExecuteActionResult> {
  return request<ExecuteActionResult>({
    url: `${BASE}/${id}/reject`,
    method: 'post',
    data: body,
  })
}

/**
 * 取消动作。
 * POST /api/v1/cs/pending-actions/{id}/cancel
 * 终态 CANCELLED，不执行业务。
 */
export function cancelPendingAction(
  id: number,
  body: CancelActionRequest,
): Promise<ExecuteActionResult> {
  return request<ExecuteActionResult>({
    url: `${BASE}/${id}/cancel`,
    method: 'post',
    data: body,
  })
}

/**
 * 批量把过期且仍 PENDING 的动作标记为 EXPIRED。
 * POST /api/v1/cs/pending-actions/expire-overdue?tenantId=
 * 返回 { expiredCount: n }
 */
export function expireOverdueActions(
  tenantId: number,
): Promise<{ expiredCount: number }> {
  return request<{ expiredCount: number }>({
    url: `${BASE}/expire-overdue`,
    method: 'post',
    params: { tenantId },
  })
}
