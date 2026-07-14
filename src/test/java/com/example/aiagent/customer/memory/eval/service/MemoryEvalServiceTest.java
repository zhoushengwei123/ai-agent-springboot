package com.example.aiagent.customer.memory.eval.service;

import com.example.aiagent.config.MemoryRecallProperties;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalDatasetEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalItemEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalRunEntity;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalDatasetMapper;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalItemMapper;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalRunMapper;
import com.example.aiagent.customer.memory.service.CustomerAgentEventMemoryService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link MemoryEvalService} 单测（阶段 I）。
 *
 * <p>验证编排链路：load dataset → 逐 item 调召回 → 算指标 → aggregate → persist run。
 * 复用项目记忆域的 Mockito 风格（参考 {@code MemoryEmbeddingOutboxServiceTest}）。</p>
 *
 * <p>不测指标算法本身（那是 {@code EvaluationMetricsCalculatorTest} 的职责），
 * 只测"召回结果是否正确转换为指标 + 是否正确持久化"。</p>
 */
@ExtendWith(MockitoExtension.class)
class MemoryEvalServiceTest {

    @Mock private CsMemoryEvalDatasetMapper datasetMapper;
    @Mock private CsMemoryEvalItemMapper itemMapper;
    @Mock private CsMemoryEvalRunMapper runMapper;
    @Mock private CustomerAgentEventMemoryService eventMemoryService;

