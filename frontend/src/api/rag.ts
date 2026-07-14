/**
 * 阶段 3：客服知识库 RAG API
 * ====================================================================
 * 对应后端 CustomerKnowledgeRagController，路径前缀 /api/v1/cs/rag。
 * 覆盖：知识空间创建、文本文档导入（切片+向量化）、知识库问答。
 * ====================================================================
 */
import { request } from './request'
import type {
  CreateKnowledgeSpaceRequest,
  KnowledgeSpace,
  ImportTextDocumentRequest,
  ImportTextDocumentResponse,
  CustomerRagChatRequest,
  CustomerRagChatResponse,
} from '@/types/rag'

const BASE = '/v1/cs/rag'

/**
 * 创建知识空间。
 * POST /api/v1/cs/rag/spaces
 */
export function createSpace(
  body: CreateKnowledgeSpaceRequest,
): Promise<KnowledgeSpace> {
  return request<KnowledgeSpace>({ url: `${BASE}/spaces`, method: 'post', data: body })
}

/**
 * 导入文本文档：切分 -> embedding -> 写 pgvector，可选立即激活版本。
 * POST /api/v1/cs/rag/documents/import-text
 */
export function importTextDocument(
  body: ImportTextDocumentRequest,
): Promise<ImportTextDocumentResponse> {
  return request<ImportTextDocumentResponse>({
    url: `${BASE}/documents/import-text`,
    method: 'post',
    data: body,
  })
}

/**
 * 客服知识库问答。
 * POST /api/v1/cs/rag/chat
 *
 * 硬规则（后端保证）：
 *   - hitStatus=HIT 时 citations 必非空。
 *   - hitStatus=NO_HIT / LOW_CONFIDENCE 时返回兜底答案，绝不编造。
 * 传 conversationId 时，问答会写回会话（user/ai 消息 + citation）。
 */
export function ragChat(body: CustomerRagChatRequest): Promise<CustomerRagChatResponse> {
  return request<CustomerRagChatResponse>({
    url: `${BASE}/chat`,
    method: 'post',
    data: body,
  })
}
