package com.example.aiagent.customer.memory.messaging;

import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.customer.memory.messaging.dto.MemoryEmbeddingTaskPayload;
import com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService;
import com.example.aiagent.service.EmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Kafka Listener 单测（阶段 K）。
 *
 * <p>风格对齐 {@code MemoryEmbeddingOutboxServiceTest}：纯 Mockito，手工 mock，无 @SpringBootTest。
 * 不依赖真实 Kafka broker——只验证"消费消息 → 生成向量 → 推进状态"的业务逻辑。
 * Acknowledgment 也 mock，验证 ack 调用时机。</p>
 */
class MemoryEmbeddingKafkaListenerTest {

    private CsCustomerMemoryEventMapper eventMapper;
    private CsCustomerMemoryEventEmbeddingMapper embeddingMapper;
    private EmbeddingService embeddingService;
    private MemoryEmbeddingOutboxService outboxService;
    private Acknowledgment ack;
    private MemoryEmbeddingKafkaListener listener;

    @BeforeEach
    void setUp() {
        eventMapper = mock(CsCustomerMemoryEventMapper.class);
        embeddingMapper = mock(CsCustomerMemoryEventEmbeddingMapper.class);
        embeddingService = mock(EmbeddingService.class);
        outboxService = mock(MemoryEmbeddingOutboxService.class);
        ack = mock(Acknowledgment.class);
        listener = new MemoryEmbeddingKafkaListener(eventMapper, embeddingMapper, embeddingService, outboxService);
    }

    /**
     * 用例 1：收到消息 → load event → embed → upsert → markDoneByConsumer → ack。
     */
    @Test
    void onEmbeddingTaskShouldGenerateVectorAndMarkDoneOnSuccess() {
        MemoryEmbeddingTaskPayload payload = payload(99L, 10L);
        CsCustomerMemoryEventEntity event = event("已脱敏长期记忆内容");
        when(eventMapper.selectById(10L)).thenReturn(event);
        when(embeddingService.embedForStorage("已脱敏长期记忆内容"))
                .thenReturn(new float[]{0.1f, 0.2f, 0.3f});
        when(embeddingMapper.upsertEmbedding(eq(1L), eq(10L), eq("test-embedding-model"), eq(3), anyString()))
                .thenReturn(1);

        listener.onEmbeddingTask(payload, ack);

        // 验证向量生成被调用，content 是脱敏后的。
        verify(embeddingService).embedForStorage("已脱敏长期记忆内容");
        // 验证 upsert 用了正确的指针字段。
        verify(embeddingMapper).upsertEmbedding(eq(1L), eq(10L), eq("test-embedding-model"), eq(3), anyString());
        // 验证标记 DONE 被调用。
        verify(outboxService).markDoneByConsumer(99L);
        // 验证成功路径 ack 被调用。
        verify(ack).acknowledge();
    }

    /**
     * 用例 2：EmbeddingService 抛异常 → 抛给 DefaultErrorHandler（不在 Listener 内吞）→ 不 ack。
     *
     * <p>这是阶段 K 的关键语义：Listener 不做重试，把异常往上抛让 Spring Kafka 的
     * DefaultErrorHandler 按 ExponentialBackOff 退避重试。如果不抛（吞掉），消息会被静默丢弃。</p>
     */
    @Test
    void onEmbeddingTaskShouldRethrowAndNotAckWhenEmbeddingFails() {
        MemoryEmbeddingTaskPayload payload = payload(99L, 10L);
        CsCustomerMemoryEventEntity event = event("已脱敏长期记忆内容");
        when(eventMapper.selectById(10L)).thenReturn(event);
        when(embeddingService.embedForStorage(anyString()))
                .thenThrow(new RuntimeException("embedding service timeout"));

        assertThatThrownBy(() -> listener.onEmbeddingTask(payload, ack))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("embedding service timeout");

        // 关键断言：异常时不调 markDoneByConsumer（避免错误标记成功）。
        verify(outboxService, never()).markDoneByConsumer(anyLong());
        // 关键断言：异常时不 ack（让 DefaultErrorHandler 控制重试和 offset）。
        verify(ack, never()).acknowledge();
    }

    /**
     * 用例 3：event 不存在 → markFailedByConsumer + ack（不重试，重投也无意义）。
     */
    @Test
    void onEmbeddingTaskShouldMarkFailedWhenEventNotFound() {
        MemoryEmbeddingTaskPayload payload = payload(99L, 10L);
        when(eventMapper.selectById(10L)).thenReturn(null);

        listener.onEmbeddingTask(payload, ack);

        // event 不存在：标记 FAILED（不抛异常，避免无意义重试）。
        verify(outboxService).markFailedByConsumer(eq(99L), anyString());
        // 不可恢复场景：ack 让 Kafka 推进 offset（不阻塞 partition）。
        verify(ack).acknowledge();
        // 不应继续生成向量。
        verify(embeddingService, never()).embedForStorage(anyString());
    }

    private MemoryEmbeddingTaskPayload payload(Long outboxId, Long eventId) {
        return new MemoryEmbeddingTaskPayload(1L, eventId, outboxId, "test-embedding-model", "TRACE-TEST");
    }

    private CsCustomerMemoryEventEntity event(String content) {
        CsCustomerMemoryEventEntity event = new CsCustomerMemoryEventEntity();
        event.setId(10L);
        event.setContent(content);
        return event;
    }
}
