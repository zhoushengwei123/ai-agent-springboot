package com.example.aiagent.customer.rag.queryrewrite;

import com.example.aiagent.customer.rag.config.CustomerRagQueryRewriteProperties;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteDecision;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Query 改写决策门（纯规则，不调 LLM）。
 *
 * <p><b>职责</b>：根据 query 特征判定走哪条改写路径（SKIP / REWRITE / DECOMPRESS / DECOMPOSE）。
 * 它是整个改写模块的"大脑"——决定要不要花一次 LLM 调用去改写。</p>
 *
 * <h3>为什么用规则不用 LLM 做决策</h3>
 * <ol>
 *   <li><b>延迟</b>：LLM 决策要 200-800ms，规则 &lt; 0.1ms。改写是检索前置，不能让"决策"
 *       本身就吃掉大半延迟预算。</li>
 *   <li><b>确定性</b>：规则对同一 query 永远判同一策略，可复现、可单测、可审计。LLM 决策
 *       可能这次判 REWRITE、下次判 SKIP，让缓存击穿、排查困难。</li>
 *   <li><b>成本</b>：用 LLM 判"要不要调 LLM"本身是悖论——每次都要先花一次 LLM 钱。</li>
 * </ol>
 *
 * <h3>判定顺序（短路优先，命中即返回）</h3>
 * <pre>
 *   1. 长度过短/过长           → SKIP（无语义/已富信息）
 *   2. 命中业务编号正则         → SKIP（编号原样透传）
 *   3. 多意图（子句 ≥ 2）       → DECOMPOSE
 *   4. 含指代词 + 有历史        → DECOMPRESS
 *   5. 口语化打分 ≥ 2           → REWRITE
 *   6. 默认                     → SKIP（规范问句直接检索）
 * </pre>
 *
 * <p><b>为什么顺序是这样</b>：DECOMPOSE 优先于 DECOMPRESS 优先于 REWRITE——
 * 多意图必须先拆才能改写（否则改写成一条 query 会丢意图）；指代必须先消解才能判断口语化
 * （"它能退吗"消解成"订单 RO-000001 能退吗"后，就不再是口语化了）。</p>
 */
@Component
public class QueryRewriteRouter {

    private final CustomerRagQueryRewriteProperties properties;

    /** 预编译的 pass-through 正则（避免每次请求重新编译）。 */
    private final List<Pattern> compiledPassThrough;

    // ============================================================
    // 口语化判定用的词表（启发式，无需分词）
    // ============================================================

    /** 高权重口语词，命中 +2 分。 */
    private static final String[] SLANG_WORDS = {
            "咋", "咋办", "咋整", "咋样", "咋弄", "咋搞",
            "搞", "弄", "整",
            "那个啥", "那个", "这个",
            "就是", "好像", "可能"
    };

    /** 指代词，命中说明需要历史消解。 */
    private static final String[] COREFERENCE_WORDS = {
            "它", "它们", "这个", "那个", "上面", "刚才", "刚才那个", "之前那个", "上次那个"
    };

    /** 多意图连接词，用于子句切分。 */
    private static final String MULTI_INTENT_SPLIT_REGEX = "(并且|而且|另外|然后|同时|还有|以及|,|，|;|；)";

    public QueryRewriteRouter(CustomerRagQueryRewriteProperties properties) {
        this.properties = properties;
        // 启动时预编译正则，避免运行时重复编译开销。
        List<String> regexList = properties.getPassThroughRegex();
        this.compiledPassThrough = new ArrayList<>(regexList.size());
        for (String regex : regexList) {
            try {
                compiledPassThrough.add(Pattern.compile(regex));
            } catch (Exception e) {
                // 正则配置错误不能让整个模块崩，跳过这一条并打日志（用 stderr 避免循环依赖 Logger）。
                System.err.println("[QueryRewriteRouter] pass-through 正则编译失败，已跳过: " + regex + "，原因: " + e.getMessage());
            }
        }
    }

