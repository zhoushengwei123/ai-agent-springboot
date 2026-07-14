package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.dto.CsMemoryEventVectorResult;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEmbeddingEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 客户长期事件记忆向量 Mapper（阶段 C 核心）。
 *
 * <p>包含两个自定义 SQL 方法，<b>不走 BaseMapper 的通用 CRUD</b>（halfvec 不能用 TypeHandler 处理）：</p>
 * <ul>
 *   <li>{@link #upsertEmbedding}：写入向量（INSERT + ON CONFLICT 幂等更新）。</li>
 *   <li>{@link #searchByVector}：向量检索（{@code <=>} 余弦距离 + ORDER BY + LIMIT）。</li>
 * </ul>
 *
 * <p><b>SQL 关键约定</b>（对齐项目 {@code CsKnowledgeChunkEmbeddingMapper}）：</p>
 * <ul>
 *   <li>向量参数用 {@code #{}::halfvec} 转型 —— Java 侧传 {@code "[0.1,-0.2,...]"} 字符串。</li>
 *   <li>余弦距离操作符 {@code <=>}，对应 {@code halfvec_cosine_ops} 索引。
 *       <b>注意</b>：在 MyBatis {@code <script>} 里 {@code <} 会被 XML 解析器误判，
 *       必须转义成 {@code &lt;=&gt;}（项目 CsKnowledgeChunkEmbeddingMapper:71/92 就是这么写的）。</li>
 *   <li>JOIN 事件表拿元数据 + WHERE 过滤 archived_at IS NULL（D 阶段归档的事件不召回）。</li>
 * </ul>
 *
 * <p><b>放 customer.memory.mapper 包的原因</b>：对齐 rag 子系统 ——
 * {@code customer/rag/mapper/CsKnowledgeChunkEmbeddingMapper} 也是放领域包下、连 PG、用 halfvec 的。
 * 该包已在 {@code AiAgentApplication.@MapperScan} 注册（阶段 B 已加 memory.mapper）。</p>
 */
public interface CsCustomerMemoryEventEmbeddingMapper extends BaseMapper<CsCustomerMemoryEventEmbeddingEntity> {

    /**
     * 写入或覆盖向量（幂等 upsert）。
     *
     * <p>UNIQUE 约束 {@code (tenant_id, memory_event_id, embedding_model)} 保证：
     * 同一事件同一模型只存一条向量；重试/重跑不会产生重复行。
     * DO UPDATE 让"重新向量化"（如换 embedding 模型）成为可能。</p>
     *
     * @param tenantId       租户 ID
     * @param memoryEventId  关联事件 ID
     * @param embeddingModel 模型名（如 Qwen3.6-27B-Q3_K_M.gguf）
     * @param embeddingDim   向量维度（4000）
     * @param embedding      向量字符串 {@code "[0.1,-0.2,...]"}（由 HalfvecCodec.encode 生成）
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO cs_customer_memory_embedding (tenant_id, memory_event_id, embedding_model, embedding_dim, embedding, created_at)
            VALUES (#{tenantId}, #{memoryEventId}, #{embeddingModel}, #{embeddingDim}, #{embedding}::halfvec, now())
            ON CONFLICT (tenant_id, memory_event_id, embedding_model)
            DO UPDATE SET embedding_dim = EXCLUDED.embedding_dim, embedding = EXCLUDED.embedding, created_at = now()
            """)
    int upsertEmbedding(@Param("tenantId") Long tenantId,
                        @Param("memoryEventId") Long memoryEventId,
                        @Param("embeddingModel") String embeddingModel,
                        @Param("embeddingDim") int embeddingDim,
                        @Param("embedding") String embedding);

    /**
     * 向量检索：召回与查询语义相关的历史事件。
     *
     * <p>SQL 做的事：</p>
     * <ol>
     *   <li>JOIN：embedding 表 JOIN event 表，一次拿到距离 + 事件元数据。</li>
     *   <li>WHERE：多租户硬隔离 + 模型名匹配 + 客户过滤 + 排除归档（D 阶段）。</li>
     *   <li>ORDER BY embedding {@code <=>} query：按余弦距离升序（最相似在前）。</li>
     *   <li>LIMIT：召回候选数（service 层会再 Java 过滤 + topK）。</li>
     * </ol>
     *
     * <p><b>不在 SQL 里做 similarity 阈值过滤</b>：会破坏 HNSW 索引性能。
     * 项目 RAG 的范式是「SQL 召回 top-N → Java 层算 similarity → 阈值过滤 → topK」三阶段，
     * 本阶段 C 第一版简化：召回后直接返回，service 层做 distance→score 转换。</p>
     *
     * @param embedding      查询向量字符串 {@code "[0.1,...]"}（HalfvecCodec.encode 生成）
     * @param embeddingModel 模型名（必须和写入时一致，否则不在同一向量空间）
     * @param tenantId       租户 ID
     * @param customerId     客户 ID（跨客户召回是数据泄露，必须过滤）
     * @param limit          召回候选数（HNSW 近邻数）
     * @return 召回结果列表，按距离升序
     */
    @Select("""
            <script>
            SELECT e.id AS event_id, e.event_type, e.content, e.source_type, e.confidence,
                   e.importance, e.customer_id, e.conversation_id, e.created_at,
                   emb.embedding &lt;=&gt; #{embedding}::halfvec AS distance
            FROM cs_customer_memory_embedding emb
            JOIN cs_customer_memory_event e ON e.id = emb.memory_event_id
            WHERE emb.tenant_id = #{tenantId}
              AND emb.embedding_model = #{embeddingModel}
              AND e.customer_id = #{customerId}
              AND e.archived_at IS NULL
            ORDER BY emb.embedding &lt;=&gt; #{embedding}::halfvec
            LIMIT #{limit}
            </script>
            """)
    List<CsMemoryEventVectorResult> searchByVector(@Param("embedding") String embedding,
                                                   @Param("embeddingModel") String embeddingModel,
                                                   @Param("tenantId") Long tenantId,
                                                   @Param("customerId") Long customerId,
                                                   @Param("limit") int limit);
}
