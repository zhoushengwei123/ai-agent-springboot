package com.example.aiagent.dto;

import java.util.List;

/**
 * RAG 链路追踪数据。
 *
 * 这个对象会在 RAG 聊天完成后一起返回给前端，
 * 前端可以渲染成时间线，让你看清"一次提问后端到底做了什么"。
 *
 * 每一个 Step 对应 RagChatService.chat() 中的一个真实步骤：
 *   step1 检索 → step2 处理会话 → step3 判断无结果 → step4 拼 Prompt
 *   → step5 组装 messages → step6 调模型 → step7 返回
 *
 * 配合 RagChatResponse.trace 一起返回。
 */
public class RagTrace {

    /** 一次 RAG 提问的总耗时（毫秒） */
    private long totalCostMs;

    /** 问题被向量化后的维度（用来确认 Embedding 正常） */
    private int queryVectorDimension;

    /** 知识库里一共有多少个 chunk 参与比较 */
    private int totalChunksCompared;

    /** 相似度阈值（前端展示用） */
    private double minSimilarity;

    /** topK 参数 */
    private int topK;

    /**
     * HNSW 召回候选上限（步骤 4 新增）。
     * 检索时先召回这么多个候选，再按相似度过滤取 topK。
     */
    private int recallLimit;

    /**
     * HNSW 检索精度参数 ef_search（步骤 4 新增）。
     * 值越大越精确越慢，默认 40。
     */
    private int hnswEfSearch;

    /** 检索阶段所有 chunk 的相似度明细（按降序排好），前端展示成排行榜 */
    private List<ChunkScore> allChunkScores;

    /** 向量召回明细（步骤 5 新增），用于观察 HNSW 这一路召回了哪些 chunk。 */
    private List<ChunkScore> vectorScores;

    /** 关键词召回明细（步骤 5 新增），用于观察 BM25/全文检索这一路召回了哪些 chunk。 */
    private List<KeywordScore> keywordScores;

    /** RRF 融合明细（步骤 5 新增），用于观察最终排序为什么这样排。 */
    private List<HybridScore> hybridScores;

    // ============================================================
    // 步骤 6 新增：Rerank 精排相关字段
    // ============================================================
    /** 是否启用了 Rerank 精排。 */
    private boolean rerankEnabled;

    /** 实际使用的 Provider（如 tei / llm-judge / llm-judge(fallback) / none）。 */
    private String rerankProvider;

    /** Rerank 精排耗时（毫秒）。 */
    private long rerankCostMs;

    /** 参与精排的候选数（= RRF 融合后取的前 N 个）。 */
    private int rerankCandidateCount;

    /** Rerank 精排明细，每条候选一份（含排名前后变化），前端画名次升降图。 */
    private List<RerankScore> rerankScores;

    /** 注入到 System Prompt 的最终上下文文本（前端可以预览） */
    private String injectedContext;

    /** 实际发给大模型的完整 messages（截断后展示） */
    private List<MessageView> messagesSent;

    /** 是否命中短路（检索无结果时为 true，没调大模型） */
    private boolean shortCircuited;

    /** 调用大模型耗时（毫秒），短路时为 0 */
    private long modelCallCostMs;

    /** 最终模型回答的字符数（短路时为 0） */
    private int answerLength;

    /** 各步骤的耗时明细（毫秒），前端可以画甘特图 */
    private List<StepTiming> stepTimings;

    // ============================================================
    // 内部类
    // ============================================================

    /**
     * 单个 chunk 的相似度明细。
     * 前端用来画"所有 chunk 和问题的相似度排行榜"。
     */
    public static class ChunkScore {
        private Long chunkId;
        private String source;
        private double similarity;
        /** 是否通过了阈值过滤 */
        private boolean passed;
        /** chunk 文本前 80 个字符（预览用） */
        private String contentPreview;

        public ChunkScore() {}

