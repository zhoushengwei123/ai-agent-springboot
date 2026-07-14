package com.example.aiagent.customer.rag.queryrewrite.dto;

/**
 * Query 改写策略枚举。
 *
 * <p>由 {@code QueryRewriteRouter.decide()} 输出，决定对当前 query 走哪种改写路径。
 * 每个策略对应一种独立的 LLM prompt 和处理逻辑。</p>
 */
public enum RewriteStrategy {

    /**
     * 跳过改写，原样透传。
     *
     * <p>触发场景：</p>
     * <ul>
     *   <li>query 太短（&lt; minLength）或太长（&gt; maxLength）</li>
     *   <li>命中业务编号正则（订单号/运单号/电话）—— 改写无意义且可能截断</li>
     *   <li>规范问句（有明确主谓宾 + 政策关键词）—— 直接检索召回率已够</li>
     *   <li>功能总开关 disabled</li>
     * </ul>
     */
    SKIP,

    /**
     * 单 query 改写：口语化 → 书面语。
     *
     * <p>触发场景：query 含口语词（"咋/搞/弄/那个啥"）或代词开头无明确宾语。</p>
     *
     * <p>示例：{@code "退货的钱多久到"} → {@code "退款到账时效"}</p>
     */
    REWRITE,

    /**
     * 历史压缩改写：用多轮对话历史消解指代。
     *
     * <p>触发场景：query 含指代词（"它/这个/那个/上面说的"）且会话历史非空。</p>
     *
     * <p>示例（上文：用户问过 RO-000001 的退货）：</p>
     * <pre>{@code
     * "它能退吗"
     *   ↓ DECOMPRESS（注入历史）
     * "订单 RO-000001 是否支持退货"
     * }</pre>
     */
    DECOMPRESS,

    /**
     * 子问题分解：多意图 query 拆成多个独立 query。
     *
     * <p>触发场景：query 含多个并列子句（"退货+开发票""查物流+申请退款"）。</p>
     *
     * <p>示例：{@code "我要退货还要开发票"} → {@code "退货政策" + "发票补开规则"}</p>
     *
     * <p><b>当前实现说明</b>：本阶段 DECOMPOSE 会调用 LLM 拆分，但下游检索仍是单 query 检索
     * （取第一个子 query 或拼接）。完整的"多 query 并行检索 + RRF 融合"是后续增强项。</p>
     */
    DECOMPOSE
}
