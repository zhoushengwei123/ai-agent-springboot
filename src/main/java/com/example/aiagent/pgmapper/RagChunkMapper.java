package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.entity.RagChunkEntity;

/**
 * RAG chunk 主表 Mapper。
 *
 * <p>它负责 {@code rag_chunk} 的标准增删改查。向量搜索不放在这里，
 * 而是放在 {@link RagChunkEmbeddingMapper}，因为真正参与 HNSW 排序的是
 * {@code rag_chunk_embedding.embedding} 字段。</p>
 */
public interface RagChunkMapper extends BaseMapper<RagChunkEntity> {
}
