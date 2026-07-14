package com.example.aiagent.customer.memory.eval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalDatasetEntity;

/**
 * 记忆评测数据集 Mapper（阶段 I）。
 *
 * <p>bare {@link BaseMapper}，无自定义 SQL——查询条件都走 service 层的 {@code LambdaQueryWrapper}，
 * 对齐项目 {@code CsMemoryRecallLogMapper} 的极简风格。</p>
 */
public interface CsMemoryEvalDatasetMapper extends BaseMapper<CsMemoryEvalDatasetEntity> {
}
