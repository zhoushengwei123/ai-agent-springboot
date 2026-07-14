package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailRefundEntity;

/**
 * {@code cs_retail_refund} Mapper。
 *
 * <p>阶段 4 只创建 PENDING 退款记录。
 * 真实支付渠道回调和支付失败重试不放在 Mapper，后续由业务动作和工作流驱动。</p>
 */
public interface CsRetailRefundMapper extends BaseMapper<CsRetailRefundEntity> {
}
