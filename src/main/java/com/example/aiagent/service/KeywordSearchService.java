package com.example.aiagent.service;

import com.example.aiagent.config.RagProperties;
import com.example.aiagent.dto.RagTrace;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.dto.ChunkKeywordResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 关键词检索服务（PostgreSQL 全文检索 / BM25 召回）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KeywordSearchService {

    /** PostgreSQL knowledge_chunk 表的 Mapper，负责执行全文检索 SQL。 */
    private final PgKnowledgeChunkMapper chunkMapper;

    /** RAG 配置对象，负责读取 keyword-candidates 等配置。 */
    private final RagProperties ragProperties;

    /**
     * 只返回关键词检索结果，不返回调试 trace。
     */
    public List<SearchResult> search(String query, int topK) {
        // 调用带 trace 的方法，复用同一套检索逻辑。
        return searchWithTrace(query, topK).getResults();
    }

    /**
     * 执行关键词检索，并返回教学调试信息。
     */
    public SearchWithTrace searchWithTrace(String query, int topK) {
        // 如果用户问题为空，全文检索没有意义，直接返回空结果。
        if (!StringUtils.hasText(query)) {
            // 创建一个空 trace，避免上游判空。
            RagTrace trace = new RagTrace();
            // 设置 topK，方便前端知道本次期望返回几个结果。
            trace.setTopK(topK);
            // 设置关键词明细为空列表。
            trace.setKeywordScores(List.of());
            // 返回空结果和空 trace。
            return new SearchWithTrace(List.of(), trace, 0);
        }

        // 从配置读取关键词召回候选数，例如 20。
        int candidateLimit = ragProperties.getKeywordCandidates();

        // 记录数据库检索开始时间，用于 trace 展示耗时。
        long start = System.currentTimeMillis();

        // 调用 Mapper 执行 PostgreSQL 全文检索 SQL。
        List<ChunkKeywordResult> candidates = chunkMapper.searchByKeyword(query, candidateLimit);

        // 计算数据库检索耗时。
        long searchCostMs = System.currentTimeMillis() - start;

        // 创建最终要返回给 RAG 的结果列表。
        List<SearchResult> results = new ArrayList<>();

        // 创建关键词检索明细列表，前端/debug 用。
        List<RagTrace.KeywordScore> keywordScores = new ArrayList<>();

        // 遍历 PostgreSQL 返回的候选。
        for (int i = 0; i < candidates.size(); i++) {
            // 取出当前候选。
            ChunkKeywordResult c = candidates.get(i);

            // rank 从 1 开始，比从 0 开始更符合搜索排序习惯。
            int rank = i + 1;

            // 把关键词检索结果转换成通用 SearchResult。
            results.add(new SearchResult(
                    c.getId(),                                      // chunk 主键。
                    c.getContent(),                                 // chunk 原文。
                    c.getSource(),                                  // 来源描述。
                    c.getKeywordScore(),                            // 这里复用 similarity 字段承载关键词分数。
                    c.getChunkIndex() != null ? c.getChunkIndex() : 0 // chunkIndex 为空时兜底为 0。
            ));

            // 把当前候选加入 trace 明细。
            keywordScores.add(new RagTrace.KeywordScore(
                    c.getId(),                       // chunk 主键。
                    c.getSource(),                   // 来源描述。
                    c.getKeywordScore(),             // PostgreSQL 关键词相关性分数。
                    rank,                            // 关键词检索名次。
                    truncate(c.getContent(), 80)     // 文本预览，最多 80 字。
            ));
        }

        // 创建 trace 对象。
        RagTrace trace = new RagTrace();

        // 设置 topK，表示上游最终希望返回几个结果。
        trace.setTopK(topK);

        // 设置 totalChunksCompared，这里语义是"关键词检索召回候选数"。
        trace.setTotalChunksCompared(candidates.size());

        // 设置关键词明细。
        trace.setKeywordScores(keywordScores);

        // 打 debug 日志，方便本地排查。
        log.debug("关键词检索完成：query={}, 召回={}, 返回={}, 耗时={}ms",
                query, candidates.size(), results.size(), searchCostMs);

        // 返回结果、trace 和耗时。
        return new SearchWithTrace(results, trace, searchCostMs);
    }

    /**
     * 截断文本，避免 trace 返回太长。
     */
    private String truncate(String text, int maxLen) {
        // 空文本直接返回空字符串，避免 NullPointerException。
        if (text == null) return "";
        // 超过最大长度就截断并追加省略号。
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    /**
     * 关键词检索结果和 trace 的复合返回对象。
     */
    public static class SearchWithTrace {
        /** 关键词检索命中的结果。 */
        private final List<SearchResult> results;
        /** 关键词检索 trace。 */
        private final RagTrace trace;
        /** 关键词检索耗时。 */
        private final long searchCostMs;

        public SearchWithTrace(List<SearchResult> results, RagTrace trace, long searchCostMs) {
            // 保存结果列表。
            this.results = results;
            // 保存 trace。
            this.trace = trace;
            // 保存耗时。
            this.searchCostMs = searchCostMs;
        }

        public List<SearchResult> getResults() { return results; }
        public RagTrace getTrace() { return trace; }
        public long getSearchCostMs() { return searchCostMs; }
    }
}
