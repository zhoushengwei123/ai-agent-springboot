package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.entity.CsKnowledgeRetrievalLogEntity;

/**
 * {@code cs_knowledge_retrieval_log} Mapper。
 *
 * <p>阶段 3 只需要插入检索日志，BaseMapper 足够。
 * 日志写入由 Service 控制，保证每次 HIT、LOW_CONFIDENCE、NO_HIT 都有可回放记录。</p>
 */
public interface CsKnowledgeRetrievalLogMapper extends BaseMapper<CsKnowledgeRetrievalLogEntity> {
}
