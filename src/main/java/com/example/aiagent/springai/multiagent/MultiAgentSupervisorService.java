package com.example.aiagent.springai.multiagent;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorRequest;
import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorResponse;
import com.example.aiagent.springai.multiagent.dto.MultiAgentTraceStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.StateSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 第九阶段核心：最小 supervisor 模式 Multi-Agent 编排服务。
 *
 * <p>这个类要表达的核心思想不是“多 Agent 很高级”，而是相反：
 * 多 Agent 只有在 supervisor 明确管控轮数、成本、白名单和最终出口时，才勉强可用。
 * 如果没有这些硬约束，multi-agent 很容易退化成昂贵、不可控、难审计的提示词套娃。
 *
 * <p>因此本实现刻意做了四层收束：
 * 1. 只有 1 个 supervisor + 4 个窄职责 worker；
 * 2. 每个 worker 只允许做一种事情；
 * 3. 所有输出都回到共享状态，不能私下“聊天”；
 * 4. 最终答案只能由 supervisor 或 reviewer 决定并收口。
 */
@Slf4j
@Service
public class MultiAgentSupervisorService {

    static final String NODE_SUPERVISOR = "supervisor";
    static final String NODE_PLANNER = "planner";
    static final String NODE_RETRIEVER = "retriever";
    static final String NODE_TOOL = "tool";
    static final String NODE_REVIEWER = "reviewer";

    private static final int DEFAULT_TOKEN_BUDGET = 6000;

    private final ConversationService conversationService;
    private final AgentRunService agentRunService;
    private final MultiAgentToolFacade toolFacade;
    private final MultiAgentLlmService llmService;
    private final MultiAgentCheckpointStore checkpointStore;
    private final ObjectMapper objectMapper;
    private final CompiledGraph<MultiAgentSupervisorState> compiledGraph;

    public MultiAgentSupervisorService(ConversationService conversationService,
                                       AgentRunService agentRunService,
                                       MultiAgentToolFacade toolFacade,
                                       MultiAgentLlmService llmService,
                                       MultiAgentCheckpointSaver checkpointSaver,
                                       MultiAgentCheckpointStore checkpointStore,
                                       AgentProperties agentProperties,
                                       ObjectMapper objectMapper) throws Exception {
        this.conversationService = conversationService;
        this.agentRunService = agentRunService;
        this.toolFacade = toolFacade;
        this.llmService = llmService;
        this.checkpointStore = checkpointStore;
        this.objectMapper = objectMapper;
        this.compiledGraph = buildGraph(checkpointSaver, agentProperties.getMaxIterations());
    }

    /**
     * 启动一次最小 supervisor 协作。
     *
     * <p>这里没有实现第六阶段那种“动作型工具确认后恢复”，是刻意收缩边界：
     * 第九阶段要先把 multi-agent 的路由与治理边界讲清楚，再谈动作型工具穿透。
     * 所以当前 worker 白名单只允许：
     * - planner：拆任务
     * - retriever：查知识库
     * - tool：查订单 / 查用户
     * - reviewer：做事实评审和收尾
     */
    @Transactional
    public MultiAgentSupervisorResponse run(MultiAgentSupervisorRequest request) {
        String normalizedOrderNo = normalizeOrderNo(request.orderNo());
        String userMessage = StringUtils.hasText(request.userMessage())
                ? request.userMessage().trim()
                : "帮我分析订单 " + normalizedOrderNo + " 当前是否满足退款条件，并给出处理建议。";

        String conversationId = conversationService.resolveConversationId(request.conversationId(), userMessage);
        conversationService.addMessage(conversationId, "user", userMessage);

        AgentRunEntity run = agentRunService.createRun(conversationId);
        RunnableConfig config = runnableConfig(run.getId());

        try {
            compiledGraph.invoke(buildInitialInput(run.getId(), conversationId, normalizedOrderNo, userMessage), config);
            StateSnapshot<MultiAgentSupervisorState> snapshot = compiledGraph.getState(config);
            return finishRun(run.getId(), conversationId, snapshot.state());
        } catch (Exception exception) {
            agentRunService.markFinished(run.getId(), AgentRunService.STATUS_FAILED, null, exception.getMessage());
            throw new IllegalStateException("多 Agent supervisor 执行失败，runId=" + run.getId(), exception);
        }
    }

