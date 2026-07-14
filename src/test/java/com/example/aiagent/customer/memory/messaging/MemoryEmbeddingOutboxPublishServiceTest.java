package com.example.aiagent.customer.memory.messaging;

import com.example.aiagent.config.MemoryKafkaProperties;
import com.example.aiagent.customer.memory.entity.CsMemoryEmbeddingOutboxEntity;
import com.example.aiagent.customer.memory.messaging.dto.MemoryEmbeddingTaskPayload;
import com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Polling Publisher 单测（阶段 K）。
 *
 * <p>风格对齐 {@code MemoryEmbeddingOutboxServiceTest}：纯 Mockito，手工 mock，无 @SpringBootTest。
 * 不依赖真实 Kafka broker——只验证"扫表 → 发送 → 标记"的状态机逻辑。</p>
 */
class MemoryEmbeddingOutboxPublishServiceTest {

    private MemoryEmbeddingOutboxService outboxService;
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
    private MemoryKafkaProperties properties;
    private MemoryEmbeddingOutboxPublishService publishService;

    @BeforeEach
    void setUp() {
        outboxService = mock(MemoryEmbeddingOutboxService.class);
        // MemoryKafkaProperties 从 record 改成 class 后，用 setter 注入测试值。
        // 风格对齐 MemoryScoreCalculatorTest 里构造 Properties 的方式。
        properties = new MemoryKafkaProperties();
        properties.setTopic("cs-memory-embedding");
        properties.setDltTopic("cs-memory-embedding-dlt");
        properties.setPartitions(1);
        properties.setReplicas(1);
        properties.getPublisher().setBatchSize(50);
        publishService = new MemoryEmbeddingOutboxPublishService(outboxService, properties, kafkaTemplate);
    }

    /**
     * 用例 1：扫到 PENDING 任务 → kafkaTemplate.send 成功 ack → 调 markPublished → published=1。
     */
    @Test
    void publishPendingShouldSendKafkaAndMarkPublishedOnSuccess() {
        CsMemoryEmbeddingOutboxEntity job = pendingJob(99L, 10L);
        when(outboxService.findPendingUnpublished(eq(1L), anyInt())).thenReturn(List.of(job));
        // mock send 返回已完成的 future（模拟 broker 立即 ack）。
        when(kafkaTemplate.send(eq("cs-memory-embedding"), eq("1"), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        when(outboxService.markPublished(99L)).thenReturn(true);

        MemoryEmbeddingOutboxPublishService.PublishResult result = publishService.publishPending(1L);

        assertThat(result.scanned()).isEqualTo(1);
        assertThat(result.published()).isEqualTo(1);
        assertThat(result.failed()).isZero();

        // 验证发送的 payload 携带正确的指针字段（不携带 content）。
        ArgumentCaptor<MemoryEmbeddingTaskPayload> captor = ArgumentCaptor.forClass(MemoryEmbeddingTaskPayload.class);
        verify(kafkaTemplate).send(eq("cs-memory-embedding"), eq("1"), captor.capture());
        MemoryEmbeddingTaskPayload sent = captor.getValue();
        assertThat(sent.tenantId()).isEqualTo(1L);
        assertThat(sent.memoryEventId()).isEqualTo(10L);
        assertThat(sent.outboxId()).isEqualTo(99L);
        assertThat(sent.embeddingModel()).isEqualTo("test-embedding-model");
        // 确认 ack 成功后调了 markPublished。
        verify(outboxService).markPublished(99L);
    }

    /**
     * 用例 2：kafkaTemplate.send 抛异常 → 不调 markPublished → failed=1（待下个周期重投）。
     */
    @Test
    void publishPendingShouldNotMarkPublishedWhenSendThrows() {
        CsMemoryEmbeddingOutboxEntity job = pendingJob(99L, 10L);
        when(outboxService.findPendingUnpublished(eq(1L), anyInt())).thenReturn(List.of(job));
        // mock send 抛异常（broker 不可达）。
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker unreachable")));

        MemoryEmbeddingOutboxPublishService.PublishResult result = publishService.publishPending(1L);

        assertThat(result.scanned()).isEqualTo(1);
        assertThat(result.published()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        // 关键断言：失败时绝不调 markPublished，让 kafka_published_at 保持 NULL。
        verify(outboxService, never()).markPublished(anyLong());
    }

    /**
     * 用例 3：扫不到任何 pending 任务 → published=0, failed=0（空跑正常）。
     */
    @Test
    void publishPendingShouldReturnZeroWhenNoPending() {
        when(outboxService.findPendingUnpublished(eq(1L), anyInt())).thenReturn(List.of());

        MemoryEmbeddingOutboxPublishService.PublishResult result = publishService.publishPending(1L);

        assertThat(result.scanned()).isZero();
        assertThat(result.published()).isZero();
        assertThat(result.failed()).isZero();
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    private CsMemoryEmbeddingOutboxEntity pendingJob(Long outboxId, Long eventId) {
        CsMemoryEmbeddingOutboxEntity job = new CsMemoryEmbeddingOutboxEntity();
        job.setId(outboxId);
        job.setTenantId(1L);
        job.setMemoryEventId(eventId);
        job.setEmbeddingModel("test-embedding-model");
        job.setOutboxStatus(MemoryEmbeddingOutboxService.STATUS_PENDING);
        job.setKafkaPublishedAt(null);
        job.setTraceId("TRACE-TEST");
        return job;
    }

    /** Mockito 的 anyInt() 静态导入快捷方式。 */
    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }
}
