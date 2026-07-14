package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsSupportQueueEntity;

/**
 * {@code cs_support_queue} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 自动分流通过它读取租户下可用客服队列。
 * Mapper 不内置多租户条件，调用方必须在 Service 的 LambdaQueryWrapper 中显式写 tenantId。</p>
 */
public interface CsSupportQueueMapper extends BaseMapper<CsSupportQueueEntity> {
}
