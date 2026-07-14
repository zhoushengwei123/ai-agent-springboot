package com.example.aiagent.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * RAG 相关配置。
 *
 * 对应 application.yml 里的 llm.rag 节点。
 *
 * 当前只有一个配置项：相似度阈值。
 * 后续可以扩展（比如 max-context-length、rerank 开关等）。
 */
@Validated
@ConfigurationProperties(prefix = "llm.rag")
public class RagProperties {

    /**
     * 向量检索的相似度阈值。
     *
     * 含义：chunk 的相似度必须 >= 这个值，才会被返回给 RagChatService。
     *       低于这个值的 chunk 被认为"和用户问题无关"，直接丢弃。
     *
     * 为什么需要这个阈值：
     *   中文 Embedding 模型有个特性——即使完全无关的两句话，
     *   余弦相似度也常常在 50%~70% 之间（语义空间的"基础接近度"）。
     *   如果阈值设得太低（比如 0.4），几乎挡不住任何东西，
     *   会导致"当兵有什么好处"这种无关问题也命中知识库。
     *
     * 调优建议：
     *   0.65 ~ 0.75  严格阈值，挡掉大部分假阳性（推荐生产环境）
     *   0.4  ~ 0.55  宽松阈值，召回多但易混入无关内容（学习/调试用）
     *
     * 建议通过实际数据来定（看 /api/knowledge/search/debug 的排行）。
     */
    @Min(value = 0, message = "min-similarity 不能小于 0")
    @Max(value = 1, message = "min-similarity 不能大于 1")
    private double minSimilarity = 0.7;

    /**
     * HNSW 召回候选数（步骤 4 新增）。
     *
     * 含义：检索时先让 pgvector HNSW 索引召回这么多个候选，
     *       然后在 Java 层按相似度阈值过滤，再取最终 topK。
     *
     * 为什么不直接 LIMIT topK：
     *   HNSW 索引只有在"ORDER BY distance LIMIT n"时才生效，
     *   如果 SQL 里直接加"WHERE similarity >= 阈值"，索引会失效退化为全表扫描。
     *   企业标准做法是"召回 → 过滤 → 精排"三阶段：
     *     召回（HNSW LIMIT hnswCandidates）→ 阈值过滤 → topK 精排
     *   这也是步骤 6 Rerank 的前置概念。
     *
     * 经验值：hnswCandidates >= topK 的 3-5 倍，且不小于 10。
     *         知识库小（< 100 chunk）时，设成覆盖全库也无所谓。
     */
    @Min(value = 1, message = "hnsw-candidates 不能小于 1")
    private int hnswCandidates = 20;

    /**
     * HNSW 检索精度参数 ef_search（步骤 4 新增）。
     *
     * 含义：HNSW 查询时的"动态候选列表大小"。
     *   - 值越大：检索越精确（越接近真实最近邻），但越慢
     *   - 值越小：越快，但可能漏掉一些近邻（召回率下降）
     *   - 默认 40，pgvector 官方推荐值
     *
     * 经验值：ef_search >= hnswCandidates，且一般 >= 10。
     *         数据量大（百万级）时调大到 100-200 提升召回率。
     *
     * 实现方式：查询前 SET LOCAL hnsw.ef_search = #{value}，
     *           只在当前事务内生效，事务结束自动恢复，不影响其他连接。
     */
    @Min(value = 1, message = "hnsw-ef-search 不能小于 1")
    private int hnswEfSearch = 40;

    /**
     * 关键词检索召回候选数（步骤 5 新增）。
     *
     * 含义：BM25/全文检索这一路最多召回多少个候选 chunk。
     * 混合检索不会直接把这些结果全部注入 Prompt，
     * 而是先和向量召回结果一起进入 RRF 融合排序。
     *
     * 经验值：和 hnswCandidates 保持一致即可，学习阶段设 20。
     */
    @Min(value = 1, message = "keyword-candidates 不能小于 1")
    private int keywordCandidates = 20;

    /**
     * RRF 融合算法的平滑常量 k（步骤 5 新增）。
     *
     * 公式：score = 1 / (k + rank)
     * rank 从 1 开始，排名越靠前贡献越大。
     *
     * 为什么默认 60：
     * 这是 RRF 论文和搜索系统里常见的经验值。
     * k 越大，不同名次之间的分差越小，融合更平滑；
     * k 越小，第一名、第二名的优势会被放大。
     */
    @Min(value = 1, message = "rrf-k 不能小于 1")
    private int rrfK = 60;

    public double getMinSimilarity() {
        return minSimilarity;
    }

    public void setMinSimilarity(double minSimilarity) {
        this.minSimilarity = minSimilarity;
    }

    public int getHnswCandidates() {
        return hnswCandidates;
    }

    public void setHnswCandidates(int hnswCandidates) {
        this.hnswCandidates = hnswCandidates;
    }

    public int getHnswEfSearch() {
        return hnswEfSearch;
    }

    public void setHnswEfSearch(int hnswEfSearch) {
        this.hnswEfSearch = hnswEfSearch;
    }

    public int getKeywordCandidates() {
        return keywordCandidates;
    }

    public void setKeywordCandidates(int keywordCandidates) {
        this.keywordCandidates = keywordCandidates;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }
}
