package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsTicketAssignmentEntity;

/**
 * {@code cs_ticket_assignment} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 用它记录每一次自动分流或后续人工转派。
 * 当前只做 insert 和按 ticketId 查询，复杂统计后续再补专用 SQL。</p>
 */
public interface CsTicketAssignmentMapper extends BaseMapper<CsTicketAssignmentEntity> {
}
