package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.entity.RagDocumentEntity;

/**
 * RAG 文档主表 Mapper。
 *
 * <p>当前只需要 MyBatis-Plus 的标准 CRUD：按 {@code docKey} 查重、插入文档、
 * 更新文档元信息。复杂检索发生在 chunk 和 embedding 表，所以这里不写自定义 SQL。</p>
 */
public interface RagDocumentMapper extends BaseMapper<RagDocumentEntity> {
}
