package com.example.aiagent.customer.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.rag.dto.CsKnowledgeChunkVectorResult;
import com.example.aiagent.customer.rag.entity.CsKnowledgeChunkEmbeddingEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code cs_knowledge_chunk_embedding} Mapper。
 *
 * <p>这个 Mapper 是阶段 3 客服知识库 RAG 的向量数据库核心。
 * BaseMapper 只能处理普通 CRUD，pgvector 的 {@code halfvec} 写入和 {@code <=>} 相似度检索必须手写 SQL。</p>
 *
 * <p>多租户和 active 版本过滤都在 SQL 中完成：
 * 如果先全库向量召回再在 Java 过滤，topK 可能已经被其它租户或旧版本占满，过滤后没有结果。</p>
 */
public interface CsKnowledgeChunkEmbeddingMapper extends BaseMapper<CsKnowledgeChunkEmbeddingEntity> {

    /**
     * 写入或更新 chunk embedding。
     *
     * <p>tenantId 是租户边界；chunkId 是 chunk 主键；embeddingModel 是模型名；
     * embeddingDim 是实际落库维度；embedding 是 pgvector 文本格式，例如 {@code [0.1,-0.2,...]}。
     * 返回值是受影响行数。
     * 副作用：插入或覆盖 {@code cs_knowledge_chunk_embedding} 中同一租户、同一 chunk、同一模型的向量。</p>
     */
    @Insert("""
            INSERT INTO cs_knowledge_chunk_embedding (tenant_id, chunk_id, embedding_model, embedding_dim, embedding, created_at)
            VALUES (#{tenantId}, #{chunkId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
            ON CONFLICT (tenant_id, chunk_id, embedding_model)
            DO UPDATE SET
                embedding_dim = EXCLUDED.embedding_dim,
                embedding = EXCLUDED.embedding,
                created_at = now()
            """)
    int upsertEmbedding(@Param("tenantId") Long tenantId,
                        @Param("chunkId") Long chunkId,
                        @Param("embeddingModel") String embeddingModel,
                        @Param("embeddingDim") int embeddingDim,
                        @Param("embedding") String embedding);

    /**
     * 在指定租户和知识空间内检索当前 active 版本 chunk。
     *
     * <p>embedding 是查询向量；embeddingModel 是模型名；tenantId 是租户边界；
     * knowledgeSpaceId 是知识空间；chunkTypes 是可选 chunk 类型过滤；limit 是召回数量。
     * 返回值按 pgvector 余弦距离升序排列，最相似的在前。
     * 副作用：无，只读查询。</p>
     *
     * <p>注意：注解 SQL 使用 {@code <script>}，MyBatis 会按 XML 解析。
     * 因此 pgvector {@code <=>} 运算符必须写成 {@code &lt;=&gt;}。</p>
     */
    @Select("""
            <script>
            SELECT
                c.id AS chunk_id,
                c.document_id,
                c.document_version_id,
                d.title AS document_title,
                c.chunk_type,
                c.stable_chunk_key,
                c.section_title,
                c.section_path,
                c.page_start,
                c.page_end,
                c.content_text,
                e.embedding &lt;=&gt; #{embedding}::halfvec AS distance
            FROM cs_knowledge_chunk_embedding e
            JOIN cs_knowledge_chunk c ON c.id = e.chunk_id
            JOIN cs_knowledge_document d ON d.id = c.document_id
            JOIN cs_knowledge_document_version v ON v.id = c.document_version_id
            WHERE e.tenant_id = #{tenantId}
              AND c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
              AND v.tenant_id = #{tenantId}
              AND d.knowledge_space_id = #{knowledgeSpaceId}
              AND (d.active_version_id = v.id OR d.active_version_id IS NULL)
              AND d.document_status = 'ACTIVE'
              AND v.version_status = 'ACTIVE'
              AND c.chunk_status = 'ACTIVE'
              AND e.embedding_model = #{embeddingModel}
              <if test="chunkTypes != null and chunkTypes.size() > 0">
              AND c.chunk_type IN
              <foreach collection="chunkTypes" item="chunkType" open="(" separator="," close=")">
                  #{chunkType}
              </foreach>
              </if>
            ORDER BY e.embedding &lt;=&gt; #{embedding}::halfvec
            LIMIT #{limit}
            </script>
            """)
    List<CsKnowledgeChunkVectorResult> searchActiveChunksByVector(@Param("embedding") String embedding,
                                                                  @Param("embeddingModel") String embeddingModel,
                                                                  @Param("tenantId") Long tenantId,
                                                                  @Param("knowledgeSpaceId") Long knowledgeSpaceId,
                                                                  @Param("chunkTypes") List<String> chunkTypes,
                                                                  @Param("limit") int limit);
}
