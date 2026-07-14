/**
 * 阶段 1：客服基础域 DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.dto 包下的 record 类。
 * 覆盖：租户、客户、会话、消息、工单、分页查询/创建请求。
 *
 * 字段与后端 record 一一对应：
 *   - 时间字段统一是 string（后端序列化为 yyyy-MM-dd HH:mm:ss）。
 *   - 可空字段（Long 可空、Boolean 包装类）标为可空。
 * ====================================================================
 */
import type { PageQuery } from './common'
import type {
  ConversationStatus,
  IntentCode,
  RiskLevel,
  Sentiment,
  SenderType,
} from '@/constants/enums'

/* ----------------------------- 租户 ----------------------------- */

/** 租户响应。对应 GET /api/v1/cs/foundation/tenants 返回的 List 元素。 */
export interface CsTenant {
  /** 租户 ID，即其它所有接口必填的 tenantId */
  id: number
  tenantCode: string
  tenantName: string
  tenantStatus: string
  industryType: string
  contactName: string
  contactEmail: string
  /** yyyy-MM-dd HH:mm:ss */
  createdAt: string
}

/* ----------------------------- 客户 ----------------------------- */

/** 客户响应。对应 GET /customers 分页 records 元素。 */
export interface CsCustomer {
  id: number
  tenantId: number
  customerNo: string
  customerName: string
  customerLevel: string
  customerStatus: string
  /** 脱敏手机号（后端已脱敏） */
  phoneMasked: string
  /** 脱敏邮箱（后端已脱敏） */
  emailMasked: string
  createdAt: string
}

/** 客户分页查询参数。 */
export interface CustomerPageQuery extends PageQuery {
  /** 必填：租户隔离边界 */
  tenantId: number
  /** 可选：按编号/名称模糊搜索 */
  keyword?: string
}

/* ----------------------------- 会话 ----------------------------- */

/** 会话响应。对应 POST /conversations 返回、GET /conversations 分页 records 元素。 */
export interface CsConversation {
  id: number
  tenantId: number
  conversationNo: string
  customerId: number
  /** 渠道类型，如 WEB/APP/WECHAT/PHONE 等 */
  channelType: string
  conversationStatus: ConversationStatus
  /** 当前意图（阶段2回写） */
  currentIntent: IntentCode | null
  /** 情绪（阶段2回写） */
  sentiment: Sentiment | null
  /** 风险等级（阶段2回写） */
  riskLevel: RiskLevel | null
  assignedQueueId: number | null
  assignedAgentId: number | null
  lastMessageAt: string | null
  createdAt: string
}

/** 会话分页查询参数。 */
export interface ConversationPageQuery extends PageQuery {
  /** 必填 */
  tenantId: number
  /** 可选过滤：会话状态 */
  status?: ConversationStatus
  /** 可选过滤：风险等级 */
  riskLevel?: RiskLevel
  /** 可选过滤：当前意图 */
  currentIntent?: IntentCode
}

/** 创建会话请求。对应 POST /api/v1/cs/foundation/conversations body。 */
export interface CreateConversationRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull */
  customerId: number
  /** 必填，@NotBlank，渠道如 WEB/APP/WECHAT */
  channelType: string
  /** 必填，@NotBlank，会话首条用户消息 */
  firstMessage: string
}

/* ----------------------------- 消息 ----------------------------- */

/** 消息响应。对应 POST /messages 返回、会话详情 recentMessages 元素。 */
export interface CsMessage {
  id: number
  tenantId: number
  conversationId: number
  senderType: SenderType
  senderId: number | null
  messageType: string
  contentText: string
  /** 是否 LLM 生成（Boolean 包装类，可能为 null） */
  llmGenerated: boolean | null
  /** 该消息的风险等级（阶段2回写） */
  riskLevel: RiskLevel | null
  /** 该消息识别出的意图（阶段2回写） */
  intentCode: IntentCode | null
  createdAt: string
}

/** 追加消息请求。对应 POST /api/v1/cs/foundation/messages body。 */
export interface AddMessageRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull */
  conversationId: number
  /** 必填，@NotBlank，发送方类型 CUSTOMER/AGENT/BOT/SYSTEM */
  senderType: SenderType
  /** 可空，发送方 ID（如客服 ID） */
  senderId?: number | null
  /** 必填，@NotBlank，消息正文 */
  contentText: string
}

/** 会话详情响应。对应 GET /conversations/{conversationId}。 */
export interface ConversationDetail {
  conversation: CsConversation
  recentMessages: CsMessage[]
}

/* ----------------------------- 工单 ----------------------------- */

/** 工单响应。对应 GET /tickets 分页 records 元素。 */
export interface CsTicket {
  id: number
  tenantId: number
  ticketNo: string
  customerId: number
  conversationId: number | null
  ticketType: string
  ticketStatus: string
  priority: string
  riskLevel: RiskLevel | null
  sentiment: Sentiment | null
  assignedQueueId: number | null
  assignedAgentId: number | null
  title: string
  /** 是否已升级（Boolean 包装类，可能为 null） */
  escalated: boolean | null
  createdAt: string
}

/** 工单分页查询参数。 */
export interface TicketPageQuery extends PageQuery {
  /** 必填 */
  tenantId: number
  status?: string
  ticketType?: string
  riskLevel?: RiskLevel
}