    private MemoryEvalService service;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        MemoryRecallProperties properties = new MemoryRecallProperties();
        service = new MemoryEvalService(datasetMapper, itemMapper, runMapper, eventMemoryService, properties, objectMapper);
    }

    @Test
    @DisplayName("完美召回场景：召回结果含全部 expected → overall.hitRate=1.0, recall@5=1.0")
    void runEvaluation_perfectRecall() throws Exception {
        // 第 1 步：准备数据集 + 2 条 item
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setId(10L);
        dataset.setTenantId(1L);
        when(datasetMapper.selectById(10L)).thenReturn(dataset);

        CsMemoryEvalItemEntity item1 = evalItem(101L, 1L, 10L, "我之前的退货结果", new Long[]{201L});
        CsMemoryEvalItemEntity item2 = evalItem(102L, 1L, 10L, "我投诉的工单", new Long[]{202L});
        when(itemMapper.selectList(any())).thenReturn(List.of(item1, item2));

        // 第 2 步：召回结果完美命中（第一条就是 expected）
        when(eventMemoryService.searchRelatedEvents(anyLong(), anyLong(), any(), anyInt()))
                .thenReturn(List.of(
                        recallHit(201L, 0.9),
                        recallHit(999L, 0.5))
                )
                .thenReturn(List.of(
                        recallHit(202L, 0.85),
                        recallHit(888L, 0.4))
                );

        // 第 3 步：跑评测
        CsMemoryEvalRunEntity run = service.runEvaluation(1L, 10L, 5, "perfect-recall-test");

        // 第 4 步：验证 run 持久化
        ArgumentCaptor<CsMemoryEvalRunEntity> captor = ArgumentCaptor.forClass(CsMemoryEvalRunEntity.class);
        verify(runMapper).insert(captor.capture());
        CsMemoryEvalRunEntity persisted = captor.getValue();
        assertThat(persisted.getStatus()).isEqualTo("DONE");
        assertThat(persisted.getDatasetId()).isEqualTo(10L);
        assertThat(persisted.getTopK()).isEqualTo(5);
        assertThat(persisted.getItemCount()).isEqualTo(2);

        // 第 5 步：验证 overall_metrics 的 hitRate=1.0、recall@5=1.0
        JsonNode overall = objectMapper.readTree(persisted.getOverallMetrics());
        assertThat(overall.get("hitRate").asDouble()).isEqualTo(1.0);
        assertThat(overall.get("recallAt5").asDouble()).isEqualTo(1.0);
        assertThat(overall.get("mrr").asDouble()).isEqualTo(1.0);  // 第一位命中 RR=1.0
    }

    @Test
    @DisplayName("零召回场景：召回结果不含 expected → recall@5=0.0, hitRate=0.0")
    void runEvaluation_zeroRecall() throws Exception {
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setId(20L);
        dataset.setTenantId(1L);
        when(datasetMapper.selectById(20L)).thenReturn(dataset);

        CsMemoryEvalItemEntity item = evalItem(301L, 1L, 20L, "找不到的", new Long[]{999L});
        when(itemMapper.selectList(any())).thenReturn(List.of(item));

        // 召回结果不含 expected=999
        when(eventMemoryService.searchRelatedEvents(anyLong(), anyLong(), any(), anyInt()))
                .thenReturn(List.of(recallHit(111L, 0.7), recallHit(222L, 0.5)));

        CsMemoryEvalRunEntity run = service.runEvaluation(1L, 20L, 5, "zero-recall-test");

        ArgumentCaptor<CsMemoryEvalRunEntity> captor = ArgumentCaptor.forClass(CsMemoryEvalRunEntity.class);
        verify(runMapper).insert(captor.capture());
        JsonNode overall = objectMapper.readTree(captor.getValue().getOverallMetrics());
        assertThat(overall.get("hitRate").asDouble()).isEqualTo(0.0);
        assertThat(overall.get("recallAt5").asDouble()).isEqualTo(0.0);
        assertThat(overall.get("mrr").asDouble()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("召回异常不阻塞：单条 item 召回失败时返回空，整体仍能跑完")
    void runEvaluation_recallFailureDegrades() {
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setId(30L);
        dataset.setTenantId(1L);
        when(datasetMapper.selectById(30L)).thenReturn(dataset);

        CsMemoryEvalItemEntity item = evalItem(401L, 1L, 30L, "异常场景", new Long[]{555L});
        when(itemMapper.selectList(any())).thenReturn(List.of(item));

        // 召回抛异常 → service 内部 catch 返回空 list
        when(eventMemoryService.searchRelatedEvents(anyLong(), anyLong(), any(), anyInt()))
                .thenThrow(new RuntimeException("embedding service down"));

        // 应该不抛异常，正常返回 run
        CsMemoryEvalRunEntity run = service.runEvaluation(1L, 30L, 5, "degrade-test");
        assertThat(run.getStatus()).isEqualTo("DONE");
    }

    @Test
    @DisplayName("dimensions 快照含 topK 和权重")
    void runEvaluation_dimensionsSnapshot() throws Exception {
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setId(40L);
        dataset.setTenantId(1L);
        when(datasetMapper.selectById(40L)).thenReturn(dataset);
        when(itemMapper.selectList(any())).thenReturn(List.of());

        service.runEvaluation(1L, 40L, 7, "snapshot-test");

        ArgumentCaptor<CsMemoryEvalRunEntity> captor = ArgumentCaptor.forClass(CsMemoryEvalRunEntity.class);
        verify(runMapper).insert(captor.capture());
        JsonNode dims = objectMapper.readTree(captor.getValue().getDimensions());
        assertThat(dims.get("topK").asInt()).isEqualTo(7);
        assertThat(dims.get("weights").get("semantic").asDouble()).isEqualTo(0.45);
        assertThat(dims.get("weights").get("importance").asDouble()).isEqualTo(0.25);
    }

    @Test
    @DisplayName("多租户防线：datasetId 存在但不属于当前 tenant 时拒绝执行")
    void runEvaluation_rejectsDatasetFromOtherTenant() {
        // 第 1 步：模拟攻击/误用场景：调用方传 tenantId=1，却拿到了 tenantId=2 的 datasetId。
        // 这个 case 不需要真的查 item，因为正确行为是在加载 dataset 后立即拦截。
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setId(50L);
        dataset.setTenantId(2L);
        when(datasetMapper.selectById(50L)).thenReturn(dataset);

        // 第 2 步：执行并断言抛出明确异常。这里验证的是 service 层防线，
        // 即使未来绕过 Controller 直接调 MemoryEvalService，也不会跨租户跑评测。
        assertThatThrownBy(() -> service.runEvaluation(1L, 50L, 5, "tenant-guard-test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("数据集不属于当前租户");

        // 第 3 步：确认没有继续读取 item、没有插入 run，避免留下误导性的空 run 记录。
        verifyNoInteractions(itemMapper);
        verifyNoInteractions(runMapper);
    }

    // ============================================================
    // 辅助构造
    // ============================================================

    private CsMemoryEvalItemEntity evalItem(Long id, Long tenantId, Long datasetId, String query, Long[] expected) {
        CsMemoryEvalItemEntity item = new CsMemoryEvalItemEntity();
        item.setId(id);
        item.setTenantId(tenantId);
        item.setDatasetId(datasetId);
        item.setCustomerId(4996L);
        item.setQueryText(query);
        item.setExpectedEventIds(expected);
        return item;
    }

    private Map<String, Object> recallHit(Long eventId, double score) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("eventId", eventId);
        hit.put("score", score);
        hit.put("finalScore", score);
        return hit;
    }
}