    /**
     * 决策入口。
     *
     * @param query      用户原句（已 trim）。caller 保证非 null。
     * @param hasHistory 当前会话是否有多轮历史（用于判断 DECOMPRESS 是否可行——
     *                   没历史的话指代词消解不出来，DECOMPRESS 无意义）。
     * @return 决策结果（strategy + reason）
     */
    public RewriteDecision decide(String query, boolean hasHistory) {
        String trimmed = query == null ? "" : query.trim();
        int len = trimmed.length();

        // ------------------------------------------------------------
        // 规则 1：长度过滤。太短无语义、太长已富信息，改写收益低。
        // ------------------------------------------------------------
        if (len < properties.getMinLength()) {
            return RewriteDecision.skip("长度过短(" + len + "<" + properties.getMinLength() + ")");
        }
        if (len > properties.getMaxLength()) {
            return RewriteDecision.skip("长度过长(" + len + ">" + properties.getMaxLength() + ")");
        }

        // ------------------------------------------------------------
        // 规则 2：业务编号原样透传。订单号、运单号改写无意义且可能截断。
        // ------------------------------------------------------------
        for (Pattern p : compiledPassThrough) {
            if (p.matcher(trimmed).find()) {
                return RewriteDecision.skip("命中业务编号正则: " + p.pattern());
            }
        }

        // ------------------------------------------------------------
        // 规则 3：多意图拆分。"我要退货还要开发票" 拆成两个独立 query。
        // 优先于 DECOMPRESS/REWRITE——多意图必须先拆，否则单 query 改写会丢意图。
        // ------------------------------------------------------------
        if (isMultiIntent(trimmed)) {
            return RewriteDecision.decompose("检测到多意图子句");
        }

        // ------------------------------------------------------------
        // 规则 4：指代消解。"它能退吗" + 历史 → "订单 RO-000001 能退吗"。
        // 必须有历史才走 DECOMPRESS，否则 LLM 也消解不出来，浪费调用。
        // ------------------------------------------------------------
        if (hasHistory && containsCoreference(trimmed)) {
            return RewriteDecision.decompress("含指代词且有历史");
        }

        // ------------------------------------------------------------
        // 规则 5：口语化改写。"退货的钱多久到" → "退款到账时效"。
        // 打分制：口语词 +2，缺标点 +1，代词开头 +1。≥2 触发 REWRITE。
        // ------------------------------------------------------------
        int slangScore = scoreColloquial(trimmed);
        if (slangScore >= 2) {
            return RewriteDecision.rewrite("口语化打分=" + slangScore);
        }

        // ------------------------------------------------------------
        // 默认：规范问句直接检索，省 LLM 调用。
        // ------------------------------------------------------------
        return RewriteDecision.skip("规范问句");
    }

    // ============================================================
    // 私有判定方法
    // ============================================================

    /** 多意图判定：按连接词切分，子句数 ≥ 2 且每子句含实词。 */
    private boolean isMultiIntent(String query) {
        String[] clauses = query.split(MULTI_INTENT_SPLIT_REGEX);
        long meaningfulClauses = Arrays.stream(clauses)
                .map(String::trim)
                .filter(c -> c.length() > 3)
                .filter(c -> c.matches(".*[\\p{IsHan}a-zA-Z]{2,}.*"))  // 含至少 2 个连续字母/汉字（实词）
                .count();
        return meaningfulClauses >= 2;
    }

    /** 是否含指代词（说明需要历史消解）。 */
    private boolean containsCoreference(String query) {
        for (String word : COREFERENCE_WORDS) {
            if (query.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 口语化打分（启发式组合，无需 NLP 分词）。
     *
     * <p>评分规则：</p>
     * <ul>
     *   <li>含高权重口语词（"咋/搞/那个啥"）→ +2</li>
     *   <li>缺标点且长度 8~25（典型口语短句）→ +1</li>
     *   <li>代词开头无明确宾语（"我的...""那个..."）→ +1</li>
     * </ul>
     *
     * <p>≥2 触发 REWRITE。这个阈值经验值：实测能放过"退货政策是什么"（0 分），
     * 抓住"退货的钱咋退"（3 分）。</p>
     */
    private int scoreColloquial(String query) {
        int score = 0;

        // 维度 1：口语词
        for (String word : SLANG_WORDS) {
            if (query.contains(word)) {
                score += 2;
                break;  // 命中一个就够，避免叠加
            }
        }

        // 维度 2：缺标点 + 典型口语长度
        boolean hasPunctuation = query.matches(".*[。?？!,!、；;].*");
        if (!hasPunctuation && query.length() >= 8 && query.length() <= 25) {
            score += 1;
        }

        // 维度 3：代词开头无明确宾语
        if (query.matches("^(我的|那个|这个|那个啥).{0,15}$")) {
            score += 1;
        }

        return score;
    }
}
