/**
 * 阶段 2：意图识别 API
 * ====================================================================
 * 对应后端 IntentAnalysisController，路径前缀 /api/v1/cs/intent。
 * 覆盖：纯文本分析（不落库）、已入库消息分析并写回。
 * ====================================================================
 */
import { request } from './request'
import type {
  IntentAnalysisRequest,
  IntentAnalysisResponse,
  AnalyzeMessageRequest,
  AnalyzeMessageResponse,
} from '@/types/intent'

const BASE = '/v1/cs/intent'

/**
 * 分析一段文本，只返回分类结果，不落库。
 * POST /api/v1/cs/intent/analyze-text
 * 用于调试规则分类效果（Apifox 式调试），不影响会话数据。
 */
export function analyzeText(
  body: IntentAnalysisRequest,
): Promise<IntentAnalysisResponse> {
  return request<IntentAnalysisResponse>({
    url: `${BASE}/analyze-text`,
    method: 'post',
    data: body,
  })
}

/**
 * 分析已入库消息，并把结果写回 cs_message / cs_conversation / 关联工单。
 * POST /api/v1/cs/intent/analyze-message
 * 说明：通常不需要手动调——阶段1的 addMessage 已自动触发这个逻辑。
 * 这个接口主要用于对历史消息补分析，或调试时单独验证写回效果。
 */
export function analyzeMessage(
  body: AnalyzeMessageRequest,
): Promise<AnalyzeMessageResponse> {
  return request<AnalyzeMessageResponse>({
    url: `${BASE}/analyze-message`,
    method: 'post',
    data: body,
  })
}
