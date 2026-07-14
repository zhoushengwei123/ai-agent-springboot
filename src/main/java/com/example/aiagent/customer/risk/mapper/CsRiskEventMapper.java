package com.example.aiagent.customer.risk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.risk.entity.CsRiskEventEntity;

/**
 * {@code cs_risk_event} Mapper。
 *
 * <p>阶段 7 用它追加风险事件审计记录，并按租户+风险等级查询。</p>
 */
public interface CsRiskEventMapper extends BaseMapper<CsRiskEventEntity> {
}
