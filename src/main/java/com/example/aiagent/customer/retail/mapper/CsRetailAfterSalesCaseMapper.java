package com.example.aiagent.customer.retail.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.retail.entity.CsRetailAfterSalesCaseEntity;

/**
 * {@code cs_retail_after_sales_case} Mapper。
 *
 * <p>阶段 4 用它创建售后单、查询售后进度。
 * 复杂状态机、人工审批和退货仓质检在后续 Workflow 阶段继续完善。</p>
 */
public interface CsRetailAfterSalesCaseMapper extends BaseMapper<CsRetailAfterSalesCaseEntity> {
}
