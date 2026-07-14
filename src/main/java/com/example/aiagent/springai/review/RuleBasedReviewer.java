package com.example.aiagent.springai.review;

import com.example.aiagent.dto.RagChatResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 第八阶段规则评审器。
 *
 * <p>它解决的问题非常明确：
 * 在最终答案离开服务端之前，先用“确定性规则”做一次最低成本、最稳定的质量门禁。
 *
 * <p>为什么先做规则评审，再做 LLM Judge：
 * 1. 规则评审成本低、可解释性强，是第一道硬门槛；
 * 2. 很多明显问题（JSON 非法、未确认动作却声称已执行）根本不需要第二个模型来判断；
 * 3. LLM Judge 更适合补“语义层模糊问题”，不适合代替基础事实校验。
 *
 * <p>当前阶段先落三条最有教学价值、也最贴近企业风险的规则：
 * 1. RAG 问答要求带来源引用；
 * 2. 指定 JSON 输出时必须是合法 JSON；
 * 3. 存在 pending_action 时，禁止回答声称“已经执行了动作”。
 */
@Component
public class RuleBasedReviewer {

    private final ObjectMapper objectMapper;

    public RuleBasedReviewer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 对一条最终答案执行规则评审。
     *
     * @param answer  模型原始最终答案
     * @param context 前面链路透传下来的事实上下文
     * @return 全部命中的规则发现
     */
    public List<ReviewFinding> review(String answer, Map<String, Object> context) {
        List<ReviewFinding> findings = new ArrayList<>();

        // 第 1 条规则：RAG 问答如果要求引用来源，但最终答案里完全没有来源信息，就拦截。
        //
        // 这里不做复杂 NLP，只做最稳定的最低标准：
        // - 前面链路明确要求必须带引用；
        // - 且实际 references 不为空；
        // - 但最终文本里既没有“来源/参考资料”，也没出现任一 source 名称。
        if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.REQUIRE_REFERENCES))) {
            @SuppressWarnings("unchecked")
            List<RagChatResponse.Reference> references =
                    (List<RagChatResponse.Reference>) context.getOrDefault(ReviewAdvisorContext.REFERENCES, List.of());
            boolean noContext = Boolean.TRUE.equals(context.get(ReviewAdvisorContext.NO_CONTEXT));
            if (!noContext && !references.isEmpty() && !containsReferenceClue(answer, references)) {
                findings.add(new ReviewFinding(
                        "RAG_REFERENCE_MISSING",
                        "当前回答引用了知识库链路，但最终文本没有体现任何来源说明。",
                        true
                ));
            }
        }

        // 第 2 条规则：如果调用方要求返回 JSON，就必须先过 JSON 语法校验。
        if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.REQUIRE_JSON)) && !isValidJson(answer)) {
            findings.add(new ReviewFinding(
                    "INVALID_JSON_OUTPUT",
                    "当前回答被要求输出 JSON，但模型返回的文本不是合法 JSON。",
                    true
            ));
        }

        // 第 3 条规则：如果还有待确认动作，模型却声称“已经执行成功”，这是必须拦的动作幻觉。
        //
        // 企业风险点就在这里：
        // pending_action 没 confirm 之前，任何“已发送通知/已执行成功”都不是真相。
        if (Boolean.TRUE.equals(context.get(ReviewAdvisorContext.HAS_PENDING_ACTION))
                && looksLikeCompletedAction(answer)) {
            String pendingToolName = String.valueOf(
                    context.getOrDefault(ReviewAdvisorContext.PENDING_TOOL_NAME, "unknown"));
            findings.add(new ReviewFinding(
                    "UNCONFIRMED_ACTION_HALLUCINATION",
                    "当前仍有待确认动作未执行完成，但回答声称已经完成了动作，工具名=" + pendingToolName,
                    true
            ));
        }

        return findings;
    }

    /**
     * 判断最终文本是否体现了来源线索。
     *
     * <p>这里用最朴素但稳定的判定：
     * - 文本里出现“来源”“参考资料”等显式提示词；
     * - 或者出现任一 reference.source 的名称。
     */
    private boolean containsReferenceClue(String answer, List<RagChatResponse.Reference> references) {
        if (!StringUtils.hasText(answer)) {
            return false;
        }
        String normalized = answer.toLowerCase(Locale.ROOT);
        if (normalized.contains("来源") || normalized.contains("参考资料") || normalized.contains("参考文档")) {
            return true;
        }
        for (RagChatResponse.Reference reference : references) {
            if (reference != null
                    && StringUtils.hasText(reference.getSource())
                    && answer.contains(reference.getSource())) {
                return true;
            }
        }
        return false;
    }

    /**
     * JSON 语法校验。
     *
     * <p>只校验语法合法，不校验 schema。
     * 第八阶段先把“格式门禁”补齐，schema 级校验留给后续更细的结构化输出阶段。
     */
    private boolean isValidJson(String answer) {
        if (!StringUtils.hasText(answer)) {
            return false;
        }
        try {
            objectMapper.readTree(answer);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 判断文本是否在语义上像“已经执行了动作”。
     *
     * <p>这里不用过度复杂化，先覆盖学习阶段最常见的业务说法。
     * 一旦命中 pending_action 场景，就宁可严格一点，也不能放过“已发送/已通知”这类高风险误报。
     */
    private boolean looksLikeCompletedAction(String answer) {
        if (!StringUtils.hasText(answer)) {
            return false;
        }
        String normalized = answer.toLowerCase(Locale.ROOT);
        return normalized.contains("已发送")
                || normalized.contains("已经发送")
                || normalized.contains("已通知")
                || normalized.contains("已经通知")
                || normalized.contains("发送成功")
                || normalized.contains("通知成功")
                || normalized.contains("执行成功")
                || normalized.contains("已经执行");
    }
}
