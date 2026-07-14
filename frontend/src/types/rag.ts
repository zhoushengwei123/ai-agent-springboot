/**
 * 阶段 3：客服知识库 RAG DTO 类型
 * ====================================================================
 * 对应后端 com.example.aiagent.customer.rag.dto 包下的 record 类。
 * 覆盖：知识空间、文档导入、问答（含 citation 召回）。
 * ====================================================================
 */
import type { HitStatus } from '@/constants/enums'

/* --------------------------- 知识空间 --------------------------- */

/** 知识空间响应。对应 POST /spaces 返回。 */
export interface KnowledgeSpace {
  /** 即后续接口的 knowledgeSpaceId */
  id: number
  tenantId: number
  spaceCode: string
  spaceName: string
  spaceType: string
  spaceStatus: string
  defaultLocale: string | null
  createdAt: string
}

/** 创建知识空间请求。对应 POST /api/v1/cs/rag/spaces body。 */
export interface CreateKnowledgeSpaceRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotBlank */
  spaceCode: string
  /** 必填，@NotBlank */
  spaceName: string
  /** 必填，@NotBlank */
  spaceType: string
}

/* --------------------------- 文档导入 --------------------------- */

/** 导入文本文档请求。对应 POST /api/v1/cs/rag/documents/import-text body。 */
export interface ImportTextDocumentRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull */
  knowledgeSpaceId: number
  /** 必填，@NotBlank，文档唯一 key */
  documentKey: string
  /** 必填，@NotBlank，标题 */
  title: string
  /** 必填，@NotBlank，来源类型 */
  sourceType: string
  /** 必填，@NotBlank，来源 URI */
  sourceUri: string
  /** 必填，@NotBlank，正文内容 */
  content: string
  /** 可空，是否立即激活该版本（true 则切 ACTIVE 并归档旧版本） */
  activate?: boolean | null
}

/** 导入文本文档响应。 */
export interface ImportTextDocumentResponse {
  tenantId: number
  knowledgeSpaceId: number
  documentId: number
  documentVersionId: number
  versionNo: number
  sourceHash: string
  chunkCount: number
  embeddingCount: number
  versionStatus: string
  activated: boolean | null
}

/* --------------------------- 问答与召回 --------------------------- */

/** 单条引用来源（citation）。嵌套在 CustomerRagChatResponse 内。 */
export interface Citation {
  chunkId: number
  documentTitle: string
  sectionTitle: string | null
  pageStart: number | null
  pageEnd: number | null
  /** 相关度分数 */
  score: number
  /** 引用正文 */
  citationText: string
}

/** 召回 chunk 摘要。嵌套在 CustomerRagChatResponse 内。 */
export interface RetrievedChunk {
  chunkId: number
  stableChunkKey: string
  chunkType: string
  /** 相关度分数 */
  score: number
  /** 内容预览（截断） */
  contentPreview: string
}

/** RAG 问答请求。对应 POST /api/v1/cs/rag/chat body。 */
export interface CustomerRagChatRequest {
  /** 必填，@NotNull */
  tenantId: number
  /** 必填，@NotNull */
  knowledgeSpaceId: number
  /** 可空，传了则答案写回会话链路（生成 user/ai 消息） */
  conversationId?: number | null
  /** 必填，@NotBlank，用户问题 */
  question: string
  /** 可空，返回 chunk 数量 */
  topK?: number | null
  /** 可空，最低相似度阈值 */
  minSimilarity?: number | null
  /** 可空，按 chunk 类型过滤 */
  chunkTypes?: string[] | null
}

/** RAG 问答响应。 */
export interface CustomerRagChatResponse {
  /** 回答正文（命中时基于片段拼接的“接地”答案；未命中时为兜底话术） */
  answer: string
  /** 命中状态：HIT/LOW_CONFIDENCE/NO_HIT */
  hitStatus: HitStatus
  /** 检索日志 queryId（用于追溯） */
  queryId: string
  /** 关联的用户消息 ID（无会话时为 null） */
  userMessageId: number | null
  /** 关联的 AI 消息 ID（无会话时为 null） */
  aiMessageId: number | null
  /** 引用来源列表 */
  citations: Citation[]
  /** 召回 chunk 摘要列表（用于展示召回时间线） */
  retrievedChunks: RetrievedChunk[]
}
