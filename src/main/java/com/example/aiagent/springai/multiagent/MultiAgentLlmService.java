package com.example.aiagent.springai.multiagent;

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
 * 第九阶段多 Agent 的“局部智能节点”服务。
 *
 * <p>第九阶段最容易犯的错，是让所有 agent 都变成“随便聊一聊”。
 * 那样虽然看起来像多 Agent，实际上不可控、不可审计、也不好 debug。
 *
 * <p>所以这里故意把每个 agent 的职责压缩成非常窄的 JSON 任务：
 * - Supervisor：只做路由决策
 * - Planner：只做任务拆解
 * - Reviewer：只做结果校验和收尾
 *
 * 这样第九阶段想讲的重点才会清楚：
 * “多 Agent 的价值不在于角色越多越厉害，而在于 supervisor 是否把每个角色边界管住。”
 */
@Component
public class MultiAgentLlmService {

    private final ChatClient chatClient;
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;

    public MultiAgentLlmService(ChatClient.Builder chatClientBuilder,
                                ChatModelProperties chatModelProperties,
                                ObjectMapper objectMapper) {
        this.chatClient = chatClientBuilder.build();
        this.chatModelProperties = chatModelProperties;
        this.objectMapper = objectMapper;
    }

    /**
     * supervisor 的唯一职责：决定下一步让谁干。
     *
     * @param state 当前共享状态
     * @return `PLANNER / RETRIEVER / TOOL / REVIEWER / FINISH`
     */
    public String decideNextAgent(MultiAgentSupervisorState state) {
        String content = chatClient.prompt()
                .system(buildSupervisorSystemPrompt())
                .user(buildSupervisorUserPrompt(state))
                .call()
                .content();
        try {
            JsonNode json = objectMapper.readTree(content);
            String nextAgent = json.path("nextAgent").asText();
            if (!StringUtils.hasText(nextAgent)) {
                throw new IllegalStateException("nextAgent 不能为空");
            }
            return nextAgent.trim().toUpperCase();
        } catch (Exception exception) {
            throw new IllegalStateException("Supervisor 路由输出不是合法 JSON：" + content, exception);
        }
    }

    /**
     * planner 的唯一职责：把当前任务压缩成 2-4 个稳定子任务。
     */
    public Map<String, Object> buildPlan(MultiAgentSupervisorState state) {
        String content = chatClient.prompt()
                .system(buildPlannerSystemPrompt())
                .user(buildPlannerUserPrompt(state))
                .call()
                .content();
        try {
            JsonNode json = objectMapper.readTree(content);
            String objective = json.path("objective").asText();
            List<String> tasks = new ArrayList<>();
            JsonNode tasksNode = json.path("tasks");
            if (tasksNode.isArray()) {
                for (JsonNode item : tasksNode) {
                    if (item.isTextual() && StringUtils.hasText(item.asText())) {
                        tasks.add(item.asText());
                    }
                }
            }
            if (!StringUtils.hasText(objective) || tasks.isEmpty()) {
                throw new IllegalStateException("planner 输出缺少 objective/tasks");
            }
            return Map.of(
                    "objective", objective.trim(),
                    "tasks", tasks,
                    "status", "PLANNED"
            );
        } catch (Exception exception) {
            throw new IllegalStateException("Planner 输出不是合法 JSON：" + content, exception);
        }
    }

    /**
     * reviewer 的职责：
     * 1. 检查当前证据是否足够；
     * 2. 如果足够，由 reviewer 汇总最终答案；
     * 3. 如果不够，要求 supervisor 再调其他 worker。
     */
    public Map<String, Object> reviewAndSummarize(MultiAgentSupervisorState state) {
        String content = chatClient.prompt()
                .system(buildReviewerSystemPrompt())
                .user(buildReviewerUserPrompt(state))
                .call()
                .content();
        try {
            JsonNode json = objectMapper.readTree(content);
            boolean approved = json.path("approved").asBoolean(false);
            String finalAnswer = json.path("finalAnswer").asText();
            String reason = json.path("reason").asText();
            if (!StringUtils.hasText(reason)) {
                throw new IllegalStateException("review reason 不能为空");
            }
            return Map.of(
                    "approved", approved,
                    "reason", reason,
                    "finalAnswer", StringUtils.hasText(finalAnswer) ? finalAnswer.trim() : ""
            );
        } catch (Exception exception) {
            throw new IllegalStateException("Reviewer 输出不是合法 JSON：" + content, exception);
        }
    }

