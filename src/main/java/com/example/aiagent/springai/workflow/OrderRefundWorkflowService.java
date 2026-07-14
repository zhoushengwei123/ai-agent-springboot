package com.example.aiagent.springai.workflow;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.service.PendingActionService;
import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowRequest;
import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowResponse;
import com.example.aiagent.springai.workflow.dto.WorkflowStepTrace;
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
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 第七阶段核心：订单退款 Workflow Orchestrator。
 *
 * <p>这不是第 6 阶段 `SpringAiApprovalAgentService` 的再包装，而是“控制权重心”的变化：</p>
 * <ul>
 *   <li>第 6 阶段：主流程仍由 Agent 循环驱动，审批只是插入一个中断点</li>
 *   <li>第 7 阶段：主流程改由后端 StateGraph 驱动，Agent 只做资格判断与结果润色</li>
 * </ul>
 *
 * <p>也就是说，复杂企业流程不再靠 prompt 硬凑，而是拆成：
 * 查询订单 → 查规则 → 判断资格 → 查客户 → 查模板 → 审批 → 通知 → 总结
 * 这样每一步都有明确状态，也就能 checkpoint、重试和恢复。</p>
 */
@Slf4j
@Service
public class OrderRefundWorkflowService {

    static final String STEP_QUERY_ORDER = "query_order";
    static final String STEP_QUERY_POLICY = "query_refund_policy";
    static final String STEP_EVALUATE = "evaluate_eligibility";
    static final String STEP_QUERY_CUSTOMER = "query_customer";
    static final String STEP_QUERY_TEMPLATE = "query_notification_template";
    static final String STEP_PREPARE_NOTIFICATION = "prepare_notification";
    static final String STEP_SEND_NOTIFICATION = "send_notification";
    static final String STEP_SUMMARIZE = "summarize_result";

    private final ConversationService conversationService;
    private final AgentRunService agentRunService;
    private final PendingActionService pendingActionService;
    private final OrderRefundWorkflowToolFacade toolFacade;
    private final OrderRefundWorkflowLlmService llmService;
    private final OrderRefundWorkflowCheckpointStore checkpointStore;
    private final ObjectMapper objectMapper;
    private final CompiledGraph<OrderRefundWorkflowState> compiledGraph;

    public OrderRefundWorkflowService(ConversationService conversationService,
                                      AgentRunService agentRunService,
                                      @Lazy PendingActionService pendingActionService,
                                      OrderRefundWorkflowToolFacade toolFacade,
                                      OrderRefundWorkflowLlmService llmService,
                                      OrderRefundWorkflowCheckpointSaver checkpointSaver,
                                      OrderRefundWorkflowCheckpointStore checkpointStore,
                                      AgentProperties agentProperties,
                                      ObjectMapper objectMapper) throws Exception {
        this.conversationService = conversationService;
        this.agentRunService = agentRunService;
        this.pendingActionService = pendingActionService;
        this.toolFacade = toolFacade;
        this.llmService = llmService;
        this.checkpointStore = checkpointStore;
        this.objectMapper = objectMapper;
        this.compiledGraph = buildGraph(checkpointSaver, agentProperties.getMaxIterations());
    }

