package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.entity.CsKnowledgeDocumentEntity;

/**
 * {@code cs_knowledge_document} Mapper。
 *
 * <p>文档主表的普通 CRUD 使用 BaseMapper。
 * 版本切换时由 Service 显式更新 activeVersionId 和 documentStatus，避免把状态机隐藏到 SQL 中。</p>
 */
public interface CsKnowledgeDocumentMapper extends BaseMapper<CsKnowledgeDocumentEntity> {
}
