package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsTicketRoutingLogEntity;

/**
 * {@code cs_ticket_routing_log} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 每次自动路由都写一条日志，记录输入、命中规则和输出结果。
 * 它用于解释分流原因，不代替工单事件流。</p>
 */
public interface CsTicketRoutingLogMapper extends BaseMapper<CsTicketRoutingLogEntity> {
}
