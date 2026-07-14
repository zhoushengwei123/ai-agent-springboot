package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailCouponCompensationEntity;

/**
 * {@code cs_retail_coupon_compensation} Mapper。
 *
 * <p>阶段 4 用它记录优惠券补偿动作。
 * 真正营销券系统发券接口后续可以通过 Tool 或外部 API 接入。</p>
 */
public interface CsRetailCouponCompensationMapper extends BaseMapper<CsRetailCouponCompensationEntity> {
}
