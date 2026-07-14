/**
 * 阶段 2：意图识别 DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.intent 包下的 record 类。
 *
 * 注意：项目里有两个同名 IntentAnalysisResponse：
 *   - com.example.aiagent.customer.intent.IntentAnalysisResponse  ← 客服产品化域，前端用这个
 *   - com.example.aiagent.dto.IntentAnalysisResponse              ← 旧 LLM 学习接口，前端不用
 * ====================================================================
 */
import type {
  BusinessType,
  IntentCode,
  RiskLevel,
  RouteTarget,
  Sentiment,
} from '@/constants/enums'

/**
 * 意图分析结果。
 * 对应 com.example.aiagent.customer.intent.IntentAnalysisResponse。
 * 由 POST /api/v1/cs/intent/analyze-text 和 /analyze-message 返回。
 */
export interface IntentAnalysisResponse {
  /** 主意图码 */
  intentCode: IntentCode
  /** 业务类型 */
  businessType: BusinessType
  /** 情绪 */
  sentiment: Sentiment
  /** 风险等级 */
  riskLevel: RiskLevel
  /** 路由目标建议 */
  routeTarget: RouteTarget
  /** 是否需要升级主管（true 时 routeTarget 已被强制改写为 ESCALATION_QUEUE） */
  shouldEscalate: boolean
  /** 置信度 0~0.99 */
  confidence: number
  /** 命中的关键词列表（规则可解释性的体现） */
  matchedKeywords: string[]
  /** 分析来源，当前固定 RULE */
  analysisSource: string
  /** 可读解释 */
  explanation: string
}

/** POST /api/v1/cs/intent/analyze-text 请求体。 */
export interface IntentAnalysisRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotBlank，待分析的文本 */
  messageText: string
}

/** POST /api/v1/cs/intent/analyze-message 请求体。 */
export interface AnalyzeMessageRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull，已入库消息的 ID */
  messageId: number
}

/** POST /api/v1/cs/intent/analyze-message 响应。 */
export interface AnalyzeMessageResponse {
  tenantId: number
  messageId: number
  conversationId: number
  /** 嵌套意图分析结果 */
  result: IntentAnalysisResponse
}
