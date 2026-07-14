/**
 * AgentGraph 全链路评估 API。
 *
 * 对应后端 /api/v1/cs/agent-graph-eval/**。
 * 这里主要用于查看自动评估事件和离线回归结果；真实在线评估由后端 chatWithGraph 自动写入。
 */
import { request } from './request'
import type {
  AgentEvalItemResult,
  AgentEvalRun,
  AgentEvalTraceEvent,
  AgentOnlineEvalEvent,
} from '@/types/eval'

const BASE = '/v1/cs/agent-graph-eval'

export function listOnlineEvalEvents(params: {
  tenantId: number
  limit?: number
  autoPassed?: boolean
}): Promise<AgentOnlineEvalEvent[]> {
  return request<AgentOnlineEvalEvent[]>({
    url: `${BASE}/online-events`,
    method: 'get',
    params,
  })
}

export function listAgentEvalRuns(params: {
  tenantId: number
  datasetId?: number
  limit?: number
}): Promise<AgentEvalRun[]> {
  return request<AgentEvalRun[]>({
    url: `${BASE}/runs`,
    method: 'get',
    params,
  })
}

export function listAgentEvalRunResults(
  runId: number,
  params: { tenantId: number; limit?: number },
): Promise<AgentEvalItemResult[]> {
  return request<AgentEvalItemResult[]>({
    url: `${BASE}/runs/${runId}/results`,
    method: 'get',
    params,
  })
}

export function listAgentEvalTrace(
  itemResultId: number,
  tenantId: number,
): Promise<AgentEvalTraceEvent[]> {
  return request<AgentEvalTraceEvent[]>({
    url: `${BASE}/results/${itemResultId}/trace`,
    method: 'get',
    params: { tenantId },
  })
}
