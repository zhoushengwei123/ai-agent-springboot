package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.dto.RagChunkVectorResult;
import com.example.aiagent.pgmapper.entity.RagChunkEmbeddingEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * RAG chunk 向量 Mapper。
 *
 * <p>这个 Mapper 是本次补强里最接近“向量数据库核心”的位置。普通 CRUD
 * 交给 BaseMapper，自定义 SQL 负责两件事：</p>
 *
 * <ol>
 *   <li>写入 halfvec：必须在 SQL 里显式 {@code #{embedding}::halfvec}。</li>
 *   <li>向量检索：必须使用 {@code ORDER BY embedding <=> query LIMIT n}，
 *   让 pgvector 的 HNSW 索引识别近似最近邻查询。</li>
 * </ol>
 */
public interface RagChunkEmbeddingMapper extends BaseMapper<RagChunkEmbeddingEntity> {

    /**
     * 写入或更新指定 chunk 的 embedding。
     *
     * <p>为什么用 upsert：同一 chunk 在同一 embedding 模型下只能有一条向量。
     * 重复导入同一份文档或重跑向量化时，不应该插出多条重复记录，而是覆盖旧向量。</p>
     *
     * @param chunkId        chunk 主键
     * @param embeddingModel embedding 模型名
     * @param embeddingDim   向量维度，必须和 halfvec 列定义一致
     * @param embedding      pgvector 文本格式，例如 {@code [0.1,-0.2,...]}
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO rag_chunk_embedding (chunk_id, embedding_model, embedding_dim, embedding, created_at)
            VALUES (#{chunkId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
            ON CONFLICT (chunk_id, embedding_model)
            DO UPDATE SET
                embedding_dim = EXCLUDED.embedding_dim,
                embedding = EXCLUDED.embedding,
                created_at = now()
            """)
    int upsertEmbedding(@Param("chunkId") Long chunkId,
                        @Param("embeddingModel") String embeddingModel,
                        @Param("embeddingDim") int embeddingDim,
                        @Param("embedding") String embedding);

    /**
     * 按向量相似度搜索 JTB RAG chunk。
     *
     * <h3>metadata filter 为什么写在 SQL 里</h3>
     * 用户问接口字段时，必须优先限制 {@code docKey/chunkType/interfaceCode/sectionNo}。
     * 如果先全库向量召回再在 Java 里过滤，可能 topK 结果全是别的接口，过滤后一个都不剩。</p>
     *
     * <h3>HNSW 注意点</h3>
     * 这里仍然保持 {@code ORDER BY e.embedding <=> #{embedding}::halfvec LIMIT ...} 的形态，
     * 让 pgvector 有机会使用 HNSW 索引。过滤条件越复杂，优化器是否选择 HNSW 取决于数据分布；
     * 本阶段先保证语义正确，后续可以通过 EXPLAIN ANALYZE 调整索引和过滤顺序。</p>
     *
     * <p>注意：注解 SQL 使用了 {@code <script>}，MyBatis 会先按 XML 解析。
     * 因此 SQL 正文里的 pgvector {@code <=>} 运算符必须写成 {@code &lt;=&gt;}，
     * 否则应用启动时会报 SAXParseException。</p>
     *
     * @param embedding     查询向量，pgvector 文本格式
     * @param embeddingModel 向量模型名
     * @param docKey        文档业务 key
     * @param chunkTypes    可选 chunk 类型过滤
     * @param interfaceCode 可选接口代码过滤
     * @param sectionNo     可选章节号过滤
     * @param limit         返回数量
     * @return 按余弦距离升序排列的 chunk
     */
    @Select("""
            <script>
            SELECT
                c.id AS chunk_id,
                c.chunk_type,
                c.section_no,
                c.section_title,
                c.table_no,
                c.table_title,
                c.interface_code,
                c.url,
                c.http_method,
                c.page_start,
                c.page_end,
                c.content_text,
                c.content_raw::text AS content_raw,
                e.embedding &lt;=&gt; #{embedding}::halfvec AS distance
            FROM rag_chunk_embedding e
            JOIN rag_chunk c ON c.id = e.chunk_id
            JOIN rag_document d ON d.id = c.doc_id
            WHERE e.embedding_model = #{embeddingModel}
              AND d.doc_key = #{docKey}
              <if test="chunkTypes != null and chunkTypes.size() > 0">
              AND c.chunk_type IN
              <foreach collection="chunkTypes" item="chunkType" open="(" separator="," close=")">
                  #{chunkType}
              </foreach>
              </if>
              <if test="interfaceCode != null and interfaceCode != ''">
              AND c.interface_code = #{interfaceCode}
              </if>
              <if test="sectionNo != null and sectionNo != ''">
              AND c.section_no = #{sectionNo}
              </if>
            ORDER BY e.embedding &lt;=&gt; #{embedding}::halfvec
            LIMIT #{limit}
            </script>
            """)
    List<RagChunkVectorResult> searchByVector(@Param("embedding") String embedding,
                                              @Param("embeddingModel") String embeddingModel,
                                              @Param("docKey") String docKey,
                                              @Param("chunkTypes") List<String> chunkTypes,
                                              @Param("interfaceCode") String interfaceCode,
                                              @Param("sectionNo") String sectionNo,
                                              @Param("limit") int limit);
}
