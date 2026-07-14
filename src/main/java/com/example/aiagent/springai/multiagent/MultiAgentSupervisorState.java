package com.example.aiagent.springai.multiagent;

import org.bsc.langgraph4j.state.AgentState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 第九阶段最小 supervisor 图的状态对象。
 *
 * <p>为什么第九阶段仍然坚持显式 `State`：
 * 多 Agent 看起来像“多个人对话”，但在工程实现里依然必须收敛成一份共享状态。
 * 如果状态边界不清楚，多 Agent 很快就会变成：
 * - 谁改了什么说不清
 * - 哪一轮决定调用了哪个能力说不清
 * - 为什么超预算/超轮数说不清
 *
 * <p>所以这里刻意把“共享状态”集中定义出来，让你在读代码时能清楚区分：
 * - 哪些字段属于 supervisor 主账
 * - 哪些字段是 worker 临时产出
 * - 哪些字段是约束条件（轮数、token 成本、最终输出者）
 */
public class MultiAgentSupervisorState extends AgentState {

    public static final String RUN_ID = "runId";
    public static final String CONVERSATION_ID = "conversationId";
    public static final String ORDER_NO = "orderNo";
    public static final String USER_MESSAGE = "userMessage";
    public static final String MAX_COLLAB_ROUNDS = "maxCollaborationRounds";
    public static final String MAX_TOKEN_BUDGET = "maxTokenBudget";
    public static final String CURRENT_ROUND = "currentRound";
    public static final String ESTIMATED_TOKENS = "estimatedTokens";
    public static final String NEXT_AGENT = "nextAgent";
    public static final String FINAL_AGENT = "finalAgent";
    public static final String FINAL_ANSWER = "finalAnswer";
    public static final String ORDER_INFO = "orderInfo";
    public static final String RETRIEVAL_INFO = "retrievalInfo";
    public static final String PLAN_INFO = "planInfo";
    public static final String TOOL_INFO = "toolInfo";
    public static final String REVIEW_INFO = "reviewInfo";
    public static final String TRACE = "trace";

    public MultiAgentSupervisorState(Map<String, Object> initData) {
        super(initData);
    }

    public Long runId() {
        return value(RUN_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    public String conversationId() {
        return value(CONVERSATION_ID).map(Object::toString).orElse(null);
    }

    public String orderNo() {
        return value(ORDER_NO).map(Object::toString).orElse("");
    }

    public String userMessage() {
        return value(USER_MESSAGE).map(Object::toString).orElse("");
    }

    public int currentRound() {
        return value(CURRENT_ROUND).map(v -> ((Number) v).intValue()).orElse(0);
    }

    public int maxCollaborationRounds() {
        return value(MAX_COLLAB_ROUNDS).map(v -> ((Number) v).intValue()).orElse(0);
    }

    public int estimatedTokens() {
        return value(ESTIMATED_TOKENS).map(v -> ((Number) v).intValue()).orElse(0);
    }

    public int maxTokenBudget() {
        return value(MAX_TOKEN_BUDGET).map(v -> ((Number) v).intValue()).orElse(0);
    }

    public String nextAgent() {
        return value(NEXT_AGENT).map(Object::toString).orElse("");
    }

    public String finalAgent() {
        return value(FINAL_AGENT).map(Object::toString).orElse("");
    }

    public String finalAnswer() {
        return value(FINAL_ANSWER).map(Object::toString).orElse("");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> map(String key) {
        return value(key)
                .map(Map.class::cast)
                .map(map -> (Map<String, Object>) map)
                .orElseGet(Map::of);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> trace() {
        return value(TRACE)
                .map(List.class::cast)
                .map(list -> (List<Map<String, Object>>) list)
                .orElseGet(ArrayList::new);
    }
}