    /**
     * 启动退款工作流。
     *
     * 这是 `POST /api/v2/workflow/order-refund` 背后真正的业务入口。
     * 它负责把一次“用户请求判断订单是否可退款，并在可退款时通知客户”的需求，
     * 转换成一条可 checkpoint、可恢复、可审计的 Workflow 运行记录。
     *
     * 这段方法表面上只有几十行，但它串起来了四类关键动作：
     * 1. 标准化输入：把 orderNo、userMessage 整理成稳定的工作流输入
     * 2. 建立运行上下文：创建 conversation + agent_run，让后续每一步都有归属
     * 3. 触发 StateGraph 执行：让 LangGraph4j 从 START 开始按节点推进
     * 4. 判断当前停在哪：要么已经跑完，要么在 `send_notification` 前被 interrupt 暂停
     *
     * 为什么 `start(...)` 不直接返回“最终一定完成”的结果：
     * 因为这个 Workflow 是人为设计成“可中断”的。
     * 当图走到发送通知前，系统会故意先停下来，转成人工确认，这就是企业流程里常见的
     * human-in-the-loop 模式。
     *
     * @param request Controller 已完成基础校验后的启动参数
     * @return 当前这次工作流运行的最新结果；可能已完成，也可能阻塞在人工确认
     */
    @Transactional
    public OrderRefundWorkflowResponse start(OrderRefundWorkflowRequest request) {
        // 第 1 步：标准化 orderNo，保证后面查订单时使用统一格式。
        // 例如用户传了 " o1001 "，这里会整理成 "O1001"。
        // 这样做的目的不是“好看”，而是避免同一订单号因为大小写或空格差异导致查不到。
        String normalizedOrderNo = normalizeOrderNo(request.orderNo());

        // 第 2 步：准备用户消息。
        // 如果前端没有传原始 userMessage，就由后端补一条默认文案。
        // 这样图中的 LLM 节点始终都能拿到一份“用户是怎么提需求的”上下文。
        String userMessage = StringUtils.hasText(request.userMessage())
                ? request.userMessage().trim()
                : "帮我看一下订单 " + normalizedOrderNo + " 是否能退款，如果能就通知客户。";

        // 第 3 步：解析 / 创建 conversationId，并把本轮用户话术写入会话历史。
        // 为什么 Workflow 也要维护 conversation：
        // - 对用户侧来说，它仍然是一段连续会话，不是孤立任务
        // - 对后续审计 / 复盘来说，需要知道这次工作流是被哪句话触发的
        String conversationId = conversationService.resolveConversationId(request.conversationId(), userMessage);
        conversationService.addMessage(conversationId, "user", userMessage);

        // 第 4 步：创建一条新的 agent_run。
        // 第七阶段虽然已经进入 Workflow 编排，但项目里“任务运行主账”仍统一落在 agent_run。
        // 这样前 6 个阶段和第 7 阶段在运行态管理上保持同一套总账模型。
        AgentRunEntity run = agentRunService.createRun(conversationId);

        // 第 5 步：构造 LangGraph4j 的线程配置。
        // 这里把 runId 作为 threadId 使用，含义是：
        // “这次工作流的 checkpoint / 恢复链路，都绑定到这条 agent_run 记录上”。
        RunnableConfig config = runnableConfig(run.getId());

        try {
            // 第 6 步：正式启动图执行。
            // buildInitialInput(...) 会把 runId、conversationId、orderNo、userMessage、
            // 以及 8 个初始步骤快照一起喂给图，作为初始状态。
            compiledGraph.invoke(buildInitialInput(run.getId(), conversationId, normalizedOrderNo, userMessage), config);

            // 第 7 步：执行结束后读取图的最新状态快照。
            // 注意这里的“结束”不一定意味着整个业务完成，也可能只是执行到了 interrupt 点。
            StateSnapshot<OrderRefundWorkflowState> snapshot = compiledGraph.getState(config);

            // 第 8 步：判断是不是停在 `send_notification` 之前。
            // 这是本工作流的关键设计：
            // CompileConfig.interruptBefore(STEP_SEND_NOTIFICATION) 会让图在进入发通知节点前先暂停。
            // 如果 next() 是 send_notification，说明：
            // - 前面的资格判断、模板准备都已完成
            // - 现在该转成 pending_action，等待人工确认
            if (STEP_SEND_NOTIFICATION.equals(snapshot.next())) {
                return buildBlockedResponse(run.getId(), conversationId, snapshot.state(), config);
            }

            // 第 9 步：如果没有卡在人工确认节点，说明图已经自然走到终点。
            // 这时把最终状态翻译成 API Response，并顺手把 run 标记为 DONE。
            return finishRunFromSnapshot(run.getId(), conversationId, snapshot.state());
        } catch (Exception exception) {
            // 第 10 步：任何异常都统一把 run 标记为 FAILED，再往外抛。
            // 这样外层即使看到异常，数据库里也已经有了可审计的失败状态，
            // 不会出现“接口报错了，但 run 还挂在 RUNNING”的脏状态。
            agentRunService.markFinished(run.getId(), AgentRunService.STATUS_FAILED, null, exception.getMessage());
            throw new IllegalStateException("订单退款 Workflow 执行失败，runId=" + run.getId(), exception);
        }
    }

