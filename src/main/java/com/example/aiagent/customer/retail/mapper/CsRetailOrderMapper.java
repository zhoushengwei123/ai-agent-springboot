package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailOrderEntity;

/**
 * {@code cs_retail_order} Mapper。
 *
 * <p>阶段 4 使用 BaseMapper 完成订单查询和状态更新。
 * 租户条件由 Service 显式拼接，避免隐藏多租户边界。</p>
 */
public interface CsRetailOrderMapper extends BaseMapper<CsRetailOrderEntity> {
}