        public ChunkScore(Long chunkId, String source, double similarity,
                          boolean passed, String contentPreview) {
            this.chunkId = chunkId;
            this.source = source;
            this.similarity = similarity;
            this.passed = passed;
            this.contentPreview = contentPreview;
        }

        public Long getChunkId() { return chunkId; }
        public void setChunkId(Long chunkId) { this.chunkId = chunkId; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public double getSimilarity() { return similarity; }
        public void setSimilarity(double similarity) { this.similarity = similarity; }
        public boolean isPassed() { return passed; }
        public void setPassed(boolean passed) { this.passed = passed; }
        public String getContentPreview() { return contentPreview; }
        public void setContentPreview(String contentPreview) { this.contentPreview = contentPreview; }
    }

    /**
     * 单个 chunk 的关键词检索明细。
     */
    public static class KeywordScore {
        /** chunk 主键。 */
        private Long chunkId;
        /** 来源描述。 */
        private String source;
        /** PostgreSQL ts_rank_cd 返回的关键词分数。 */
        private double keywordScore;
        /** 关键词检索中的名次，从 1 开始。 */
        private int rank;
        /** chunk 文本前 80 个字符。 */
        private String contentPreview;

        public KeywordScore() {}

        public KeywordScore(Long chunkId, String source, double keywordScore,
                            int rank, String contentPreview) {
            this.chunkId = chunkId;
            this.source = source;
            this.keywordScore = keywordScore;
            this.rank = rank;
            this.contentPreview = contentPreview;
        }

        public Long getChunkId() { return chunkId; }
        public void setChunkId(Long chunkId) { this.chunkId = chunkId; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public double getKeywordScore() { return keywordScore; }
        public void setKeywordScore(double keywordScore) { this.keywordScore = keywordScore; }
        public int getRank() { return rank; }
        public void setRank(int rank) { this.rank = rank; }
        public String getContentPreview() { return contentPreview; }
        public void setContentPreview(String contentPreview) { this.contentPreview = contentPreview; }
    }

    /**
     * 单个 chunk 的 RRF 融合明细。
     */
    public static class HybridScore {
        /** chunk 主键。 */
        private Long chunkId;
        /** 来源描述。 */
        private String source;
        /** 向量检索名次，没命中向量检索时为 null。 */
        private Integer vectorRank;
        /** 关键词检索名次，没命中关键词检索时为 null。 */
        private Integer keywordRank;
        /** 向量检索贡献的 RRF 分数。 */
        private double vectorRrfScore;
        /** 关键词检索贡献的 RRF 分数。 */
        private double keywordRrfScore;
        /** 最终 RRF 总分。 */
        private double finalScore;
        /** chunk 文本前 80 个字符。 */
        private String contentPreview;

        public HybridScore() {}

        public HybridScore(Long chunkId, String source, Integer vectorRank, Integer keywordRank,
                           double vectorRrfScore, double keywordRrfScore,
                           double finalScore, String contentPreview) {
            this.chunkId = chunkId;
            this.source = source;
            this.vectorRank = vectorRank;
            this.keywordRank = keywordRank;
            this.vectorRrfScore = vectorRrfScore;
            this.keywordRrfScore = keywordRrfScore;
            this.finalScore = finalScore;
            this.contentPreview = contentPreview;
        }

        public Long getChunkId() { return chunkId; }
        public void setChunkId(Long chunkId) { this.chunkId = chunkId; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public Integer getVectorRank() { return vectorRank; }
        public void setVectorRank(Integer vectorRank) { this.vectorRank = vectorRank; }
        public Integer getKeywordRank() { return keywordRank; }
        public void setKeywordRank(Integer keywordRank) { this.keywordRank = keywordRank; }
        public double getVectorRrfScore() { return vectorRrfScore; }
        public void setVectorRrfScore(double vectorRrfScore) { this.vectorRrfScore = vectorRrfScore; }
        public double getKeywordRrfScore() { return keywordRrfScore; }
        public void setKeywordRrfScore(double keywordRrfScore) { this.keywordRrfScore = keywordRrfScore; }
        public double getFinalScore() { return finalScore; }
        public void setFinalScore(double finalScore) { this.finalScore = finalScore; }
        public String getContentPreview() { return contentPreview; }
        public void setContentPreview(String contentPreview) { this.contentPreview = contentPreview; }
    }

