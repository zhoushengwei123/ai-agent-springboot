package com.example.aiagent.customer.agent.eval.service;

import com.example.aiagent.customer.agent.eval.config.AgentGraphEvalCostProperties;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphRequest;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AgentGraph 评估观测指标提取器。
 *
 * <p><b>职责</b>：把 {@link AgentGraphResponse#observability()}、RAG 摘要、trace、回答文本等运行产物，
 * 统一整理成评估系统能直接消费的结构化指标。</p>
 *
 * <p><b>为什么单独成类</b>：在线自动评估和离线 golden case 回归都需要同一套指标。
 * 如果两边各自解析 response，就会出现“线上看板一个口径、离线评分另一个口径”的问题。
 * 本类就是评估口径的唯一入口。</p>
 *
 * <p><b>成本边界</b>：当前没有供应商 usage 原始值，因此 token/cost 是估算值。
 * 估算值适合做趋势监控、版本对比、异常膨胀发现；不能当财务结算依据。</p>
 */
@Component
@RequiredArgsConstructor
public class AgentGraphEvalObservationExtractor {

    private final AgentGraphEvalCostProperties costProperties;
    private final ObjectMapper objectMapper;

    /**
     * 构建一次 graph 执行的机器可读评估指标。
     *
     * @param request   原始请求。只用于即时估算 token，不会被本类持久化。
     * @param response  graph 响应，包含节点观测指标。
     * @param latencyMs 主链路总耗时。
     * @return 包含 memory/queryRewrite/rag/latency/cost 五大块的 Map。
     */
    public Map<String, Object> extract(AgentGraphRequest request, AgentGraphResponse response, long latencyMs) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        Map<String, Object> observability = response == null || response.observability() == null
                ? Map.of()
                : response.observability();

        metrics.put("memory", mapSection(observability.get("memory")));
        metrics.put("queryRewrite", mapSection(observability.get("queryRewrite")));
        metrics.put("rag", buildRagMetrics(response, observability));
        metrics.put("latency", Map.of("latencyMs", latencyMs));
        metrics.put("cost", buildCostMetrics(request, response));
        return metrics;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapSection(Object value) {
        if (value instanceof Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }
        return new LinkedHashMap<>();
    }

    private Map<String, Object> buildRagMetrics(AgentGraphResponse response, Map<String, Object> observability) {
        Map<String, Object> ragMetrics = mapSection(observability.get("rag"));
        Map<String, Object> ragAnswer = response == null || response.ragAnswer() == null ? Map.of() : response.ragAnswer();
        if (!ragMetrics.containsKey("hitStatus")) {
            ragMetrics.put("hitStatus", stringValue(ragAnswer.get("hitStatus")));
        }
        if (!ragMetrics.containsKey("citationCount")) {
            ragMetrics.put("citationCount", intValue(ragAnswer.get("citationCount")));
        }
        if (!ragMetrics.containsKey("called")) {
            ragMetrics.put("called", !"NOT_CALLED".equals(stringValue(ragMetrics.get("hitStatus"))));
        }
        return ragMetrics;
    }

    private Map<String, Object> buildCostMetrics(AgentGraphRequest request, AgentGraphResponse response) {
        int inputTokens = estimateTokens(joinForEstimate(
                request == null ? null : request.messageText(),
                toJson(response == null ? null : response.intent()),
                toJson(response == null ? null : response.toolResults()),
                toJson(response == null ? null : response.ragAnswer()),
                toJson(response == null ? null : response.trace())
        ));
        int outputTokens = estimateTokens(response == null ? null : response.answer());
        int totalTokens = inputTokens + outputTokens;

        BigDecimal estimatedCost = BigDecimal.ZERO;
        if (costProperties.isEnabled()) {
            estimatedCost = BigDecimal.valueOf(inputTokens)
                    .multiply(nullToZero(costProperties.getInputTokenPricePer1kCny()))
                    .add(BigDecimal.valueOf(outputTokens)
                            .multiply(nullToZero(costProperties.getOutputTokenPricePer1kCny())))
                    .divide(BigDecimal.valueOf(1000), 8, RoundingMode.HALF_UP);
        }

        Map<String, Object> cost = new LinkedHashMap<>();
        cost.put("estimatedInputTokens", inputTokens);
        cost.put("estimatedOutputTokens", outputTokens);
        cost.put("estimatedTotalTokens", totalTokens);
        cost.put("estimatedCostCny", estimatedCost);
        cost.put("estimated", true);
        return cost;
    }

    /**
     * 粗略 token 估算。
     *
     * <p>中文字符通常接近 1 char ≈ 1 token，英文/JSON 接近 4 chars ≈ 1 token。
     * 本方法按字符类型分别计数，比简单 length/4 更适合中文客服场景。</p>
     */
    private int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isWhitespace(ch)) {
                continue;
            }
            Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
            if (Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS.equals(block)
                    || Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS.equals(block)
                    || Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION.equals(block)) {
                tokens += 1.0;
            } else {
                tokens += 0.25;
            }
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    private String joinForEstimate(String... parts) {
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                builder.append(part).append('\n');
            }
        }
        return builder.toString();
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            return String.valueOf(value);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof List<?> list) {
            return list.size();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private BigDecimal nullToZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
