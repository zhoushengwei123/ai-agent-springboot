package com.example.aiagent.customer.memory.service;

import com.example.aiagent.customer.memory.entity.CsMemoryRecallLogEntity;
import com.example.aiagent.customer.memory.mapper.CsMemoryRecallLogMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link MemoryRecallLogService} 自动化回归测试（阶段 J）。
 *
 * <p>召回日志是 Eval 和线上排障的数据源，本测试固定 3 个协议：</p>
 * <ul>
 *   <li>{@code candidates_json} 必须完整保存候选列表，后续才能复盘 finalScore；</li>
 *   <li>{@code adopted_ids} 必须从候选里抽取 eventId，后续才能直接算 Recall@K；</li>
 *   <li>日志写失败不能影响 Agent 主链路。</li>
 * </ul>
 */
class MemoryRecallLogServiceTest {

    private CsMemoryRecallLogMapper recallLogMapper;
    private MemoryRecallLogService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        recallLogMapper = mock(CsMemoryRecallLogMapper.class);
        objectMapper = new ObjectMapper();
        service = new MemoryRecallLogService(recallLogMapper, objectMapper);
    }

    @Test
    @DisplayName("recordMemoryLoadRecall：序列化 candidates_json 并提取 adopted_ids")
    void recordMemoryLoadRecallShouldSerializeCandidatesAndExtractAdoptedIds() throws Exception {
        List<Map<String, Object>> memories = List.of(
                memory(201L, "RETURN_ELIGIBILITY_CHECKED", 0.91),
                memory("202", "BUSINESS_ACTION_EXECUTED", 0.88)
        );

        service.recordMemoryLoadRecall(1L, 4996L, 100L, 300L,
                "我之前那个退货怎么样了", 5, memories, 42);

        ArgumentCaptor<CsMemoryRecallLogEntity> captor = ArgumentCaptor.forClass(CsMemoryRecallLogEntity.class);
        verify(recallLogMapper).insert(captor.capture());
        CsMemoryRecallLogEntity inserted = captor.getValue();

        assertThat(inserted.getTenantId()).isEqualTo(1L);
        assertThat(inserted.getCustomerId()).isEqualTo(4996L);
        assertThat(inserted.getAdoptedCount()).isEqualTo(2);
        assertThat(inserted.getAdoptedIds()).containsExactly(201L, 202L);
        assertThat(inserted.getRecallMs()).isEqualTo(42);

        JsonNode candidates = objectMapper.readTree(inserted.getCandidatesJson());
        assertThat(candidates).hasSize(2);
        assertThat(candidates.get(0).get("eventType").asText()).isEqualTo("RETURN_ELIGIBILITY_CHECKED");
        assertThat(candidates.get(0).get("finalScore").asDouble()).isEqualTo(0.91);
    }

    @Test
    @DisplayName("recordMemoryLoadRecall：日志写失败也不抛出")
    void recordMemoryLoadRecallShouldSwallowInsertFailure() {
        doThrow(new RuntimeException("log table unavailable"))
                .when(recallLogMapper).insert(any(CsMemoryRecallLogEntity.class));

        service.recordMemoryLoadRecall(1L, 4996L, 100L, 300L,
                "召回日志失败场景", 5, List.of(memory(201L, "ORDER_QUERIED", 0.3)), -10);

        verify(recallLogMapper).insert(any(CsMemoryRecallLogEntity.class));
    }

    private Map<String, Object> memory(Object eventId, String eventType, double finalScore) {
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("eventId", eventId);
        memory.put("eventType", eventType);
        memory.put("content", "测试记忆");
        memory.put("score", finalScore);
        memory.put("finalScore", finalScore);
        return memory;
    }
}
