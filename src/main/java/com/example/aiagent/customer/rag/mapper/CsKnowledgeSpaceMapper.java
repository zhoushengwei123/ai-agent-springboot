package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.entity.CsKnowledgeSpaceEntity;

/**
 * {@code cs_knowledge_space} Mapper。
 *
 * <p>阶段 3 通过 BaseMapper 完成空间创建和按条件查询。
 * 多租户条件不隐藏在 Mapper 内部，而是在 Service 显式传入，便于学习和排查跨租户问题。</p>
 */
public interface CsKnowledgeSpaceMapper extends BaseMapper<CsKnowledgeSpaceEntity> {
}
