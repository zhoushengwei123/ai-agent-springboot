package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailOrderItemEntity;

/**
 * {@code cs_retail_order_item} Mapper。
 *
 * <p>订单明细只通过订单 ID 查询，退货资格判断由 Service 根据 refundableQty 聚合处理。</p>
 */
public interface CsRetailOrderItemMapper extends BaseMapper<CsRetailOrderItemEntity> {
}
