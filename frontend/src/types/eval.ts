/**
 * AgentGraph 全链路评估前端类型。
 *
 * 后端分两类数据：
 * - OnlineEvalEvent：真实 chatWithGraph 流量自动生成的质量信号。
 * - EvalRun / EvalItemResult：离线 golden case 回归评估结果。
 */

export interface AgentOnlineEvalEvent {
  id: number
  tenantId: number
  customerId: number | null
  conversationId: number | null
  agentRunId: number | null
  channelType: string | null
  queryHash: string | null
  graphStatus: string | null
  intentCode: string | null
  riskLevel: string | null
  shouldEscalate: boolean | null
  toolCount: number
  pendingActionCount: number
  traceNodeCount: number
  memoryLoaded: boolean | null
  memorySlotCount: number
  memoryRelatedCount: number
  rewriteStrategy: string | null
  rewriteEffective: boolean | null
  rewriteLatencyMs: number | null
  ragHitStatus: string | null
  ragCitationCount: number
  estimatedInputTokens: number
  estimatedOutputTokens: number
  estimatedTotalTokens: number
  estimatedCostCny: number
  autoScore: number
  autoPassed: boolean
  signalsJson: string | null
  findingsJson: string | null
  latencyMs: number | null
  createdAt: string
}

export interface AgentEvalRun {
  id: number
  tenantId: number
  datasetId: number
  runName: string | null
  runStatus: string
  agentVersion: string | null
  intentModelVersion: string | null
  itemCount: number
  passedCount: number
  overallMetricsJson: string | null
  baselineRunId: number | null
  diffMetricsJson: string | null
  costMs: number | null
  errorMessage: string | null
  createdAt: string
  updatedAt: string
}

export interface AgentEvalItemResult {
  id: number
  runId: number
  itemId: number
  tenantId: number
  status: string
  score: number
  nodeScoresJson: string | null
  expectedJson: string | null
  actualJson: string | null
  findingsJson: string | null
  latencyMs: number | null
  errorMessage: string | null
  createdAt: string
}

export interface AgentEvalTraceEvent {
  id: number
  runId: number
  itemResultId: number
  agentRunId: number | null
  nodeName: string
  nodeStatus: string | null
  outputSummaryJson: string | null
  metricsContextJson: string | null
  costMs: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
}

export type JsonRecord = Record<string, unknown>