    /**
     * 用户确认后执行动作，并返回恢复后的最新状态。
     *
     * <p>真正的 resume 触发点仍然走 `PendingActionService.confirm()`，因为：
     * 1. 动作执行、审计日志、状态流转这些既有逻辑已经在那边收口；
     * 2. confirm 成功后它会自动回调本类的 `resumeAfterApproval(...)`；
     * 3. 这里则只负责把确认后的最终 `agent_run` 状态重新翻译成 API 响应。</p>
     *
     * 这意味着本方法不是“自己恢复图”，而是“借助既有确认体系完成动作执行后，
     * 再把恢复后的最终结果读出来返回给接口调用方”。
     *
     * @param pendingActionId 待确认动作主键
     * @return 确认后的最新工作流状态
     */
    @Transactional
    public OrderRefundWorkflowResponse confirm(Long pendingActionId) {
        // 第 1 步：走统一的 PendingAction 确认入口。
        // 这里会完成：
        // - 待确认动作状态流转
        // - 真实工具执行（这里是 sendNotification）
        // - 审计日志落库
        // - 成功后回调本类的 resumeAfterApproval(...)
        PendingActionEntity entity = pendingActionService.confirm(pendingActionId);

        // 第 2 步：从 pending_action 反查它归属的 agent_run。
        // 如果拿不到 runId，说明这不是订单退款 Workflow 体系生成的待确认动作。
        Long runId = entity.getAgentRunId();
        if (runId == null) {
            throw new IllegalArgumentException("该 pending_action 不属于退款 Workflow，id=" + pendingActionId);
        }

        // 第 3 步：如果动作执行本身失败，直接把整条 Workflow run 标记失败。
        // 这里的失败不是“确认动作失败”，而是“图外的真实通知动作执行失败”。
        // 这类错误不能继续总结成成功结果，必须明确进入 FAILED。
        if ("FAILED".equals(entity.getStatus())) {
            failWorkflowRun(runId, "通知执行失败：" + entity.getErrorMessage(), true);
        }

        // 第 4 步：把当前 run 的状态重新装配成对外响应。
        // 正常情况下，成功确认后 resumeAfterApproval(...) 已经把图推进到 DONE；
        // 如果中途失败，这里则会返回 FAILED 的最终状态。
        return buildResponseFromRun(runId);
    }

