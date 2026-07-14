package com.example.aiagent.customer.risk.service;

import com.example.aiagent.config.ChatModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * LLM 语义风险判断器（阶段 7 第 2 层风险检测）。
 *
 * <p>这个类用 LLM 补充 {@code RuleBasedIntentRouter}（规则检测）的语义盲区。
 * 规则只能匹配关键词（投诉/12315/曝光），但用户可能用变体表达威胁：
 * 「我要让全网都知道你们怎么骗人的」「走着瞧」「你们等着」——这些没有规则关键词但有威胁语义。</p>
 *
 * <p>调用时机：仅当规则检测<b>未</b>检出 HIGH/CRITICAL 时才调用（省 token）。
 * 如果规则已检出高风险，LLM 层跳过（规则结果优先）。</p>
 *
 * <p>失败降级：LLM 调用失败或返回不可解析时，返回 {@code LlmRiskResult.none()}，
 * 不阻塞主流程——风险判断宁可漏判（规则已兜底），不可误阻塞正常用户。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmRiskAssessor {

    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;

    /**
     * 用 LLM 判断消息是否有隐含的投诉/威胁/舆情风险。
     *
     * <p>调用时机：{@link RiskAssessmentService} 在规则检测未命中 HIGH/CRITICAL 后调用。
     * 返回 {@link LlmRiskResult}，含 riskLevel + reason + riskType。</p>
     *
     * @param messageText 用户消息文本。
     * @return LLM 判断结果；失败时返回 none()（不阻塞主流程）。
     */
    public LlmRiskResult assess(String messageText) {
        if (!StringUtils.hasText(messageText)) {
            return LlmRiskResult.none();
        }
        try {
            String content = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服风险判断助手。判断用户消息是否有隐含的投诉、威胁、舆情或法律风险。
                            风险类型：
                            - COMPLAINT：明确或隐含的投诉意图（如"让全网知道""走着瞧""你们等着"）
                            - ABUSE：辱骂、人身攻击
                            - LEGAL_THREAT：法律威胁（如"找律师""法院见"的变体表达）
                            - REGULATORY：监管投诉（如"投诉到相关部门"的变体）
                            - NONE：无风险

                            输出严格 JSON：{"riskLevel":"NONE|MEDIUM|HIGH|CRITICAL","riskType":"...","reason":"..."}
                            要求：
                            1. 宁可保守（NONE），不可过度标记正常用户为高风险。
                            2. 只有明确的威胁/投诉意图才标 HIGH 或 CRITICAL。
                            3. reason 不超过 50 字。
                            """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                    .user("用户消息：" + messageText)
                    .call()
                    .content();
            return parseResult(content);
        } catch (Exception exception) {
            log.warn("LLM 风险判断失败，降级返回 NONE：{}", exception.getMessage());
            return LlmRiskResult.none();
        }
    }

    /**
     * 解析 LLM 返回的 JSON。
     *
     * <p>LLM 输出可能不严格（多余文本、markdown 代码块），这里做容错提取。</p>
     */
    private LlmRiskResult parseResult(String content) {
        if (!StringUtils.hasText(content)) {
            return LlmRiskResult.none();
        }
        try {
            // 尝试从可能含 markdown 代码块的输出里提取 JSON。
            String json = extractJson(content);
            JsonNode node = objectMapper.readTree(json);
            String riskLevel = node.path("riskLevel").asText("NONE").toUpperCase();
            String riskType = node.path("riskType").asText("NONE").toUpperCase();
            String reason = node.path("reason").asText("");
            // 只接受 HIGH/CRITICAL 作为 LLM 层的升级信号；MEDIUM 及以下不升级（避免过度标记）。
            if ("HIGH".equals(riskLevel) || "CRITICAL".equals(riskLevel)) {
                return new LlmRiskResult(riskLevel, riskType, reason);
            }
            return LlmRiskResult.none();
        } catch (Exception exception) {
            log.warn("LLM 风险判断 JSON 解析失败，降级返回 NONE：content={}", content);
            return LlmRiskResult.none();
        }
    }

    /**
     * 从可能含 markdown 代码块的文本里提取 JSON 对象。
     */
    private String extractJson(String content) {
        String trimmed = content.trim();
        // 去掉 markdown 代码块标记。
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceAll("^```\\w*\\n?", "").replaceAll("\\n?```$", "").trim();
        }
        // 找第一个 { 到最后一个 }。
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }

    /**
     * LLM 风险判断结果。
     *
     * @param riskLevel 风险等级（HIGH/CRITICAL 或 NONE）。
     * @param riskType 风险类型。
     * @param reason LLM 给出的判断原因。
     */
    public record LlmRiskResult(String riskLevel, String riskType, String reason) {
        /** 无风险的空结果（降级用）。 */
        public static LlmRiskResult none() {
            return new LlmRiskResult("NONE", "NONE", "");
        }

        /** 是否检测到风险。 */
        public boolean hasRisk() {
            return !"NONE".equals(riskLevel);
        }
    }
}
