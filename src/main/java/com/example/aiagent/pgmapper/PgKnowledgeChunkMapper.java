package com.example.aiagent.pgmapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.pgmapper.dto.ChunkKeywordResult;
import com.example.aiagent.pgmapper.dto.ChunkVectorResult;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 知识库文本块 Mapper（PostgreSQL + pgvector）。
 *
 * 在 pgmapper 包下，由 AiAgentApplication 的 @MapperScan 扫描，连到 PostgreSQL。
 *
 * <h3>步骤 4 新增的两个自定义 SQL（核心）</h3>
 * <ol>
 *   <li>{@link #updateEmbedding} —— 给 chunk 写入向量（上传链路补向量化用）</li>
 *   <li>{@link #searchByVector} —— 用 pgvector HNSW 索引做相似度检索（检索主链路用）</li>
 * </ol>
 *
 * <h3>为什么这些必须写自定义 SQL</h3>
 * BaseMapper 只支持标准 CRUD，pgvector 的 {@code <=>} 运算符、{@code ::halfvec} 强制转换
 * 都是 PostgreSQL 特有语法，MyBatis-Plus 不认识，必须手写 SQL。
 *
 * <h3>SQL 里的占位符说明</h3>
 * <ul>
 *   <li>{@code #{embedding}} —— MyBatis 参数占位符，会变成 JDBC 的 ? 占位（防 SQL 注入）</li>
 *   <li>{@code ::halfvec} —— PostgreSQL 的类型转换语法，把字符串强制转成 halfvec 类型</li>
 *   <li>{@code <=>} —— pgvector 余弦距离运算符（HNSW 索引识别它）</li>
 * </ul>
 */
public interface PgKnowledgeChunkMapper extends BaseMapper<PgKnowledgeChunkEntity> {

    /**
     * 给指定 chunk 写入向量（步骤 4 新增）。
     *
     * <h3>使用场景</h3>
     * 上传文档切分后，每个 chunk 先用 BaseMapper.insert 入库（此时 embedding 为 null），
     * 然后调用 Embedding 生成向量，再用本方法 UPDATE 回去。
     *
     * <h3>为什么要分两步（先 insert 再 update）而不是一次性 insert 带向量</h3>
     * BaseMapper.insert 不支持 pgvector 的 ::halfvec 转换（实体里 embedding 是 String）。
     * 如果用 insert 直接塞字符串，PostgreSQL 会报"类型不匹配"。
     * 分两步：先 insert 拿到 id，再用自定义 SQL 带类型转换 update 向量字段。
     *
     * <h3>SQL 解释</h3>
     * <pre>
     *   UPDATE knowledge_chunk
     *   SET embedding = #{embedding}::halfvec   ← 把字符串参数转成 halfvec 再赋值
     *   WHERE id = #{id}
     * </pre>
     *
     * @param id        chunk 主键
     * @param embedding 向量字符串，格式 "[0.1,0.2,...]"（4000 个浮点数，逗号分隔，方括号包裹）
     * @return 受影响行数（成功返回 1）
     */
    @Update("UPDATE knowledge_chunk SET embedding = #{embedding}::halfvec WHERE id = #{id}")
    int updateEmbedding(@Param("id") Long id, @Param("embedding") String embedding);

    /**
     * 用 pgvector HNSW 索引做相似度检索（步骤 4 核心 SQL）。
     *
     * <h3>这是整个第五阶段最关键的一条 SQL</h3>
     *
     * <h3>SQL 逐行解释</h3>
     * <pre>
     *   SELECT
     *     id, content, source, chunk_index,
     *     embedding <=> #{embedding}::halfvec AS distance   ← 计算余弦<b>距离</b>，作为一列返回
     *   FROM knowledge_chunk
     *   WHERE status = 'active'                              ← 只查启用状态的 chunk
     *   ORDER BY embedding <=> #{embedding}::halfvec         ← 按距离升序（最近的在前）
     *   LIMIT #{limit}                                       ← 只取前 limit 个
     * </pre>
     *
     * <h3>为什么 ORDER BY 用的是 <=> 而不是 SELECT 里的别名 distance</h3>
     * PostgreSQL 的 SQL 执行顺序：FROM → WHERE → SELECT → DISTINCT → ORDER BY → LIMIT。
     * ORDER BY 理论上能用 SELECT 里的别名，但为了清晰、避免歧义，
     * 以及某些 PG 版本对别名在 ORDER BY 里的限制，显式重写表达式更稳妥。
     *
     * <h3>为什么这个 SQL 能走 HNSW 索引（关键！）</h3>
     * pgvector 的 HNSW 索引会自动识别这种"ORDER BY embedding <=> 参数 LIMIT n"模式，
     * 走近似最近邻（ANN）检索，复杂度 O(log n)，10 万 chunk 毫秒级。
     *
     * <b>铁律：不要在这个 SQL 里加 {@code WHERE (1 - (embedding <=> ...)) >= 阈值}</b>
     * 一旦加 WHERE 过滤相似度，PostgreSQL 优化器可能放弃 HNSW 索引退化为全表扫描，
     * 性能从毫秒级跌到秒级。相似度阈值的过滤放在 Java 层做（VectorSearchService）。
     *
     * <h3>为什么 SELECT 不返回 embedding 字段</h3>
     * 4000 维 halfvec 即使是 float16 也有 8KB，召回 20 个就是 160KB 的无用网络传输。
     * 检索只需要"内容 + 距离"，不需要向量本身，所以 SELECT 不带 embedding。
     *
     * @param embedding 查询向量字符串，格式 "[0.1,0.2,...]"（必须和入库维度一致，都是 4000）
     * @param limit     召回候选数（HNSW 返回的前 limit 个最近邻）
     * @return 召回结果列表，按距离升序（最相似的在前）
     */
    @org.apache.ibatis.annotations.Select(
            "SELECT id, content, source, chunk_index, " +
            "embedding <=> #{embedding}::halfvec AS distance " +
            "FROM knowledge_chunk " +
            "WHERE status = 'active' " +
            "ORDER BY embedding <=> #{embedding}::halfvec " +
            "LIMIT #{limit}")
    List<ChunkVectorResult> searchByVector(@Param("embedding") String embedding,
                                           @Param("limit") int limit);

    /**
     * 用 PostgreSQL 全文检索召回关键词候选（步骤 5 新增）。
     *
     * <h3>这条 SQL 在混合检索里的定位</h3>
     * 向量检索擅长语义相似，比如"年假有几天"能命中"带薪年休假"。
     * 关键词检索擅长精确词匹配，比如用户明确提到"病假工资"、"试用期"时，
     * BM25/全文检索能把包含这些词的 chunk 拉上来。
     *
     * <h3>SQL 逐段解释</h3>
     * <pre>
     *   WITH query AS (
     *     SELECT websearch_to_tsquery('simple', #{query}) AS q
     *   )
     *   SELECT
     *     id, content, source, chunk_index,
     *     ts_rank_cd(tsv, query.q) AS keyword_score
     *   FROM knowledge_chunk, query
     *   WHERE status = 'active'
     *     AND tsv @@ query.q
     *   ORDER BY keyword_score DESC
     *   LIMIT #{limit}
     * </pre>
     *
     * <h3>为什么用 websearch_to_tsquery</h3>
     * {@code websearch_to_tsquery} 接近搜索框语法，能处理普通用户输入，
     * 比直接拼 {@code to_tsquery} 更安全，不容易因为特殊字符导致 SQL 解析失败。
     *
     * <h3>为什么这里叫 BM25</h3>
     * PostgreSQL 内置 {@code ts_rank_cd} 不是严格 Lucene BM25，
     * 但企业教学阶段常把它归入"关键词相关性检索"一类：
     * 它基于词项命中、位置、覆盖密度给分，承担 BM25 这一路召回的角色。
     * 真正生产追求强 BM25 时，可以把这一层替换成 Elasticsearch/OpenSearch。
     *
     * <h3>中文注意事项</h3>
     * 当前 schema 用 {@code simple} 配置，中文没有专业分词。
     * 这一步先学习混合检索架构；后续如果要提升中文关键词召回，
     * 可以换 PG zhparser，或把 KeywordSearchService 后端换成 Elasticsearch。
     *
     * @param query 用户原始问题
     * @param limit 关键词召回候选数
     * @return 按 keywordScore 从高到低排序的候选列表
     */
    @org.apache.ibatis.annotations.Select(
            "WITH query AS ( " +
            "  SELECT websearch_to_tsquery('simple', #{query}) AS q " +
            ") " +
            "SELECT id, content, source, chunk_index, " +
            "       ts_rank_cd(tsv, query.q) AS keyword_score " +
            "FROM knowledge_chunk, query " +
            "WHERE status = 'active' " +
            "  AND tsv @@ query.q " +
            "ORDER BY keyword_score DESC " +
            "LIMIT #{limit}")
    List<ChunkKeywordResult> searchByKeyword(@Param("query") String query,
                                             @Param("limit") int limit);

    /**
     * 设置当前事务内的 HNSW 检索精度参数 ef_search（步骤 4 新增）。
     *
     * <h3>作用</h3>
     * {@code hnsw.ef_search} 控制 HNSW 查询时的"动态候选列表大小"：
     * <ul>
     *   <li>值越大：检索越精确（越接近真实最近邻），但越慢</li>
     *   <li>值越小：越快，但可能漏掉近邻（召回率下降）</li>
     *   <li>默认 40，pgvector 官方推荐值</li>
     * </ul>
     *
     * <h3>为什么用 SET LOCAL 而不是 SET</h3>
     * <ul>
     *   <li>{@code SET}：会话级，改了之后这个数据库连接的所有后续查询都受影响</li>
     *   <li>{@code SET LOCAL}：事务级，只在当前事务内生效，COMMIT/ROLLBACK 后自动恢复</li>
     * </ul>
     * 连接池会复用连接，用 SET 会污染后续请求；SET LOCAL 用完即恢复，安全。
     *
     * <h3>为什么用 @Update 注解而不是 @Select</h3>
     * SET 语句不返回结果集，MyBatis 用 @Update 执行非查询语句。
     * 返回值是受影响行数（SET 语句通常返回 0，无意义，忽略即可）。
     *
     * <h3>必须在同一事务内调用</h3>
     * SET LOCAL 的效果只在当前事务内有效。
     * 所以调用方（VectorSearchService.searchWithTrace）必须标 {@code @Transactional}，
     * 且在 searchByVector 之前调用本方法。
     *
     * <b>注意</b>：参数必须用 SQL 字面量拼接还是占位符？
     *   SET LOCAL 不支持参数占位符（JDBC 会报语法错误），所以用字符串拼接。
     *   这里 value 是 int，来自受信任的配置文件，不存在 SQL 注入风险。
     *
     * @param value ef_search 值（一般 40-200）
     */
    @Update("SET LOCAL hnsw.ef_search = ${value}")
    void setHnswEfSearch(@Param("value") int value);
}
