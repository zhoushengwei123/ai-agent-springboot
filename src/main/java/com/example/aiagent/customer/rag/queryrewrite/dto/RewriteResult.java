package com.example.aiagent.customer.rag.queryrewrite.dto;

/**
 * Query 改写结果。
 *
 * <p>由 {@code QueryRewriteService.rewrite()} 返回，封装一次改写的全部上下文，
 * 供图节点写入 state（{@code rewrittenQuery}）和 trace（策略 + 耗时 + 失败原因）。</p>
 *
 * @param originalQuery  用户原句（state.userMessage），永不为 null。
 * @param rewrittenQuery 改写后的 query；SKIP 策略或 fail-open 时等于 originalQuery。
 * @param strategy       实际生效的策略（SKIP / REWRITE / DECOMPRESS / DECOMPOSE）。
 * @param cacheHit       是否命中缓存（L1 或 L2 任一命中即为 true）。
 * @param latencyMs      改写总耗时（含决策门 + LLM 调用 + 缓存读写），用于 trace 和监控。
 * @param failReason     失败原因（超时/异常/熔断）；成功时为 null。
 */
public record RewriteResult(
        String originalQuery,
        String rewrittenQuery,
        RewriteStrategy strategy,
        boolean cacheHit,
        long latencyMs,
        String failReason
) {
    /**
     * 改写是否实际生效（用于 trace 区分"真改写了"和"原样透传"）。
     *
     * <p>判定标准：策略不是 SKIP 且改写结果不等于原句。fail-open 时 strategy 可能是 REWRITE
     * 但 rewrittenQuery 等于原句，这种也算"未生效"（避免 trace 误导）。</p>
     */
    public boolean isEffective() {
        return strategy != RewriteStrategy.SKIP
                && rewrittenQuery != null
                && !rewrittenQuery.equals(originalQuery);
    }

    /**
     * fail-open 工厂方法：构造一个"等于原句"的兜底结果。
     *
     * <p>所有失败路径（超时、异常、熔断、disabled）都走这个工厂，保证返回值永远非 null
     * 且 rewrittenQuery 永远等于 originalQuery——这是改写层 fail-open 的硬约定。</p>
     *
     * @param originalQuery 用户原句
     * @param intendedStrategy 本来想用的策略（用于 trace 区分"想改写但失败了" vs "压根不需要改写"）
     * @param latencyMs 已耗费的时间
     * @param failReason 失败原因
     */
    public static RewriteResult failOpen(String originalQuery, RewriteStrategy intendedStrategy,
                                         long latencyMs, String failReason) {
        return new RewriteResult(
                originalQuery,
                originalQuery,    // ← 改写结果 = 原句（fail-open 核心）
                intendedStrategy,
                false,
                latencyMs,
                failReason
        );
    }

    /**
     * SKIP 工厂方法：构造一个"原样透传"的结果（决策门判定不需要改写）。
     *
     * <p>和 failOpen 的区别：这是主动跳过（规范问句/含业务编号），不是失败。
     * trace 里会显示 SKIP + 触发原因，和 failOpen 的"失败兜底"语义不同。</p>
     */
    public static RewriteResult skip(String originalQuery, long latencyMs) {
        return new RewriteResult(
                originalQuery,
                originalQuery,
                RewriteStrategy.SKIP,
                false,
                latencyMs,
                null
        );
    }
}
