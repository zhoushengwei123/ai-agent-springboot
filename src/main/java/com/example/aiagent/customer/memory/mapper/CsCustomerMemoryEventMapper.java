package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;

/**
 * 客户长期事件记忆 Mapper，映射 {@code cs_customer_memory_event}（阶段 B）。
 *
 * <p>纯 BaseMapper 接口，无自定义 XML、无注解 SQL。
 * 所有查询用 {@code LambdaQueryWrapper} 在 Service 层拼条件（对齐项目其它 Mapper 风格）。</p>
 *
 * <p>本阶段（阶段 B）只有 insert，没有自定义查询 —— 读取要等阶段 C 接向量检索。</p>
 */
public interface CsCustomerMemoryEventMapper extends BaseMapper<CsCustomerMemoryEventEntity> {
}
