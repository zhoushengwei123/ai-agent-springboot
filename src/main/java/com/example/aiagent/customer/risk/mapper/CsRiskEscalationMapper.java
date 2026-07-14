package com.example.aiagent.customer.risk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.risk.entity.CsRiskEscalationEntity;

/**
 * {@code cs_risk_escalation} Mapper。
 *
 * <p>阶段 7 用它创建和管理风险升级记录，主管通过它 accept/resolve/cancel。</p>
 */
public interface CsRiskEscalationMapper extends BaseMapper<CsRiskEscalationEntity> {
}
