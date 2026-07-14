package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.entity.CsMemoryGovernanceAuditEntity;

/**
 * {@code cs_memory_governance_audit} Mapper。
 *
 * <p>阶段 F 第一版只需要追加审计流水和按 tenant/operator/action 查询最近记录，
 * MyBatis-Plus 的 {@link BaseMapper} 已经足够。复杂报表（按天聚合、按操作人统计）
 * 后续可单独加 XML/自定义 SQL，不影响当前治理主链路。</p>
 */
public interface CsMemoryGovernanceAuditMapper extends BaseMapper<CsMemoryGovernanceAuditEntity> {
}
