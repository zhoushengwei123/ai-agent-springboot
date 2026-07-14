package com.example.aiagent.customer.approval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.approval.entity.CsBusinessActionEntity;

/**
 * {@code cs_business_action} Mapper。
 *
 * <p>阶段 5.6 用它创建业务动作、按租户和状态查询待审批动作、回写执行结果。
 * 复杂的风险判定、状态机推进和审计写入都集中在 {@code BusinessActionService}，
 * Mapper 只负责读写，不承载业务规则。</p>
 */
public interface CsBusinessActionMapper extends BaseMapper<CsBusinessActionEntity> {
}
