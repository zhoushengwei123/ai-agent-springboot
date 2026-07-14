package com.example.aiagent.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.entity.CsCustomerEntity;

/**
 * {@code cs_customer} 的 MyBatis-Plus Mapper。
 *
 * <p>所有调用方都必须在 Service 层加 {@code tenantId} 条件。
 * Mapper 不内置租户条件，是为了避免隐藏 SQL 行为；多租户边界在业务方法里显式可见，更适合学习和面试讲解。</p>
 */
public interface CsCustomerMapper extends BaseMapper<CsCustomerEntity> {
}
