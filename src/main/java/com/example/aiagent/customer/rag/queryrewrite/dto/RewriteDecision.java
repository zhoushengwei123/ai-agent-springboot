package com.example.aiagent.customer.rag.queryrewrite.dto;

/**
 * 决策门输出：策略 + 触发原因。
 *
 * <p>由 {@code QueryRewriteRouter.decide(query, hasHistory)} 返回。它只决定"走哪条路"，
 * 不真正执行改写——执行由 {@code QueryRewriteService} 根据 strategy 调对应 LLM prompt。</p>
 *
 * @param strategy 建议的改写策略
 * @param reason   触发该策略的原因（用于 trace 和日志，方便排查"为什么这条 query 被判 SKIP"）
 */
public record RewriteDecision(
        RewriteStrategy strategy,
        String reason
) {

    /** 便捷工厂：判定为 SKIP。 */
    public static RewriteDecision skip(String reason) {
        return new RewriteDecision(RewriteStrategy.SKIP, reason);
    }

    /** 便捷工厂：判定为 REWRITE。 */
    public static RewriteDecision rewrite(String reason) {
        return new RewriteDecision(RewriteStrategy.REWRITE, reason);
    }

    /** 便捷工厂：判定为 DECOMPRESS。 */
    public static RewriteDecision decompress(String reason) {
        return new RewriteDecision(RewriteStrategy.DECOMPRESS, reason);
    }

    /** 便捷工厂：判定为 DECOMPOSE。 */
    public static RewriteDecision decompose(String reason) {
        return new RewriteDecision(RewriteStrategy.DECOMPOSE, reason);
    }
}
