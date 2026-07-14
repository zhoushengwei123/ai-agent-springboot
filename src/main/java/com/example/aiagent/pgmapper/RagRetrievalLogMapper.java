package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.entity.RagRetrievalLogEntity;

/**
 * RAG 召回日志 Mapper。
 *
 * <p>日志写入使用 BaseMapper.insert 即可。它单独成表的意义是：后续做召回评估、
 * 排查误召回、对比不同切片策略时，不需要翻应用日志，直接查数据库即可。</p>
 */
public interface RagRetrievalLogMapper extends BaseMapper<RagRetrievalLogEntity> {
}
