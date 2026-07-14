package com.example.aiagent.customer.rag.queryrewrite;

import com.example.aiagent.customer.rag.config.CustomerRagQueryRewriteProperties;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteDecision;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteResult;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteStrategy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Query 改写门面服务（编排：缓存 → 决策门 → 熔断 → LLM → fail-open → 落缓存）。
 *
 * <p><b>职责</b>：把改写流程的各个组件（决策门、客户端、缓存、熔断器）编排成一条完整的链路，
 * 对外只暴露一个 {@link #rewrite(String, Map, boolean)} 方法。它是图节点
 * {@code executeQueryRewrite} 调用的唯一入口。</p>
 *
 * <h3>完整执行顺序</h3>
 * <pre>
 * 1. 功能开关检查：enabled=false → 直接透传原句
 * 2. L1/L2 缓存命中？→ 直接返回（0 LLM 调用）
 * 3. 决策门 decide(query, hasHistory)：判定 SKIP / REWRITE / DECOMPRESS / DECOMPOSE
 *    ├─ SKIP → 返回原句（0 LLM 调用）
 *    └─ 其它 → 继续
 * 4. 熔断器检查：熔断 OPEN → fail-open 透传原句
 * 5. 超时包装 + LLM 调用（虚拟线程执行，timeoutMs 截断）
 *    ├─ 成功 → 落缓存 + 返回结果
 *    ├─ 超时 → recordFailure + fail-open
 *    └─ 异常 → recordFailure + fail-open
 * </pre>
 *
 * <h3>fail-open 三防线</h3>
 * <ol>
 *   <li><b>超时</b>：虚拟线程 + Future.get(timeoutMs)。改写是检索前置，不能吃掉检索预算。</li>
 *   <li><b>异常</b>：catch 所有 Throwable（包括 LLM 报错、JSON 解析错、网络错），返回原句。</li>
 *   <li><b>熔断</b>：失败率持续 ≥50% 时熔断器 OPEN，后续请求直接跳过 LLM 调用。</li>
 * </ol>
 *
 * <h3>⚠️ DECOMPRESS 不缓存</h3>
 * <p>DECOMPRESS 结果依赖对话历史，跨会话相同 query 的改写结果不同。缓存会跨会话污染。
 * 所以 DECOMPRESS 命中不走缓存、也不写缓存。</p>
 */
@Slf4j
@Service
public class QueryRewriteService {

    private final CustomerRagQueryRewriteProperties properties;
    private final QueryRewriteRouter router;
    private final QueryRewriteClient client;
    private final QueryRewriteCache cache;
    private final QueryRewriteCircuitBreaker circuitBreaker;

    /**
     * 改写用的线程池。
     *
     * <p>用固定大小线程池而非虚拟线程：项目当前 JDK 17，{@code Executors.newVirtualThreadPerTaskExecutor()}
     * 是 JDK 21+ 方法。JDK 17 下用 8 个线程的固定池足够（改写是轻量 IO 任务，主要等 LLM 响应，
     * 8 个并发足够覆盖客服峰值 QPS）。</p>
     *
     * <p>未来升级到 JDK 21 后，可一行替换为 {@code Executors.newVirtualThreadPerTaskExecutor()}，
     * 更适合高并发 IO 场景。</p>
     */
    private final ExecutorService rewriteExecutor = Executors.newFixedThreadPool(
            8, r -> {
                Thread t = new Thread(r, "query-rewrite-worker");
                t.setDaemon(true);  // 守护线程，不阻塞 JVM 退出
                return t;
            });

    public QueryRewriteService(CustomerRagQueryRewriteProperties properties,
                               QueryRewriteRouter router,
                               QueryRewriteClient client,
                               QueryRewriteCache cache,
                               QueryRewriteCircuitBreaker circuitBreaker) {
        this.properties = properties;
        this.router = router;
        this.client = client;
        this.cache = cache;
        this.circuitBreaker = circuitBreaker;
    }

    /**
     * 执行 Query 改写。
     *
     * @param userMessage   用户原句（来自 state.userMessage）
     * @param memoryContext 会话记忆上下文（含 summary/history，DECOMPRESS 用；其它策略不用）
     * @param hasHistory    当前会话是否有多轮历史（决策门判定 DECOMPRESS 可行性的依据）
     * @return 改写结果（永不为 null；fail-open 时 rewrittenQuery = userMessage）
     */
    public RewriteResult rewrite(String userMessage, Map<String, Object> memoryContext, boolean hasHistory) {
        long startNanos = System.nanoTime();
        long latencyMs = 0;

        // ------------------------------------------------------------
        // 第 1 步：功能开关检查。
        // ------------------------------------------------------------
        if (!properties.isEnabled()) {
            latencyMs = elapsedMs(startNanos);
            return RewriteResult.skip(userMessage, latencyMs);
        }

        // 输入防御：null/空 query 直接 SKIP。
        if (userMessage == null || userMessage.isBlank()) {
            latencyMs = elapsedMs(startNanos);
            return RewriteResult.skip(userMessage == null ? "" : userMessage, latencyMs);
        }

        // ------------------------------------------------------------
        // 第 2 步：决策门判定（纯规则，<0.1ms）。
        // 必须先决策——DECOMPRESS 不能查缓存（依赖历史），其它策略可以。
        // ------------------------------------------------------------
        RewriteDecision decision = router.decide(userMessage, hasHistory);

        if (decision.strategy() == RewriteStrategy.SKIP) {
            latencyMs = elapsedMs(startNanos);
            // SKIP 也包装成 RewriteResult，但 strategy=SKIP，下游知道不用改写。
            return new RewriteResult(userMessage, userMessage, RewriteStrategy.SKIP, false, latencyMs, null);
        }

        // ------------------------------------------------------------
        // 第 3 步：缓存查询（DECOMPRESS 跳过缓存）。
        // ------------------------------------------------------------
        boolean cacheable = decision.strategy() != RewriteStrategy.DECOMPRESS;
        if (cacheable) {
            Optional<String> cached = cache.get(userMessage);
            if (cached.isPresent()) {
                latencyMs = elapsedMs(startNanos);
                return new RewriteResult(userMessage, cached.get(), decision.strategy(),
                        true, latencyMs, null);
            }
        }

        // ------------------------------------------------------------
        // 第 4 步：熔断器检查。熔断 OPEN 时直接 fail-open。
        // ------------------------------------------------------------
        if (!circuitBreaker.allowRequest()) {
            latencyMs = elapsedMs(startNanos);
            log.warn("QueryRewrite 熔断器开启，跳过改写。状态：{}", circuitBreaker.getState());
            return RewriteResult.failOpen(userMessage, decision.strategy(), latencyMs,
                    "熔断器开启：" + circuitBreaker.getState());
        }

        // ------------------------------------------------------------
        // 第 5 步：超时包装 + LLM 调用。
        // ------------------------------------------------------------
        String historyContext = extractHistoryContext(memoryContext);
        long llmStartNanos = System.nanoTime();  // 记录 LLM 调用起始，给熔断器统计耗时
        try {
            Future<String> future = rewriteExecutor.submit(
                    () -> client.rewrite(decision.strategy(), userMessage, historyContext));

            String rewritten = future.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);

            // 成功：记录成功 + 落缓存 + 返回。
            // Resilience4j 2.2.0 的 onSuccess 需要 (duration, TimeUnit)，用于慢调用统计。
            long durationNanos = System.nanoTime() - llmStartNanos;
            circuitBreaker.recordSuccess(durationNanos);
            if (cacheable && rewritten != null && !rewritten.isBlank()) {
                cache.put(userMessage, rewritten);
            }
            latencyMs = elapsedMs(startNanos);
            return new RewriteResult(userMessage, rewritten, decision.strategy(),
                    false, latencyMs, null);

        } catch (TimeoutException e) {
            // 超时：LLM 响应慢，截断。
            long durationNanos = System.nanoTime() - llmStartNanos;
            circuitBreaker.recordFailure(durationNanos, e);
            latencyMs = elapsedMs(startNanos);
            log.warn("QueryRewrite 超时（{}ms），fail-open。query='{}'",
                    properties.getTimeoutMs(), truncate(userMessage, 50));
            return RewriteResult.failOpen(userMessage, decision.strategy(), latencyMs,
                    "超时" + properties.getTimeoutMs() + "ms");

        } catch (Exception e) {
            // 异常：LLM 报错、JSON 解析错、网络错。
            long durationNanos = System.nanoTime() - llmStartNanos;
            circuitBreaker.recordFailure(durationNanos, e);
            latencyMs = elapsedMs(startNanos);
            log.warn("QueryRewrite 异常，fail-open：{}", e.getMessage());
            return RewriteResult.failOpen(userMessage, decision.strategy(), latencyMs,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ============================================================
    // 私有辅助方法
    // ============================================================

    /** 从 memoryContext 提取历史上下文文本（DECOMPRESS 用）。 */
    private String extractHistoryContext(Map<String, Object> memoryContext) {
        if (memoryContext == null || memoryContext.isEmpty()) {
            return null;
        }
        Object summary = memoryContext.get("summary");
        return summary == null ? null : summary.toString();
    }

    /** 计算从 startNanos 到现在的毫秒数。 */
    private long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** 截断字符串（日志输出用，避免长 query 刷屏）。 */
    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }
}
