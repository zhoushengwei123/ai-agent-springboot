package com.example.aiagent.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客服长期记忆 Kafka 投递链路配置（阶段 K）。
 *
 * <p><b>职责</b>：把 application.yml 里 {@code customer.memory.kafka.*} 这一组业务自定义参数
 * 绑定成强类型对象，给 {@link MemoryKafkaConfig}（Bean 定义）、
 * Polling Publisher、@KafkaListener 复用。</p>
 *
 * <p><b>和 {@code spring.kafka.*} 的区别</b>：</p>
 * <ul>
 *   <li>{@code spring.kafka.*}（如 bootstrap-servers / producer.key-serializer）：
 *       Spring Kafka 自动装配读的标准字段，配在 application.yml 的 spring.kafka 下。</li>
 *   <li>{@code customer.memory.kafka.*}（本类）：本项目业务自定义字段
 *       （topic 名、retry 退避参数、publisher 调度参数），配在 application.yml 的 customer.memory.kafka 下。</li>
 * </ul>
 *
 * <p><b>为什么用 class + getter/setter 而不是 record</b>（踩过的坑，注释防忘）：</p>
 *
 * <p>第一版用 record + 嵌套 record（仿 EmbeddingModelProperties 风格 A），但启动报绑定失败：
 * Spring Boot 4 对 {@code @ConfigurationProperties} record 的<b>嵌套 record 绑定</b>有问题——
 * 嵌套块（publisher/consumer）绑定到嵌套 record 时，顶层 record 的嵌套字段没有默认值机制
 * （record 没有 setter），导致整个绑定链路失败。
 * 平铺字段（topic/partitions 等）也受牵连，被绑成默认值 0/null。</p>
 *
 * <p>EmbeddingModelProperties 能用 record 是因为它<b>没有嵌套 record</b>——全是平铺基本类型字段。
 * 本类有 publisher/consumer 两个嵌套块，必须用 class + getter/setter（对齐 MemoryRecallProperties 风格 B）。
 * class 能用字段默认值兜底未配置的情况，getter/setter 让 Spring relaxed binding 正常工作。</p>
 *
 * <p>application.yml 示例：</p>
 * <pre>
 * customer:
 *   memory:
 *     kafka:
 *       topic: cs-memory-embedding
 *       dlt-topic: cs-memory-embedding-dlt
 *       partitions: 1
 *       replicas: 1
 *       publisher:
 *         fixed-delay-ms: 10000
 *         batch-size: 100
 *         initial-delay-ms: 15000
 *       consumer:
 *         max-attempts: 6
 *         back-off-interval-ms: 60000
 *         back-off-multiplier: 2.0
 *         back-off-max-interval-ms: 3600000
 * </pre>
 */
@Validated
@ConfigurationProperties(prefix = "customer.memory.kafka")
public class MemoryKafkaProperties {

    /** 主 topic：投递 embedding 任务（@KafkaListener 消费这里）。 */
    @NotBlank(message = "customer.memory.kafka.topic 不能为空")
    private String topic;

    /** 死信 topic：超过最大重试次数的失败消息发到这里，等人工 replay。 */
    @NotBlank(message = "customer.memory.kafka.dlt-topic 不能为空")
    private String dltTopic;

    /** topic 分区数。本地单 broker 用 1；生产 3-6 提升并发。 */
    @Min(value = 1, message = "partitions 不能小于 1")
    private int partitions = 1;

    /** topic 副本数。本地单 broker 必须 1；生产改 3（配合 acks=all 才有高可用）。 */
    @Min(value = 1, message = "replicas 不能小于 1")
    private int replicas = 1;

    /** Polling Publisher 调度参数（@Scheduled 扫 outbox 表周期等）。 */
    private Publisher publisher = new Publisher();

    /** Consumer 重试参数（DefaultErrorHandler + 指数退避，对齐阶段 H 原语义）。 */
    private Consumer consumer = new Consumer();

