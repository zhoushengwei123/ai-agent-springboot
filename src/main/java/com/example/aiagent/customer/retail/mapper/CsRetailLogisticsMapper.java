package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailLogisticsEntity;

/**
 * {@code cs_retail_logistics} Mapper。
 *
 * <p>阶段 4 用它按订单查询物流状态。
 * 延迟提醒和主动触达不在 Mapper 中实现，会在主动服务阶段处理。</p>
 */
public interface CsRetailLogisticsMapper extends BaseMapper<CsRetailLogisticsEntity> {
}
