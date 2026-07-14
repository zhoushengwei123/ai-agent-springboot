package com.example.aiagent.controller;

import com.example.aiagent.config.RerankProperties;
import com.example.aiagent.service.rerank.RerankService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Rerank 精排调试接口（第五阶段步骤 6 新增）。
 *
 * <h3>这个 Controller 做什么</h3>
 * 给开发者一个"单独看精排效果"的入口：
 * 输入一个问题，后端跑完完整检索（召回 + RRF + Rerank），
 * 返回精排前后的完整 trace——你能看到每个候选的名次变化（↑3 / ↓2）。
 *
 * <h3>和现有接口的区别</h3>
 * <ul>
 *   <li>{@code /api/chat/rag} —— 完整 RAG（含模型生成），关注最终答案</li>
 *   <li>{@code /api/knowledge/search/debug} —— 混合检索（含 RRF），关注召回</li>
 *   <li>{@code /api/knowledge/rerank/debug} —— 本接口，关注精排阶段的名次重排</li>
 * </ul>
 * 这三个接口 trace 字段层层递进，正好对应检索链路的三个阶段。
 *
 * <h3>教学价值</h3>
 * 这个接口被 {@code static/rerank.html} 前端页面调用，
 * 页面会用 trace.rerankScores 画出"召回排名 → 精排排名"的名次升降箭头，
 * 直观展示 Cross-Encoder 如何把召回阶段靠后但实际更相关的 chunk 提上来。
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class RerankController {

    private final com.example.aiagent.service.HybridSearchService hybridSearchService;
    private final RerankProperties rerankProperties;

    /**
     * Rerank 精排调试接口。
     *
     * <p>跑完整检索链路（向量 + 关键词 + RRF + Rerank），返回精排明细。
     *
     * <p>测试方法（Apifox）：
     * <pre>
     *   POST http://127.0.0.1:8081/api/knowledge/rerank/debug
     *   Content-Type: application/json
     *
     *   { "query": "年假当年没休完怎么办", "topK": 3 }
     * </pre>
     *
     * <p>重点看返回：
     * <ul>
     *   <li>{@code topResults} —— 精排后最终注入 Prompt 的 topK</li>
     *   <li>{@code trace.rerankScores} —— 每条候选的名次变化（rankBefore → rankAfter）</li>
     *   <li>{@code trace.rerankProvider} —— 实际用的 Provider（含降级标记）</li>
     *   <li>{@code trace.hybridScores} —— RRF 融合明细（精排前）</li>
     * </ul>
     */
    @PostMapping("/rerank/debug")
    public Map<String, Object> rerankDebug(@RequestBody Map<String, Object> request) {
        String query = (String) request.getOrDefault("query", "");
        Object topKRaw = request.getOrDefault("topK", 3);
        int topK = (topKRaw instanceof Number n) ? n.intValue() : 3;

        com.example.aiagent.service.HybridSearchService.SearchWithTrace result =
                hybridSearchService.searchWithTrace(query, topK);

        return new java.util.LinkedHashMap<>() {{
            put("query", query);
            put("topK", topK);
            put("rerankConfig", Map.of(
                    "provider", rerankProperties.getProvider(),
                    "candidateLimit", rerankProperties.getCandidateLimit(),
                    "minScore", rerankProperties.getMinScore(),
                    "enabled", rerankProperties.isEnabled()
            ));
            put("rerankProvider", result.getTrace().getRerankProvider());
            put("rerankEnabled", result.getTrace().isRerankEnabled());
            put("rerankCostMs", result.getTrace().getRerankCostMs());
            put("rerankCandidateCount", result.getTrace().getRerankCandidateCount());
            put("embedCostMs", result.getEmbedCostMs());
            put("vectorSearchCostMs", result.getVectorSearchCostMs());
            put("keywordSearchCostMs", result.getKeywordSearchCostMs());
            put("totalSearchCostMs", result.getTotalSearchCostMs());
            put("topResults", result.getResults());
            put("trace", result.getTrace());
        }};
    }
}
