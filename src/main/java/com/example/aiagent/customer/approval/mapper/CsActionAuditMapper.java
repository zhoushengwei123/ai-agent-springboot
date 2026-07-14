package com.example.aiagent.customer.approval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.approval.entity.CsActionAuditEntity;

/**
 * {@code cs_action_audit} Mapper。
 *
 * <p>阶段 5.6 用它追加不可篡改的审计流水。
 * 审计表只追加不修改，任何一次状态推进都通过 {@code BusinessActionService.recordAudit(...)} 写一条新记录。</p>
 */
public interface CsActionAuditMapper extends BaseMapper<CsActionAuditEntity> {
}