    /**
     * 单个 chunk 的 Rerank 精排明细（步骤 6 新增）。
     *
     * <p>前端用它画"精排前后名次变化图"：
     * 每条候选显示 rankBefore → rankAfter 的升降箭头（↑3 / ↓2），
     * 直观展示 Cross-Encoder 把哪些召回阶段靠后但实际更相关的 chunk 提上来了。
     */
    public static class RerankScore {
        /** chunk 主键。 */
        private Long chunkId;
        /** 来源描述。 */
        private String source;
        /** 召回阶段原始分数（向量相似度 / RRF 融合分）。 */
        private double originalScore;
        /** Rerank 精排后的相关性分数（0~1）。 */
        private double rerankScore;
        /** 召回阶段名次（RRF 融合后），从 1 开始。 */
        private int rankBefore;
        /** 精排后名次，从 1 开始。 */
        private int rankAfter;
        /** 排名变化 = rankBefore - rankAfter。正值=上升，负值=下降。 */
        private int rankChange;
        /** 最终用于排序的分数。 */
        private double finalScore;
        /** chunk 文本前 80 个字符。 */
        private String contentPreview;

        public RerankScore() {}

        public RerankScore(Long chunkId, String source, double originalScore, double rerankScore,
                           int rankBefore, int rankAfter, int rankChange, double finalScore,
                           String contentPreview) {
            this.chunkId = chunkId;
            this.source = source;
            this.originalScore = originalScore;
            this.rerankScore = rerankScore;
            this.rankBefore = rankBefore;
            this.rankAfter = rankAfter;
            this.rankChange = rankChange;
            this.finalScore = finalScore;
            this.contentPreview = contentPreview;
        }

        public Long getChunkId() { return chunkId; }
        public void setChunkId(Long chunkId) { this.chunkId = chunkId; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public double getOriginalScore() { return originalScore; }
        public void setOriginalScore(double originalScore) { this.originalScore = originalScore; }
        public double getRerankScore() { return rerankScore; }
        public void setRerankScore(double rerankScore) { this.rerankScore = rerankScore; }
        public int getRankBefore() { return rankBefore; }
        public void setRankBefore(int rankBefore) { this.rankBefore = rankBefore; }
        public int getRankAfter() { return rankAfter; }
        public void setRankAfter(int rankAfter) { this.rankAfter = rankAfter; }
        public int getRankChange() { return rankChange; }
        public void setRankChange(int rankChange) { this.rankChange = rankChange; }
        public double getFinalScore() { return finalScore; }
        public void setFinalScore(double finalScore) { this.finalScore = finalScore; }
        public String getContentPreview() { return contentPreview; }
        public void setContentPreview(String contentPreview) { this.contentPreview = contentPreview; }
    }

    /**
     * 发给大模型的一条消息（前端展示用）。
     * content 做了截断，避免太长。
     */
    public static class MessageView {
        private String role;
        private String contentPreview;
        private int contentLength;

        public MessageView() {}

        public MessageView(String role, String contentPreview, int contentLength) {
            this.role = role;
            this.contentPreview = contentPreview;
            this.contentLength = contentLength;
        }

        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }
        public String getContentPreview() { return contentPreview; }
        public void setContentPreview(String contentPreview) { this.contentPreview = contentPreview; }
        public int getContentLength() { return contentLength; }
        public void setContentLength(int contentLength) { this.contentLength = contentLength; }
    }

    /**
     * 单个步骤的耗时。
     * name 是步骤名（"检索"、"调模型"等），costMs 是毫秒。
     */
    public static class StepTiming {
        private String name;
        private long costMs;

        public StepTiming() {}

