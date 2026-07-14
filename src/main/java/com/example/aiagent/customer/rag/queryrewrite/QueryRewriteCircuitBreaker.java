package com.example.aiagent.customer.rag.queryrewrite;

import com.example.aiagent.customer.rag.config.CustomerRagQueryRewriteProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Query 改写熔断器（基于 Resilience4j）。
 *
 * <p><b>职责</b>：LLM 持续不可用时跳过改写（fail-open 第三道防线），避免雪崩。</p>
 *
 * <h3>为什么需要熔断</h3>
 * <p>fail-open 的超时（1.5s）和 catch 只能处理"单次失败"。如果 LLM 服务整体挂了，
 * 每个请求都会先花 1.5s 等超时再降级——在客服高并发场景下，这 1.5s × N 请求会拖垮整个 RAG。
 * 熔断器在失败率持续超过阈值时"打开"，后续请求直接跳过改写，不再等超时。</p>
 *
 * <h3>为什么手动 @Bean 不用 auto-config</h3>
 * <p>resilience4j-spring-boot3 官方只适配到 Boot 3，Boot 4 + SF7 下 auto-config 行为未经验证。
 * 手动 @Bean 暴露 CircuitBreaker 最稳——只用核心 API（CircuitBreakerRegistry + CircuitBreaker），
 * 不依赖 Boot 3 的特有装配。</p>
 *
 * <h3>状态机</h3>
 * <pre>
 *   CLOSED（正常）
 *     ↓ 失败率 ≥ 50%（滑窗 20 次统计）
 *   OPEN（熔断，请求直接失败跳过改写）
 *     ↓ 等待 30 秒
 *   HALF_OPEN（半开，放一个请求试探）
 *     ↓ 成功 → CLOSED
 *     ↓ 失败 → OPEN（再等 30 秒）
 * </pre>
 */
@Slf4j
@Component
public class QueryRewriteCircuitBreaker {

    private final CircuitBreaker circuitBreaker;
    private final CustomerRagQueryRewriteProperties properties;

    public QueryRewriteCircuitBreaker(CustomerRagQueryRewriteProperties properties) {
        this.properties = properties;
        CustomerRagQueryRewriteProperties.CircuitBreaker cfg = properties.getCircuitBreaker();

        // 构造熔断器配置。
        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .failureRateThreshold(cfg.getFailureRateThreshold())
                .slidingWindowSize(cfg.getSlidingWindowSize())
                .waitDurationInOpenState(Duration.ofSeconds(cfg.getWaitDurationInOpenStateSeconds()))
                .permittedNumberOfCallsInHalfOpenState(1)  // 半开状态只放 1 个请求试探
                .build();

        this.circuitBreaker = CircuitBreaker.of("query-rewrite", cbConfig);

        // 注册状态转换监听，方便运维感知熔断发生。
        circuitBreaker.getEventPublisher()
                .onStateTransition(e -> log.warn("QueryRewrite 熔断器状态转换：{} → {}",
                        e.getStateTransition().getFromState(),
                        e.getStateTransition().getToState()));
    }

    /**
     * 检查当前是否允许调用 LLM（熔断器是否处于关闭或半开状态）。
     *
     * <p>这是 fail-open 的前置判断——熔断打开时直接跳过 LLM 调用，
     * 避免每个请求都花 timeoutMs 等超时。</p>
     *
     * <p>注意 Resilience4j 2.2.0 的 API：{@code tryAcquirePermission()} 返回 boolean，
     * OPEN 状态返回 false 不抛异常（{@code acquirePermission()} 会抛 CallNotPermittedException，
     * 不适合我们的 fail-open 场景）。</p>
     */
    public boolean allowRequest() {
        // tryAcquirePermission 返回 true 表示允许调用（CLOSED 或 HALF_OPEN 状态）。
        // OPEN 状态返回 false。
        return circuitBreaker.tryAcquirePermission();
    }

    /**
     * 记录一次成功调用（HALF_OPEN 状态下成功会转回 CLOSED）。
     *
     * @param durationNanos 本次调用的耗时（纳秒），用于 Resilience4j 慢调用判定
     */
    public void recordSuccess(long durationNanos) {
        // Resilience4j 2.2.0 的 onSuccess 需要 (long duration, TimeUnit unit)。
        // 即使没配 slowCallDurationThreshold，也要传耗时（API 强制要求）。
        circuitBreaker.onSuccess(durationNanos, TimeUnit.NANOSECONDS);
    }

    /**
     * 记录一次失败调用（达到失败率阈值会触发 OPEN）。
     *
     * @param durationNanos 本次调用的耗时（纳秒）
     * @param throwable     失败异常
     */
    public void recordFailure(long durationNanos, Throwable throwable) {
        // Resilience4j 2.2.0 的 onError 需要 (long duration, TimeUnit unit, Throwable)。
        circuitBreaker.onError(durationNanos, TimeUnit.NANOSECONDS, throwable);
    }

    /** 获取当前熔断器状态（用于 trace 和监控）。 */
    public String getState() {
        return circuitBreaker.getState().name();
    }
}
