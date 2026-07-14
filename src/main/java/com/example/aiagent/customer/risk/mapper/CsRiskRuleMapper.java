package com.example.aiagent.customer.risk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.risk.entity.CsRiskRuleEntity;

/**
 * {@code cs_risk_rule} Mapper。
 *
 * <p>阶段 7 用它加载租户级 ACTIVE 风险规则，补充硬编码关键词检测。</p>
 */
public interface CsRiskRuleMapper extends BaseMapper<CsRiskRuleEntity> {
}