    /**
     * `PendingActionService.confirm()` 成功执行 `sendNotification` 后，会回调本方法恢复 Workflow。
     *
     * <p>恢复技巧是第七阶段最值得讲清楚的地方：</p>
     * <ol>
     *   <li>Graph 在 `send_notification` 节点前被 interrupt，checkpoint 里保存了“下一步就是发通知”</li>
     *   <li>真实通知由人工确认后在图外执行</li>
     *   <li>恢复时不再回头执行该节点，而是用 `updateState(..., asNode="send_notification")`
     *       把“通知结果”写回状态，并把指针直接推进到 `summarize_result`</li>
     * </ol>
     *
     * 这是整个 human-in-the-loop Workflow 的恢复核心。
     * 如果这里理解了，就理解了“为什么 Workflow 可以中断后继续，而不是从头重跑”。
     */
    public void resumeAfterApproval(Long runId,
                                    String toolCallId,
                                    String toolName,
                                    String observation) {
        // toolCallId / toolName 是动作执行回调时带回来的上下文，
        // 当前版本恢复逻辑主要依赖 runId 和 observation。
        // 这里保留完整签名，是为了和 PendingActionService 的通用回调协议对齐。
        RunnableConfig config = runnableConfig(runId);

        // 第 1 步：读取当前图快照。
        // 此时快照应当仍停留在 `send_notification` 前的 interrupt 状态。
        StateSnapshot<OrderRefundWorkflowState> snapshot = compiledGraph.getState(config);

        try {
            // 第 2 步：先把“发送通知”这一步的展示状态更新为 COMPLETED。
            // 这里更新的是给前端 / 文档 / 审计看的步骤轨迹，不是 LangGraph4j 内部节点本身。
            List<WorkflowStepTrace> steps = markStepStatus(
                    readSteps(snapshot.state()),
                    STEP_SEND_NOTIFICATION,
                    "COMPLETED",
                    "通知已执行，等待总结结果"
            );

            // 第 3 步：把图外执行出来的 observation 写回图状态。
            // updateState(..., STEP_SEND_NOTIFICATION) 的关键含义是：
            // “假装 send_notification 这个节点刚刚执行完，并把这些字段作为它的产出”。
            // 这样图的下一跳就能自然进入 summarize_result，而不是重新回去发通知。
            RunnableConfig updatedConfig = compiledGraph.updateState(
                    config,
                    Map.of(
                            OrderRefundWorkflowState.NOTIFICATION_RESULT, readJsonObject(observation),
                            OrderRefundWorkflowState.STEPS, toRawStepList(steps)
                    ),
                    STEP_SEND_NOTIFICATION
            );

            // 第 4 步：同步保存步骤快照，并把 run 状态改回 RUNNING。
            // 因为它之前是 BLOCKED_ON_CONFIRM，现在人工确认已经完成，应该恢复成继续执行中。
            checkpointStore.saveSteps(runId, steps);
            agentRunService.markRunning(runId);

            // 第 5 步：从更新后的 checkpoint 位置继续推动图执行。
            // 这里传 null input 是因为恢复时不需要新初始输入，图会直接使用 checkpoint 中的状态。
            compiledGraph.invoke((Map<String, Object>) null, updatedConfig);

            // 第 6 步：执行完成后重新取最终快照，再统一走 finishRunFromSnapshot 收口。
            StateSnapshot<OrderRefundWorkflowState> finishedSnapshot = compiledGraph.getState(config);
            finishRunFromSnapshot(runId, snapshot.state().conversationId(), finishedSnapshot.state());
        } catch (Exception exception) {
            // 第 7 步：恢复链路出错时，必须显式标记 FAILED。
            // 否则 run 会永远停在 BLOCKED 或 RUNNING，用户无法判断真实结果。
            failWorkflowRun(runId, "Workflow 恢复失败：" + exception.getMessage(), false);
        }
    }

    /**
     * 从当前 `agent_run` 构造对外响应。
     *
     * 这是 Controller.confirm(...) 最终返回结果前的“翻译层”：
     * 数据库存的是 run / pending_action / step snapshot，
     * API 对外暴露的是一个结构化的 `OrderRefundWorkflowResponse`。
     */
    public OrderRefundWorkflowResponse buildResponseFromRun(Long runId) {
        // 第 1 步：先读取总账 run，再读取步骤快照。
        AgentRunEntity run = agentRunService.getById(runId);
        List<WorkflowStepTrace> steps = checkpointStore.loadSteps(runId);

        // 第 2 步：如果 run 还处于 BLOCKED_ON_CONFIRM，就按“等待确认”语义组装响应。
        // 这里需要补查最新的 pending_action，因为前端继续调用 confirm 时要用它的 id。
        if (AgentRunService.STATUS_BLOCKED.equals(run.getStatus())) {
            PendingActionEntity pendingAction = pendingActionService.getLatestPendingByRunId(runId);
            return new OrderRefundWorkflowResponse(
                    run.getConversationId(),
                    runId,
                    pendingAction == null ? "等待人工确认" : pendingAction.getConfirmMessage(),
                    AgentRunService.STATUS_BLOCKED,
                    false,
                    pendingAction != null,
                    pendingAction == null ? null : pendingAction.getId(),
                    steps
            );
        }

        // 第 3 步：非 BLOCKED 场景统一按终态响应处理。
        // DONE 时 answer 取 finalAnswer；
        // FAILED 时 finalAnswer 往往为空，需要退回用 errorMessage 告知用户。
        String answer = StringUtils.hasText(run.getFinalAnswer()) ? run.getFinalAnswer() : run.getErrorMessage();
        boolean finished = AgentRunService.STATUS_DONE.equals(run.getStatus()) || AgentRunService.STATUS_FAILED.equals(run.getStatus());
        return new OrderRefundWorkflowResponse(
                run.getConversationId(),
                runId,
                answer,
                run.getStatus(),
                finished,
                false,
                null,
                steps
        );
    }