    private String buildSupervisorSystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在扮演多 Agent 系统里的 Supervisor。"
                + "\n你只能做路由决策，不能直接回答用户。"
                + "\n你必须只输出一个合法 JSON 对象，不要输出 Markdown 或解释。"
                + "\nJSON 结构："
                + "\n{"
                + "\n  \"nextAgent\": \"PLANNER 或 RETRIEVER 或 TOOL 或 REVIEWER 或 FINISH\""
                + "\n}"
                + "\n决策规则："
                + "\n1. 缺少 plan 时优先 PLANNER。"
                + "\n2. 缺少退款知识证据时优先 RETRIEVER。"
                + "\n3. 缺少订单事实或客户事实时优先 TOOL。"
                + "\n4. 证据齐全后让 REVIEWER 评审。"
                + "\n5. 只有当 reviewer 已经给出 approved=true 且 finalAnswer 非空时，才能输出 FINISH。";
    }

    private String buildPlannerSystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在扮演 PlannerAgent。"
                + "\n你只负责把任务拆成稳定、可执行的小步骤，不要直接回答用户。"
                + "\n你必须只输出一个合法 JSON 对象。"
                + "\nJSON 结构："
                + "\n{"
                + "\n  \"objective\": \"一句话目标\","
                + "\n  \"tasks\": [\"子任务1\", \"子任务2\", \"子任务3\"]"
                + "\n}";
    }

    private String buildReviewerSystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你现在扮演 ReviewerAgent。"
                + "\n你负责检查多 Agent 产出的事实是否足够支撑最终回答。"
                + "\n你必须只输出一个合法 JSON 对象。"
                + "\nJSON 结构："
                + "\n{"
                + "\n  \"approved\": true 或 false,"
                + "\n  \"reason\": \"一句中文理由\","
                + "\n  \"finalAnswer\": \"给用户的最终中文回答，若证据不足则留空字符串\""
                + "\n}"
                + "\n规则："
                + "\n1. 没有订单事实时不能通过。"
                + "\n2. 没有退款知识证据时不能通过。"
                + "\n3. 不要编造已经调用过的工具结果。"
                + "\n4. 只有在 evidence 足够时，才返回 approved=true。";
    }

    private String buildSupervisorUserPrompt(MultiAgentSupervisorState state) {
        return "当前共享状态：\n" + safeJson(Map.of(
                "currentRound", state.currentRound(),
                "maxRounds", state.maxCollaborationRounds(),
                "estimatedTokens", state.estimatedTokens(),
                "maxTokenBudget", state.maxTokenBudget(),
                "planInfo", state.map(MultiAgentSupervisorState.PLAN_INFO),
                "orderInfo", state.map(MultiAgentSupervisorState.ORDER_INFO),
                "retrievalInfo", state.map(MultiAgentSupervisorState.RETRIEVAL_INFO),
                "toolInfo", state.map(MultiAgentSupervisorState.TOOL_INFO),
                "reviewInfo", state.map(MultiAgentSupervisorState.REVIEW_INFO)
        ));
    }

    private String buildPlannerUserPrompt(MultiAgentSupervisorState state) {
        return "用户请求：\n" + state.userMessage()
                + "\n\n订单号：\n" + state.orderNo()
                + "\n\n请把这项售后分析任务拆成 2-4 个稳定子任务。";
    }

    private String buildReviewerUserPrompt(MultiAgentSupervisorState state) {
        return "请评审下面这份多 Agent 共享状态是否已足够回答用户：\n"
                + safeJson(Map.of(
                "userMessage", state.userMessage(),
                "orderNo", state.orderNo(),
                "planInfo", state.map(MultiAgentSupervisorState.PLAN_INFO),
                "orderInfo", state.map(MultiAgentSupervisorState.ORDER_INFO),
                "retrievalInfo", state.map(MultiAgentSupervisorState.RETRIEVAL_INFO),
                "toolInfo", state.map(MultiAgentSupervisorState.TOOL_INFO)
        ));
    }

    private String safeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("多 Agent prompt 序列化失败", exception);
        }
    }
}
