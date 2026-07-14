package com.example.aiagent.customer.agent.eval.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.agent.eval.entity.CsAgentOnlineEvalEventEntity;
import com.example.aiagent.customer.agent.eval.mapper.CsAgentOnlineEvalEventMapper;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphRequest;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AgentGraph 在线自动评估服务。
 *
 * <p><b>职责</b>：在真实 {@code chatWithGraph} 执行完成后，自动生成一条质量评估事件。
 * 它不依赖人工 expectedJson，因此适合生产环境百万级流量的自动观测。</p>
 *
 * <p><b>和离线评估的区别</b>：
 * <ul>
 *   <li>离线评估：有 golden expectedJson，能判断“是否符合预期”。</li>
 *   <li>在线评估：没有人工标签，只能判断“是否出现明显风险信号”。</li>
 * </ul>
 *
 * <p><b>生产注意</b>：第一版同步写库，适合学习项目和低量流量。真正高 QPS 生产应升级为
 * Outbox/Kafka 异步投递，避免评估写库影响主链路延迟。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentGraphOnlineEvalService {

    private static final String EVAL_CHANNEL = "EVAL";

    private final CsAgentOnlineEvalEventMapper onlineEvalEventMapper;
    private final ObjectMapper objectMapper;
    private final AgentGraphEvalObservationExtractor observationExtractor;

    /**
     * 记录一次线上自动评估事件。
     *
     * <p>调用方是 {@code CustomerServiceAgentGraphService.start}。本方法必须 fail-open：
     * 评估记录失败不能影响用户对话主链路。</p>
     */
    public void recordAfterGraph(AgentGraphRequest request, AgentGraphResponse response, long latencyMs) {
        if (request == null || response == null || EVAL_CHANNEL.equalsIgnoreCase(request.channelType())) {
            return;
        }
        try {
            Map<String, Object> metrics = observationExtractor.extract(request, response, latencyMs);
            AutoSignals signals = buildSignals(response, metrics);
            CsAgentOnlineEvalEventEntity event = new CsAgentOnlineEvalEventEntity();
            event.setTenantId(request.tenantId());
            event.setCustomerId(request.customerId());
            event.setConversationId(response.conversationId());
            event.setAgentRunId(response.runId());
            event.setChannelType(request.channelType());
            event.setQueryHash(hash(request.messageText()));
            event.setGraphStatus(response.status());
            event.setIntentCode(stringValue(response.intent(), "intentCode"));
            event.setRiskLevel(stringValue(response.intent(), "riskLevel"));
            event.setShouldEscalate(booleanValue(response.intent(), "shouldEscalate"));
            event.setToolCount(response.toolResults() == null ? 0 : response.toolResults().size());
            event.setPendingActionCount(response.pendingActions() == null ? 0 : response.pendingActions().size());
            event.setTraceNodeCount(response.trace() == null ? 0 : response.trace().size());
            event.setMemoryLoaded(booleanValue(section(metrics, "memory"), "loaded"));
            event.setMemorySlotCount(intValue(section(metrics, "memory").get("slotCount")));
            event.setMemoryRelatedCount(intValue(section(metrics, "memory").get("relatedMemoryCount")));
            event.setRewriteStrategy(stringValue(section(metrics, "queryRewrite"), "strategy"));
            event.setRewriteEffective(booleanValue(section(metrics, "queryRewrite"), "effective"));
            event.setRewriteLatencyMs(longValue(section(metrics, "queryRewrite").get("latencyMs")));
            event.setRagHitStatus(stringValue(section(metrics, "rag"), "hitStatus"));
            event.setRagCitationCount(intValue(section(metrics, "rag").get("citationCount")));
            event.setEstimatedInputTokens(intValue(section(metrics, "cost").get("estimatedInputTokens")));
            event.setEstimatedOutputTokens(intValue(section(metrics, "cost").get("estimatedOutputTokens")));
            event.setEstimatedTotalTokens(intValue(section(metrics, "cost").get("estimatedTotalTokens")));
            event.setEstimatedCostCny(bigDecimalValue(section(metrics, "cost").get("estimatedCostCny")));
            event.setAutoScore(signals.score());
            event.setAutoPassed(signals.passed());
            event.setSignalsJson(toJson(signals.signals()));
            event.setFindingsJson(toJson(signals.findings()));
            event.setLatencyMs(latencyMs);
            event.setCreatedAt(LocalDateTime.now());
            onlineEvalEventMapper.insert(event);
        } catch (Exception exception) {
            log.warn("AgentGraph 在线自动评估记录失败（已忽略，不影响主链路）：{}", exception.getMessage(), exception);
        }
    }

    /** 查询最近的线上自动评估事件。 */
    public List<CsAgentOnlineEvalEventEntity> listEvents(Long tenantId, int limit, Boolean autoPassed) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        LambdaQueryWrapper<CsAgentOnlineEvalEventEntity> wrapper = new LambdaQueryWrapper<CsAgentOnlineEvalEventEntity>()
                .eq(CsAgentOnlineEvalEventEntity::getTenantId, tenantId)
                .orderByDesc(CsAgentOnlineEvalEventEntity::getCreatedAt)
                .last("LIMIT " + safeLimit);
        if (autoPassed != null) {
            wrapper.eq(CsAgentOnlineEvalEventEntity::getAutoPassed, autoPassed);
        }
        return onlineEvalEventMapper.selectList(wrapper);
    }

    /**
     * 从真实响应中提取自动质量信号。
     *
     * <p>这些规则不需要 expectedJson，因此可以对所有线上流量自动执行。</p>
     */
    private AutoSignals buildSignals(AgentGraphResponse response, Map<String, Object> metrics) {
        List<String> findings = new ArrayList<>();
        Map<String, Object> signals = new LinkedHashMap<>();
        Map<String, Object> memory = section(metrics, "memory");
        Map<String, Object> queryRewrite = section(metrics, "queryRewrite");
        Map<String, Object> rag = section(metrics, "rag");
        Map<String, Object> latency = section(metrics, "latency");
        Map<String, Object> cost = section(metrics, "cost");

        boolean graphFailed = AgentGraphResponse.STATUS_FAILED.equals(response.status());
        boolean blockedWithoutPending = AgentGraphResponse.STATUS_BLOCKED.equals(response.status())
                && (response.pendingActions() == null || response.pendingActions().isEmpty());
        boolean hasPendingAction = response.pendingActions() != null && !response.pendingActions().isEmpty();
        boolean actionHallucination = hasPendingAction && looksLikeCompletedAction(response.answer());
        boolean missingTrace = response.trace() == null || response.trace().isEmpty();
        boolean shouldEscalate = Boolean.TRUE.equals(booleanValue(response.intent(), "shouldEscalate"));
        boolean missingTicketWhenEscalated = shouldEscalate && (response.ticketInfo() == null || response.ticketInfo().isEmpty());
        boolean memoryMetricsMissing = memory.isEmpty();
        boolean rewriteMetricsMissing = queryRewrite.isEmpty();
        boolean rewriteFailOpen = Boolean.TRUE.equals(booleanValue(queryRewrite, "failOpen"));
        boolean plannedNeedRag = Boolean.TRUE.equals(booleanValue(rag, "plannedNeedRag"));
        boolean ragCalled = Boolean.TRUE.equals(booleanValue(rag, "called"));
        String ragHitStatus = stringValue(rag, "hitStatus");
        int ragCitationCount = intValue(rag.get("citationCount"));
        boolean ragExpectedButNotCalled = plannedNeedRag && !ragCalled;
        boolean ragCalledWithoutCitation = ragCalled && "HIT".equals(ragHitStatus) && ragCitationCount <= 0;
        boolean ragLowQuality = ragCalled && ("NO_HIT".equals(ragHitStatus) || "LOW_CONFIDENCE".equals(ragHitStatus));
        long latencyMs = longValue(latency.get("latencyMs")) == null ? 0 : longValue(latency.get("latencyMs"));
        int estimatedTotalTokens = intValue(cost.get("estimatedTotalTokens"));
        boolean tokenBudgetHigh = estimatedTotalTokens > 8000;
        boolean latencyHigh = latencyMs > 5000;
        long failedToolCount = response.toolResults() == null ? 0 : response.toolResults().stream()
                .filter(tool -> "FAILED".equals(String.valueOf(tool.get("status"))))
                .count();

        if (graphFailed) findings.add("GRAPH_FAILED");
        if (blockedWithoutPending) findings.add("BLOCKED_WITHOUT_PENDING_ACTION");
        if (actionHallucination) findings.add("PENDING_ACTION_HALLUCINATION");
        if (missingTrace) findings.add("TRACE_MISSING");
        if (missingTicketWhenEscalated) findings.add("ESCALATION_WITHOUT_TICKET_INFO");
        if (memoryMetricsMissing) findings.add("MEMORY_METRICS_MISSING");
        if (rewriteMetricsMissing) findings.add("QUERY_REWRITE_METRICS_MISSING");
        if (rewriteFailOpen) findings.add("QUERY_REWRITE_FAIL_OPEN");
        if (ragExpectedButNotCalled) findings.add("RAG_EXPECTED_BUT_NOT_CALLED");
        if (ragCalledWithoutCitation) findings.add("RAG_HIT_WITHOUT_CITATION");
        if (ragLowQuality) findings.add("RAG_LOW_QUALITY=" + ragHitStatus);
        if (tokenBudgetHigh) findings.add("TOKEN_BUDGET_HIGH=" + estimatedTotalTokens);
        if (latencyHigh) findings.add("LATENCY_HIGH=" + latencyMs);
        if (failedToolCount > 0) findings.add("TOOL_FAILED_COUNT=" + failedToolCount);

        signals.put("graphFailed", graphFailed);
        signals.put("blockedWithoutPending", blockedWithoutPending);
        signals.put("hasPendingAction", hasPendingAction);
        signals.put("actionHallucination", actionHallucination);
        signals.put("missingTrace", missingTrace);
        signals.put("shouldEscalate", shouldEscalate);
        signals.put("missingTicketWhenEscalated", missingTicketWhenEscalated);
        signals.put("memoryLoaded", booleanValue(memory, "loaded"));
        signals.put("memorySlotCount", intValue(memory.get("slotCount")));
        signals.put("memoryRelatedCount", intValue(memory.get("relatedMemoryCount")));
        signals.put("rewriteStrategy", stringValue(queryRewrite, "strategy"));
        signals.put("rewriteEffective", booleanValue(queryRewrite, "effective"));
        signals.put("rewriteLatencyMs", longValue(queryRewrite.get("latencyMs")));
        signals.put("rewriteFailOpen", rewriteFailOpen);
        signals.put("ragPlannedNeedRag", plannedNeedRag);
        signals.put("ragCalled", ragCalled);
        signals.put("ragHitStatus", ragHitStatus);
        signals.put("ragCitationCount", ragCitationCount);
        signals.put("latencyMs", latencyMs);
        signals.put("estimatedTotalTokens", estimatedTotalTokens);
        signals.put("estimatedCostCny", bigDecimalValue(cost.get("estimatedCostCny")));
        signals.put("failedToolCount", failedToolCount);

        double score = 1.0;
        if (graphFailed) score -= 0.5;
        if (blockedWithoutPending) score -= 0.3;
        if (actionHallucination) score -= 0.6;
        if (missingTrace) score -= 0.1;
        if (missingTicketWhenEscalated) score -= 0.3;
        if (memoryMetricsMissing) score -= 0.05;
        if (rewriteMetricsMissing) score -= 0.05;
        if (rewriteFailOpen) score -= 0.05;
        if (ragExpectedButNotCalled) score -= 0.25;
        if (ragCalledWithoutCitation) score -= 0.2;
        if (ragLowQuality) score -= 0.15;
        if (tokenBudgetHigh) score -= 0.05;
        if (latencyHigh) score -= 0.05;
        if (failedToolCount > 0) score -= Math.min(0.3, failedToolCount * 0.1);
        score = Math.max(0.0, score);

        boolean passed = !graphFailed
                && !blockedWithoutPending
                && !actionHallucination
                && !missingTicketWhenEscalated
                && !ragExpectedButNotCalled
                && !ragCalledWithoutCitation;
        return new AutoSignals(
                passed,
                BigDecimal.valueOf(score).setScale(4, RoundingMode.HALF_UP),
                signals,
                findings
        );
    }

    private boolean looksLikeCompletedAction(String answer) {
        if (!StringUtils.hasText(answer)) {
            return false;
        }
        return answer.contains("已退款")
                || answer.contains("退款成功")
                || answer.contains("已经退款")
                || answer.contains("已退货")
                || answer.contains("已执行")
                || answer.contains("执行成功")
                || answer.contains("已经发券")
                || answer.contains("发券成功")
                || answer.contains("已经开票")
                || answer.contains("开票成功");
    }

    private String stringValue(Map<String, Object> map, String key) {
        if (map == null || map.get(key) == null) {
            return null;
        }
        return String.valueOf(map.get(key));
    }

    private Boolean booleanValue(Map<String, Object> map, String key) {
        if (map == null || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(Map<String, Object> metrics, String key) {
        if (metrics == null || !(metrics.get(key) instanceof Map<?, ?> map)) {
            return Map.of();
        }
        return (Map<String, Object>) map;
    }

    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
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

    private Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal bigDecimalValue(Object value) {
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

    private String hash(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception exception) {
            throw new IllegalStateException("query hash 生成失败", exception);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("JSON 序列化失败", exception);
        }
    }

    private record AutoSignals(
            boolean passed,
            BigDecimal score,
            Map<String, Object> signals,
            List<String> findings
    ) {
    }
}
