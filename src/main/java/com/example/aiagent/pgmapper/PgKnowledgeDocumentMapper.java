package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.entity.PgKnowledgeDocumentEntity;

/**
 * 知识库文档 Mapper（PostgreSQL）。
 *
 * 在独立的 com.example.aiagent.pgmapper 包下（不是 mapper 的子包），
 * PgDataSourceConfig 的 @MapperScan(basePackages = "com.example.aiagent.pgmapper") 会扫到它，
 * 它就自动连到 PostgreSQL，而不是 MySQL。
 *
 * 关键：为什么用独立顶层包而不是 mapper.pg 子包？
 *   因为 MyBatis 的 @MapperScan(basePackages="com.example.aiagent.mapper") 会扫子包，
 *   如果 pgmapper 是 mapper 的子包，PG 的 Mapper 会被 MySQL 的 SqlSessionFactory 覆盖，
 *   报 "Unknown column" 错误。独立包彻底避免冲突。
 */
public interface PgKnowledgeDocumentMapper extends BaseMapper<PgKnowledgeDocumentEntity> {
}
