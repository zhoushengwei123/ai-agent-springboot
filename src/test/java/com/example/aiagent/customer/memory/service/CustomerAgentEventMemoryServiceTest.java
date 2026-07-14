package com.example.aiagent.customer.memory.service;

import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.config.MemoryRecallProperties;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.service.EmbeddingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link CustomerAgentEventMemoryService} 自动化回归测试（阶段 J）。
 *
 * <p>本测试不是覆盖所有业务文案，而是固定长期记忆写入侧最容易回归的 3 条企业级约定：</p>
 * <ul>
 *   <li>低价值高频事件（ORDER_QUERIED）只落事件表，不投递 embedding outbox；</li>
 *   <li>达到阈值的事件（RETURN_ELIGIBILITY_CHECKED）必须投递 outbox，等待异步向量化；</li>
 *   <li>记忆写入是旁路能力，底层落库失败不能把 Agent 主链路打挂。</li>
 * </ul>
 *
 * <p>这些 case 对应路线图阶段 J 的“数据集固化 + 自动化回归”：以后改 importance 阈值、
 * PII 门禁或 Outbox 时，只要破坏上述协议，单测会第一时间失败。</p>
 */
class CustomerAgentEventMemoryServiceTest {

    private CsCustomerMemoryEventMapper eventMapper;
    private MemoryEmbeddingOutboxService outboxService;
    private CustomerAgentEventMemoryService service;

    @BeforeEach
    void setUp() {
        eventMapper = mock(CsCustomerMemoryEventMapper.class);
        CsCustomerMemoryEventEmbeddingMapper embeddingMapper = mock(CsCustomerMemoryEventEmbeddingMapper.class);
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        MemoryPiiSanitizer piiSanitizer = mock(MemoryPiiSanitizer.class);
        outboxService = mock(MemoryEmbeddingOutboxService.class);

        // 第 1 步：用真实配置类保留默认阈值 0.4，测试才真正锁住“0.3 不向量化 / 0.4 向量化”的协议。
        MemoryRecallProperties recallProperties = new MemoryRecallProperties();
        EmbeddingModelProperties embeddingProperties = new EmbeddingModelProperties(
                "local",
                "http://127.0.0.1:8080/v1",
                "test-embedding-model",
                0,
                3
        );

        // 第 2 步：PII 脱敏器在这里不是被测对象，统一返回原文即可。
        // 这样测试聚焦在 EventMemoryService 的写入协议，不被 PII 正则细节干扰。
        when(piiSanitizer.sanitize(any(), any(), any()))
                .thenAnswer(invocation -> new MemoryPiiSanitizer.SanitizedMemory(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        MemoryPiiSanitizer.PII_LOW,
                        null,
                        List.of()
                ));

        // 第 3 步：模拟 MyBatis insert 后回填自增 id。Outbox enqueue 依赖 entity.id，
        // 如果测试不回填，会把“ORM 行为”误判成业务问题。
        doAnswer(invocation -> {
            CsCustomerMemoryEventEntity entity = invocation.getArgument(0);
            entity.setId(9001L);
            return 1;
        }).when(eventMapper).insert(any(CsCustomerMemoryEventEntity.class));

        service = new CustomerAgentEventMemoryService(
                eventMapper,
                new ObjectMapper(),
                embeddingService,
                embeddingMapper,
                embeddingProperties,
                piiSanitizer,
                outboxService,
                recallProperties,
                new MemoryScoreCalculator()
        );
    }

    @Test
    @DisplayName("ORDER_QUERIED：importance=0.3，低于阈值，不投递 embedding outbox")
    void recordOrderQueriedShouldNotEnqueueEmbedding() {
        service.recordOrderQueried(1L, 4996L, 100L, 200L, "RO-000010", "查询订单详情");

        ArgumentCaptor<CsCustomerMemoryEventEntity> captor = ArgumentCaptor.forClass(CsCustomerMemoryEventEntity.class);
        verify(eventMapper).insert(captor.capture());
        CsCustomerMemoryEventEntity inserted = captor.getValue();

        assertThat(inserted.getEventType()).isEqualTo("ORDER_QUERIED");
        assertThat(inserted.getImportance()).isEqualByComparingTo(new BigDecimal("0.3000"));
        assertThat(inserted.getEmbeddingStatus()).isNull();
        verify(outboxService, never()).enqueue(any(), any(), any(), any());
    }

    @Test
    @DisplayName("RETURN_ELIGIBILITY_CHECKED：importance=0.4，达到阈值，投递 embedding outbox")
    void recordReturnEligibilityCheckedShouldEnqueueEmbedding() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eligible", true);

        when(outboxService.enqueue(eq(1L), eq(9001L), any(), any())).thenReturn(true);

        service.recordReturnEligibilityChecked(1L, 4996L, 100L, 200L,
                "RO-000010", "订单满足售后申请条件", payload);

        ArgumentCaptor<CsCustomerMemoryEventEntity> captor = ArgumentCaptor.forClass(CsCustomerMemoryEventEntity.class);
        verify(eventMapper).insert(captor.capture());
        CsCustomerMemoryEventEntity inserted = captor.getValue();

        assertThat(inserted.getEventType()).isEqualTo("RETURN_ELIGIBILITY_CHECKED");
        assertThat(inserted.getImportance()).isEqualByComparingTo(new BigDecimal("0.4000"));
        assertThat(inserted.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_PENDING);
        verify(outboxService).enqueue(eq(1L), eq(9001L), any(), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("写入失败不抛出：长期记忆是旁路能力，不能拖垮主链路")
    void recordOrderQueriedShouldSwallowInsertFailure() {
        doThrow(new RuntimeException("database unavailable"))
                .when(eventMapper).insert(any(CsCustomerMemoryEventEntity.class));

        service.recordOrderQueried(1L, 4996L, 100L, 200L, "RO-000010", "查询订单详情");

        verify(outboxService, never()).enqueue(any(), any(), any(), any());
    }
}
