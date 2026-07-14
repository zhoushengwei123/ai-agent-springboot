package com.example.aiagent.springai.workflow;

import com.example.aiagent.config.ChatModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 第七阶段 Workflow 里的“局部智能节点”。
 *
 * <p>设计边界很刻意：</p>
 * <ul>
 *   <li>LangGraph4j：负责节点顺序、分支、checkpoint、resume</li>
 *   <li>本类：负责单个节点里那一小段必须让模型判断/生成的工作</li>
 * </ul>
 *
 * <p>这样才能体现主纲要求的那句话：
 * “Agent 只在需要判断的步骤出现，主流程由后端 Workflow 控制。”</p>
 */
@Component
public class OrderRefundWorkflowLlmService {

    private final ChatClient chatClient;
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;

    public OrderRefundWorkflowLlmService(ChatClient.Builder chatClientBuilder,
                                         ChatModelProperties chatModelProperties,
                                         ObjectMapper objectMapper) {
        this.chatClient = chatClientBuilder.build();
        this.chatModelProperties = chatModelProperties;
        this.objectMapper = objectMapper;
    }

    public OrderRefundDecision decideEligibility(String userMessage,
                                                 Map<String, Object> orderInfo,
                                                 Map<String, Object> refundPolicyKnowledge) {
        String content = chatClient.prompt()
                .system(buildEligibilitySystemPrompt())
                .user(buildEligibilityUserPrompt(userMessage, orderInfo, refundPolicyKnowledge))
                .call()
                .content();

        try {
            JsonNode json = objectMapper.readTree(content);
            boolean eligible = json.path("eligible").asBoolean(false);
            String reason = json.path("reason").asText();
            if (!StringUtils.hasText(reason)) {
                throw new IllegalStateException("refund reason 不能为空");
            }
            List<String> evidence = new ArrayList<>();
            JsonNode evidenceNode = json.path("evidence");
            if (evidenceNode.isArray()) {
                for (JsonNode item : evidenceNode) {
                    if (item.isTextual() && StringUtils.hasText(item.asText())) {
                        evidence.add(item.asText());
                    }
                }
            }
            return new OrderRefundDecision(eligible, reason, evidence);
        } catch (Exception exception) {
            throw new IllegalStateException("退款判断节点返回的 JSON 不合法：" + content, exception);
        }
    }

    public OrderRefundNotificationPlan buildNotificationPlan(String userMessage,
                                                             Map<String, Object> orderInfo,
                                                             Map<String, Object> customerInfo,
                                                             Map<String, Object> templateKnowledge,
                                                             OrderRefundDecision decision) {
        String content = chatClient.prompt()
                .system(buildNotificationSystemPrompt())
                .user(buildNotificationUserPrompt(userMessage, orderInfo, customerInfo, templateKnowledge, decision))
                .call()
                .content();

        try {
            JsonNode json = objectMapper.readTree(content);
            String recipient = json.path("recipient").asText();
            String channel = json.path("channel").asText();
            String templateCode = json.path("templateCode").asText();
            String message = json.path("message").asText();
            if (!StringUtils.hasText(recipient)
                    || !StringUtils.hasText(channel)
                    || !StringUtils.hasText(templateCode)
                    || !StringUtils.hasText(message)) {
                throw new IllegalStateException("通知方案缺少必填字段");
            }
            return new OrderRefundNotificationPlan(recipient, channel, templateCode, message);
        } catch (Exception exception) {
            throw new IllegalStateException("通知方案节点返回的 JSON 不合法：" + content, exception);
        }
    }

    public String summarizeResult(OrderRefundWorkflowState state) {
        String content = chatClient.prompt()
                .system(buildSummarySystemPrompt())
                .user(buildSummaryUserPrompt(state))
                .call()
                .content();

        if (StringUtils.hasText(content)) {
            return content.trim();
        }

        Map<String, Object> decision = state.map(OrderRefundWorkflowState.REFUND_DECISION);
        boolean eligible = Boolean.TRUE.equals(decision.get("eligible"));
        return eligible
                ? "订单 " + state.orderNo() + " 已判断为可退款，且通知步骤已完成。"
                : "订单 " + state.orderNo() + " 当前不满足退款条件。";
    }

    private String buildEligibilitySystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在只负责“退款资格判断”这一小步。"
                + "\n你必须只输出一个合法 JSON 对象，不要输出 Markdown、代码块或解释文字。"
                + "\nJSON 结构："
                + "\n{"
                + "\n  \"eligible\": true 或 false,"
                + "\n  \"reason\": \"一句中文结论\","
                + "\n  \"evidence\": [\"证据1\", \"证据2\"]"
                + "\n}"
                + "\n判断时只能依据提供的订单信息和退款规则，不要编造平台政策。";
    }

    private String buildNotificationSystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在只负责“生成退款通过通知方案”这一小步。"
                + "\n你必须只输出一个合法 JSON 对象，不要输出 Markdown、代码块或解释文字。"
                + "\nJSON 结构："
                + "\n{"
                + "\n  \"recipient\": \"接收人\","
                + "\n  \"channel\": \"IN_APP\","
                + "\n  \"templateCode\": \"ORDER_REFUND_APPROVED\","
                + "\n  \"message\": \"通知正文\""
                + "\n}"
                + "\n约束："
                + "\n1. 只能使用已经给出的订单事实、客户信息和退款结论。"
                + "\n2. templateCode 固定使用 ORDER_REFUND_APPROVED。"
                + "\n3. channel 固定优先用 IN_APP。"
                + "\n4. message 必须简洁、稳妥、中文。";
    }

    private String buildSummarySystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在只负责“总结退款工作流结果”这一小步。"
                + "\n要求："
                + "\n1. 只输出最终给用户看的中文总结。"
                + "\n2. 先说结论，再给关键原因。"
                + "\n3. 不要暴露内部节点名、checkpoint、pending_action 这些实现术语。";
    }

    private String buildEligibilityUserPrompt(String userMessage,
                                              Map<String, Object> orderInfo,
                                              Map<String, Object> refundPolicyKnowledge) {
        return "用户请求：\n" + userMessage
                + "\n\n订单信息：\n" + safeJson(orderInfo)
                + "\n\n退款规则检索结果：\n" + safeJson(refundPolicyKnowledge)
                + "\n\n请判断该订单当前是否满足退款条件。";
    }

    private String buildNotificationUserPrompt(String userMessage,
                                               Map<String, Object> orderInfo,
                                               Map<String, Object> customerInfo,
                                               Map<String, Object> templateKnowledge,
                                               OrderRefundDecision decision) {
        return "用户请求：\n" + userMessage
                + "\n\n订单信息：\n" + safeJson(orderInfo)
                + "\n\n客户信息：\n" + safeJson(customerInfo)
                + "\n\n通知模板检索结果：\n" + safeJson(templateKnowledge)
                + "\n\n退款结论：\n" + safeJson(Map.of(
                "eligible", decision.eligible(),
                "reason", decision.reason(),
                "evidence", decision.evidence()
        ))
                + "\n\n请生成一份可以发送给客户的退款通过通知方案。";
    }

    private String buildSummaryUserPrompt(OrderRefundWorkflowState state) {
        return "请基于下面的工作流状态总结最终处理结果：\n" + safeJson(state.data());
    }

    private String safeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Workflow LLM Prompt 序列化失败", exception);
        }
    }
}