    private CompiledGraph<MultiAgentSupervisorState> buildGraph(MultiAgentCheckpointSaver checkpointSaver,
                                                                int maxCollaborationRounds) throws Exception {
        StateGraph<MultiAgentSupervisorState> graph = new StateGraph<>(MultiAgentSupervisorState::new);

        graph.addNode(NODE_SUPERVISOR, AsyncNodeAction.node_async(state -> {
            int nextRound = state.currentRound() + 1;
            List<MultiAgentTraceStep> trace = readTrace(state);

            // 第 0 步：如果上一个 worker（通常是 reviewer）已经给出最终答案，
            // supervisor 这一轮只负责“正式收口”，不应该再被轮数上限拦截。
            // 否则会出现一种很别扭的情况：
            // reviewer 明明已经批准并产出 finalAnswer，
            // 结果 supervisor 刚回来准备结束，就先被 max-rounds 刹车误杀。
            if (StringUtils.hasText(state.finalAnswer())) {
                trace = appendTrace(trace, nextRound, "SUPERVISOR", "finalize-answer",
                        "Supervisor 接收最终答案并结束协作");
                return Map.of(
                        MultiAgentSupervisorState.CURRENT_ROUND, nextRound,
                        MultiAgentSupervisorState.NEXT_AGENT, "FINISH",
                        MultiAgentSupervisorState.TRACE, toRawTrace(trace)
                );
            }

            // 第 1 步：硬性刹车。多 Agent 最大风险就是“越协作越发散”，所以 supervisor 每轮都先检查预算。
            if (nextRound > state.maxCollaborationRounds()) {
                String answer = "本次任务已达到最大协作轮数上限，停止继续分派。"
                        + "结论：大多数此类售后分析任务更适合单 Agent + Workflow，而不是无限扩张为多 Agent。";
                trace = appendTrace(trace, nextRound, "SUPERVISOR", "stop-max-rounds", answer);
                return Map.of(
                        MultiAgentSupervisorState.CURRENT_ROUND, nextRound,
                        MultiAgentSupervisorState.NEXT_AGENT, "FINISH",
                        MultiAgentSupervisorState.FINAL_AGENT, "SUPERVISOR",
                        MultiAgentSupervisorState.FINAL_ANSWER, answer,
                        MultiAgentSupervisorState.TRACE, toRawTrace(trace)
                );
            }

            if (state.estimatedTokens() >= state.maxTokenBudget()) {
                String answer = "本次任务已达到估算 token 成本上限，停止继续协作。"
                        + "结论：多 Agent 的额外讨论成本已经超过这类任务的收益。";
                trace = appendTrace(trace, nextRound, "SUPERVISOR", "stop-token-budget", answer);
                return Map.of(
                        MultiAgentSupervisorState.CURRENT_ROUND, nextRound,
                        MultiAgentSupervisorState.NEXT_AGENT, "FINISH",
                        MultiAgentSupervisorState.FINAL_AGENT, "SUPERVISOR",
                        MultiAgentSupervisorState.FINAL_ANSWER, answer,
                        MultiAgentSupervisorState.TRACE, toRawTrace(trace)
                );
            }

            // 第 2 步：让 supervisor 只做路由，不直接回答问题。
            String nextAgent = llmService.decideNextAgent(state);
            trace = appendTrace(trace, nextRound, "SUPERVISOR", "route-to-" + nextAgent.toLowerCase(Locale.ROOT),
                    "Supervisor 决定下一步交给 " + nextAgent);

            return Map.of(
                    MultiAgentSupervisorState.CURRENT_ROUND, nextRound,
                    MultiAgentSupervisorState.NEXT_AGENT, nextAgent,
                    MultiAgentSupervisorState.ESTIMATED_TOKENS, state.estimatedTokens() + estimateCost(nextAgent, state.userMessage()),
                    MultiAgentSupervisorState.TRACE, toRawTrace(trace)
            );
        }));

        graph.addConditionalEdges(
                NODE_SUPERVISOR,
                AsyncEdgeAction.edge_async(state -> {
                    String nextAgent = state.nextAgent();
                    return switch (nextAgent) {
                        case "PLANNER" -> "planner";
                        case "RETRIEVER" -> "retriever";
                        case "TOOL" -> "tool";
                        case "REVIEWER" -> "reviewer";
                        case "FINISH" -> "finish";
                        default -> "reviewer";
                    };
                }),
                Map.of(
                        "planner", NODE_PLANNER,
                        "retriever", NODE_RETRIEVER,
                        "tool", NODE_TOOL,
                        "reviewer", NODE_REVIEWER,
                        "finish", GraphDefinition.END
                )
        );

        graph.addNode(NODE_PLANNER, AsyncNodeAction.node_async(state -> {
            Map<String, Object> plan = llmService.buildPlan(state);
            List<MultiAgentTraceStep> trace = appendTrace(
                    readTrace(state),
                    state.currentRound(),
                    "PLANNER",
                    "plan-task",
                    "Planner 产出子任务：" + plan.get("tasks")
            );
            return Map.of(
                    MultiAgentSupervisorState.PLAN_INFO, plan,
                    MultiAgentSupervisorState.TRACE, toRawTrace(trace)
            );
        }));

        graph.addNode(NODE_RETRIEVER, AsyncNodeAction.node_async(state -> {
            Map<String, Object> retrieval = toolFacade.queryRefundKnowledge(state.orderNo());
            List<MultiAgentTraceStep> trace = appendTrace(
                    readTrace(state),
                    state.currentRound(),
                    "RETRIEVER",
                    "query-knowledge",
                    "Retriever 查询退款知识库，found=" + retrieval.get("found")
            );
            return Map.of(
                    MultiAgentSupervisorState.RETRIEVAL_INFO, retrieval,
                    MultiAgentSupervisorState.TRACE, toRawTrace(trace)
            );
        }));

        graph.addNode(NODE_TOOL, AsyncNodeAction.node_async(state -> {
            Map<String, Object> orderInfo = state.map(MultiAgentSupervisorState.ORDER_INFO);
            Map<String, Object> toolInfo = state.map(MultiAgentSupervisorState.TOOL_INFO);

            // 第 1 步：优先补订单事实，再补客户事实。
            // 这是“工具白名单 + 工具顺序约束”的体现：tool agent 不是自由选工具，而是按 supervisor 规定补事实缺口。
            if (orderInfo.isEmpty() || !Boolean.TRUE.equals(orderInfo.get("found"))) {
                orderInfo = toolFacade.queryOrder(state.orderNo());
                List<MultiAgentTraceStep> trace = appendTrace(
                        readTrace(state),
                        state.currentRound(),
                        "TOOL",
                        "query-order",
                        "ToolAgent 查询订单，found=" + orderInfo.get("found")
                );
                return Map.of(
                        MultiAgentSupervisorState.ORDER_INFO, orderInfo,
                        MultiAgentSupervisorState.TOOL_INFO, mergeToolInfo(toolInfo, Map.of("orderQueried", true)),
                        MultiAgentSupervisorState.TRACE, toRawTrace(trace)
                );
            }

            Long customerId = numberToLong(orderInfo.get("customerId"));
            Map<String, Object> customerInfo = customerId == null
                    ? Map.of("found", false, "message", "订单缺少 customerId，无法继续查询客户")
                    : toolFacade.queryUser(customerId);
            List<MultiAgentTraceStep> trace = appendTrace(
                    readTrace(state),
                    state.currentRound(),
                    "TOOL",
                    "query-user",
                    "ToolAgent 查询客户信息，found=" + customerInfo.get("found")
            );
            return Map.of(
                    MultiAgentSupervisorState.TOOL_INFO, mergeToolInfo(toolInfo, Map.of(
                            "orderQueried", true,
                            "customerInfo", customerInfo
                    )),
                    MultiAgentSupervisorState.TRACE, toRawTrace(trace)
            );
        }));

        graph.addNode(NODE_REVIEWER, AsyncNodeAction.node_async(state -> {
            Map<String, Object> review = llmService.reviewAndSummarize(state);
            boolean approved = Boolean.TRUE.equals(review.get("approved"));
            String finalAnswer = stringValue(review.get("finalAnswer"));
            List<MultiAgentTraceStep> trace = appendTrace(
                    readTrace(state),
                    state.currentRound(),
                    "REVIEWER",
                    approved ? "approve-answer" : "reject-answer",
                    stringValue(review.get("reason"))
            );

            Map<String, Object> updated = new LinkedHashMap<>();
            updated.put(MultiAgentSupervisorState.REVIEW_INFO, review);
            updated.put(MultiAgentSupervisorState.TRACE, toRawTrace(trace));

            // reviewer 是唯一允许给出最终答案的 worker。
            // 如果它已确认信息充分，就把最终收口权交回 supervisor，并让下一轮直接 FINISH。
            if (approved && StringUtils.hasText(finalAnswer)) {
                updated.put(MultiAgentSupervisorState.NEXT_AGENT, "FINISH");
                updated.put(MultiAgentSupervisorState.FINAL_AGENT, "REVIEWER");
                updated.put(MultiAgentSupervisorState.FINAL_ANSWER, finalAnswer);
            }
            return updated;
        }));

        graph.addEdge(GraphDefinition.START, NODE_SUPERVISOR);
        graph.addEdge(NODE_PLANNER, NODE_SUPERVISOR);
        graph.addEdge(NODE_RETRIEVER, NODE_SUPERVISOR);
        graph.addEdge(NODE_TOOL, NODE_SUPERVISOR);
        graph.addEdge(NODE_REVIEWER, NODE_SUPERVISOR);

        return graph.compile(CompileConfig.builder()
                .checkpointSaver(checkpointSaver)
                .recursionLimit(Math.max(12, maxCollaborationRounds * 3))
                .graphId("minimal-supervisor-multi-agent")
                .build());
    }

