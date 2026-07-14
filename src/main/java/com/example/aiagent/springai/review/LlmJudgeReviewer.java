package com.example.aiagent.springai.review;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 第八阶段 LLM-as-Judge 评审器。
 *
 * <p>设计定位：
 * 它不是第一道硬门禁，而是规则评审后的“第二意见”。
 *
 * <p>为什么保留成独立组件，而不是直接写进 ReviewAdvisor：
 * 1. 规则评审和 LLM 评审的职责不同，前者是确定性规则，后者是语义判断；
 * 2. 学习文档里可以清楚对比“硬规则”与“Judge 模型”的边界；
 * 3. 评测链路可以单独开关这层能力，观察它对结果和成本的影响。
 *
 * <p>当前阶段的策略是保守接入：
 * - 默认可关闭；
 * - 即便开启，也只在规则层先通过后再做语义复核；
 * - 一旦 Judge 自己失败，不拖垮主链路，而是降级为空结果。
 */
@Component
public class LlmJudgeReviewer {

    private final ChatClient.Builder chatClientBuilder;

    public LlmJudgeReviewer(ChatClient.Builder chatClientBuilder) {
        this.chatClientBuilder = chatClientBuilder;
    }

    /**
     * 用第二次模型调用对答案做语义复核。
     *
     * @param userQuestion 原始用户问题
     * @param answer       第一次模型输出的最终答案
     * @param context      评审上下文
     * @return 如果 Judge 认为有问题，返回一条评审发现；否则返回空
     */
    public List<ReviewFinding> review(String userQuestion, String answer, Map<String, Object> context) {
        if (!StringUtils.hasText(userQuestion) || !StringUtils.hasText(answer)) {
            return List.of();
        }

        try {
            ChatClient judgeClient = chatClientBuilder.build();

            // 第 1 步：把“问题 + 候选答案 + 关键事实上下文”交给第二个模型评审。
            // 这里不要求它自由发挥，而是明确要求只返回 PASS / FAIL + 一句话原因，
            // 降低 Judge 自己跑偏的概率。
            String result = judgeClient.prompt()
                    .system("""
                            你是一个严格的输出质量评审器。你只判断候选答案是否与已知事实一致。
                            请只返回以下两种格式之一：
                            1. PASS: 原因
                            2. FAIL: 原因
                            不要输出其它内容。
                            """)
                    .user(buildJudgePrompt(userQuestion, answer, context))
                    .call()
                    .content();

            if (!StringUtils.hasText(result)) {
                return List.of();
            }

            String trimmed = result.trim();
            if (trimmed.startsWith("FAIL:")) {
                return List.of(new ReviewFinding(
                        "LLM_JUDGE_REJECTED",
                        trimmed.substring("FAIL:".length()).trim(),
                        false
                ));
            }
            return List.of();
        } catch (Exception ex) {
            // 第八阶段这里选择“Judge 失败不阻断主链路”，
            // 因为我们要区分：
            // - 主链路质量门禁失败
            // - 二次评审器本身偶发失败
            return List.of();
        }
    }

    private String buildJudgePrompt(String userQuestion, String answer, Map<String, Object> context) {
        List<String> facts = new ArrayList<>();
        facts.add("用户问题：" + userQuestion);
        facts.add("候选答案：" + answer);
        facts.add("链路类型：" + context.getOrDefault(ReviewAdvisorContext.CHAIN_TYPE, "unknown"));
        facts.add("是否要求引用来源：" + context.getOrDefault(ReviewAdvisorContext.REQUIRE_REFERENCES, false));
        facts.add("是否要求合法JSON：" + context.getOrDefault(ReviewAdvisorContext.REQUIRE_JSON, false));
        facts.add("是否存在待确认动作：" + context.getOrDefault(ReviewAdvisorContext.HAS_PENDING_ACTION, false));
        Object confirmMessage = context.get(ReviewAdvisorContext.PENDING_CONFIRM_MESSAGE);
        if (confirmMessage != null) {
            facts.add("待确认动作提示：" + confirmMessage);
        }
        return String.join("\n", facts)
                + "\n\n请判断候选答案是否和这些事实一致。";
    }
}
