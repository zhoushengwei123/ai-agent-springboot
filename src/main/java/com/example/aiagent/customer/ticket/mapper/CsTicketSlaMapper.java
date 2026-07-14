package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsTicketSlaEntity;

/**
 * {@code cs_ticket_sla} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 自动分流后写入 FIRST_RESPONSE 和 RESOLUTION SLA。
 * 后续可以基于这个 Mapper 扩展 SLA 超时扫描任务。</p>
 */
public interface CsTicketSlaMapper extends BaseMapper<CsTicketSlaEntity> {
}
