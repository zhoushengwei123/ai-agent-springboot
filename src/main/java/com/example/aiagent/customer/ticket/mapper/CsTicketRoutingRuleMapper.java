package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsTicketRoutingRuleEntity;

/**
 * {@code cs_ticket_routing_rule} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 通过它读取租户级分流规则。
 * 规则优先级和启停状态由 Service 查询时排序和过滤，不在 Mapper 中隐式处理。</p>
 */
public interface CsTicketRoutingRuleMapper extends BaseMapper<CsTicketRoutingRuleEntity> {
}
