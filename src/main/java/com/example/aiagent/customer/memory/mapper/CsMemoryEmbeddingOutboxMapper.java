package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.entity.CsMemoryEmbeddingOutboxEntity;

/**
 * {@code cs_memory_embedding_outbox} Mapper。
 *
 * <p>阶段 H 第一版用 MyBatis-Plus 的 {@link BaseMapper} 即可覆盖：
 * 投递任务、查询 due 任务、更新状态、治理面板列表。后续如果要做多实例并发领取，
 * 可以在这里补 {@code SELECT ... FOR UPDATE SKIP LOCKED} 自定义 SQL。</p>
 */
public interface CsMemoryEmbeddingOutboxMapper extends BaseMapper<CsMemoryEmbeddingOutboxEntity> {
}
