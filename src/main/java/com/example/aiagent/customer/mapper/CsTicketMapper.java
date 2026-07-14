package com.example.aiagent.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.entity.CsTicketEntity;

/**
 * {@code cs_ticket} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 1 只做工单分页查询，验证种子工单数据和多租户过滤。
 * 工单状态机、分配、SLA、事件写入会在后续工单自动分流阶段继续完善。</p>
 */
public interface CsTicketMapper extends BaseMapper<CsTicketEntity> {
}
