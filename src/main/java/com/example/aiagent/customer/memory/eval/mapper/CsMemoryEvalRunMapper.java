package com.example.aiagent.customer.memory.eval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalRunEntity;

/**
 * 记忆评测执行记录 Mapper（阶段 I）。
 *
 * <p>bare {@link BaseMapper}，{@code dimensions/overallMetrics/itemDetails} 的 JSONB 读写由实体
 * {@link com.example.aiagent.config.JsonbTypeHandler} 自动处理。</p>
 */
public interface CsMemoryEvalRunMapper extends BaseMapper<CsMemoryEvalRunEntity> {
}
