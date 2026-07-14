package com.example.aiagent.springai.rag.jtb;

import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.pgmapper.RagChunkEmbeddingMapper;
import com.example.aiagent.pgmapper.RagRetrievalLogMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.pgmapper.dto.RagChunkVectorResult;
import com.example.aiagent.pgmapper.entity.RagRetrievalLogEntity;
import com.example.aiagent.service.EmbeddingService;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagSearchRequest;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagSearchResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * JTB RAG debug 检索服务。
 *
 * <p>这个服务的目标不是生成最终自然语言答案，而是让你看清楚“一个问题到底召回了哪些
 * chunk”。只有先证明切片和召回是对的，后面接 ChatClient 生成答案才有意义。</p>
 */
@Service
@RequiredArgsConstructor
public class JtbRagSearchService {

    private final EmbeddingService embeddingService;
    private final EmbeddingModelProperties embeddingProperties;
    private final RagChunkEmbeddingMapper embeddingMapper;
    private final RagRetrievalLogMapper retrievalLogMapper;
    private final ObjectMapper objectMapper;

    /**
     * 执行 debug 搜索。
     *
     * @param request 搜索条件
     * @return 召回摘要、引用和 chunk 明细
     * @throws Exception JSON 序列化或 embedding 调用失败时抛出
     */
    @Transactional
    public JtbRagSearchResponse search(JtbRagSearchRequest request) throws Exception {
        long start = System.currentTimeMillis();
        String queryId = "rag-query-" + UUID.randomUUID();

        // 第 1 步：问题向量化。查询向量和入库向量必须使用同一个截断策略。
        float[] queryVector = embeddingService.embedQueryForSearch(request.getQuery());
        String encoded = HalfvecCodec.encode(queryVector);

        // 第 2 步：带 metadata filter 做向量检索。
        JtbRagSearchRequest.Filters filters = request.getFilters() == null
                ? new JtbRagSearchRequest.Filters()
                : request.getFilters();
        List<RagChunkVectorResult> results = embeddingMapper.searchByVector(
                encoded,
                embeddingProperties.model(),
                request.getDocKey(),
                filters.getChunkTypes(),
                filters.getInterfaceCode(),
                filters.getSectionNo(),
                request.getTopK()
        );

        // 第 3 步：保存召回日志。召回日志是后续评估 hit@k、排查误召回的基础数据。
        saveRetrievalLog(queryId, request, results, (int) (System.currentTimeMillis() - start));

        return new JtbRagSearchResponse(
                queryId,
                buildDebugAnswer(request.getQuery(), results),
                toCitations(results),
                toRetrievedChunks(results, request.isIncludeRawContent())
        );
    }

    private void saveRetrievalLog(String queryId, JtbRagSearchRequest request,
                                  List<RagChunkVectorResult> results, int latencyMs) throws Exception {
        RagRetrievalLogEntity log = new RagRetrievalLogEntity();
        log.setQueryId(queryId);
        log.setUserQuery(request.getQuery());
        log.setDocFilter(objectMapper.writeValueAsString(request.getFilters()));
        log.setRetrievalStrategy(request.getRetrievalStrategy());
        log.setTopK(request.getTopK());
        log.setResultChunkIds(objectMapper.writeValueAsString(results.stream()
                .map(RagChunkVectorResult::getChunkId)
                .toList()));
        log.setLatencyMs(latencyMs);
        log.setCreatedAt(LocalDateTime.now());
        retrievalLogMapper.insert(log);
    }

    private String buildDebugAnswer(String query, List<RagChunkVectorResult> results) {
        if (results.isEmpty()) {
            return "未召回相关 chunk，请检查 docKey、chunkTypes、interfaceCode、sectionNo 或 embedding 是否已入库。";
        }
        RagChunkVectorResult top = results.get(0);
        double similarity = 1 - top.getDistance();
        return "调试摘要：问题「" + query + "」最相关 chunk 为 "
                + top.getChunkType() + " / " + nullToEmpty(top.getSectionNo()) + " "
                + nullToEmpty(top.getSectionTitle()) + "，相似度约 "
                + String.format(java.util.Locale.ROOT, "%.4f", similarity)
                + "。请以 retrievedChunks 和 citations 为准检查召回是否正确。";
    }

    private List<JtbRagSearchResponse.Citation> toCitations(List<RagChunkVectorResult> results) {
        return results.stream()
                .map(result -> new JtbRagSearchResponse.Citation(
                        result.getChunkType(),
                        result.getSectionNo(),
                        result.getTableNo(),
                        result.getPageStart(),
                        result.getPageEnd()
                ))
                .toList();
    }

    private List<JtbRagSearchResponse.RetrievedChunk> toRetrievedChunks(List<RagChunkVectorResult> results,
                                                                        boolean includeRawContent) {
        return results.stream()
                .map(result -> new JtbRagSearchResponse.RetrievedChunk(
                        result.getChunkId(),
                        1 - result.getDistance(),
                        result.getChunkType(),
                        result.getSectionNo(),
                        result.getSectionTitle(),
                        result.getTableNo(),
                        result.getTableTitle(),
                        result.getInterfaceCode(),
                        result.getUrl(),
                        result.getHttpMethod(),
                        result.getPageStart(),
                        result.getPageEnd(),
                        truncate(result.getContentText(), 1200),
                        includeRawContent ? result.getContentRaw() : null
                ))
                .toList();
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
