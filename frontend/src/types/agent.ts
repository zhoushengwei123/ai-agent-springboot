/**
 * 阶段 5.7：统一客服 Agent 对话 DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.agent.dto 包下的 record 类。
 * 覆盖：阶段4.5 if/else 路由、阶段5.5 Tool Calling、阶段5.6 动作提议、
 * 阶段5.7 AgentGraph 主入口。
 *
 * 注意：/chat-graph 是当前智能客服 Agent 的最终整合入口。
 *      它的请求字段和 CustomerAgentChatRequest 基本一致，但响应是图状态模型。
 * ====================================================================
 */
import type { IntentAnalysisResponse } from './intent'
import type { Citation } from './rag'
import type { PendingActionSummary } from './pendingActionSummary'

/** 统一 Agent 对话请求。对应多个 /api/v1/cs/agent/* 接口共用。 */
export interface CustomerAgentChatRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull */
  customerId: number
  /** 可空，传了则写回会话链路 */
  conversationId?: number | null
  /** 可空，渠道类型 */
  channelType?: string | null
  /** 必填，@NotBlank，用户消息 */
  messageText: string
  /** 可空，RAG 检索的知识空间 ID */
  knowledgeSpaceId?: number | null
  /** 可空，订单号（订单类问题用） */
  orderNo?: string | null
  /** 可空，RAG topK */
  topK?: number | null
  /** 可空，RAG 最低相似度 */
  minSimilarity?: number | null
}

/** Agent 工具调用结果（嵌套在响应里）。 */
export interface AgentToolResult {
  /** 工具名，如 queryOrder/queryLogistics/queryKnowledge */
  toolName: string
  /** 执行状态：SUCCESS/FAILED */
  status: string
  /** 摘要说明 */
  summary: string | null
  /** 工具返回数据 */
  payload: Record<string, unknown> | null
}

/** 统一 Agent 对话响应（基础版，阶段 4.5/5.5 共用）。 */
export interface CustomerAgentChatResponse {
  /** 最终回答 */
  answer: string
  /** 路由决策说明 */
  routeDecision: string | null
  /** RAG 检索 queryId */
  ragQueryId: string | null
  /** RAG 命中状态 */
  ragHitStatus: string | null
  /** 关联工单号 */
  ticketNo: string | null
  conversationId: number | null
  userMessageId: number | null
  aiMessageId: number | null
  ticketId: number | null
  /** 意图分析结果（嵌套） */
  intent: IntentAnalysisResponse | null
  /** RAG 引用来源 */
  citations: Citation[]
  /** 工具调用结果 */
  toolResults: AgentToolResult[]
  /** 调试 trace */
  trace: Record<string, unknown> | null
  /** 是否需要转人工 */
  handoffRequired: boolean
}

/** 阶段 5.6 动作提议响应（在基础版上加 pendingActions）。 */
export interface CustomerAgentActionChatResponse extends Omit<CustomerAgentChatResponse, 'trace'> {
  /** 执行模式，固定 SPRING_AI_TOOL_CALLING_WITH_ACTIONS */
  mode: string
  trace: Record<string, unknown> | string | null
  /** Agent 提议的业务动作（可能需要人工审批） */
  pendingActions: PendingActionSummary[]
}

/** AgentGraph 启动请求。当前字段与 CustomerAgentChatRequest 一致，单独命名便于页面表达主入口。 */
export type AgentGraphRequest = CustomerAgentChatRequest

/** AgentGraph 手动恢复请求。正常 approve 后后端会自动回调，手动 resume 用于调试/补偿。 */
export interface AgentGraphResumeRequest {
  tenantId: number
  pendingActionId: number
}

/** AgentGraph trace 单步记录。后端是 Map，这里保留扩展字段。 */
export interface AgentGraphTraceStep {
  node?: string
  action?: string
  summary?: string
  timestamp?: string
  [key: string]: unknown
}

/** AgentGraph 工具结果。后端由 ToolResult 转 Map 返回，字段和 5.5/5.6 基本一致。 */
export interface AgentGraphToolResult {
  toolName?: string
  status?: string
  summary?: string | null
  payload?: unknown
  [key: string]: unknown
}

/** AgentGraph 待确认动作。后端由 PendingActionSummary 转 Map 返回。 */
export interface AgentGraphPendingAction extends PendingActionSummary {
  /** 第 9.5 阶段：该动作属于哪个结构化子任务。 */
  taskId?: string
  [key: string]: unknown
}

/** 第 9.5 阶段结构化子任务；字段由后端受控 Planner/Gate/Dispatcher 生成。 */
export interface AgentGraphTaskSpec {
  taskId: string
  originalIndex: number
  sourceSpan: string
  taskType: string
  agentRole: string
  normalizedQuery: string
  requiredSlots: string[]
  businessKeys: Record<string, string>
  requiresApproval: boolean
  confidence: number
  status: string
  toolNames: string[]
  planningReason: string
}

/** 第 9.5 阶段任务总账。 */
export interface AgentGraphTaskPlan {
  planVersion: string
  originalQuery: string
  multiIntent: boolean
  source: string
  plannerConfidence: number
  coverageComplete: boolean
  coverageFindings: string[]
  subTasks: AgentGraphTaskSpec[]
}

/** 每个 taskId 的独立执行结果；最终回答必须逐项覆盖。 */
export interface AgentGraphTaskResult {
  taskId: string
  taskType: string
  agentRole: string
  status: string
  answer: string
  toolResults: AgentGraphToolResult[]
  pendingActions: AgentGraphPendingAction[]
  errorCode: string | null
  errorMessage: string | null
  attempts: number
  latencyMs: number
}

/** AgentGraph 响应。对应 /api/v1/cs/agent/chat-graph 和 /chat-graph/resume。 */
export interface AgentGraphResponse {
  answer: string | null
  conversationId: number | null
  runId: number | null
  status: 'DONE' | 'BLOCKED_ON_CONFIRM' | 'FAILED' | string
  intent: Record<string, unknown> | null
  toolResults: AgentGraphToolResult[]
  pendingActions: AgentGraphPendingAction[]
  ragAnswer: Record<string, unknown> | null
  ticketInfo: Record<string, unknown> | null
  trace: AgentGraphTraceStep[]
  /** 机器可读节点指标，与 trace 的自然语言展示分离。 */
  observability: Record<string, unknown>
  taskPlan: AgentGraphTaskPlan | Record<string, never>
  taskResults: AgentGraphTaskResult[]
  taskSummary: Record<string, unknown>
  outcome: 'SUCCESS' | 'PARTIAL_SUCCESS' | 'NEED_CLARIFICATION' | 'PENDING_APPROVAL' | 'FAILED' | string
  blockedAtNode: string | null
  errorMessage: string | null
}
