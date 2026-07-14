package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsTicketEventEntity;

/**
 * {@code cs_ticket_event} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 每次自动分流、状态变化、失败降级都会写事件。
 * 事件表是审计事实，不应该被业务代码随意覆盖更新。</p>
 */
public interface CsTicketEventMapper extends BaseMapper<CsTicketEventEntity> {
}
