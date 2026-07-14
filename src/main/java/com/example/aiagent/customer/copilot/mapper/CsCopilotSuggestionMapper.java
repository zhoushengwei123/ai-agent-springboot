package com.example.aiagent.customer.copilot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.copilot.entity.CsCopilotSuggestionEntity;

/**
 * {@code cs_copilot_suggestion} Mapper。
 *
 * <p>阶段 6 Copilot 用它保存推荐回复、会话摘要、下一步动作等建议，并按租户/工单查询建议列表。</p>
 */
public interface CsCopilotSuggestionMapper extends BaseMapper<CsCopilotSuggestionEntity> {
}