    public String getTopic() { return topic; }
    public void setTopic(String topic) { this.topic = topic; }
    public String getDltTopic() { return dltTopic; }
    public void setDltTopic(String dltTopic) { this.dltTopic = dltTopic; }
    public int getPartitions() { return partitions; }
    public void setPartitions(int partitions) { this.partitions = partitions; }
    public int getReplicas() { return replicas; }
    public void setReplicas(int replicas) { this.replicas = replicas; }
    public Publisher getPublisher() { return publisher; }
    public void setPublisher(Publisher publisher) { this.publisher = publisher; }
    public Consumer getConsumer() { return consumer; }
    public void setConsumer(Consumer consumer) { this.consumer = consumer; }

    /**
     * Polling Publisher 调度参数。
     */
    public static class Publisher {
        /** 扫描周期（毫秒）。10s 平衡投递延迟和 DB 压力。 */
        @Min(value = 1000, message = "fixed-delay-ms 不能小于 1000（1秒）")
        private long fixedDelayMs = 10000L;

        /** 单次扫描最多投递条数。100 防止一次发太多撑爆 Kafka 缓冲。 */
        @Min(value = 1, message = "batch-size 不能小于 1")
        private int batchSize = 100;

        /** 应用启动后多久开始第一次扫描。15s 给 broker 留就绪时间。 */
        @Min(value = 0, message = "initial-delay-ms 不能小于 0")
        private long initialDelayMs = 15000L;

        public long getFixedDelayMs() { return fixedDelayMs; }
        public void setFixedDelayMs(long fixedDelayMs) { this.fixedDelayMs = fixedDelayMs; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public long getInitialDelayMs() { return initialDelayMs; }
        public void setInitialDelayMs(long initialDelayMs) { this.initialDelayMs = initialDelayMs; }
    }

    /**
     * Consumer 重试参数（对应 Spring Kafka 的 DefaultErrorHandler + ExponentialBackOff）。
     *
     * <p><b>语义对齐阶段 H 的 {@code MemoryEmbeddingOutboxService}</b>：</p>
     * <ul>
     *   <li>{@code maxAttempts=6}：尝试 1 次 + 重试 5 次，等于原 H 的 {@code maxRetries=5}。</li>
     *   <li>{@code backOffIntervalMs=60000}（1 分钟初始退避）+ {@code multiplier=2.0}
     *       → 退避序列 1/2/4/8/16 分钟，与原 {@code backoffMinutes(retryCount)=1<<retryCount} 完全等价。</li>
     *   <li>{@code backOffMaxIntervalMs=3600000}（60 分钟上限）：与原 {@code Math.min(60, ...)} 一致。</li>
     * </ul>
     */
    public static class Consumer {
        /** 总尝试次数（含首次）。6 = 1 次正常 + 5 次重试。 */
        @Min(value = 1, message = "max-attempts 不能小于 1")
        private int maxAttempts = 6;

        /** 初始退避间隔（毫秒）。 */
        @Min(value = 1000, message = "back-off-interval-ms 不能小于 1000")
        private long backOffIntervalMs = 60000L;

        /** 退避倍率。2.0 = 指数退避。 */
        @Min(value = 1, message = "back-off-multiplier 不能小于 1")
        private double backOffMultiplier = 2.0;

        /** 退避上限（毫秒）。 */
        @Min(value = 1000, message = "back-off-max-interval-ms 不能小于 1000")
        private long backOffMaxIntervalMs = 3600000L;

        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public long getBackOffIntervalMs() { return backOffIntervalMs; }
        public void setBackOffIntervalMs(long backOffIntervalMs) { this.backOffIntervalMs = backOffIntervalMs; }
        public double getBackOffMultiplier() { return backOffMultiplier; }
        public void setBackOffMultiplier(double backOffMultiplier) { this.backOffMultiplier = backOffMultiplier; }
        public long getBackOffMaxIntervalMs() { return backOffMaxIntervalMs; }
        public void setBackOffMaxIntervalMs(long backOffMaxIntervalMs) { this.backOffMaxIntervalMs = backOffMaxIntervalMs; }
    }
}
