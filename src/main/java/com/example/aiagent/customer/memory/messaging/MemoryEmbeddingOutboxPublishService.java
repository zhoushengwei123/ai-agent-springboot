package com.example.aiagent.customer.memory.messaging;

import com.example.aiagent.config.MemoryKafkaProperties;
import com.example.aiagent.customer.memory.entity.CsMemoryEmbeddingOutboxEntity;
import com.example.aiagent.customer.memory.messaging.dto.MemoryEmbeddingTaskPayload;
import com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 长期记忆 embedding 任务的 Polling Publisher（阶段 K 核心）。
 *
 * <p><b>职责</b>：周期性扫描 outbox 表里"未投递"的 PENDING 任务，发到 Kafka topic，
 * 发送成功后用条件 update 标记 {@code kafka_published_at}。</p>
 *
 * <p><b>为什么需要 Polling Publisher 而不是 insertEvent 时直接 kafkaTemplate.send</b>：</p>
 * <ul>
 *   <li>{@code kafkaTemplate.send} 不在 DB 事务内（Kafka 不是 XA 资源），
 *       会有"DB 事务提交了但消息没发出去"的一致性窗口。</li>
 *   <li>Polling Publisher 模式：业务事务只写 outbox 表，发送异步进行。
 *       即使发送时 broker 挂了、应用崩了，outbox 记录还在 DB，下个周期还会重投。</li>
 *   <li>这是"事务性 Outbox 模式"的标准实现（参考 microservices.io/outbox）。</li>
 * </ul>
 *
 * <p><b>多实例竞争处理</b>：本服务不锁记录，多实例可能扫到同一批任务。
 * 靠 {@link MemoryEmbeddingOutboxService#markPublished} 的条件 update
 * （WHERE kafka_published_at IS NULL）保证只有第一个实例真正标记成功，
 * 其他实例的 send 是冗余的但不影响正确性——Kafka producer 是幂等的（enable.idempotence=true），
 * Consumer 侧 upsertEmbedding 也是幂等的（ON CONFLICT DO UPDATE）。</p>
 *
 * <p><b>发送语义</b>：用 {@code .get(30s)} 同步等待 broker ack。
 * 原因：Polling Publisher 的关键价值就是"可靠性"，如果异步 fire-and-forget，
 * broker 没收到也不会重投，就失去 Polling Publisher 的意义了。
 * 30s 是单条消息 ack 的合理上限（delivery.timeout.ms 也是 2 分钟，这里更激进）。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryEmbeddingOutboxPublishService {

    private final MemoryEmbeddingOutboxService outboxService;
    private final MemoryKafkaProperties properties;

    /**
     * KafkaTemplate：注入 MemoryKafkaConfig 显式定义的（带 idempotence + acks=all）。
     * 用 @Qualifier 避免和 Spring Boot 自动装配的默认 KafkaTemplate 冲突。
     */
    @Qualifier("memoryEmbeddingKafkaTemplate")
    private final KafkaTemplate<String, Object> kafkaTemplate;

    /** 同步等待 broker ack 的超时（秒）。超时则视为发送失败，下个周期重投。 */
    private static final long SEND_TIMEOUT_SECONDS = 30;

    /**
     * 扫描并投递一批 pending 任务。
     *
     * <p>由 {@link MemoryEmbeddingOutboxPublishScheduler} 的 @Scheduled 周期调用，
     * 也由 POST /embedding-outbox/run 手动补偿入口调用。</p>
     *
     * @param tenantId 租户 ID（多租户隔离）
     * @return 投递统计 {scanned, published, failed}
     */
    public PublishResult publishPending(Long tenantId) {
        int batchSize = properties.getPublisher().getBatchSize();
        List<CsMemoryEmbeddingOutboxEntity> pending =
                outboxService.findPendingUnpublished(tenantId, batchSize);

        int published = 0;
        int failed = 0;
        for (CsMemoryEmbeddingOutboxEntity job : pending) {
            boolean ok = publishOne(job);
            if (ok) {
                published++;
            } else {
                failed++;
            }
        }
        log.info("Polling Publisher 投递：tenantId={}, scanned={}, published={}, failed={}",
                tenantId, pending.size(), published, failed);
        return new PublishResult(pending.size(), published, failed);
    }

    /**
     * 投递单条任务到 Kafka。
     *
     * <p><b>三步走</b>：</p>
     * <ol>
     *   <li>构造 payload record（不携带 content，只携带指针）。</li>
     *   <li>{@code kafkaTemplate.send} + {@code .get(30s)} 同步等待 ack。
     *       失败（超时/异常）则直接返回 false，<b>不</b>调用 markPublished——
     *       下个周期还会扫到这条（kafka_published_at 仍为 NULL）。</li>
     *   <li>ack 成功后调 markPublished（条件 update），返回 true。</li>
     * </ol>
     *
     * <p><b>partition key</b>：用 tenantId.toString()。同一租户的消息进同一 partition，
     * 保证该租户内 embedding 任务按投递顺序消费（虽不严格需要，但便于排查）。</p>
     *
     * @return true=已成功投递并标记；false=发送失败（待下个周期重投）
     */
    private boolean publishOne(CsMemoryEmbeddingOutboxEntity job) {
        MemoryEmbeddingTaskPayload payload = new MemoryEmbeddingTaskPayload(
                job.getTenantId(),
                job.getMemoryEventId(),
                job.getId(),
                job.getEmbeddingModel(),
                job.getTraceId());

        try {
            // 第 1 步：发送。key=tenantId（保证同租户同 partition），value=payload record。
            CompletableFuture<SendResult<String, Object>> future = kafkaTemplate.send(
                    properties.getTopic(),
                    job.getTenantId().toString(),
                    payload);
            // 第 2 步：同步等待 ack。超时或失败抛异常 → 进 catch。
            future.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            // 第 3 步：ack 成功，标记已投递（条件 update，多实例下保证幂等标记）。
            boolean marked = outboxService.markPublished(job.getId());
            if (!marked) {
                // 罕见情况：本实例发送成功，但另一个实例已经标记了（多实例并发）。
                // 不算失败——消息已经被/将被消费，只是不是本实例标记的。
                log.debug("Polling Publisher 发送成功但已被其他实例标记：outboxId={}", job.getId());
            }
            return true;
        } catch (Exception e) {
            // 发送失败：不调 markPublished，让 outbox.kafka_published_at 保持 NULL，
            // 下个周期 @Scheduled 还会扫到它重投。
            // KafkaTemplate 自身有 retry（见 MemoryKafkaConfig 的 delivery.timeout.ms=120s），
            // 走到这里说明已经重试到超时，属于真失败（broker 持续不可用）。
            log.warn("Polling Publisher 投递失败（将在下个周期重投）：outboxId={}, eventId={}, error={}",
                    job.getId(), job.getMemoryEventId(), e.getMessage());
            return false;
        }
    }

    /**
     * 投递统计。
     *
     * @param scanned   本次扫描条数
     * @param published 成功投递条数
     * @param failed    失败条数（含"发送超时"和"send 抛异常"）
     */
    public record PublishResult(int scanned, int published, int failed) {
        public Map<String, Object> toMap(Long auditId) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("scannedCount", scanned);
            result.put("publishedCount", published);
            result.put("failedCount", failed);
            result.put("auditId", auditId);
            return result;
        }
    }
}
