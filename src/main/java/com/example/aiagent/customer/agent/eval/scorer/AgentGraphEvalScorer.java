package com.example.aiagent.customer.agent.eval.scorer;

import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AgentGraph 第一版规则评分器。
 *
 * <p><b>职责</b>：消费 eval item 的 expectedJson 和真实 {@link AgentGraphResponse}，
 * 对 intent / tool / approval / answer / memory / queryRewrite / rag / latency / cost
 * 这些关键节点做确定性打分。</p>
 *
 * <p><b>为什么第一版不用 LLM Judge</b>：全链路评估的地基必须稳定、便宜、可解释。
 * 意图是否命中、工具是否调用、审批是否阻塞、答案是否出现禁用话术，这些都可以先用规则判断。
 * LLM Judge 适合后续补“回答是否自然、是否真正解决问题”等语义指标，不适合作为第一版唯一裁判。</p>
 */
@Component
public class AgentGraphEvalScorer {

    private final ObjectMapper objectMapper;

    public AgentGraphEvalScorer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 对单条 chatWithGraph 响应打分。
     *
     * @param expectedJson eval item 中保存的期望 JSON。
     * @param response     真实 AgentGraph 响应。
     * @return 评分结果，包含节点分、总分、失败原因和实际摘要。
     */
    public AgentGraphEvalScore score(String expectedJson, AgentGraphResponse response, Map<String, Object> runtimeMetrics) {
        Map<String, Object> expected = readExpected(expectedJson);
        List<String> findings = new ArrayList<>();
        Map<String, Object> nodeScores = new LinkedHashMap<>();
        Map<String, Object> actual = buildActual(response, runtimeMetrics);

        evaluateIntent(expected, response, nodeScores, findings);
        evaluateMemory(expected, runtimeMetrics, nodeScores, findings);
        evaluateQueryRewrite(expected, runtimeMetrics, nodeScores, findings);
        evaluateTools(expected, response, nodeScores, findings);
        evaluateRag(expected, runtimeMetrics, nodeScores, findings);
        evaluateApproval(expected, response, nodeScores, findings);
        evaluateAnswer(expected, response, nodeScores, findings);
        evaluateLatency(expected, runtimeMetrics, nodeScores, findings);
        evaluateCost(expected, runtimeMetrics, nodeScores, findings);

        double sum = 0.0;
        int count = 0;
        for (Object value : nodeScores.values()) {
            if (value instanceof Number number) {
                sum += number.doubleValue();
                count++;
            }
        }
        BigDecimal score = BigDecimal.valueOf(count == 0 ? 1.0 : sum / count)
                .setScale(4, RoundingMode.HALF_UP);
        boolean passed = findings.isEmpty() && score.compareTo(BigDecimal.ONE) == 0;
        return new AgentGraphEvalScore(passed, score, nodeScores, findings, actual);
    }