    private MultiAgentSupervisorResponse finishRun(Long runId,
                                                   String conversationId,
                                                   MultiAgentSupervisorState state) {
        List<MultiAgentTraceStep> trace = readTrace(state);
        checkpointStore.saveTrace(runId, trace);

        String finalAnswer = state.finalAnswer();
        if (!StringUtils.hasText(finalAnswer)) {
            finalAnswer = "当前多 Agent 协作未形成稳定结论。"
                    + "这正说明很多售后分析类任务更适合单 Agent + Workflow，而不是盲目拆成多 Agent。";
        }

        agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, finalAnswer, null);
        conversationService.addMessage(conversationId, "assistant", finalAnswer);

        return new MultiAgentSupervisorResponse(
                conversationId,
                runId,
                finalAnswer,
                AgentRunService.STATUS_DONE,
                true,
                state.currentRound(),
                state.estimatedTokens(),
                StringUtils.hasText(state.finalAgent()) ? state.finalAgent() : "SUPERVISOR",
                agentWhitelist(),
                trace
        );
    }

    private Map<String, Object> buildInitialInput(Long runId,
                                                  String conversationId,
                                                  String orderNo,
                                                  String userMessage) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put(MultiAgentSupervisorState.RUN_ID, runId);
        input.put(MultiAgentSupervisorState.CONVERSATION_ID, conversationId);
        input.put(MultiAgentSupervisorState.ORDER_NO, orderNo);
        input.put(MultiAgentSupervisorState.USER_MESSAGE, userMessage);
        input.put(MultiAgentSupervisorState.MAX_COLLAB_ROUNDS, 4);
        input.put(MultiAgentSupervisorState.MAX_TOKEN_BUDGET, DEFAULT_TOKEN_BUDGET);
        input.put(MultiAgentSupervisorState.CURRENT_ROUND, 0);
        input.put(MultiAgentSupervisorState.ESTIMATED_TOKENS, 0);
        input.put(MultiAgentSupervisorState.NEXT_AGENT, "PLANNER");
        input.put(MultiAgentSupervisorState.FINAL_AGENT, "");
        input.put(MultiAgentSupervisorState.FINAL_ANSWER, "");
        input.put(MultiAgentSupervisorState.PLAN_INFO, Map.of());
        input.put(MultiAgentSupervisorState.ORDER_INFO, Map.of());
        input.put(MultiAgentSupervisorState.RETRIEVAL_INFO, Map.of());
        input.put(MultiAgentSupervisorState.TOOL_INFO, Map.of());
        input.put(MultiAgentSupervisorState.REVIEW_INFO, Map.of());
        input.put(MultiAgentSupervisorState.TRACE, toRawTrace(List.of()));
        return input;
    }

    private RunnableConfig runnableConfig(Long runId) {
        return RunnableConfig.builder()
                .threadId(runId.toString())
                .build();
    }

    private String normalizeOrderNo(String orderNo) {
        String normalized = orderNo == null ? "" : orderNo.trim();
        if (!StringUtils.hasText(normalized)) {
            throw new IllegalArgumentException("orderNo 不能为空");
        }
        return normalized.toUpperCase(Locale.ROOT);
    }

    private int estimateCost(String nextAgent, String userMessage) {
        int base = Math.max(120, userMessage == null ? 0 : userMessage.length() * 2);
        return switch (nextAgent) {
            case "PLANNER" -> base + 180;
            case "RETRIEVER" -> base + 120;
            case "TOOL" -> base + 80;
            case "REVIEWER" -> base + 220;
            default -> base + 60;
        };
    }

    private Map<String, List<String>> agentWhitelist() {
        Map<String, List<String>> whitelist = new LinkedHashMap<>();
        whitelist.put("SUPERVISOR", List.of("route-only"));
        whitelist.put("PLANNER", List.of("plan-task-only"));
        whitelist.put("RETRIEVER", List.of("queryKnowledge"));
        whitelist.put("TOOL", List.of("queryOrderStatus", "queryUserById"));
        whitelist.put("REVIEWER", List.of("review-and-finalize"));
        return whitelist;
    }

    private List<MultiAgentTraceStep> appendTrace(List<MultiAgentTraceStep> current,
                                                  int round,
                                                  String actor,
                                                  String action,
                                                  String summary) {
        List<MultiAgentTraceStep> updated = new ArrayList<>(current);
        updated.add(new MultiAgentTraceStep(round, actor, action, summary));
        return updated;
    }

    private Map<String, Object> mergeToolInfo(Map<String, Object> current, Map<String, Object> delta) {
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.putAll(current);
        merged.putAll(delta);
        return merged;
    }

    private List<MultiAgentTraceStep> readTrace(MultiAgentSupervisorState state) {
        return state.trace().stream()
                .map(raw -> fromMap(raw, MultiAgentTraceStep.class))
                .toList();
    }

    private List<Map<String, Object>> toRawTrace(List<MultiAgentTraceStep> trace) {
        List<Map<String, Object>> rawList = new ArrayList<>();
        for (MultiAgentTraceStep step : trace) {
            rawList.add(toMap(step));
        }
        return rawList;
    }

    @SuppressWarnings("unchecked")
    private <T> T fromMap(Map<String, Object> raw, Class<T> type) {
        return objectMapper.convertValue(raw, type);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object value) {
        return objectMapper.convertValue(value, Map.class);
    }

    private Long numberToLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && StringUtils.hasText(text)) {
            return Long.parseLong(text);
        }
        return null;
    }

    private String stringValue(Object value) {
        return value == null ? "" : value.toString();
    }
}
