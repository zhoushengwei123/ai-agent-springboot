package com.example.aiagent.customer.memory.messaging.dto;

/**
 * Kafka 消息体：长期记忆 embedding 任务（阶段 K）。
 *
 * <p><b>职责</b>：Polling Publisher 把 outbox 任务的关键字段打包成这个 record 发到 Kafka，
 * {@code @KafkaListener} 收到后按这些字段回查事件并生成向量。</p>
 *
 * <p><b>为什么消息体不带 event.content（事件内容）</b>：</p>
 * <ul>
 *   <li><b>解耦</b>：消息体只承载"指针"（memoryEventId），不承载"数据"（content）。
 *       这样如果 event 在投递后被 PII 二次清洗或修正，Listener 能读到最新版本。</li>
 *   <li><b>瘦身</b>：event.content 可能几 KB，消息体小则 Kafka 吞吐高。</li>
 *   <li><b>安全</b>：content 可能含 PII（虽已脱敏），不让它在 Kafka 多一份副本。</li>
 *   <li><b>一致性</b>：Listener 永远从 DB 读"权威"版本，不会出现"消息里是旧 content，DB 是新 content"。</li>
 * </ul>
 *
 * <p><b>为什么是 record 而不是 class</b>：不可变、自动 equals/hashCode/toString、
 * Jackson 反序列化友好（Jackson 2.12+ 原生支持 record）。
 * Kafka 消息体本来就该是不可变的——发出去后没人能改。</p>
 *
 * <p><b>序列化</b>：见 {@code MemoryKafkaConfig}，producer 用 {@code JsonSerializer}
 * 把这个 record 序列化成 JSON 字节，consumer 用 {@code JsonDeserializer} 反序列化回 record。</p>
 *
 * @param tenantId       租户 ID（partition key 用它，保证同租户消息进同 partition）
 * @param memoryEventId  长期记忆事件 ID（Listener 按它回查 cs_customer_memory_event）
 * @param outboxId       outbox 任务 ID（Listener 完成后用它推进 outbox 状态）
 * @param embeddingModel 期望的 embedding 模型名（用于校验和换模型重建场景）
 * @param traceId        链路追踪 ID（透传，便于排查 publisher/consumer 链路）
 */
public record MemoryEmbeddingTaskPayload(
        Long tenantId,
        Long memoryEventId,
        Long outboxId,
        String embeddingModel,
        String traceId
) {
}