    private CompiledGraph<OrderRefundWorkflowState> buildGraph(OrderRefundWorkflowCheckpointSaver checkpointSaver,
                                                               int recursionLimit) throws Exception {
        StateGraph<OrderRefundWorkflowState> graph = new StateGraph<>(OrderRefundWorkflowState::new);

        graph.addNode(STEP_QUERY_ORDER, AsyncNodeAction.node_async(state -> Map.of(
                OrderRefundWorkflowState.ORDER_INFO, toolFacade.queryOrder(state.orderNo()),
                OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                        readSteps(state),
                        STEP_QUERY_ORDER,
                        "COMPLETED",
                        "订单信息查询完成"
                ))
        )));

        graph.addNode(STEP_QUERY_POLICY, AsyncNodeAction.node_async(state -> Map.of(
                OrderRefundWorkflowState.REFUND_POLICY, toolFacade.queryRefundPolicyKnowledge(),
                OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                        readSteps(state),
                        STEP_QUERY_POLICY,
                        "COMPLETED",
                        "退款规则检索完成"
                ))
        )));

        graph.addNode(STEP_EVALUATE, AsyncNodeAction.node_async(state -> {
            OrderRefundDecision decision = llmService.decideEligibility(
                    state.userMessage(),
                    state.map(OrderRefundWorkflowState.ORDER_INFO),
                    state.map(OrderRefundWorkflowState.REFUND_POLICY)
            );

            List<WorkflowStepTrace> steps = markStepStatus(
                    readSteps(state),
                    STEP_EVALUATE,
                    "COMPLETED",
                    decision.reason()
            );

            if (!decision.eligible()) {
                steps = markStepStatus(steps, STEP_QUERY_CUSTOMER, "SKIPPED", "退款资格不满足，跳过客户查询");
                steps = markStepStatus(steps, STEP_QUERY_TEMPLATE, "SKIPPED", "退款资格不满足，跳过模板检索");
                steps = markStepStatus(steps, STEP_PREPARE_NOTIFICATION, "SKIPPED", "退款资格不满足，跳过通知准备");
                steps = markStepStatus(steps, STEP_SEND_NOTIFICATION, "SKIPPED", "退款资格不满足，不执行通知");
            }

            return Map.of(
                    OrderRefundWorkflowState.REFUND_DECISION, toMap(decision),
                    OrderRefundWorkflowState.STEPS, toRawStepList(steps)
            );
        }));

        graph.addConditionalEdges(
                STEP_EVALUATE,
                AsyncEdgeAction.edge_async(state -> {
                    Map<String, Object> decision = state.map(OrderRefundWorkflowState.REFUND_DECISION);
                    return Boolean.TRUE.equals(decision.get("eligible")) ? "eligible" : "ineligible";
                }),
                Map.of(
                        "eligible", STEP_QUERY_CUSTOMER,
                        "ineligible", STEP_SUMMARIZE
                )
        );

        graph.addNode(STEP_QUERY_CUSTOMER, AsyncNodeAction.node_async(state -> {
            Map<String, Object> orderInfo = state.map(OrderRefundWorkflowState.ORDER_INFO);
            Long customerId = numberToLong(orderInfo.get("customerId"));
            Map<String, Object> customerInfo = customerId == null ? Map.of(
                    "found", false,
                    "message", "订单缺少 customerId，无法继续通知流程"
            ) : toolFacade.queryUser(customerId);

            return Map.of(
                    OrderRefundWorkflowState.CUSTOMER_INFO, customerInfo,
                    OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                            readSteps(state),
                            STEP_QUERY_CUSTOMER,
                            "COMPLETED",
                            Boolean.TRUE.equals(customerInfo.get("found")) ? "客户信息查询完成" : "未查询到客户信息，后续将按兜底方式准备通知"
                    ))
            );
        }));

        graph.addNode(STEP_QUERY_TEMPLATE, AsyncNodeAction.node_async(state -> Map.of(
                OrderRefundWorkflowState.NOTIFICATION_TEMPLATE, toolFacade.queryNotificationTemplateKnowledge(),
                OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                        readSteps(state),
                        STEP_QUERY_TEMPLATE,
                        "COMPLETED",
                        "通知模板检索完成"
                ))
        )));

        graph.addNode(STEP_PREPARE_NOTIFICATION, AsyncNodeAction.node_async(state -> {
            OrderRefundDecision decision = fromMap(
                    state.map(OrderRefundWorkflowState.REFUND_DECISION),
                    OrderRefundDecision.class
            );
            OrderRefundNotificationPlan plan = llmService.buildNotificationPlan(
                    state.userMessage(),
                    state.map(OrderRefundWorkflowState.ORDER_INFO),
                    state.map(OrderRefundWorkflowState.CUSTOMER_INFO),
                    state.map(OrderRefundWorkflowState.NOTIFICATION_TEMPLATE),
                    decision
            );

            return Map.of(
                    OrderRefundWorkflowState.NOTIFICATION_PLAN, toMap(plan),
                    OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                            readSteps(state),
                            STEP_PREPARE_NOTIFICATION,
                            "COMPLETED",
                            "通知方案准备完成，等待人工审批"
                    ))
            );
        }));

        // 这个节点本身不会直接执行。
        // CompileConfig.interruptBefore("send_notification") 会让图在进入该节点前先暂停，
        // 真实通知动作改由 pending_action + 人工确认驱动。
        graph.addNode(STEP_SEND_NOTIFICATION, AsyncNodeAction.node_async(state -> Map.of()));

        graph.addNode(STEP_SUMMARIZE, AsyncNodeAction.node_async(state -> Map.of(
                OrderRefundWorkflowState.FINAL_REPLY, llmService.summarizeResult(state),
                OrderRefundWorkflowState.STEPS, toRawStepList(markStepStatus(
                        readSteps(state),
                        STEP_SUMMARIZE,
                        "COMPLETED",
                        "结果总结完成"
                ))
        )));

        graph.addEdge(GraphDefinition.START, STEP_QUERY_ORDER);
        graph.addEdge(STEP_QUERY_ORDER, STEP_QUERY_POLICY);
        graph.addEdge(STEP_QUERY_POLICY, STEP_EVALUATE);
        graph.addEdge(STEP_QUERY_CUSTOMER, STEP_QUERY_TEMPLATE);
        graph.addEdge(STEP_QUERY_TEMPLATE, STEP_PREPARE_NOTIFICATION);
        graph.addEdge(STEP_PREPARE_NOTIFICATION, STEP_SEND_NOTIFICATION);
        graph.addEdge(STEP_SEND_NOTIFICATION, STEP_SUMMARIZE);
        graph.addEdge(STEP_SUMMARIZE, GraphDefinition.END);

        return graph.compile(CompileConfig.builder()
                .checkpointSaver(checkpointSaver)
                .interruptBefore(STEP_SEND_NOTIFICATION)
                .recursionLimit(Math.max(8, recursionLimit))
                .graphId("order-refund-workflow")
                .build());
    }

    private OrderRefundWorkflowResponse buildBlockedResponse(Long runId,
                                                             String conversationId,
                                                             OrderRefundWorkflowState state,
                                                             RunnableConfig config) throws Exception {
        // 第 1 步：从图状态里取出通知方案。
        // 能走到这里说明前面的资格判断、客户信息、模板准备都已经完成，
        // 并且 LLM 已经生成了一份待发送通知计划。
        OrderRefundNotificationPlan plan = fromMap(
                state.map(OrderRefundWorkflowState.NOTIFICATION_PLAN),
                OrderRefundNotificationPlan.class
        );

        // 第 2 步：把通知方案整理成 sendNotification 工具真正需要的参数。
        // 这里做一次显式 Map 装配，是为了把“图状态对象”和“工具入参协议”解耦开。
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("recipient", plan.recipient());
        arguments.put("channel", plan.channel());
        arguments.put("templateCode", plan.templateCode());
        arguments.put("message", plan.message());

        // 第 3 步：创建一条 pending_action，交给统一的人工确认体系管理。
        // 这样后面的确认、执行、审计、失败重试逻辑都能复用前面阶段已经打好的基础设施。
        PendingActionEntity pendingAction = pendingActionService.createPendingForRun(
                conversationId,
                runId,
                "workflow-send-notification-" + runId,
                "sendNotification",
                objectMapper.writeValueAsString(arguments),
                buildConfirmMessage(plan)
        );

        // 第 4 步：把工作流可视步骤里的“发送通知”节点标记成 BLOCKED。
        // 这一步非常重要，因为用户界面需要明确展示“不是失败，也不是完成，而是在等人工确认”。
        List<WorkflowStepTrace> steps = markStepStatus(
                readSteps(state),
                STEP_SEND_NOTIFICATION,
                "BLOCKED",
                "已生成通知方案，等待人工确认后执行"
        );

        // 第 5 步：把 pendingActionId 和步骤快照写回图状态。
        // 这么做的目的是让 checkpoint 自身也知道“当前阻塞点对应哪个人工动作”。
        compiledGraph.updateState(config, Map.of(
                OrderRefundWorkflowState.PENDING_ACTION_ID, pendingAction.getId(),
                OrderRefundWorkflowState.STEPS, toRawStepList(steps)
        ));

        // 第 6 步：同步更新外部总账状态与会话消息。
        // 图内状态更新只解决“Workflow 自己知道停住了”，
        // agent_run / conversation 还需要显式更新，才能让 API 和聊天记录一致。
        checkpointStore.saveSteps(runId, steps);
        agentRunService.markBlockedOnConfirm(runId);
        conversationService.addMessage(conversationId, "assistant", pendingAction.getConfirmMessage());

        // 第 7 步：返回一个“需要确认”的 API 响应给前端。
        return new OrderRefundWorkflowResponse(
                conversationId,
                runId,
                pendingAction.getConfirmMessage(),
                AgentRunService.STATUS_BLOCKED,
                false,
                true,
                pendingAction.getId(),
                steps
        );
    }

    private OrderRefundWorkflowResponse finishRunFromSnapshot(Long runId,
                                                              String conversationId,
                                                              OrderRefundWorkflowState state) {
        // 第 1 步：优先从当前图状态读取步骤快照。
        // 正常情况下，图最后一个节点 summarize_result 会把完整步骤一起留在 state 里。
        List<WorkflowStepTrace> steps = readSteps(state);
        if (steps.isEmpty()) {
            // 极少数情况下当前快照里没有 steps，就退回用持久化快照兜底。
            steps = checkpointStore.loadSteps(runId);
        } else {
            // 如果 state 里有最新 steps，就反写回数据库，保证 run 记录和图最终状态一致。
            checkpointStore.saveSteps(runId, steps);
        }

        // 第 2 步：读取最终回复，并把 agent_run 标记为 DONE。
        // 这里 finalReply 是 summarize_result 节点生成的、面向用户的自然语言结果。
        String finalReply = state.finalReply();
        agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, finalReply, null);

        // 第 3 步：把最终回复写入 conversation，保证聊天记录闭环。
        conversationService.addMessage(conversationId, "assistant", finalReply);

        // 第 4 步：组装最终成功响应。
        return new OrderRefundWorkflowResponse(
                conversationId,
                runId,
                finalReply,
                AgentRunService.STATUS_DONE,
                true,
                false,
                null,
                steps
        );
    }

    private void failWorkflowRun(Long runId, String message, boolean overwriteNotificationStep) {
        AgentRunEntity run = agentRunService.getById(runId);
        List<WorkflowStepTrace> steps = checkpointStore.loadSteps(runId);
        if (overwriteNotificationStep) {
            // 某些失败是发生在“发通知”这个动作本身，此时需要把该节点显式改成 FAILED，
            // 否则步骤列表里还停留在 BLOCKED，会和真实执行结果矛盾。
            steps = markStepStatus(steps, STEP_SEND_NOTIFICATION, "FAILED", message);
            checkpointStore.saveSteps(runId, steps);
        }
        agentRunService.markFinished(runId, AgentRunService.STATUS_FAILED, null, message);
        if (StringUtils.hasText(run.getConversationId())) {
            conversationService.addMessage(run.getConversationId(), "assistant", message);
        }
    }

    private Map<String, Object> buildInitialInput(Long runId,
                                                  String conversationId,
                                                  String orderNo,
                                                  String userMessage) {
        // 这里构造的是“图的初始状态”，不是随便拼一个请求 DTO。
        // 后续所有节点读取的数据都从这里开始逐步累积，所以 runId / conversationId /
        // orderNo / userMessage / steps 必须在起点就准备齐全。
        Map<String, Object> input = new LinkedHashMap<>();
        input.put(OrderRefundWorkflowState.RUN_ID, runId);
        input.put(OrderRefundWorkflowState.CONVERSATION_ID, conversationId);
        input.put(OrderRefundWorkflowState.ORDER_NO, orderNo);
        input.put(OrderRefundWorkflowState.USER_MESSAGE, userMessage);
        input.put(OrderRefundWorkflowState.STEPS, toRawStepList(initialSteps()));
        return input;
    }

    private RunnableConfig runnableConfig(Long runId) {
        // 统一把 runId 映射成 LangGraph4j 的 threadId。
        // 这是 checkpoint 能和 agent_run 对齐的关键约定。
        return RunnableConfig.builder()
                .threadId(runId.toString())
                .build();
    }

    private List<WorkflowStepTrace> initialSteps() {
        return List.of(
                new WorkflowStepTrace(STEP_QUERY_ORDER, "查询订单", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_QUERY_POLICY, "检索退款规则", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_EVALUATE, "判断退款资格", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_QUERY_CUSTOMER, "查询客户信息", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_QUERY_TEMPLATE, "检索通知模板", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_PREPARE_NOTIFICATION, "准备通知方案", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_SEND_NOTIFICATION, "发送通知", "PENDING", "等待执行"),
                new WorkflowStepTrace(STEP_SUMMARIZE, "总结处理结果", "PENDING", "等待执行")
        );
    }

    private List<WorkflowStepTrace> markStepStatus(List<WorkflowStepTrace> current,
                                                   String stepCode,
                                                   String status,
                                                   String summary) {
        List<WorkflowStepTrace> updated = new ArrayList<>();
        for (WorkflowStepTrace step : current) {
            if (step.stepCode().equals(stepCode)) {
                updated.add(new WorkflowStepTrace(step.stepCode(), step.stepName(), status, summary));
            } else {
                updated.add(step);
            }
        }
        return updated;
    }

    private List<WorkflowStepTrace> readSteps(OrderRefundWorkflowState state) {
        return state.steps().stream()
                .map(raw -> fromMap(raw, WorkflowStepTrace.class))
                .toList();
    }

    private String normalizeOrderNo(String orderNo) {
        String normalized = orderNo == null ? "" : orderNo.trim();
        if (!StringUtils.hasText(normalized)) {
            throw new IllegalArgumentException("orderNo 不能为空");
        }
        return normalized.toUpperCase(Locale.ROOT);
    }

    private String buildConfirmMessage(OrderRefundNotificationPlan plan) {
        return "即将向客户发送退款通知：\n"
                + "  接收人：" + plan.recipient() + "\n"
                + "  渠道：" + plan.channel() + "\n"
                + "  模板：" + plan.templateCode() + "\n"
                + "  内容：" + plan.message() + "\n"
                + "请确认是否执行？";
    }

    private Map<String, Object> readJsonObject(String json) {
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class));
        } catch (Exception exception) {
            throw new IllegalStateException("通知结果 JSON 解析失败：" + json, exception);
        }
    }

    private List<Map<String, Object>> toRawStepList(List<WorkflowStepTrace> steps) {
        List<Map<String, Object>> rawList = new ArrayList<>();
        for (WorkflowStepTrace step : steps) {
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
}
