package com.example.aiagent.springai.review;

import java.util.List;

/**
 * ReviewAdvisor 的统一评审结果。
 *
 * <p>职责：
 * 1. 汇总规则评审和 LLM Judge 的判断；
 * 2. 明确告诉上层“最终是否放行”；
 * 3. 当不放行时，给出一个诚实且可直接返回用户的兜底答案。
 *
 * @param approved      是否通过门禁。true=放行原答案；false=改写为 fallbackAnswer
 * @param fallbackAnswer 门禁失败时要返回给用户的诚实兜底文本；通过时可为 null
 * @param findings      全部评审发现
 * @param judgeSummary  LLM Judge 的摘要说明；未启用时可为 null
 */
public record ReviewResult(
        boolean approved,
        String fallbackAnswer,
        List<ReviewFinding> findings,
        String judgeSummary
) {

    /**
     * 通过门禁时的快捷构造方法。
     */
    public static ReviewResult approved(List<ReviewFinding> findings, String judgeSummary) {
        return new ReviewResult(true, null, findings, judgeSummary);
    }

    /**
     * 拒绝放行时的快捷构造方法。
     */
    public static ReviewResult rejected(String fallbackAnswer,
                                        List<ReviewFinding> findings,
                                        String judgeSummary) {
        return new ReviewResult(false, fallbackAnswer, findings, judgeSummary);
    }
}
