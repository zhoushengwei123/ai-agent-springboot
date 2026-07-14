package com.example.aiagent.customer.copilot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.copilot.entity.CsConversationSummaryEntity;

/**
 * {@code cs_conversation_summary} Mapper。
 *
 * <p>阶段 6 Copilot 用它保存 AI 生成的会话摘要，服务 Copilot、转人工、质检和复盘。</p>
 */
public interface CsConversationSummaryMapper extends BaseMapper<CsConversationSummaryEntity> {
}
