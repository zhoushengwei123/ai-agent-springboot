package com.example.aiagent.customer.memory.service;

import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.entity.CsMemoryEmbeddingOutboxEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.customer.memory.mapper.CsMemoryEmbeddingOutboxMapper;
import com.example.aiagent.service.EmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MemoryEmbeddingOutboxServiceTest {

    private CsMemoryEmbeddingOutboxMapper outboxMapper;
    private CsCustomerMemoryEventMapper eventMapper;
    private CsCustomerMemoryEventEmbeddingMapper embeddingMapper;
    private EmbeddingService embeddingService;
    private MemoryEmbeddingOutboxService service;

    @BeforeEach
    void setUp() {
        outboxMapper = mock(CsMemoryEmbeddingOutboxMapper.class);
        eventMapper = mock(CsCustomerMemoryEventMapper.class);
        embeddingMapper = mock(CsCustomerMemoryEventEmbeddingMapper.class);
        embeddingService = mock(EmbeddingService.class);
        EmbeddingModelProperties properties = new EmbeddingModelProperties(
                "local",
                "http://127.0.0.1:8080/v1",
                "test-embedding-model",
                0,
                3
        );
        service = new MemoryEmbeddingOutboxService(outboxMapper, eventMapper, embeddingMapper, embeddingService, properties);
    }

    @Test
    void processDueShouldGenerateEmbeddingAndMarkDone() {
        CsMemoryEmbeddingOutboxEntity job = pendingJob(0, 5);
        CsCustomerMemoryEventEntity event = event();
        when(outboxMapper.selectList(any())).thenReturn(List.of(job));
        when(eventMapper.selectById(10L)).thenReturn(event);
        when(embeddingService.embedForStorage("已脱敏长期记忆内容")).thenReturn(new float[]{0.1f, 0.2f, 0.3f});
        when(embeddingMapper.upsertEmbedding(eq(1L), eq(10L), eq("test-embedding-model"), eq(3), anyString()))
                .thenReturn(1);

        MemoryEmbeddingOutboxService.ProcessResult result = service.processDue(1L, 20);

        assertThat(result.pickedCount()).isEqualTo(1);
        assertThat(result.doneCount()).isEqualTo(1);
        assertThat(result.retryableCount()).isZero();
        assertThat(result.failedCount()).isZero();
        assertThat(job.getOutboxStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_DONE);
        assertThat(job.getLastError()).isNull();
        assertThat(job.getProcessedAt()).isNotNull();
        assertThat(event.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_DONE);
        verify(embeddingMapper).upsertEmbedding(eq(1L), eq(10L), eq("test-embedding-model"), eq(3), anyString());
    }

    @Test
    void processDueShouldMarkRetryableWhenEmbeddingFailsBeforeMaxRetries() {
        CsMemoryEmbeddingOutboxEntity job = pendingJob(0, 2);
        CsCustomerMemoryEventEntity event = event();
        when(outboxMapper.selectList(any())).thenReturn(List.of(job));
        when(eventMapper.selectById(10L)).thenReturn(event);
        when(embeddingService.embedForStorage("已脱敏长期记忆内容")).thenThrow(new RuntimeException("embedding service timeout"));

        MemoryEmbeddingOutboxService.ProcessResult result = service.processDue(1L, 20);

        assertThat(result.pickedCount()).isEqualTo(1);
        assertThat(result.doneCount()).isZero();
        assertThat(result.retryableCount()).isEqualTo(1);
        assertThat(result.failedCount()).isZero();
        assertThat(job.getOutboxStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_RETRYABLE);
        assertThat(job.getRetryCount()).isEqualTo(1);
        assertThat(job.getLastError()).contains("embedding service timeout");
        assertThat(job.getNextRetryAt()).isAfter(LocalDateTime.now().minusSeconds(1));
        assertThat(event.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_RETRYABLE);
    }

    @Test
    void processDueShouldMarkFailedWhenMaxRetriesExhausted() {
        CsMemoryEmbeddingOutboxEntity job = pendingJob(1, 2);
        CsCustomerMemoryEventEntity event = event();
        when(outboxMapper.selectList(any())).thenReturn(List.of(job));
        when(eventMapper.selectById(10L)).thenReturn(event);
        when(embeddingService.embedForStorage("已脱敏长期记忆内容")).thenThrow(new RuntimeException("embedding service timeout"));

        MemoryEmbeddingOutboxService.ProcessResult result = service.processDue(1L, 20);

        assertThat(result.pickedCount()).isEqualTo(1);
        assertThat(result.doneCount()).isZero();
        assertThat(result.retryableCount()).isZero();
        assertThat(result.failedCount()).isEqualTo(1);
        assertThat(job.getOutboxStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_FAILED);
        assertThat(job.getRetryCount()).isEqualTo(2);
        assertThat(job.getProcessedAt()).isNotNull();
        assertThat(event.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingOutboxService.STATUS_FAILED);
    }

    private CsMemoryEmbeddingOutboxEntity pendingJob(int retryCount, int maxRetries) {
        CsMemoryEmbeddingOutboxEntity job = new CsMemoryEmbeddingOutboxEntity();
        job.setId(99L);
        job.setTenantId(1L);
        job.setMemoryEventId(10L);
        job.setEmbeddingModel("test-embedding-model");
        job.setOutboxStatus(MemoryEmbeddingOutboxService.STATUS_PENDING);
        job.setRetryCount(retryCount);
        job.setMaxRetries(maxRetries);
        job.setNextRetryAt(LocalDateTime.now().minusMinutes(1));
        job.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        job.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        return job;
    }

    private CsCustomerMemoryEventEntity event() {
        CsCustomerMemoryEventEntity event = new CsCustomerMemoryEventEntity();
        event.setId(10L);
        event.setTenantId(1L);
        event.setCustomerId(20L);
        event.setEventType("RETURN_ELIGIBILITY_CHECKED");
        event.setContent("已脱敏长期记忆内容");
        event.setImportance(new BigDecimal("0.4000"));
        event.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        event.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        return event;
    }
}
