package com.example.aiagent.customer.memory.messaging;

import com.example.aiagent.config.MemoryKafkaProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 长期记忆 embedding Outbox 的 Polling Publisher 调度器（阶段 K）。
 *
 * <p><b>职责</b>：用 {@code @Scheduled} 周期调用 {@link MemoryEmbeddingOutboxPublishService#publishPending}，
 * 把 outbox 表里 PENDING + kafka_published_at IS NULL 的任务投递到 Kafka。</p>
 *
 * <p><b>为什么单独抽一个类</b>：</p>
 * <ul>
 *   <li>把"调度触发"和"业务执行"分离：PublishService 不依赖 @Scheduled，可被 Controller 手动调用。</li>
 *   <li>未来要按租户/实例隔离调度（如每个租户独立 fixedDelay），改这个类即可。</li>
 *   <li>定时任务的失败处理、并发控制（@Scheduled 单线程默认串行）独立演化。</li>
 * </ul>
 *
 * <h3>关于 @EnableScheduling（项目首个先例，必须在文档里讲清楚取舍）</h3>
 *
 * <p>项目原架构刻意避免 @Scheduled（见 {@code MemoryGovernanceService} 注释：
 * "不引 @Scheduled/@EnableScheduling，避免线程池配置复杂度，多实例时人工可控"）。</p>
 *
 * <p>阶段 K 引入 @Scheduled 的理由：</p>
 * <ol>
 *   <li><b>Polling Publisher 的硬需求</b>：企业级事务性 Outbox 模式天然需要一个"周期扫描"的触发源。
 *       不用 @Scheduled 就只能靠外部调度（K8s CronJob / Airflow）周期 POST 一个接口——
 *       那是另一种企业级方案，但本项目作为单体学习项目，外部调度反而增加部署复杂度。</li>
 *   <li><b>多实例重复执行已被处理</b>：{@code markPublished} 的条件 update
 *       （WHERE kafka_published_at IS NULL）保证多实例并发时只有一个真正标记成功，
 *       其他实例的 send 是冗余但无害的（Kafka 幂等 producer + Consumer 幂等 upsert）。</li>
 *   <li><b>退路保留</b>：@Scheduled 失效时，POST /embedding-outbox/run 仍能手动触发补偿。
 *       Kafka 挂了时，原 H 阶段的 processDue 也能应急（双轨并存）。</li>
 * </ol>
 *
 * <p>未来如果觉得 @Scheduled 不可控，可以把 {@code @Scheduled} 注解去掉，
 * 改成 K8s CronJob 周期调 POST /embedding-outbox/run——本类只承担"调度入口"职责，
 * 业务逻辑全在 PublishService，迁移成本极低。</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MemoryEmbeddingOutboxPublishScheduler {

    private final MemoryEmbeddingOutboxPublishService publishService;
    private final MemoryKafkaProperties properties;

    /**
     * 周期扫描并投递 outbox 任务。
     *
     * <p><b>fixedDelayString vs fixedRateString</b>：用 fixedDelay（上次结束到下次开始的间隔），
     * 不用 fixedRate（固定频率）。原因：如果一批任务处理慢（broker 拥塞），fixedRate 会堆积，
     * fixedDelay 保证上次处理完才计下次，更安全。</p>
     *
     * <p><b>多租户处理</b>：当前只扫 tenantId=1（本地学习环境只有这一个租户）。
     * 生产应该改成"遍历所有活跃租户"，或每租户独立 Scheduler（更复杂但隔离更彻底）。
     * 本阶段保持最简，注释标记 TODO。</p>
     *
     * <p><b>异常吞噬</b>：@Scheduled 方法抛异常会被 Spring 默默吞（只打 ERROR 日志），
     * 不会中断下次调度。这里显式 try/catch + log，保证不会因单次失败让线程池出问题。</p>
     */
    @Scheduled(fixedDelayString = "${customer.memory.kafka.publisher.fixed-delay-ms:10000}",
            initialDelayString = "${customer.memory.kafka.publisher.initial-delay-ms:15000}")
    public void schedulePublishPending() {
        try {
            // TODO 阶段 L：遍历所有活跃租户，不只 tenantId=1。
            // 当前本地环境只有种子租户 1，生产化时需要从 cs_tenant 查活跃租户列表。
            Long tenantId = 1L;
            publishService.publishPending(tenantId);
        } catch (Exception e) {
            // 任何异常都不要让 @Scheduled 线程崩溃，下次周期继续。
            // 最常见异常：DB 连接抖动、Kafka broker 不可达。
            log.error("Polling Publisher 周期任务异常（下次周期会重试）", e);
        }
    }
}
