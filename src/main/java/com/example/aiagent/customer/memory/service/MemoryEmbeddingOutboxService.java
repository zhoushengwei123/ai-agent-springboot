package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.entity.CsMemoryEmbeddingOutboxEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.customer.memory.mapper.CsMemoryEmbeddingOutboxMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.service.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 长期记忆 embedding Outbox 服务（阶段 H 起；阶段 K 升级为双轨）。
 *
 * <p><b>职责</b>：把长期记忆事件的向量构建从写入主链路中剥离出来。写入侧调用
 * {@link #enqueue} 只投递任务（写 outbox 表 PENDING + kafka_published_at=NULL）；
 * 真正生成向量交给异步链路处理。</p>
 *
 * <p><b>双轨并存（阶段 K 关键设计，对齐 AGENTS.md "手写版只增不删"）</b>：</p>
 * <ul>
 *   <li><b>阶段 H 手写 worker</b>：{@link #processDue} / {@link #processOne} 系列。
 *       手动扫描表 + 手写指数退避状态机 + 手写 DONE/RETRYABLE/FAILED 推进。
 *       {@code @Deprecated} 但<b>代码保留</b>，作为"演进前态"对照基准，单测仍跑。</li>
 *   <li><b>阶段 K Kafka 链路</b>：投递由 Polling Publisher
 *       （{@code MemoryEmbeddingOutboxPublishService}）扫 {@link #findPendingUnpublished}
 *       调 {@link #markPublished}；消费由 @KafkaListener
 *       （{@code MemoryEmbeddingKafkaListener}）调 {@link #markDoneByConsumer}
 *       / {@link #markFailedByConsumer}。</li>
 * </ul>
 *
 * <p><b>为什么需要 Outbox</b>：embedding 服务属于外部依赖，可能慢、失败、限流。
 * 如果事件写入时同步生成 embedding，用户对话或业务动作会被外部依赖拖慢。
 * Outbox 让“业务事实已落库”和“向量索引稍后补齐”解耦，并提供重试、失败保留、批量补偿能力。</p>
 *
 * <p><b>事务一致性</b>（阶段 K 核心价值）：{@link #enqueue} 与 event 的 insert 必须在同一 DB 事务
 * （由 {@code CustomerAgentEventMemoryService.insertEvent} 的 @Transactional 保证）。
 * Kafka 发送从 DB 事务剥离——即使 Kafka 挂了，outbox 表的记录还在，下个周期还能投递。
 * 这就是"事务性 Outbox 模式"：DB 事务保证 outbox 落库，Polling Publisher 保证最终投递到 Kafka。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryEmbeddingOutboxService {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_RETRYABLE = "RETRYABLE";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_FAILED = "FAILED";

    private static final int DEFAULT_MAX_RETRIES = 5;
    private static final int DEFAULT_PROCESS_LIMIT = 20;
    private static final int MAX_PROCESS_LIMIT = 200;
    private static final int MAX_LIST_LIMIT = 500;
    private static final int MAX_ERROR_LENGTH = 1000;

    private final CsMemoryEmbeddingOutboxMapper outboxMapper;
    private final CsCustomerMemoryEventMapper eventMapper;
    private final CsCustomerMemoryEventEmbeddingMapper embeddingMapper;
    private final EmbeddingService embeddingService;
    private final EmbeddingModelProperties embeddingProperties;

    /**
     * Worker 批处理结果。
     *
     * @param pickedCount    本次领取任务数
     * @param doneCount      成功生成向量数
     * @param retryableCount 失败但仍可重试数
     * @param failedCount    最终失败数
     */
    public record ProcessResult(int pickedCount, int doneCount, int retryableCount, int failedCount) {
        public int affectedCount() {
            return doneCount + retryableCount + failedCount;
        }

        public Map<String, Object> toMap(Long auditId) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("pickedCount", pickedCount);
            result.put("doneCount", doneCount);
            result.put("retryableCount", retryableCount);
            result.put("failedCount", failedCount);
            result.put("auditId", auditId);
            return result;
        }
    }

    /**
     * 投递一条 embedding outbox。
     *
     * <p>调用时机：长期记忆事件 insert 成功后，且 importance 达到向量化阈值时调用。
     * 这里不直接生成 embedding，只记录“稍后需要生成”。</p>
     *
     * @param tenantId      租户 ID
     * @param memoryEventId 长期记忆事件 ID
     * @param traceId       链路追踪 ID，可为空
     * @param now           当前时间，由写入方传入，保持 event/outbox 时间基准一致
     * @return true=投递成功；false=投递失败
     */
    public boolean enqueue(Long tenantId, Long memoryEventId, String traceId, LocalDateTime now) {
        try {
            CsMemoryEmbeddingOutboxEntity outbox = new CsMemoryEmbeddingOutboxEntity();
            outbox.setTenantId(tenantId);
            outbox.setMemoryEventId(memoryEventId);
            outbox.setEmbeddingModel(embeddingProperties.model());
            outbox.setOutboxStatus(STATUS_PENDING);
            outbox.setRetryCount(0);
            outbox.setMaxRetries(DEFAULT_MAX_RETRIES);
            outbox.setNextRetryAt(now);
            outbox.setCreatedAt(now);
            outbox.setUpdatedAt(now);
            outbox.setTraceId(traceId);
            outboxMapper.insert(outbox);
            log.debug("长期记忆 embedding outbox 已投递：tenantId={}, eventId={}, outboxId={}",
                    tenantId, memoryEventId, outbox.getId());
            return true;
        } catch (RuntimeException e) {
            log.warn("长期记忆 embedding outbox 投递失败：tenantId={}, eventId={}, error={}",
                    tenantId, memoryEventId, e.getMessage());
            return false;
        }
    }

    /**
     * 处理当前到期的 embedding outbox 任务（阶段 H 手写 worker，阶段 K 起保留作双轨对照）。
     *
     * <p><b>阶段 K 状态</b>：投递与消费已由 Kafka 链路接管（Polling Publisher + @KafkaListener）。
     * 这个方法保留作为：</p>
     * <ul>
     *   <li>双轨对照基准：手动 worker vs Kafka 链路，方便对比和回归。</li>
     *   <li>Kafka 不可用时的应急补偿入口（POST /embedding-outbox/run）。</li>
     *   <li>原有单测 {@code MemoryEmbeddingOutboxServiceTest} 的回归保障。</li>
     * </ul>
     * 新代码不要调用它，请走 Kafka 链路。
     *
     * <p>第一版由治理 API 手动触发；未来可以加 @Scheduled 或外部 CronJob 调用这个方法。
     * limit 被钳制到 [1,200]，避免一次处理太多导致接口超时。</p>
     *
     * @param tenantId 租户 ID
     * @param limit    本次最多处理任务数
     * @return 批处理统计
     * @deprecated 阶段 K 起由 Kafka Polling Publisher + @KafkaListener 接管。保留作双轨对照和应急补偿。
     */
    @Deprecated
    public ProcessResult processDue(Long tenantId, int limit) {
        int effectiveLimit = clamp(limit, 1, MAX_PROCESS_LIMIT, DEFAULT_PROCESS_LIMIT);
        LocalDateTime now = LocalDateTime.now();
        List<CsMemoryEmbeddingOutboxEntity> jobs = outboxMapper.selectList(new LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity>()
                .eq(CsMemoryEmbeddingOutboxEntity::getTenantId, tenantId)
                .in(CsMemoryEmbeddingOutboxEntity::getOutboxStatus, STATUS_PENDING, STATUS_RETRYABLE)
                .le(CsMemoryEmbeddingOutboxEntity::getNextRetryAt, now)
                .orderByAsc(CsMemoryEmbeddingOutboxEntity::getNextRetryAt)
                .orderByAsc(CsMemoryEmbeddingOutboxEntity::getId)
                .last("LIMIT " + effectiveLimit));

        int done = 0;
        int retryable = 0;
        int failed = 0;
        String workerId = workerId();
        for (CsMemoryEmbeddingOutboxEntity job : jobs) {
            String finalStatus = processOne(job, workerId);
            if (STATUS_DONE.equals(finalStatus)) {
                done++;
            } else if (STATUS_RETRYABLE.equals(finalStatus)) {
                retryable++;
            } else if (STATUS_FAILED.equals(finalStatus)) {
                failed++;
            }
        }
        return new ProcessResult(jobs.size(), done, retryable, failed);
    }

    /**
     * 查询最近 outbox 任务，供治理面板和 Apifox 验收使用。
     */
    public List<Map<String, Object>> listOutbox(Long tenantId, String status, int limit) {
        LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity> wrapper = new LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity>()
                .eq(CsMemoryEmbeddingOutboxEntity::getTenantId, tenantId)
                .orderByDesc(CsMemoryEmbeddingOutboxEntity::getUpdatedAt)
                .orderByDesc(CsMemoryEmbeddingOutboxEntity::getId)
                .last("LIMIT " + clamp(limit, 1, MAX_LIST_LIMIT, DEFAULT_PROCESS_LIMIT));
        if (StringUtils.hasText(status)) {
            wrapper.eq(CsMemoryEmbeddingOutboxEntity::getOutboxStatus, status.trim().toUpperCase());
        }
        return outboxMapper.selectList(wrapper).stream()
                .map(this::toMap)
                .toList();
    }

    // ============================================================
    // 阶段 K：Kafka 投递链路专用方法（Publisher / Consumer 调用）
    // ============================================================

    /**
     * 扫描待投递到 Kafka 的 outbox 任务（Polling Publisher 用）。
     *
     * <p><b>查询条件</b>：{@code outbox_status=PENDING AND kafka_published_at IS NULL}。</p>
     *
     * <p><b>为什么不扫 RETRYABLE</b>：RETRYABLE 是阶段 H 手写 worker 的状态（nextRetryAt 退避）。
     * 阶段 K 的 Kafka 链路里，消费失败由 DefaultErrorHandler + DLT 处理，不需要 DB 层的 RETRYABLE。
     * 所以 Polling Publisher 只关心"还没投递过的 PENDING 任务"。</p>
     *
     * <p><b>多实例竞争</b>：本方法不锁记录，多个 Polling Publisher 实例可能扫到同一批。
     * 这是可接受的——{@link #markPublished} 用条件 update（WHERE kafka_published_at IS NULL）
     * 保证只有第一个 update 成功的实例算投递成功，其他实例发现已 published 会跳过。
     * 生产可升级为 SELECT ... FOR UPDATE SKIP LOCKED 进一步减少无效发送。</p>
     *
     * @param tenantId 租户 ID（多租户隔离，每租户独立扫描）
     * @param limit    单次最多扫描条数（钳制到 [1, 200]）
     * @return 待投递任务列表（已按 id 升序，保证投递顺序稳定）
     */
    public List<CsMemoryEmbeddingOutboxEntity> findPendingUnpublished(Long tenantId, int limit) {
        int effectiveLimit = clamp(limit, 1, MAX_PROCESS_LIMIT, DEFAULT_PROCESS_LIMIT);
        return outboxMapper.selectList(new LambdaQueryWrapper<CsMemoryEmbeddingOutboxEntity>()
                .eq(CsMemoryEmbeddingOutboxEntity::getTenantId, tenantId)
                .eq(CsMemoryEmbeddingOutboxEntity::getOutboxStatus, STATUS_PENDING)
                .isNull(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt)
                .orderByAsc(CsMemoryEmbeddingOutboxEntity::getId)
                .last("LIMIT " + effectiveLimit));
    }

    /**
     * 标记任务已成功投递到 Kafka（Polling Publisher 发送成功后调用）。
     *
     * <p><b>关键：用条件 update 实现乐观锁</b>。
     * WHERE id=? AND kafka_published_at IS NULL —— 只有第一个执行的实例会真正 update（affectedRows=1），
     * 其他并发实例 affectedRows=0，会被识别为"已被别人投递"跳过。
     * 这样避免多实例重复发送同一条消息到 Kafka。</p>
     *
     * <p>注意：这里不更新 outbox_status——outbox_status 表示 embedding 构建状态，
     * 由 Consumer 推进；kafka_published_at 表示投递状态，由 Publisher 推进。两者正交。</p>
     *
     * @param outboxId outbox 任务 ID
     * @return true=本次成功标记（affectedRows=1）；false=已被其他实例标记（affectedRows=0）
     */
    public boolean markPublished(Long outboxId) {
        LocalDateTime now = LocalDateTime.now();
        int affected = outboxMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CsMemoryEmbeddingOutboxEntity>()
                        .eq(CsMemoryEmbeddingOutboxEntity::getId, outboxId)
                        .isNull(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt)
                        .set(CsMemoryEmbeddingOutboxEntity::getKafkaPublishedAt, now)
                        .set(CsMemoryEmbeddingOutboxEntity::getUpdatedAt, now));
        return affected > 0;
    }

    /**
     * 标记任务由 Consumer 成功处理（@KafkaListener 向量生成成功后调用）。
     *
     * <p><b>语义</b>：outbox_status → DONE；processed_at 写入；
     * retry_count / last_error 不动（保留历史失败痕迹，便于审计）。</p>
     *
     * <p>同时把关联 event.embedding_status 推进到 DONE，
     * 让治理面板查客户记忆时直接看到"向量已生成"。</p>
     *
     * @param outboxId outbox 任务 ID
     */
    public void markDoneByConsumer(Long outboxId) {
        CsMemoryEmbeddingOutboxEntity job = outboxMapper.selectById(outboxId);
        if (job == null) {
            log.warn("Consumer 标记 DONE 失败：outbox 不存在 outboxId={}", outboxId);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        job.setOutboxStatus(STATUS_DONE);
        job.setProcessedAt(now);
        job.setUpdatedAt(now);
        outboxMapper.updateById(job);

        // 同步推进 event.embedding_status（业务视角索引状态快照）。
        updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_DONE);
        log.debug("Consumer 处理成功：outboxId={}, eventId={}", outboxId, job.getMemoryEventId());
    }

    /**
     * 标记任务由 Consumer 最终失败（消息进入 DLT 后调用）。
     *
     * <p><b>语义</b>：outbox_status → FAILED；processed_at 写入；last_error 保留 Consumer 抛的异常信息。
     * event.embedding_status 也推进到 FAILED，治理面板能看到。</p>
     *
     * <p><b>与阶段 H 手写 worker 的区别</b>：阶段 H 在 DB 层手写 retry_count + nextRetryAt 退避；
     * 阶段 K 这些都在 Kafka 消费层（DefaultErrorHandler 的 ExponentialBackOff），
     * 走到本方法时已经耗尽重试，直接 FAILED，不再退避。</p>
     *
     * @param outboxId outbox 任务 ID
     * @param error    Consumer 抛的异常信息（截断到 MAX_ERROR_LENGTH）
     */
    public void markFailedByConsumer(Long outboxId, String error) {
        CsMemoryEmbeddingOutboxEntity job = outboxMapper.selectById(outboxId);
        if (job == null) {
            log.warn("Consumer 标记 FAILED 失败：outbox 不存在 outboxId={}", outboxId);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        String truncated = truncate(error == null ? "unknown consumer error" : error, MAX_ERROR_LENGTH);
        job.setOutboxStatus(STATUS_FAILED);
        job.setLastError(truncated);
        job.setProcessedAt(now);
        job.setUpdatedAt(now);
        outboxMapper.updateById(job);

        updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_FAILED);
        log.warn("Consumer 最终失败（已进 DLT）：outboxId={}, eventId={}, error={}",
                outboxId, job.getMemoryEventId(), truncated);
    }

    /**
     * 重置 FAILED 任务为可重投状态（治理补偿入口 POST /embedding-outbox/dlt/replay 用）。
     *
     * <p><b>语义</b>：把 outbox_status 从 FAILED 改回 PENDING，清空 kafka_published_at 和 processed_at，
     * 让 Polling Publisher 下个周期重新投递到主 topic。</p>
     *
     * <p><b>为什么不直接消费 DLT topic</b>：消费 DLT 需要额外的 Consumer 配置 + offset 管理，
     * 复杂度高且和主消费链路耦合。本方案的 trade-off：
     * Kafka DLT topic 里的消息成为"只读审计副本"（kafka-ui 可查），真正的重投走 DB 状态重置。
     * 这样 DLT 的核心价值（"消息不丢，可查可审计"）保留了，重投实现又极简。</p>
     *
     * <p><b>注意</b>：调用前应确认失败原因已修复（如 embedding 服务已恢复），
     * 否则重投后还会再次进 DLT。</p>
     *
     * @param outboxId 要重投的 outbox 任务 ID
     * @return true=重置成功；false=任务不存在或不是 FAILED 状态
     */
    public boolean resetForReplay(Long outboxId) {
        CsMemoryEmbeddingOutboxEntity job = outboxMapper.selectById(outboxId);
        if (job == null) {
            log.warn("DLT replay 失败：outbox 不存在 outboxId={}", outboxId);
            return false;
        }
        if (!STATUS_FAILED.equals(job.getOutboxStatus())) {
            log.warn("DLT replay 失败：outbox 不是 FAILED 状态 outboxId={}, status={}",
                    outboxId, job.getOutboxStatus());
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        job.setOutboxStatus(STATUS_PENDING);
        job.setKafkaPublishedAt(null);
        job.setProcessedAt(null);
        job.setRetryCount(0);
        job.setUpdatedAt(now);
        outboxMapper.updateById(job);

        // event 状态也回到 PENDING，让治理面板看到"正在重投"。
        updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_PENDING);
        log.info("DLT replay 重置完成：outboxId={}, eventId={}（Polling Publisher 下个周期会重新投递）",
                outboxId, job.getMemoryEventId());
        return true;
    }

    /**
     * 处理单条任务。
     */
    private String processOne(CsMemoryEmbeddingOutboxEntity job, String workerId) {
        LocalDateTime now = LocalDateTime.now();
        markProcessing(job, workerId, now);
        try {
            CsCustomerMemoryEventEntity event = eventMapper.selectById(job.getMemoryEventId());
            if (event == null) {
                return markFailure(job, "memory event not found: " + job.getMemoryEventId(), now);
            }

            // 第 1 步：用事件表中的 content 生成向量。
            // content 已经在阶段 G 做过 PII 脱敏，因此这里不会把高敏明文写入向量索引。
            float[] vector = embeddingService.embedForStorage(event.getContent());
            String encoded = HalfvecCodec.encode(vector);

            // 第 2 步：写入最终向量表。upsert 保证重试安全，不会生成重复 embedding 行。
            embeddingMapper.upsertEmbedding(
                    job.getTenantId(),
                    job.getMemoryEventId(),
                    job.getEmbeddingModel(),
                    vector.length,
                    encoded);

            // 第 3 步：事件状态和 outbox 状态一起推进到 DONE。
            event.setEmbeddingStatus(STATUS_DONE);
            event.setUpdatedAt(LocalDateTime.now());
            eventMapper.updateById(event);
            markDone(job);
            return STATUS_DONE;
        } catch (RuntimeException e) {
            return markFailure(job, e.getMessage(), LocalDateTime.now());
        }
    }

    /**
     * 标记任务处理中。
     */
    private void markProcessing(CsMemoryEmbeddingOutboxEntity job, String workerId, LocalDateTime now) {
        job.setOutboxStatus(STATUS_PROCESSING);
        job.setLockedAt(now);
        job.setLockedBy(workerId);
        job.setUpdatedAt(now);
        outboxMapper.updateById(job);
    }

    /**
     * 标记任务成功。
     */
    private void markDone(CsMemoryEmbeddingOutboxEntity job) {
        LocalDateTime now = LocalDateTime.now();
        job.setOutboxStatus(STATUS_DONE);
        job.setLastError(null);
        job.setProcessedAt(now);
        job.setUpdatedAt(now);
        outboxMapper.updateById(job);
        log.debug("长期记忆 embedding outbox 处理成功：outboxId={}, eventId={}", job.getId(), job.getMemoryEventId());
    }

    /**
     * 标记失败并计算是否继续重试。
     */
    private String markFailure(CsMemoryEmbeddingOutboxEntity job, String rawError, LocalDateTime now) {
        int retryCount = safeInt(job.getRetryCount()) + 1;
        int maxRetries = Math.max(1, safeInt(job.getMaxRetries()));
        String error = truncate(rawError == null ? "unknown embedding error" : rawError, MAX_ERROR_LENGTH);
        job.setRetryCount(retryCount);
        job.setLastError(error);
        job.setUpdatedAt(now);

        boolean exhausted = retryCount >= maxRetries;
        if (exhausted) {
            job.setOutboxStatus(STATUS_FAILED);
            job.setProcessedAt(now);
            updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_FAILED);
            outboxMapper.updateById(job);
            log.warn("长期记忆 embedding outbox 最终失败：outboxId={}, eventId={}, retryCount={}, error={}",
                    job.getId(), job.getMemoryEventId(), retryCount, error);
            return STATUS_FAILED;
        }

        job.setOutboxStatus(STATUS_RETRYABLE);
        job.setNextRetryAt(now.plusMinutes(backoffMinutes(retryCount)));
        outboxMapper.updateById(job);
        updateEventEmbeddingStatus(job.getMemoryEventId(), STATUS_RETRYABLE);
        log.warn("长期记忆 embedding outbox 处理失败，等待重试：outboxId={}, eventId={}, retryCount={}, error={}",
                job.getId(), job.getMemoryEventId(), retryCount, error);
        return STATUS_RETRYABLE;
    }

    /**
     * 同步更新事件表的 embedding_status。
     */
    private void updateEventEmbeddingStatus(Long memoryEventId, String status) {
        CsCustomerMemoryEventEntity event = eventMapper.selectById(memoryEventId);
        if (event == null) {
            return;
        }
        event.setEmbeddingStatus(status);
        event.setUpdatedAt(LocalDateTime.now());
        eventMapper.updateById(event);
    }

    private Map<String, Object> toMap(CsMemoryEmbeddingOutboxEntity outbox) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", outbox.getId());
        item.put("tenantId", outbox.getTenantId());
        item.put("memoryEventId", outbox.getMemoryEventId());
        item.put("embeddingModel", outbox.getEmbeddingModel());
        item.put("outboxStatus", outbox.getOutboxStatus());
        item.put("retryCount", outbox.getRetryCount());
        item.put("maxRetries", outbox.getMaxRetries());
        item.put("nextRetryAt", outbox.getNextRetryAt());
        item.put("lockedAt", outbox.getLockedAt());
        item.put("lockedBy", outbox.getLockedBy());
        item.put("lastError", outbox.getLastError());
        item.put("processedAt", outbox.getProcessedAt());
        item.put("kafkaPublishedAt", outbox.getKafkaPublishedAt());   // 阶段 K 新增：投递状态
        item.put("createdAt", outbox.getCreatedAt());
        item.put("updatedAt", outbox.getUpdatedAt());
        item.put("traceId", outbox.getTraceId());
        return item;
    }

    private int clamp(int value, int min, int max, int defaultValue) {
        int actual = value <= 0 ? defaultValue : value;
        return Math.max(min, Math.min(actual, max));
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private long backoffMinutes(int retryCount) {
        return Math.min(60, 1L << Math.min(retryCount - 1, 6));
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private String workerId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-manual";
        } catch (Exception e) {
            return "memory-embedding-worker-manual";
        }
    }
}
