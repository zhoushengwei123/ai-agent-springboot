package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.dto.retrieval.CsKnowledgeChunkIndexRecord;
import com.example.aiagent.customer.rag.entity.CsKnowledgeChunkEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code cs_knowledge_chunk} Mapper。
 *
 * <p>chunk 主表的写入、状态更新和按 ID 查询使用 BaseMapper。
 * 向量检索放在 {@link CsKnowledgeChunkEmbeddingMapper}，因为真正参与 HNSW 排序的是 embedding 表。</p>
 */
public interface CsKnowledgeChunkMapper extends BaseMapper<CsKnowledgeChunkEntity> {

    /**
     * 查询某个知识空间下所有可被线上检索使用的 ACTIVE chunk。
     *
     * <p>调用时机：Elasticsearch 索引初始化、全量重建或文档版本激活后同步索引时调用。
     * tenantId 是多租户边界；knowledgeSpaceId 是知识库边界。
     * 返回值是写入 ES 所需的扁平化投影，包含 chunk、document、version 的字段。
     * 副作用：无，只读查询。</p>
     *
     * <p>为什么 SQL 中必须同时判断 document.active_version_id、version_status 和 chunk_status：
     * 生产 RAG 只能检索当前线上版本。如果只判断 chunk_status=ACTIVE，但文档 active_version 已切换，
     * 旧版本 chunk 仍可能被 ES 同步进去，导致回答引用过期政策。</p>
     */
    @Select("""
            SELECT
                c.id AS chunk_id,
                c.tenant_id,
                d.knowledge_space_id,
                c.document_id,
                c.document_version_id,
                d.document_key,
                d.title AS document_title,
                v.version_no,
                c.stable_chunk_key,
                c.chunk_type,
                c.section_title,
                c.section_path,
                c.page_start,
                c.page_end,
                c.content_text,
                c.content_hash,
                c.updated_at
            FROM cs_knowledge_chunk c
            JOIN cs_knowledge_document d ON d.id = c.document_id
            JOIN cs_knowledge_document_version v ON v.id = c.document_version_id
            WHERE c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
              AND v.tenant_id = #{tenantId}
              AND d.knowledge_space_id = #{knowledgeSpaceId}
              AND d.document_status = 'ACTIVE'
              AND (d.active_version_id = v.id OR d.active_version_id IS NULL)
              AND v.version_status = 'ACTIVE'
              AND c.chunk_status = 'ACTIVE'
            ORDER BY c.document_id, c.id
            """)
    List<CsKnowledgeChunkIndexRecord> selectActiveChunksForIndex(@Param("tenantId") Long tenantId,
                                                                 @Param("knowledgeSpaceId") Long knowledgeSpaceId);

    /**
     * 查询某份文档当前 active version 下的所有 ACTIVE chunk。
     *
     * <p>调用时机：import-text 激活新版本后，用于把新版本 chunk 同步到 Elasticsearch。
     * tenantId 是租户边界；documentId 是刚导入或更新的文档 ID。
     * 返回值只包含该文档当前 active 版本的 chunk，避免把同一文档旧版本同步进 ES。</p>
     */
    @Select("""
            SELECT
                c.id AS chunk_id,
                c.tenant_id,
                d.knowledge_space_id,
                c.document_id,
                c.document_version_id,
                d.document_key,
                d.title AS document_title,
                v.version_no,
                c.stable_chunk_key,
                c.chunk_type,
                c.section_title,
                c.section_path,
                c.page_start,
                c.page_end,
                c.content_text,
                c.content_hash,
                c.updated_at
            FROM cs_knowledge_chunk c
            JOIN cs_knowledge_document d ON d.id = c.document_id
            JOIN cs_knowledge_document_version v ON v.id = c.document_version_id
            WHERE c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
              AND v.tenant_id = #{tenantId}
              AND d.id = #{documentId}
              AND d.document_status = 'ACTIVE'
              AND (d.active_version_id = v.id OR d.active_version_id IS NULL)
              AND v.version_status = 'ACTIVE'
              AND c.chunk_status = 'ACTIVE'
            ORDER BY c.id
            """)
    List<CsKnowledgeChunkIndexRecord> selectActiveChunksForDocumentIndex(@Param("tenantId") Long tenantId,
                                                                         @Param("documentId") Long documentId);
}
