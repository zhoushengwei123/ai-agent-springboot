package com.example.aiagent.config;

import com.example.aiagent.customer.memory.messaging.dto.MemoryEmbeddingTaskPayload;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;
// ⚠️ Spring Kafka 4 坑位（写代码踩过）：
// ExponentialBackOffWithMaxRetries 不在 org.springframework.util.backoff（那是 Spring core 的 ExponentialBackOff/FixedBackOff），
// 也不在 spring-retry 库（那是 @Retryable 用的 ExponentialBackOffPolicy）。
// 它在 spring-kafka 自己的 support 包里——是 spring-kafka 为了"按次数控制重试"专门提供的
// （因为 Spring core 的 ExponentialBackOff 只能用 maxElapsedTime 间接控制）。
// 官方 GitHub issue #3849 确认：这个类和 spring-retry 库无关，spring-kafka 自带。
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客服长期记忆 Kafka 投递链路的 Bean 装配（阶段 K）。
 *
 * <p><b>职责</b>：定义 Kafka 生产者、消费者、监听器容器、错误处理、topic 创建等基础设施 Bean，
 * 并把 {@link MemoryKafkaProperties} 里的业务参数注入到这些 Bean 里。</p>
 *
 * <p><b>为什么不用 Spring Boot 自动装配的 KafkaTemplate / ContainerFactory</b>：</p>
 * <ul>
 *   <li>学习项目要求"每个 Bean 的设计意图都能讲清楚"——自动装配藏住了细节。</li>
 *   <li>本阶段需要把 {@link DefaultErrorHandler} + 退避 + DLT 显式挂到 ContainerFactory，
 *       这部分必须手写，否则用不上 Spring Kafka 4 的核心能力。</li>
 *   <li>Polling Publisher 需要的 {@link KafkaTemplate} 也要走显式 ProducerFactory，
 *       才能把 {@code enable.idempotence=true}、{@code acks=all} 等关键生产参数钉死。</li>
 * </ul>
 *
 * <p><b>风格对齐 {@code RestClientConfig}</b>：一个 {@code @Configuration} 类，
 * 每个 Bean 用方法参数注入依赖，不依赖字段注入。</p>
 *
 * <h3>Spring Kafka 4 关键 API 坑位（写代码踩过的，注释防忘）</h3>
 * <ol>
 *   <li><b>退避类的包路径</b>：{@code ExponentialBackOffWithMaxRetries} 在
 *       {@code org.springframework.kafka.support} 包（spring-kafka 自带），
 *       <b>不在</b> {@code org.springframework.util.backoff}（那是 Spring core 的 ExponentialBackOff/FixedBackOff），
 *       <b>也不需要</b> spring-retry 依赖。它专门解决"按次数控制重试"——
 *       Spring core 的 ExponentialBackOff 只能用 maxElapsedTime 间接控制。</li>
 *   <li><b>DefaultErrorHandler 没有 setMaxAttempts</b>：重试次数完全由传入的 BackOff 决定。
 *       {@code ExponentialBackOffWithMaxRetries} 的构造参数 maxRetries = 想要的重试次数（不含首次）。</li>
 *   <li><b>DLT 命名约定</b>：Spring Kafka 4 默认 DLT topic 名是 {@code <topic>-dlt}
 *       （老版本是 {@code <topic>.DLT}）。本阶段用 {@link DeadLetterPublishingRecoverer}
 *       显式指定目标 topic，避免依赖默认命名约定造成歧义。</li>
 *   <li><b>JsonDeserializer 默认信任</b>：必须显式声明 trusted packages，
 *       否则反序列化会抛 {@code ClassNot assignable} 拒绝，是 Spring Kafka 防远程代码执行的安全措施。</li>
 * </ol>
 */
@Configuration
@EnableKafka                                  // 启用 @KafkaListener 注解处理（项目首次引入）
@EnableConfigurationProperties(MemoryKafkaProperties.class)   // 兜底注册（@ConfigurationPropertiesScan 已能扫到，双保险）
public class MemoryKafkaConfig {

    // ============================================================
    // Topic 声明（应用启动时自动建 topic）
    // ============================================================

