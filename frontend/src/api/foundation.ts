/**
 * 阶段 1：客服基础域 API
 * ====================================================================
 * 对应后端 CustomerFoundationController，路径前缀 /api/v1/cs/foundation。
 * 覆盖：租户、客户、会话、消息、工单的查询与创建。
 *
 * 多租户约定：
 *   所有查询/创建接口都必带 tenantId。前端从全局租户 store 取当前选中租户。
 * ====================================================================
 */
import { request } from './request'
import type { PageResponse } from '@/types/common'
import type {
  CsTenant,
  CsCustomer,
  CustomerPageQuery,
  CsConversation,
  ConversationPageQuery,
  CreateConversationRequest,
  CsMessage,
  AddMessageRequest,
  ConversationDetail,
  CsTicket,
  TicketPageQuery,
} from '@/types/foundation'

const BASE = '/v1/cs/foundation'

/* ----------------------------- 租户 ----------------------------- */

/**
 * 查询启用的租户列表。
 * GET /api/v1/cs/foundation/tenants
 * 这是整个工作台的入口：拿到 tenantId 后才能调其它接口。
 */
export function listActiveTenants(): Promise<CsTenant[]> {
  return request<CsTenant[]>({ url: `${BASE}/tenants`, method: 'get' })
}

/* ----------------------------- 客户 ----------------------------- */

/**
 * 分页查询客户（强制租户边界）。
 * GET /api/v1/cs/foundation/customers
 */
export function pageCustomers(query: CustomerPageQuery): Promise<PageResponse<CsCustomer>> {
  return request<PageResponse<CsCustomer>>({
    url: `${BASE}/customers`,
    method: 'get',
    params: query,
  })
}

/* ----------------------------- 会话 ----------------------------- */

/**
 * 分页查询会话，支持按状态/风险/意图过滤。
 * GET /api/v1/cs/foundation/conversations
 */
export function pageConversations(
  query: ConversationPageQuery,
): Promise<PageResponse<CsConversation>> {
  return request<PageResponse<CsConversation>>({
    url: `${BASE}/conversations`,
    method: 'get',
    params: query,
  })
}

/**
 * 查询会话详情（含最近 N 条消息）。
 * GET /api/v1/cs/foundation/conversations/{conversationId}
 * @param conversationId 会话 ID
 * @param tenantId 租户 ID（query 必填）
 * @param recentMessageLimit 最近消息条数，默认由后端决定
 */
export function getConversationDetail(
  conversationId: number,
  tenantId: number,
  recentMessageLimit?: number,
): Promise<ConversationDetail> {
  return request<ConversationDetail>({
    url: `${BASE}/conversations/${conversationId}`,
    method: 'get',
    params: { tenantId, recentMessageLimit },
  })
}

/**
 * 创建客服会话并写入首条用户消息（不调 LLM）。
 * POST /api/v1/cs/foundation/conversations
 * 咬合点：会话创建后，首条消息会被阶段2意图识别自动分析并写回会话/消息字段。
 */
export function createConversation(
  body: CreateConversationRequest,
): Promise<CsConversation> {
  return request<CsConversation>({
    url: `${BASE}/conversations`,
    method: 'post',
    data: body,
  })
}

/**
 * 给已有会话追加消息。
 * POST /api/v1/cs/foundation/messages
 * ★ 核心咬合点：addMessage 内部自动调用 IntentAnalysisService.analyzeMessageAndPersist，
 *   会把意图/情绪/风险写回 cs_message 和 cs_conversation。前端发完消息后刷新列表，
 *   就能看到会话的 currentIntent / riskLevel 实时变化。
 */
export function addMessage(body: AddMessageRequest): Promise<CsMessage> {
  return request<CsMessage>({ url: `${BASE}/messages`, method: 'post', data: body })
}

/* ----------------------------- 工单 ----------------------------- */

/**
 * 分页查询工单（只读）。
 * GET /api/v1/cs/foundation/tickets
 */
export function pageTickets(query: TicketPageQuery): Promise<PageResponse<CsTicket>> {
  return request<PageResponse<CsTicket>>({
    url: `${BASE}/tickets`,
    method: 'get',
    params: query,
  })
}
