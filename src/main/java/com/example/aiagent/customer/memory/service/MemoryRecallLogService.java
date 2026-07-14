package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.memory.entity.CsMemoryRecallLogEntity;
import com.example.aiagent.customer.memory.mapper.CsMemoryRecallLogMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 长期记忆召回日志服务（阶段 E）。
 *
 * <p><b>职责</b>：把 {@code MemoryLoad} 节点的长期记忆召回过程落到
 * {@code cs_memory_recall_log}，并提供治理 API 查询这些日志。它不负责真正召回记忆；
 * 真正召回仍由 {@link CustomerAgentEventMemoryService#searchRelatedEvents} 完成。</p>
 *
 * <p><b>为什么不把日志写入放进 CustomerAgentEventMemoryService</b>：
 * EventMemoryService 的职责是“写事件 + 找事件”；召回日志属于“观测与评测”。
 * 分开后，后续做 MemoryEvalRunner、召回报表、排序权重对比时，可以只演进本服务，
 * 不污染实时召回主逻辑。</p>
 *
 * <p><b>可靠性约定</b>：日志是旁路观测数据，写失败不能影响用户对话。
 * 因此 {@link #recordMemoryLoadRecall} 会 catch 全部异常，只打 warn，不向上抛。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryRecallLogService {

    private static final String EMPTY_JSON_ARRAY = "[]";

    private final CsMemoryRecallLogMapper recallLogMapper;
    private final ObjectMapper objectMapper;

    /**
     * 记录一次 MemoryLoad 长期记忆召回。
     *
     * <p><b>调用时机</b>：{@code CustomerServiceAgentGraphService.executeMemoryLoad} 调完
     * {@code searchRelatedEvents} 之后、把 relatedMemories 放进 state 之前/之后均可。
     * 第一版没有额外 Token Budget 裁剪，因此 relatedMemories 就是“候选集”和“采纳集”。</p>
     *
     * <p><b>关键副作用</b>：向 {@code cs_memory_recall_log} 插入一行日志。
     * 失败不会抛异常，避免记忆日志拖垮主链路。</p>
     *
     * @param tenantId 租户 ID
     * @param customerId 客户 ID
     * @param conversationId 会话 ID
     * @param agentRunId Agent Run ID
     * @param queryText 本次召回 query，通常为用户本轮消息
     * @param topK 召回 topK
     * @param relatedMemories 已合并排序后的召回结果
     * @param recallMs 召回耗时，单位毫秒
     */
    public void recordMemoryLoadRecall(Long tenantId, Long customerId, Long conversationId,
                                       Long agentRunId, String queryText, int topK,
                                       List<Map<String, Object>> relatedMemories, int recallMs) {
        try {
            List<Map<String, Object>> safeMemories = relatedMemories == null ? List.of() : relatedMemories;
            CsMemoryRecallLogEntity entity = new CsMemoryRecallLogEntity();
            entity.setTenantId(tenantId);
            entity.setCustomerId(customerId);
            entity.setConversationId(conversationId);
            entity.setAgentRunId(agentRunId);
            entity.setQueryText(queryText == null ? "" : queryText);
            entity.setTopK(topK);
            entity.setCandidatesJson(toJson(safeMemories));
            entity.setAdoptedCount(safeMemories.size());
            entity.setAdoptedIds(extractEventIds(safeMemories));
            entity.setRecallMs(Math.max(recallMs, 0));
            entity.setCreatedAt(LocalDateTime.now());
            recallLogMapper.insert(entity);
            log.debug("MemoryLoad 召回日志已写入：tenantId={}, customerId={}, conversationId={}, hits={}",
                    tenantId, customerId, conversationId, safeMemories.size());
        } catch (Exception exception) {
            log.warn("MemoryLoad 召回日志写入失败（不影响主链路）：tenantId={}, customerId={}, conversationId={}",
                    tenantId, customerId, conversationId, exception);
        }
    }

    /**
     * 查询某客户最近的记忆召回日志。
     *
     * <p>用于治理面板或 Apifox debug：当用户问“为什么没有记住我上次的问题”，
     * 可以先按 customerId 查最近几次 MemoryLoad，确认有没有召回到相关事件。</p>
     */
    public List<Map<String, Object>> listCustomerRecallLogs(Long tenantId, Long customerId, int limit) {
        List<CsMemoryRecallLogEntity> logs = recallLogMapper.selectList(new LambdaQueryWrapper<CsMemoryRecallLogEntity>()
                .eq(CsMemoryRecallLogEntity::getTenantId, tenantId)
                .eq(CsMemoryRecallLogEntity::getCustomerId, customerId)
                .orderByDesc(CsMemoryRecallLogEntity::getCreatedAt)
                .last("LIMIT " + clampLimit(limit)));
        return toResponse(logs);
    }

    /**
     * 查询某会话最近的记忆召回日志。
     *
     * <p>比按客户查更聚焦，适合一次 chat-graph debug：先拿 response.runId / conversationId，
     * 再看这轮 MemoryLoad 实际召回了哪些长期事件。</p>
     */
    public List<Map<String, Object>> listConversationRecallLogs(Long tenantId, Long conversationId, int limit) {
        List<CsMemoryRecallLogEntity> logs = recallLogMapper.selectList(new LambdaQueryWrapper<CsMemoryRecallLogEntity>()
                .eq(CsMemoryRecallLogEntity::getTenantId, tenantId)
                .eq(CsMemoryRecallLogEntity::getConversationId, conversationId)
                .orderByDesc(CsMemoryRecallLogEntity::getCreatedAt)
                .last("LIMIT " + clampLimit(limit)));
        return toResponse(logs);
    }

    /** 把召回结果里的 eventId 提取成 PG BIGINT[] 所需的 Long[]。 */
    private Long[] extractEventIds(List<Map<String, Object>> memories) {
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> memory : memories) {
            Object raw = memory.get("eventId");
            if (raw instanceof Number number) {
                ids.add(number.longValue());
            } else if (raw != null) {
                try {
                    ids.add(Long.parseLong(raw.toString()));
                } catch (NumberFormatException ignored) {
                    // eventId 异常只影响 adoptedIds，不影响 candidatesJson 的完整记录。
                }
            }
        }
        return ids.toArray(Long[]::new);
    }

    /** 对外返回 Map，避免 Controller 暴露 Entity 细节。 */
    private List<Map<String, Object>> toResponse(List<CsMemoryRecallLogEntity> logs) {
        List<Map<String, Object>> result = new ArrayList<>(logs.size());
        for (CsMemoryRecallLogEntity log : logs) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", log.getId());
            item.put("tenantId", log.getTenantId());
            item.put("customerId", log.getCustomerId());
            item.put("conversationId", log.getConversationId());
            item.put("agentRunId", log.getAgentRunId());
            item.put("queryText", log.getQueryText());
            item.put("topK", log.getTopK());
            item.put("adoptedCount", log.getAdoptedCount());
            item.put("adoptedIds", log.getAdoptedIds());
            item.put("recallMs", log.getRecallMs());
            item.put("candidates", parseJsonArray(log.getCandidatesJson()));
            item.put("createdAt", log.getCreatedAt());
            result.add(item);
        }
        return result;
    }

    /** limit 钳制，避免治理接口被误传超大值拖慢数据库。 */
    private int clampLimit(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
    }

    /** Java 对象转 JSON；失败时返回空数组，保证日志行仍可落库。 */
    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? List.of() : value);
        } catch (Exception exception) {
            log.warn("召回日志 candidatesJson 序列化失败，降级为空数组", exception);
            return EMPTY_JSON_ARRAY;
        }
    }

    /** JSON 数组字符串转 Java 对象；解析失败返回空 List，避免治理接口 500。 */
    private Object parseJsonArray(String json) {
        try {
            return objectMapper.readValue(json == null ? EMPTY_JSON_ARRAY : json, List.class);
        } catch (Exception exception) {
            log.warn("召回日志 candidatesJson 解析失败，降级为空数组：{}", json, exception);
            return List.of();
        }
    }
}