        public StepTiming(String name, long costMs) {
            this.name = name;
            this.costMs = costMs;
        }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public long getCostMs() { return costMs; }
        public void setCostMs(long costMs) { this.costMs = costMs; }
    }

    // ============================================================
    // getter / setter
    // ============================================================

    public long getTotalCostMs() { return totalCostMs; }
    public void setTotalCostMs(long totalCostMs) { this.totalCostMs = totalCostMs; }

    public int getQueryVectorDimension() { return queryVectorDimension; }
    public void setQueryVectorDimension(int queryVectorDimension) { this.queryVectorDimension = queryVectorDimension; }

    public int getTotalChunksCompared() { return totalChunksCompared; }
    public void setTotalChunksCompared(int totalChunksCompared) { this.totalChunksCompared = totalChunksCompared; }

    public double getMinSimilarity() { return minSimilarity; }
    public void setMinSimilarity(double minSimilarity) { this.minSimilarity = minSimilarity; }

    public int getTopK() { return topK; }
    public void setTopK(int topK) { this.topK = topK; }

    public int getRecallLimit() { return recallLimit; }
    public void setRecallLimit(int recallLimit) { this.recallLimit = recallLimit; }

    public int getHnswEfSearch() { return hnswEfSearch; }
    public void setHnswEfSearch(int hnswEfSearch) { this.hnswEfSearch = hnswEfSearch; }

    public List<ChunkScore> getAllChunkScores() { return allChunkScores; }
    public void setAllChunkScores(List<ChunkScore> allChunkScores) { this.allChunkScores = allChunkScores; }

    public List<ChunkScore> getVectorScores() { return vectorScores; }
    public void setVectorScores(List<ChunkScore> vectorScores) { this.vectorScores = vectorScores; }

    public List<KeywordScore> getKeywordScores() { return keywordScores; }
    public void setKeywordScores(List<KeywordScore> keywordScores) { this.keywordScores = keywordScores; }

    public List<HybridScore> getHybridScores() { return hybridScores; }
    public void setHybridScores(List<HybridScore> hybridScores) { this.hybridScores = hybridScores; }

    public boolean isRerankEnabled() { return rerankEnabled; }
    public void setRerankEnabled(boolean rerankEnabled) { this.rerankEnabled = rerankEnabled; }

    public String getRerankProvider() { return rerankProvider; }
    public void setRerankProvider(String rerankProvider) { this.rerankProvider = rerankProvider; }

    public long getRerankCostMs() { return rerankCostMs; }
    public void setRerankCostMs(long rerankCostMs) { this.rerankCostMs = rerankCostMs; }

    public int getRerankCandidateCount() { return rerankCandidateCount; }
    public void setRerankCandidateCount(int rerankCandidateCount) { this.rerankCandidateCount = rerankCandidateCount; }

    public List<RerankScore> getRerankScores() { return rerankScores; }
    public void setRerankScores(List<RerankScore> rerankScores) { this.rerankScores = rerankScores; }

    public String getInjectedContext() { return injectedContext; }
    public void setInjectedContext(String injectedContext) { this.injectedContext = injectedContext; }

    public List<MessageView> getMessagesSent() { return messagesSent; }
    public void setMessagesSent(List<MessageView> messagesSent) { this.messagesSent = messagesSent; }

    public boolean isShortCircuited() { return shortCircuited; }
    public void setShortCircuited(boolean shortCircuited) { this.shortCircuited = shortCircuited; }

    public long getModelCallCostMs() { return modelCallCostMs; }
    public void setModelCallCostMs(long modelCallCostMs) { this.modelCallCostMs = modelCallCostMs; }

    public int getAnswerLength() { return answerLength; }
    public void setAnswerLength(int answerLength) { this.answerLength = answerLength; }

    public List<StepTiming> getStepTimings() { return stepTimings; }
    public void setStepTimings(List<StepTiming> stepTimings) { this.stepTimings = stepTimings; }
}
