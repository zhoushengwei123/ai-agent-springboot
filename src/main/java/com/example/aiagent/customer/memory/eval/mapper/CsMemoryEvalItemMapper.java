package com.example.aiagent.customer.memory.eval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalItemEntity;

/**
 * 记忆评测条目 Mapper（阶段 I）。
 *
 * <p>bare {@link BaseMapper}，{@code expectedEventIds} 的 BIGINT[] 读写由实体的
 * {@link com.example.aiagent.config.PgLongArrayTypeHandler} 自动处理，无需自定义 SQL。</p>
 */
public interface CsMemoryEvalItemMapper extends BaseMapper<CsMemoryEvalItemEntity> {
}
