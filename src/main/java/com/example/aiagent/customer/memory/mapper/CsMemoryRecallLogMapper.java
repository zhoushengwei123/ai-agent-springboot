package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.entity.CsMemoryRecallLogEntity;

/**
 * {@code cs_memory_recall_log} Mapper。
 *
 * <p>阶段 E 第一版只需要插入和按 tenant/customer/conversation 查询，BaseMapper 足够。
 * 查询条件统一放在 {@code MemoryRecallLogService} 里，保持 Mapper 简单。</p>
 */
public interface CsMemoryRecallLogMapper extends BaseMapper<CsMemoryRecallLogEntity> {
}
