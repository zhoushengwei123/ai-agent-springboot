/**
 * 阶段 5：工单自动分流 API
 * ====================================================================
 * 对应后端 TicketRoutingController，路径前缀 /api/v1/cs/tickets。
 *
 * 注意：这里只覆盖"分流"和"详情查询"接口。
 * 工单的列表分页仍走阶段1的 /foundation/tickets（只读），
 * 因为分流 Controller 没有提供 list 端点。
 * ====================================================================
 */
import { request } from './request'
import type {
  TicketRouteRequest,
  TicketRouteResponse,
  TicketBatchRouteRequest,
  TicketBatchRouteResponse,
  TicketDetail,
} from '@/types/ticket'

const BASE = '/v1/cs/tickets'

/**
 * 自动分流单个工单。
 * POST /api/v1/cs/tickets/route
 * 会写：工单主表状态 + 分配历史 + 事件流 + SLA + 分流日志。
 * SKIPPED 表示该工单不符合分流条件（如已分配且未强制重分流）。
 */
export function routeTicket(
  body: TicketRouteRequest,
): Promise<TicketRouteResponse> {
  return request<TicketRouteResponse>({
    url: `${BASE}/route`,
    method: 'post',
    data: body,
  })
}

/**
 * 批量分流指定状态的工单（默认 OPEN）。
 * POST /api/v1/cs/tickets/route-open
 * 用于把一批待分配工单一次性按规则分到队列/客服。
 */
export function routeOpenTickets(
  body: TicketBatchRouteRequest,
): Promise<TicketBatchRouteResponse> {
  return request<TicketBatchRouteResponse>({
    url: `${BASE}/route-open`,
    method: 'post',
    data: body,
  })
}

/**
 * 查工单聚合详情（含分配历史、事件流、SLA）。
 * GET /api/v1/cs/tickets/{ticketId}?tenantId=
 */
export function getTicketDetail(
  ticketId: number,
  tenantId: number,
): Promise<TicketDetail> {
  return request<TicketDetail>({
    url: `${BASE}/${ticketId}`,
    method: 'get',
    params: { tenantId },
  })
}