    /**
     * KafkaAdmin：负责在应用启动时扫描本配置类里的 {@link NewTopic} Bean 并自动创建 topic。
     *
     * <p><b>为什么必须显式声明</b>：阶段 K 第一版只声明了 {@link NewTopic}，但本项目同时手写了
     * ProducerFactory、ConsumerFactory、ListenerContainerFactory。这样做会绕开一部分 Spring Boot
     * Kafka 自动装配链路，导致默认 {@code KafkaAdmin} 没有稳定创建，最终表现为：
     * 新环境里 broker 没有 topic，Consumer 分配到 0 partition，Polling Publisher 发送失败。</p>
     *
     * <p><b>和 NewTopic 的关系</b>：{@link NewTopic} 只是"topic 设计图"，
     * {@code KafkaAdmin} 才是"拿设计图去 broker 创建 topic 的执行者"。
     * 二者缺一不可。显式声明后，应用启动阶段会按 {@code spring.kafka.bootstrap-servers}
     * 连接 broker，并幂等创建主 topic 与 DLT topic；topic 已存在时不会重复创建。</p>
     *
     * @param bootstrapServers Kafka broker 地址，来自 {@code spring.kafka.bootstrap-servers}
     * @return Spring Kafka 管理客户端 Bean，用于执行 topic 自动创建
     */
    @Bean
    public KafkaAdmin memoryKafkaAdmin(
            @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
        Map<String, Object> config = new HashMap<>();
        config.put(org.apache.kafka.clients.admin.AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        return new KafkaAdmin(config);
    }

    /**
     * 主 topic：embedding 任务投递。
     *
     * <p>为什么用 {@link NewTopic} Bean 而不是手动 kafka-topics --create：</p>
     * <ul>
     *   <li>应用启动时 Spring Kafka 的 KafkaAdmin 自动建 topic（幂等，已存在不报错）。</li>
     *   <li>topic 定义和代码同源，避免"代码升级但 topic 配置忘了改"的运维事故。</li>
     *   <li>需要 broker 端 {@code auto.create.topics.enable=false}（docker-compose 已配）才能学到东西——
     *       这样 topic 创建完全由应用代码掌控，不会出现 producer 写错 topic 名时 broker 默默建一个错配的。</li>
     * </ul>
     */
    @Bean
    public NewTopic memoryEmbeddingTopic(MemoryKafkaProperties properties) {
        return TopicBuilder.name(properties.getTopic())
                .partitions(properties.getPartitions())
                .replicas(properties.getReplicas())
                .build();
    }

    /**
     * 死信 topic：超过最大重试次数的失败消息发到这里。
     *
     * <p>partition / replicas 和主 topic 一致。生产可考虑给 DLT 更低优先级的存储策略。</p>
     */
    @Bean
    public NewTopic memoryEmbeddingDltTopic(MemoryKafkaProperties properties) {
        return TopicBuilder.name(properties.getDltTopic())
                .partitions(properties.getPartitions())
                .replicas(properties.getReplicas())
                .build();
    }

    // ============================================================
    // Producer（Polling Publisher 用）
    // ============================================================

    /**
     * ProducerFactory：创建 KafkaProducer 实例的工厂。
     *
     * <p>关键生产参数（这里强制设，不读 application.yml 的 spring.kafka.producer）：</p>
     * <ul>
     *   <li>{@code enable.idempotence=true}：幂等 producer，防止重试时同一条消息发两次。
     *       是"至少一次"投递升级到"精确一次"语义的前提（Consumer 侧仍需配合幂等 upsert 才完整）。</li>
     *   <li>{@code acks=all}：leader + 所有 ISR 副本确认才算成功。本地单 broker 退化为"leader 写入即可"，
     *       但语义保持，生产切多副本不用改代码。</li>
     *   <li>{@code max.in.flight.requests.per.connection=5}：单连接未确认请求数上限。
     *       幂等 producer 要求 ≤ 5，否则可能因重排序破坏幂等。</li>
     * </ul>
     */
    @Bean
    public ProducerFactory<String, Object> memoryEmbeddingProducerFactory(
            @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
        Map<String, Object> config = new HashMap<>();
        // ⚠️ bootstrap.servers 必须显式加（踩过的坑）：
        // 手写 ProducerFactory 不像 Spring Boot 自动装配那样自动读 spring.kafka.bootstrap-servers，
        // 不加的话启动时 KafkaProducer 构造报 "No resolvable bootstrap urls"。
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        // 序列化器：String key + JSON value（payload 是 record，JsonSerializer 自动处理）。
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        // 可靠性三件套：幂等 + acks all + 限制在途请求。
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
        // 退避：broker 拒绝/超时时 producer 内部自动重试（和 Polling Publisher 的退避是两层，
        // 这里只兜底瞬时网络抖动）。
        config.put(ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE);
        config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 120000);   // 2 分钟总超时
        config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 30000);      // 单次请求 30s
        return new DefaultKafkaProducerFactory<>(config);
    }

    /**
     * KafkaTemplate：Polling Publisher 注入它发消息。
     *
     * <p>用 {@code @Qualifier} 绑定到上面的 ProducerFactory，避免和 Spring Boot 自动装配的默认
     * KafkaTemplate 冲突（默认那个走 spring.kafka.producer.* 配置，没有 idempotence）。</p>
     */
    @Bean
    public KafkaTemplate<String, Object> memoryEmbeddingKafkaTemplate(
            @Qualifier("memoryEmbeddingProducerFactory") ProducerFactory<String, Object> factory) {
        return new KafkaTemplate<>(factory);
    }

    // ============================================================
    // Consumer（@KafkaListener 用）
    // ============================================================

    /**
     * ConsumerFactory：创建 KafkaConsumer 实例的工厂。
     *
     * <p>关键参数：</p>
     * <ul>
     *   <li>{@code group.id}：固定为 cs-memory-embedding-worker（多实例共享做负载均衡）。</li>
     *   <li>{@code enable.auto.commit=false}：禁用自动 commit，由 ListenerContainer 的 ack-mode 控制。
     *       和 application.yml 的 spring.kafka.listener.ack-mode=manual_immediate 配合，
     *       保证"处理完才 commit"，不会出现"消息标记已消费但向量没落库"。</li>
     *   <li>{@code auto.offset.reset=earliest}：没有 offset 时从头消费（学习项目不丢消息优先）。</li>
     *   <li>{@link JsonDeserializer#USE_TYPE_INFO_HEADERS} 设为 false：
     *       不依赖消息头的 type info 反序列化（默认 __TypeId__ header），
     *       而是固定目标类型 {@link MemoryEmbeddingTaskPayload}。
     *       这样消息体纯净（producer 不写 type header），跨语言消费也兼容。</li>
     * </ul>
     */
    @Bean
    public ConsumerFactory<String, MemoryEmbeddingTaskPayload> memoryEmbeddingConsumerFactory(
            @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
        Map<String, Object> config = new LinkedHashMap<>();
        // ⚠️ bootstrap.servers 必须显式加（同 ProducerFactory，手写 Factory 不自动读 spring.kafka.*）。
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        // group.id + offset 重置策略。
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "cs-memory-embedding-worker");
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        // 反序列化器：String key + JSON value 固定类型。
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JsonDeserializer.class);
        // JsonDeserializer 安全配置：信任包 + 关闭 type header。
        config.put(JsonDeserializer.TRUSTED_PACKAGES, "com.example.aiagent.*");
        config.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, false);
        config.put(JsonDeserializer.VALUE_DEFAULT_TYPE, MemoryEmbeddingTaskPayload.class.getName());
        return new DefaultKafkaConsumerFactory<>(config);
    }

    /**
     * 错误处理器：失败重试 + 指数退避 + 死信。
     *
     * <p><b>Spring Kafka 4 关键</b>：退避用 {@link ExponentialBackOffWithMaxRetries}
     * （spring-kafka 的 support 包自带，专门做"按次数重试"）。</p>
     *
     * <p>语义对齐阶段 H：{@code maxRetries=5}（首次 + 5 次重试 = 6 次尝试，等于原 maxRetries=5），
     * 初始 1 分钟，倍率 2.0，上限 60 分钟。</p>
     *
     * @param kafkaTemplate 用于把死信消息发到 DLT topic（必须能投递到 dlt-topic）
     * @param properties    读取 maxAttempts / 退避参数 / dlt-topic 名
     */
    @Bean
    public DefaultErrorHandler memoryEmbeddingErrorHandler(
            @Qualifier("memoryEmbeddingKafkaTemplate") KafkaTemplate<String, Object> kafkaTemplate,
            MemoryKafkaProperties properties) {
        // 第 1 步：指数退避。maxRetries = maxAttempts - 1（首次不算重试）。
        // Spring Kafka 4 的 ExponentialBackOffWithMaxRetries 接受的是"重试次数"，不是"总尝试次数"。
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(
                properties.getConsumer().getMaxAttempts() - 1);
        backOff.setInitialInterval(properties.getConsumer().getBackOffIntervalMs());
        backOff.setMultiplier(properties.getConsumer().getBackOffMultiplier());
        backOff.setMaxInterval(properties.getConsumer().getBackOffMaxIntervalMs());

        // 第 2 步：死信 recoverer。失败耗尽后把消息原样发到 dlt-topic。
        // 显式指定目标 topic，不依赖 Spring Kafka 4 默认的 <topic>-dlt 命名约定（防歧义）。
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new org.apache.kafka.common.TopicPartition(
                        properties.getDltTopic(),
                        record.partition()));

        // 第 3 步：组装 DefaultErrorHandler。
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);

        // 第 4 步（可选但推荐）：哪些异常不重试，直接进 DLT。
        // 这里不配置——所有异常都走退避。生产可加 ClassNotFoundException 等不可恢复异常的过滤。
        return handler;
    }

    /**
     * 监听器容器工厂：把 ConsumerFactory + ErrorHandler + ack-mode 组装起来。
     *
     * <p>{@code @KafkaListener} 注解的容器就是由这个工厂创建的。
     * 它决定了消费线程模型、ack 模式、失败重试策略。</p>
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, MemoryEmbeddingTaskPayload>
            memoryEmbeddingKafkaListenerContainerFactory(
                    @Qualifier("memoryEmbeddingConsumerFactory")
                    ConsumerFactory<String, MemoryEmbeddingTaskPayload> consumerFactory,
                    @Qualifier("memoryEmbeddingErrorHandler") DefaultErrorHandler errorHandler) {
        ConcurrentKafkaListenerContainerFactory<String, MemoryEmbeddingTaskPayload> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(errorHandler);
        // 单线程消费。生产改 3（= partition 数）让多消费者分担。
        factory.setConcurrency(1);
        // ack 模式：手动立即（处理完一条立即 commit）。
        // 和 application.yml 的 spring.kafka.listener.ack-mode 一致，但这里在 Factory 层再钉一次，
        // 防止 application.yml 漏配时退化为 BATCH（每批 commit，崩溃可能丢一批）。
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        return factory;
    }
}
