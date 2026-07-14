/**
 * 阶段 5.7：统一客服 Agent 对话 API
 * ====================================================================
 * 对应后端 CustomerAgentChatController，路径前缀 /api/v1/cs/agent。
 *
 * 注意：这组接口依赖后端配置 LLM API Key 才能正常工作（会真实调用模型）。
 *      如果后端未配置 Key，调用会返回 500。
 *
 * 几个不同模式的区别（对应后端阶段演进）：
 *   - chat：阶段4.5 if/else 手写路由编排。
 *   - chat-tool-calling：阶段5.5 Spring AI Tool Calling。
 *   - chat-with-actions：阶段5.6 在 5.5 基础上加动作提议。
 *   - chat-graph：阶段5.7 LangGraph4j 图执行（支持中断/恢复）。
 * ====================================================================
 */
import { request } from './request'
import type {
  CustomerAgentChatRequest,
  CustomerAgentChatResponse,
  CustomerAgentActionChatResponse,
  AgentGraphRequest,
  AgentGraphResumeRequest,
  AgentGraphResponse,
} from '@/types/agent'

const BASE = '/v1/cs/agent'

/**
 * 阶段 4.5 if/else 路由编排版 Agent 对话。
 * POST /api/v1/cs/agent/chat
 */
export function agentChat(
  body: CustomerAgentChatRequest,
): Promise<CustomerAgentChatResponse> {
  return request<CustomerAgentChatResponse>({
    url: `${BASE}/chat`,
    method: 'post',
    data: body,
  })
}

/**
 * 阶段 5.5 Spring AI Tool Calling 版 Agent 对话。
 * POST /api/v1/cs/agent/chat-tool-calling
 */
export function agentChatToolCalling(
  body: CustomerAgentChatRequest,
): Promise<CustomerAgentChatResponse> {
  return request<CustomerAgentChatResponse>({
    url: `${BASE}/chat-tool-calling`,
    method: 'post',
    data: body,
  })
}

/**
 * 阶段 5.6 带动作提议版 Agent 对话。
 * POST /api/v1/cs/agent/chat-with-actions
 * 响应比基础版多了 pendingActions（可能需要审批的动作卡片）。
 */
export function agentChatWithActions(
  body: CustomerAgentChatRequest,
): Promise<CustomerAgentActionChatResponse> {
  return request<CustomerAgentActionChatResponse>({
    url: `${BASE}/chat-with-actions`,
    method: 'post',
    data: body,
  })
}

/**
 * 阶段 5.7 AgentGraph 主入口。
 * POST /api/v1/cs/agent/chat-graph
 * 当前智能客服最终主链路：意图风控、上下文加载、计划、工具执行、审批闸门、RAG 提取、工单升级、最终回答。
 */
export function agentChatGraph(
  body: AgentGraphRequest,
): Promise<AgentGraphResponse> {
  return request<AgentGraphResponse>({
    url: `${BASE}/chat-graph`,
    method: 'post',
    data: body,
  })
}

/**
 * AgentGraph 手动恢复入口。
 * POST /api/v1/cs/agent/chat-graph/resume
 * 正常 approve/confirm 后后端会自动恢复；页面仍保留手动调用，方便断点调试和补偿。
 */
export function resumeAgentGraph(
  body: AgentGraphResumeRequest,
): Promise<AgentGraphResponse> {
  return request<AgentGraphResponse>({
    url: `${BASE}/chat-graph/resume`,
    method: 'post',
    data: body,
  })
}
