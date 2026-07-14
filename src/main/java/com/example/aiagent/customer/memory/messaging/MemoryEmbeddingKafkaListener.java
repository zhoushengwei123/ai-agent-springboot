package com.example.aiagent.customer.memory.messaging;

import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.customer.memory.messaging.dto.MemoryEmbeddingTaskPayload;
import com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.service.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * 长期记忆 embedding 任务的 Kafka 消费者（阶段 K 核心）。
 *
 * <p><b>职责</b>：消费 {@code cs-memory-embedding} topic 的消息，按消息里的 memoryEventId
 * 回查事件内容，生成向量并 upsert 到向量表，最后推进 outbox/event 状态。</p>
 *
 * <p><b>业务逻辑来源</b>：从阶段 H 的 {@code MemoryEmbeddingOutboxService.processOne} 迁移，
 * 核心 4 步（load event → embed → upsert → 推进状态）完全相同。
 * 区别只在"重试和失败处理"——阶段 H 是 DB 层手写 retryCount + nextRetryAt，
 * 阶段 K 是 Kafka 层的 DefaultErrorHandler + ExponentialBackOffWithMaxRetries + DLT。</p>
 *
 * <h3>失败处理语义（重点理解）</h3>
 *
 * <ol>
 *   <li><b>Listener 抛异常</b>：DefaultErrorHandler 拦截，按 ExponentialBackOff 退避重试
 *       （1/2/4/8/16 分钟，最多 5 次重试 = 阶段 H 的 maxRetries=5）。</li>
 *   <li><b>重试耗尽</b>：DefaultErrorHandler 调 DeadLetterPublishingRecoverer 把消息发到 DLT topic
 *       （cs-memory-embedding-dlt），然后 commit offset（避免毒丸阻塞 partition）。</li>
 *   <li><b>DLT 消息处理</b>：本类不消费 DLT（避免和重试逻辑耦合）。
 *       DLT 消息等运维通过 POST /embedding-outbox/dlt/replay 手动重投。</li>
 *   <li><b>不可恢复异常</b>（如 event 不存在）：本类直接 markFailedByConsumer + ack，
 *       不抛异常（不让它进 DLT，因为重投也无意义）。</li>
 * </ol>
 *
 * <h3>ack 语义</h3>
 *
 * <p>用 {@link Acknowledgment#acknowledge()} 手动 ack。
 * 配合 MemoryKafkaConfig 的 ack-mode=MANUAL_IMMEDIATE：
 * 处理成功（或不可恢复失败）才 ack，处理抛异常时 DefaultErrorHandler 控制 ack（重试时不 ack，耗尽后才 ack）。</p>
 *
 * <p><b>幂等性</b>：即使消息被重复消费（Kafka at-least-once），{@code upsertEmbedding}
 * 用 ON CONFLICT DO UPDATE 保证不产生重复向量；{@code markDoneByConsumer} 是状态机推进，
 * 重复调用结果一致。所以不需要额外的"已处理"标记表。</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MemoryEmbeddingKafkaListener {

    private final CsCustomerMemoryEventMapper eventMapper;
    private final CsCustomerMemoryEventEmbeddingMapper embeddingMapper;
    private final EmbeddingService embeddingService;
    private final MemoryEmbeddingOutboxService outboxService;

    /**
     * 消费 embedding 任务消息。
     *
     * <p>{@code containerFactory} 必须指向 {@link com.example.aiagent.config.MemoryKafkaConfig}
     * 定义的 {@code memoryEmbeddingKafkaListenerContainerFactory}（挂了 DefaultErrorHandler + DLT）。
     * 不指定会走 Spring Boot 自动装配的默认 factory（没有错误处理）。</p>
     *
     * @param payload Kafka 消息体（含 tenantId/memoryEventId/outboxId/embeddingModel/traceId）
     * @param ack     手动 ack 句柄
     */
    @KafkaListener(
            topics = "${customer.memory.kafka.topic}",
            groupId = "cs-memory-embedding-worker",
            containerFactory = "memoryEmbeddingKafkaListenerContainerFactory")
    public void onEmbeddingTask(MemoryEmbeddingTaskPayload payload, Acknowledgment ack) {
        log.debug("Consumer 收到 embedding 任务：outboxId={}, eventId={}, traceId={}",
                payload.outboxId(), payload.memoryEventId(), payload.traceId());
        try {
            processEmbedding(payload);
            // 处理成功：ack 让 Kafka 推进 offset。
            ack.acknowledge();
        } catch (RuntimeException e) {
            // 处理失败：抛异常给 DefaultErrorHandler（它会按退避策略重试，耗尽后发 DLT）。
            // 这里不 ack——DefaultErrorHandler 决定何时 ack（重试中不 ack，耗尽后才 ack）。
            log.warn("Consumer 处理失败（交给 DefaultErrorHandler 重试）：outboxId={}, eventId={}, error={}",
                    payload.outboxId(), payload.memoryEventId(), e.getMessage());
            throw e;
        }
    }

    /**
     * 真正的业务处理（从 processOne 迁移）。
     *
     * <p>四步走：</p>
     * <ol>
     *   <li>load event.content（PII 已在阶段 G 脱敏，向量索引不含高敏明文）。</li>
     *   <li>{@code embedForStorage} 生成向量（5120→4000 截断在 EmbeddingService 内部）。</li>
     *   <li>{@code upsertEmbedding} 幂等写入向量表（ON CONFLICT DO UPDATE）。</li>
     *   <li>推进 outbox/event 状态到 DONE。</li>
     * </ol>
     *
     * <p><b>event 不存在的处理</b>：直接 markFailedByConsumer + 返回，不抛异常。
     * 因为这是不可恢复的（事件被删了，重投也没用），让它进重试循环没意义。</p>
     */
    private void processEmbedding(MemoryEmbeddingTaskPayload payload) {
        // 第 1 步：load 事件。
        CsCustomerMemoryEventEntity event = eventMapper.selectById(payload.memoryEventId());
        if (event == null) {
            // 事件不存在（可能被 GDPR 删除请求清掉）：标 FAILED 不重试。
            // 如果抛异常让 DefaultErrorHandler 重试，重试再多次也是同样结果，浪费资源。
            outboxService.markFailedByConsumer(payload.outboxId(),
                    "memory event not found: " + payload.memoryEventId());
            return;
        }

        // 第 2 步：生成向量。
        // 注意：content 已在阶段 G 经 MemoryPiiSanitizer 脱敏，向量索引不含高敏明文。
        float[] vector = embeddingService.embedForStorage(event.getContent());
        String encoded = HalfvecCodec.encode(vector);

        // 第 3 步：幂等 upsert 向量表。
        // 重试或重复消费时，ON CONFLICT DO UPDATE 保证不产生重复向量行。
        embeddingMapper.upsertEmbedding(
                payload.tenantId(),
                payload.memoryEventId(),
                payload.embeddingModel(),
                vector.length,
                encoded);

        // 第 4 步：推进 outbox/event 状态到 DONE。
        outboxService.markDoneByConsumer(payload.outboxId());
    }
}
