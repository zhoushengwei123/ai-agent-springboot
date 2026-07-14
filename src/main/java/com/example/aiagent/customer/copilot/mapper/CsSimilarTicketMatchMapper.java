package com.example.aiagent.customer.copilot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.copilot.entity.CsSimilarTicketMatchEntity;

/**
 * {@code cs_similar_ticket_match} Mapper。
 *
 * <p>阶段 6 Copilot 用它保存为当前工单找到的历史相似工单匹配结果。</p>
 */
public interface CsSimilarTicketMatchMapper extends BaseMapper<CsSimilarTicketMatchEntity> {
}
