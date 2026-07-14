package com.example.aiagent.customer.approval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.approval.entity.CsPendingActionEntity;

/**
 * {@code cs_pending_action} Mapper。
 *
 * <p>阶段 5.6 用它为业务动作挂审批单、按状态查询待审批列表、推进审批状态。
 * 一个 business_action 同一时刻只允许有一条 PENDING 单，
 * 该约束由 {@code BusinessActionService} 在创建前查询保证。</p>
 */
public interface CsPendingActionMapper extends BaseMapper<CsPendingActionEntity> {
}
