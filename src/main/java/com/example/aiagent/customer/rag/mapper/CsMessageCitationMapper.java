package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.entity.CsMessageCitationEntity;

/**
 * {@code cs_message_citation} Mapper。
 *
 * <p>阶段 3 用它保存 AI 回复引用来源。
 * 引用必须落库，不能只放在接口响应里，否则会话回放、质检和审计都无法追踪回答依据。</p>
 */
public interface CsMessageCitationMapper extends BaseMapper<CsMessageCitationEntity> {
}
