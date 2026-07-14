package com.example.aiagent.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.entity.CsTenantEntity;

/**
 * {@code cs_tenant} 的 MyBatis-Plus Mapper。
 *
 * <p>当前不写自定义 SQL，是因为阶段 1 只需要按主键、状态和创建时间做基础查询，
 * {@link BaseMapper} 已经能覆盖。后续如果做租户权限、套餐、配额等复杂查询，再补充显式 SQL。</p>
 */
public interface CsTenantMapper extends BaseMapper<CsTenantEntity> {
}