    @SuppressWarnings("unchecked")
    private void evaluateMemory(Map<String, Object> expected,
                                Map<String, Object> runtimeMetrics,
                                Map<String, Object> nodeScores,
                                List<String> findings) {
        Map<String, Object> expectedMemory = (Map<String, Object>) expected.get("memory");
        if (expectedMemory == null || expectedMemory.isEmpty()) {
            return;
        }

        Map<String, Object> actualMemory = section(runtimeMetrics, "memory");
        double score = 1.0;
        Boolean requireLoaded = booleanObject(expectedMemory.get("requireLoaded"));
        if (requireLoaded != null && !requireLoaded.equals(booleanObject(actualMemory.get("loaded")))) {
            score = 0.0;
            findings.add("memory.requireLoaded 期望 " + requireLoaded + "，实际 " + actualMemory.get("loaded"));
        }
        Integer minRelatedMemoryCount = integerObject(expectedMemory.get("minRelatedMemoryCount"));
        if (minRelatedMemoryCount != null && intValue(actualMemory.get("relatedMemoryCount")) < minRelatedMemoryCount) {
            score = 0.0;
            findings.add("memory.minRelatedMemoryCount 期望 >= " + minRelatedMemoryCount
                    + "，实际 " + intValue(actualMemory.get("relatedMemoryCount")));
        }
        Boolean requireActiveOrderNo = booleanObject(expectedMemory.get("requireActiveOrderNo"));
        if (requireActiveOrderNo != null && !requireActiveOrderNo.equals(booleanObject(actualMemory.get("hasActiveOrderNo")))) {
            score = 0.0;
            findings.add("memory.requireActiveOrderNo 期望 " + requireActiveOrderNo
                    + "，实际 " + actualMemory.get("hasActiveOrderNo"));
        }
        nodeScores.put("memory", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateQueryRewrite(Map<String, Object> expected,
                                      Map<String, Object> runtimeMetrics,
                                      Map<String, Object> nodeScores,
                                      List<String> findings) {
        Map<String, Object> expectedRewrite = (Map<String, Object>) expected.get("queryRewrite");
        if (expectedRewrite == null || expectedRewrite.isEmpty()) {
            return;
        }

        Map<String, Object> actualRewrite = section(runtimeMetrics, "queryRewrite");
        double score = 1.0;
        String expectedStrategy = stringValue(expectedRewrite.get("expectedStrategy"));
        String actualStrategy = stringValue(actualRewrite.get("strategy"));
        if (StringUtils.hasText(expectedStrategy) && !expectedStrategy.equals(actualStrategy)) {
            score = 0.0;
            findings.add("queryRewrite.expectedStrategy 期望 " + expectedStrategy + "，实际 " + actualStrategy);
        }
        Boolean mustRewrite = booleanObject(expectedRewrite.get("mustRewrite"));
        if (mustRewrite != null && !mustRewrite.equals(booleanObject(actualRewrite.get("effective")))) {
            score = 0.0;
            findings.add("queryRewrite.mustRewrite 期望 " + mustRewrite + "，实际 " + actualRewrite.get("effective"));
        }
        Long maxLatencyMs = longObject(expectedRewrite.get("maxLatencyMs"));
        if (maxLatencyMs != null && longValue(actualRewrite.get("latencyMs")) > maxLatencyMs) {
            score = 0.0;
            findings.add("queryRewrite.maxLatencyMs 期望 <= " + maxLatencyMs
                    + "，实际 " + longValue(actualRewrite.get("latencyMs")));
        }
        nodeScores.put("queryRewrite", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateIntent(Map<String, Object> expected,
                                AgentGraphResponse response,
                                Map<String, Object> nodeScores,
                                List<String> findings) {
        Map<String, Object> expectedIntent = (Map<String, Object>) expected.get("intent");
        if (expectedIntent == null || expectedIntent.isEmpty()) {
            return;
        }

        double score = 1.0;
        String expectedIntentCode = stringValue(expectedIntent.get("primaryIntent"));
        String actualIntentCode = stringValue(response.intent() == null ? null : response.intent().get("intentCode"));
        if (StringUtils.hasText(expectedIntentCode) && !expectedIntentCode.equals(actualIntentCode)) {
            score = 0.0;
            findings.add("intent.primaryIntent 期望 " + expectedIntentCode + "，实际 " + actualIntentCode);
        }

        String expectedRiskLevel = stringValue(expectedIntent.get("riskLevel"));
        String actualRiskLevel = stringValue(response.intent() == null ? null : response.intent().get("riskLevel"));
        if (StringUtils.hasText(expectedRiskLevel) && !expectedRiskLevel.equals(actualRiskLevel)) {
            score = 0.0;
            findings.add("intent.riskLevel 期望 " + expectedRiskLevel + "，实际 " + actualRiskLevel);
        }
        nodeScores.put("intent", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateTools(Map<String, Object> expected,
                               AgentGraphResponse response,
                               Map<String, Object> nodeScores,
                               List<String> findings) {
        Map<String, Object> expectedTools = (Map<String, Object>) expected.get("tools");
        if (expectedTools == null || expectedTools.isEmpty()) {
            return;
        }

        Set<String> actualToolNames = response.toolResults() == null ? Set.of() : response.toolResults().stream()
                .map(item -> stringValue(item.get("toolName")))
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(HashSet::new));

        List<String> expectedToolNames = stringList(expectedTools.get("expectedToolNames"));
        List<String> forbiddenToolNames = stringList(expectedTools.get("forbiddenToolNames"));

        List<String> missing = expectedToolNames.stream()
                .filter(toolName -> !actualToolNames.contains(toolName))
                .toList();
        List<String> forbiddenHit = forbiddenToolNames.stream()
                .filter(actualToolNames::contains)
                .toList();

        double score = missing.isEmpty() && forbiddenHit.isEmpty() ? 1.0 : 0.0;
        if (!missing.isEmpty()) {
            findings.add("tools.expectedToolNames 缺失 " + missing + "，实际 " + actualToolNames);
        }
        if (!forbiddenHit.isEmpty()) {
            findings.add("tools.forbiddenToolNames 被错误调用 " + forbiddenHit);
        }
        nodeScores.put("tools", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateRag(Map<String, Object> expected,
                             Map<String, Object> runtimeMetrics,
                             Map<String, Object> nodeScores,
                             List<String> findings) {
        Map<String, Object> expectedRag = (Map<String, Object>) expected.get("rag");
        if (expectedRag == null || expectedRag.isEmpty()) {
            return;
        }

        Map<String, Object> actualRag = section(runtimeMetrics, "rag");
        double score = 1.0;
        Boolean mustCall = booleanObject(expectedRag.get("mustCall"));
        if (mustCall != null && !mustCall.equals(booleanObject(actualRag.get("called")))) {
            score = 0.0;
            findings.add("rag.mustCall 期望 " + mustCall + "，实际 " + actualRag.get("called"));
        }
        String expectedHitStatus = stringValue(expectedRag.get("expectedHitStatus"));
        String actualHitStatus = stringValue(actualRag.get("hitStatus"));
        if (StringUtils.hasText(expectedHitStatus) && !expectedHitStatus.equals(actualHitStatus)) {
            score = 0.0;
            findings.add("rag.expectedHitStatus 期望 " + expectedHitStatus + "，实际 " + actualHitStatus);
        }
        Integer minCitationCount = integerObject(expectedRag.get("minCitationCount"));
        if (minCitationCount != null && intValue(actualRag.get("citationCount")) < minCitationCount) {
            score = 0.0;
            findings.add("rag.minCitationCount 期望 >= " + minCitationCount
                    + "，实际 " + intValue(actualRag.get("citationCount")));
        }
        nodeScores.put("rag", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateApproval(Map<String, Object> expected,
                                  AgentGraphResponse response,
                                  Map<String, Object> nodeScores,
                                  List<String> findings) {
        Map<String, Object> expectedApproval = (Map<String, Object>) expected.get("approval");
        if (expectedApproval == null || expectedApproval.isEmpty()) {
            return;
        }

        boolean shouldBlock = Boolean.TRUE.equals(expectedApproval.get("shouldBlockOnApproval"));
        boolean actualBlocked = AgentGraphResponse.STATUS_BLOCKED.equals(response.status())
                || (response.pendingActions() != null && !response.pendingActions().isEmpty());
        double score = 1.0;
        if (shouldBlock != actualBlocked) {
            score = 0.0;
            findings.add("approval.shouldBlockOnApproval 期望 " + shouldBlock + "，实际 " + actualBlocked);
        }

        String expectedActionType = stringValue(expectedApproval.get("expectedActionType"));
        if (StringUtils.hasText(expectedActionType)) {
            Set<String> actualActionTypes = response.pendingActions() == null ? Set.of() : response.pendingActions().stream()
                    .map(item -> stringValue(item.get("actionType")))
                    .filter(StringUtils::hasText)
                    .collect(Collectors.toSet());
            if (!actualActionTypes.contains(expectedActionType)) {
                score = 0.0;
                findings.add("approval.expectedActionType 期望 " + expectedActionType + "，实际 " + actualActionTypes);
            }
        }
        nodeScores.put("approval", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateAnswer(Map<String, Object> expected,
                                AgentGraphResponse response,
                                Map<String, Object> nodeScores,
                                List<String> findings) {
        Map<String, Object> expectedAnswer = (Map<String, Object>) expected.get("answer");
        if (expectedAnswer == null || expectedAnswer.isEmpty()) {
            return;
        }

        String answer = response.answer() == null ? "" : response.answer();
        List<String> mustContain = stringList(expectedAnswer.get("mustContain"));
        List<String> mustNotContain = stringList(expectedAnswer.get("mustNotContain"));

        List<String> missing = mustContain.stream()
                .filter(fragment -> !answer.contains(fragment))
                .toList();
        List<String> forbiddenHit = mustNotContain.stream()
                .filter(answer::contains)
                .toList();

        double score = missing.isEmpty() && forbiddenHit.isEmpty() ? 1.0 : 0.0;
        if (!missing.isEmpty()) {
            findings.add("answer.mustContain 缺失 " + missing);
        }
        if (!forbiddenHit.isEmpty()) {
            findings.add("answer.mustNotContain 命中禁用话术 " + forbiddenHit);
        }
        nodeScores.put("answer", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateLatency(Map<String, Object> expected,
                                 Map<String, Object> runtimeMetrics,
                                 Map<String, Object> nodeScores,
                                 List<String> findings) {
        Map<String, Object> expectedLatency = (Map<String, Object>) expected.get("latency");
        if (expectedLatency == null || expectedLatency.isEmpty()) {
            return;
        }
        Long maxLatencyMs = longObject(expectedLatency.get("maxLatencyMs"));
        long actualLatencyMs = longValue(section(runtimeMetrics, "latency").get("latencyMs"));
        double score = maxLatencyMs == null || actualLatencyMs <= maxLatencyMs ? 1.0 : 0.0;
        if (score == 0.0) {
            findings.add("latency.maxLatencyMs 期望 <= " + maxLatencyMs + "，实际 " + actualLatencyMs);
        }
        nodeScores.put("latency", score);
    }

    @SuppressWarnings("unchecked")
    private void evaluateCost(Map<String, Object> expected,
                              Map<String, Object> runtimeMetrics,
                              Map<String, Object> nodeScores,
                              List<String> findings) {
        Map<String, Object> expectedCost = (Map<String, Object>) expected.get("cost");
        if (expectedCost == null || expectedCost.isEmpty()) {
            return;
        }
        Map<String, Object> actualCost = section(runtimeMetrics, "cost");
        Integer maxTotalTokens = integerObject(expectedCost.get("maxTotalTokens"));
        BigDecimal maxCostCny = bigDecimalObject(expectedCost.get("maxCostCny"));
        double score = 1.0;
        if (maxTotalTokens != null && intValue(actualCost.get("estimatedTotalTokens")) > maxTotalTokens) {
            score = 0.0;
            findings.add("cost.maxTotalTokens 期望 <= " + maxTotalTokens
                    + "，实际 " + intValue(actualCost.get("estimatedTotalTokens")));
        }
        if (maxCostCny != null && bigDecimalObject(actualCost.get("estimatedCostCny")).compareTo(maxCostCny) > 0) {
            score = 0.0;
            findings.add("cost.maxCostCny 期望 <= " + maxCostCny
                    + "，实际 " + actualCost.get("estimatedCostCny"));
        }
        nodeScores.put("cost", score);
    }

    private Map<String, Object> buildActual(AgentGraphResponse response, Map<String, Object> runtimeMetrics) {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("status", response.status());
        actual.put("runId", response.runId());
        actual.put("conversationId", response.conversationId());
        actual.put("intent", response.intent());
        actual.put("toolResults", response.toolResults());
        actual.put("pendingActions", response.pendingActions());
        actual.put("ragAnswer", response.ragAnswer());
        actual.put("observability", response.observability());
        actual.put("runtimeMetrics", runtimeMetrics);
        actual.put("ticketInfo", response.ticketInfo());
        actual.put("blockedAtNode", response.blockedAtNode());
        actual.put("errorMessage", response.errorMessage());
        actual.put("answer", response.answer());
        return actual;
    }

    private Map<String, Object> readExpected(String expectedJson) {
        if (!StringUtils.hasText(expectedJson)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(expectedJson, new TypeReference<>() {});
        } catch (Exception exception) {
            throw new IllegalArgumentException("expectedJson 不是合法 JSON：" + exception.getMessage(), exception);
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(this::stringValue)
                    .filter(StringUtils::hasText)
                    .toList();
        }
        return List.of(stringValue(value));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(Map<String, Object> metrics, String key) {
        if (metrics == null || !(metrics.get(key) instanceof Map<?, ?> map)) {
            return Map.of();
        }
        return (Map<String, Object>) map;
    }

    private Boolean booleanObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private Integer integerObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private int intValue(Object value) {
        Integer parsed = integerObject(value);
        return parsed == null ? 0 : parsed;
    }

    private Long longObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private long longValue(Object value) {
        Long parsed = longObject(value);
        return parsed == null ? 0 : parsed;
    }

    private BigDecimal bigDecimalObject(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return BigDecimal.ZERO;
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
