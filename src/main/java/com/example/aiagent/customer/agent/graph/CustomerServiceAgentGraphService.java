package com.example.aiagent.customer.agent.graph;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.agent.eval.service.AgentGraphOnlineEvalService;
import com.example.aiagent.customer.agent.graph.checkpoint.CustomerAgentGraphCheckpointSaver;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphRequest;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskAggregation;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskAggregator;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskCompletenessGate;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskDispatcher;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskPlan;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskResult;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskSpec;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskStatus;
import com.example.aiagent.customer.agent.specialist.CustomerSpecialistAgentProfile;
import com.example.aiagent.customer.agent.specialist.CustomerSpecialistAgentRegistry;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskType;
import com.example.aiagent.customer.agent.orchestration.MultiIntentPlanningService;
import com.example.aiagent.customer.agent.tool.CustomerAgentActionTools;
import com.example.aiagent.customer.agent.tool.CustomerAgentToolContext;
import com.example.aiagent.customer.agent.tool.CustomerAgentTools;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteResult;
import com.example.aiagent.customer.approval.service.AgentGraphResumeCallback;
import com.example.aiagent.customer.approval.entity.CsBusinessActionEntity;
import com.example.aiagent.customer.approval.entity.CsPendingActionEntity;
import com.example.aiagent.customer.approval.mapper.CsBusinessActionMapper;
import com.example.aiagent.customer.approval.mapper.CsPendingActionMapper;
import com.example.aiagent.customer.approval.dto.PendingActionSummary;
import com.example.aiagent.customer.entity.CsConversationEntity;
import com.example.aiagent.customer.entity.CsCustomerEntity;
import com.example.aiagent.customer.entity.CsMessageEntity;
import com.example.aiagent.customer.entity.CsTenantEntity;
import com.example.aiagent.customer.entity.CsTicketEntity;
import com.example.aiagent.customer.intent.IntentAnalysisResponse;
import com.example.aiagent.customer.intent.IntentAnalysisService;
import com.example.aiagent.customer.mapper.CsConversationMapper;
import com.example.aiagent.customer.mapper.CsCustomerMapper;
import com.example.aiagent.customer.mapper.CsMessageMapper;
import com.example.aiagent.customer.mapper.CsTenantMapper;
import com.example.aiagent.customer.mapper.CsTicketMapper;
import com.example.aiagent.customer.retail.dto.RetailOrderDetailResponse;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import com.example.aiagent.customer.ticket.dto.TicketRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketRouteResponse;
import com.example.aiagent.customer.ticket.service.TicketRoutingService;
import com.example.aiagent.service.AgentRunService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.StateSnapshot;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阶段 5.7 客服 AgentGraph 的核心编排服务（第 9.5 阶段完成结构化多意图生产化补强）。
 *
 * <p>这个类把客服 Agent 从阶段 5.5/5.6 的「单轮 ChatClient + 工具」升级为基于 LangGraph4j
 * {@link StateGraph} 的可中断/可恢复/可审计 AgentGraph；第 9.5 阶段又加入 Planner、完整性门禁、
 * 确定性 Dispatcher 和 TaskAggregator，使核心接口不再依赖一次 LLM 自觉处理全部诉求。</p>
 *
 * <h3>核心能力（区别于 5.5/5.6）</h3>
 * <ul>
 *   <li><b>可中断</b>：执行到 ApprovalGate 节点前用 {@code interruptBefore} 暂停，等待用户确认/主管审批。</li>
 *   <li><b>可恢复</b>：确认后用 {@code updateState(config, results, ApprovalGate)} + {@code invoke(null, config)}
 *       从 checkpoint 继续，不从头重跑（复用 workflow 包已验证的 resume 模式）。</li>
 *   <li><b>可审计</b>：每个节点把执行轨迹追加到 state.trace，checkpoint 落到 {@code agent_run.messages_snapshot}。</li>
 * </ul>
 *
 * <h3>当前图结构</h3>
 * <pre>
 * START → IntentRisk → (高风险?) → TicketEscalation → FinalAnswer → END
 *                       (正常?) ↘
 *   MemoryLoad → QueryRewrite → ContextLoad
 *     → MultiIntentPlanner → TaskCompleteness → TaskDispatch → Plan
 *     → ToolExecution（逐 task）→ TaskAggregate → (有 pending?)
 *       ├─ 是 → ApprovalGate → TaskAggregate → RagAnswer → TicketEscalation → FinalAnswer → END
 *       └─ 否 → RagAnswer → TicketEscalation → FinalAnswer → END
 * </pre>
 * ApprovalGate 是唯一的 {@code interruptBefore} 点。
 *
 * <h3>协作对象</h3>
 * <ul>
 *   <li>{@link CustomerAgentTools} / {@link CustomerAgentActionTools} —— ToolExecution 节点复用 5.5/5.6 工具</li>
 *   <li>{@link IntentAnalysisService} / {@link TicketRoutingService} —— IntentRisk 和 TicketEscalation 节点复用</li>
 *   <li>{@link AgentRunService} —— 统一的运行总账（createRun/markBlocked/markRunning/markFinished）</li>
 *   <li>{@link CustomerAgentGraphCheckpointSaver} —— LangGraph4j checkpoint 适配器</li>
 * </ul>
 *
 * <h3>与 5.6 的集成</h3>
 * <p>图的恢复由 {@code BusinessActionExecutor} 在动作执行成功后回调 {@link #resumeAfterApproval(Long)} 触发。
 * 5.6 的 {@code /pending-actions/{id}/confirm} 接口不变，只是在执行成功后多了一步「检查是否要恢复图」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerServiceAgentGraphService implements AgentGraphResumeCallback {

    // ============================================================
    // 节点名常量（图的顶点）
    // ============================================================

    /** 意图与风险识别节点。 */
    public static final String NODE_INTENT_RISK = "intent_risk";
    /**
     * 会话记忆加载节点（阶段 A 新增）。
     * <p>插在 IntentRisk 和 ContextLoad 之间，从 cs_conversation_memory 读槽位和摘要注入 state。</p>
     */
    public static final String NODE_MEMORY_LOAD = "memory_load";
    /**
     * Query 改写节点（query_rewrite 阶段新增）。
     * <p>插在 memory_load 之后、context_load 之前。对 state.userMessage 按特征路由改写：
     * SKIP / REWRITE / DECOMPRESS / DECOMPOSE。改写结果写 state.rewrittenQuery，
     * 供 buildToolUserPrompt 注入 prompt 引导模型调 searchCustomerKnowledge 时用改写后的 query。</p>
     */
    public static final String NODE_QUERY_REWRITE = "query_rewrite";
    /** 上下文加载节点。 */
    public static final String NODE_CONTEXT_LOAD = "context_load";
    /** 计划生成节点。 */
    public static final String NODE_PLAN = "plan";
    /** 第 9.5 阶段：把用户原文拆成强类型 subTasks[]，不执行任何业务工具。 */
    public static final String NODE_MULTI_INTENT_PLANNER = "multi_intent_planner";
    /** 第 9.5 阶段：校验原始诉求覆盖并把遗漏转换为显式追问任务。 */
    public static final String NODE_TASK_COMPLETENESS = "task_completeness_gate";
    /** 第 9.5 阶段：按 taskType 确定性分配 Agent 和 ToolCallback 白名单。 */
    public static final String NODE_TASK_DISPATCH = "task_dispatcher";
    /** 第 9.5 阶段：核对每个 taskId 的终态结果并生成确定性回答骨架。 */
    public static final String NODE_TASK_AGGREGATE = "task_aggregator";
    /** 工具执行节点（复用 5.5/5.6 工具）。 */
    public static final String NODE_TOOL_EXECUTION = "tool_execution";
    /** 审批闸门节点（interruptBefore 此节点）。 */
    public static final String NODE_APPROVAL_GATE = "approval_gate";
    /** RAG 政策回答节点。 */
    public static final String NODE_RAG_ANSWER = "rag_answer";
    /** 工单升级节点。 */
    public static final String NODE_TICKET_ESCALATION = "ticket_escalation";
    /** 最终回答节点。 */
    public static final String NODE_FINAL_ANSWER = "final_answer";

    // ============================================================
    // 业务常量
    // ============================================================

    private static final String STATUS_OPEN = "OPEN";
    private static final String SENDER_TYPE_CUSTOMER = "CUSTOMER";
    private static final String SENDER_TYPE_AI = "AI";
    private static final String MESSAGE_TYPE_TEXT = "TEXT";
    private static final String DEFAULT_CHANNEL_TYPE = "WEB";
    private static final String DEFAULT_RISK_LEVEL = "NONE";
    private static final String DEFAULT_SENTIMENT = "NEUTRAL";
    private static final String EMPTY_JSON = "{}";
    private static final long DEFAULT_KNOWLEDGE_SPACE_ID = 12L;
    private static final int DEFAULT_HISTORY_LIMIT = 12;
    private static final DateTimeFormatter BUSINESS_NO_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final Pattern ORDER_NO_IN_TEXT_PATTERN = Pattern.compile("\\bRO-\\d{6}\\b", Pattern.CASE_INSENSITIVE);

    /**
     * 订单号严格匹配正则（整串校验，用于校验槽位里继承来的 activeOrderNo）。
     * <p>和 {@link com.example.aiagent.customer.agent.tool.CustomerAgentTools} 里的工具层校验一致，
     * 确保记忆槽位的订单号能通过工具层白名单检查。</p>
     */
    private static final Pattern ORDER_NO_PATTERN_STRICT = Pattern.compile("^RO-\\d{6}$", Pattern.CASE_INSENSITIVE);

    /** 阶段 C：跨会话召回的 topK（最终注入 prompt 的相关事件条数上限）。 */
    private static final int MEMORY_RECALL_TOP_K = 5;
    /** 图递归上限，保证 7 节点图在最坏路径下不会无限循环。 */
    private static final int RECURSION_LIMIT = 20;

    private final IntentAnalysisService intentAnalysisService;
    private final TicketRoutingService ticketRoutingService;
    /** 订单归属校验与只读订单事实服务；ContextLoad 用它阻止同租户跨客户订单访问。 */
    private final RetailAfterSalesService retailAfterSalesService;
    /**
     * 阶段 7 风险评估服务（规则+LLM 两层判断 + 落 risk_event + 创建 complaint/escalation）。
     *
     * <p>用 {@code @Lazy} 注入，因为 RiskAssessmentService 间接依赖大量 bean，
     * 且只在 TicketEscalation 节点才用到，懒加载避免启动期循环依赖风险。</p>
     */
    @org.springframework.context.annotation.Lazy
    private final com.example.aiagent.customer.risk.service.RiskAssessmentService riskAssessmentService;
    private final CustomerAgentTools customerAgentTools;
    private final CustomerAgentActionTools customerAgentActionTools;
    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final AgentRunService agentRunService;
    private final CustomerAgentGraphCheckpointSaver checkpointSaver;
    private final CsTenantMapper tenantMapper;
    private final CsCustomerMapper customerMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsTicketMapper ticketMapper;
    private final CsBusinessActionMapper businessActionMapper;
    private final CsPendingActionMapper pendingActionMapper;
    private final ObjectMapper objectMapper;
    /**
     * 会话记忆服务（阶段 A 新增）。
     * <p>读路径在 executeMemoryLoad 调 {@code loadMemoryContext}；写路径在 executeFinalAnswer 末尾的
     * writeConversationMemory 调 {@code upsertSlots}。</p>
     */
    private final com.example.aiagent.customer.memory.service.CustomerAgentMemoryService customerAgentMemoryService;
    /**
     * 长期事件记忆服务（阶段 B 新增）。
     * <p>在 ToolExecution 扫工具结果写 ORDER_QUERIED/RETURN_ELIGIBILITY_CHECKED，
     * 在 TicketEscalation 建单后写 HIGH_RISK_COMPLAINT。</p>
     */
    private final com.example.aiagent.customer.memory.service.CustomerAgentEventMemoryService eventMemoryService;
    /**
     * 阶段 E 新增：长期记忆召回日志服务。
     *
     * <p>MemoryLoad 已经能召回 relatedMemories，但只有 trace 中的“召回 N 条”还不够做生产排查。
     * 本服务把 query、候选事件、采纳 ID、耗时写入 {@code cs_memory_recall_log}，
     * 为后续 Recall@K/Precision@K 评测提供原始数据。</p>
     */
    private final com.example.aiagent.customer.memory.service.MemoryRecallLogService memoryRecallLogService;
    /**
     * AgentGraph 在线自动评估服务。
     *
     * <p>它在每次真实 {@code chatWithGraph} 执行结束后自动记录质量信号，
     * 包括图状态、意图、工具数量、pending_action 数量、trace 数量和动作幻觉风险。
     * 这层解决“生产环境不能人工逐条触发评估”的问题。</p>
     */
    private final AgentGraphOnlineEvalService agentGraphOnlineEvalService;

    /** 第 9.5 阶段：LLM Planner + 规则超时兜底。 */
    private final MultiIntentPlanningService multiIntentPlanningService;
    /** 第 9.5 阶段：任务覆盖和订单白名单完整性门禁。 */
    private final CustomerTaskCompletenessGate customerTaskCompletenessGate;
    /** 第 9.5 阶段：受控 Agent/ToolCallback 路由。 */
    private final CustomerTaskDispatcher customerTaskDispatcher;
    /** 第 9.6 阶段：领域角色协议注册表，防止 role 与 taskType/PROMPT 边界漂移。 */
    private final CustomerSpecialistAgentRegistry customerSpecialistAgentRegistry;
    /** 第 9.5 阶段：逐任务终态核对和部分成功聚合。 */
    private final CustomerTaskAggregator customerTaskAggregator;

    /**
     * Query 改写服务（query_rewrite 阶段新增）。
     *
     * <p>被 {@code executeQueryRewrite} 节点调用。改写 state.userMessage → state.rewrittenQuery，
     * 供 buildToolUserPrompt 注入 prompt 引导模型调 searchCustomerKnowledge。</p>
     */
    private final com.example.aiagent.customer.rag.queryrewrite.QueryRewriteService queryRewriteService;

    /**
     * 编译后的图（单例，构造时一次性编译复用）。
     *
     * <p>为什么单例编译：图的拓扑（节点+边）是静态的，每次请求重建浪费 CPU。
     * checkpoint 通过 threadId（=runId）区分不同请求的状态，所以同一个 CompiledGraph 可以服务多个并发请求。</p>
     */
    private volatile CompiledGraph<CustomerServiceAgentState> compiledGraph;

    /**
     * 懒加载获取编译后的图。
     *
     * <p>图编译可能抛 {@code GraphStateException}（LangGraph4j 的 checked exception），
     * 这里包成 {@link IllegalStateException} 抛出，让调用方不用处理 checked exception。
     * 编译只在第一次调用时发生，后续复用单例。</p>
     */
    private CompiledGraph<CustomerServiceAgentState> compiledGraph() {
        CompiledGraph<CustomerServiceAgentState> graph = compiledGraph;
        if (graph == null) {
            synchronized (this) {
                graph = compiledGraph;
                if (graph == null) {
                    try {
                        graph = buildGraph();
                    } catch (org.bsc.langgraph4j.GraphStateException exception) {
                        throw new IllegalStateException("AgentGraph 编译失败", exception);
                    }
                    compiledGraph = graph;
                }
            }
        }
        return graph;
    }

    // ============================================================
    // 公开入口 1：启动图
    // ============================================================

    /**
     * 启动一次客服 AgentGraph 执行。
     *
     * <p>调用时机：前端或 Apifox 调用 {@code POST /api/v1/cs/agent/chat-graph}。
     * 返回值可能是 {@code DONE}（图一次性走完）或 {@code BLOCKED_ON_CONFIRM}（卡在审批节点）。</p>
     *
     * <p>关键副作用：写用户消息、写 agent_run、可能写 AI 消息、可能创建工单、
     * ToolExecution 节点可能 propose pending_action（5.6 协议，不直接执行业务）。</p>
     *
     * @param request HTTP body 反序列化的启动请求。
     * @return 图执行响应。
     */
    @Transactional
    public AgentGraphResponse start(AgentGraphRequest request) {
        long graphStart = System.currentTimeMillis();
        // 第 1 步：校验租户和客户（和 5.5/5.6 一致的安全边界）。
        requireTenantExists(request.tenantId());
        CsCustomerEntity customer = requireCustomerInTenant(request.tenantId(), request.customerId());

        // 第 2 步：获取或创建会话。
        CsConversationEntity conversation = findOrCreateConversation(request, customer);

        // 第 3 步：执行前置意图识别（用于风控和写消息元数据）。
        IntentAnalysisResponse intent = intentAnalysisService.analyzeText(request.tenantId(), request.messageText());

        // 第 4 步：写入用户消息（先落库，保证可审计）。
        CsMessageEntity userMessage = insertMessage(
                request.tenantId(), conversation.getId(), SENDER_TYPE_CUSTOMER, customer.getId(),
                request.messageText(), false, intent.riskLevel(), intent.intentCode(),
                toJson(Map.of("intentAnalysis", intent, "source", "stage-5.7-agent-graph-user"))
        );
        updateConversationAnalysis(conversation, intent);

        // 第 5 步：创建 agent_run（统一运行总账）。
        com.example.aiagent.entity.AgentRunEntity run = agentRunService.createRun(conversation.getId().toString());

        // 第 6 步：构造图启动配置（threadId = runId，checkpoint 绑定它）。
        RunnableConfig config = runnableConfig(run.getId());

        // 第 7 步：构造初始状态并启动图。
        Map<String, Object> initialInput = buildInitialInput(request, conversation, customer, intent, run.getId(), userMessage.getId());

        try {
            compiledGraph().invoke(initialInput, config);
            // 第 8 步：invoke 结束后读取最新状态快照。
            // 「结束」可能是走到 END，也可能是卡在 interruptBefore(ApprovalGate)。
            StateSnapshot<CustomerServiceAgentState> snapshot = compiledGraph().getState(config);

            // 第 9 步：判断是否卡在 ApprovalGate。
            if (NODE_APPROVAL_GATE.equals(snapshot.next())) {
                agentRunService.markBlockedOnConfirm(run.getId());
                AgentGraphResponse response = buildBlockedResponse(run.getId(), conversation.getId(), snapshot.state(), NODE_APPROVAL_GATE);
                agentGraphOnlineEvalService.recordAfterGraph(request, response, System.currentTimeMillis() - graphStart);
                return response;
            }

            // 第 10 步：未卡审批，说明图已走到 END，标记 DONE 并返回。
            agentRunService.markFinished(run.getId(), AgentRunService.STATUS_DONE, snapshot.state().finalAnswer(), null);
            touchConversation(conversation.getId());
            AgentGraphResponse response = buildDoneResponse(run.getId(), conversation.getId(), snapshot.state());
            agentGraphOnlineEvalService.recordAfterGraph(request, response, System.currentTimeMillis() - graphStart);
            return response;
        } catch (Exception exception) {
            // 第 11 步：任何异常统一标记 FAILED，避免 run 挂在 RUNNING。
            log.warn("AgentGraph 执行失败 runId={}", run.getId(), exception);
            agentRunService.markFinished(run.getId(), AgentRunService.STATUS_FAILED, null, exception.getMessage());
            AgentGraphResponse response = buildFailedResponse(run.getId(), conversation.getId(), exception.getMessage());
            agentGraphOnlineEvalService.recordAfterGraph(request, response, System.currentTimeMillis() - graphStart);
            return response;
        }
    }

    // ============================================================
    // 公开入口 2：审批通过后恢复图
    // ============================================================

    /**
     * HTTP 手动恢复入口的租户安全包装。
     *
     * <p>自动回调发生在可信服务内部，只传 pendingActionId；公开 HTTP 接口还必须验证请求 tenantId 与
     * pending_action、business_action、conversation 三处一致，防止拿到其它租户 ID 后恢复其工作流。</p>
     *
     * @param tenantId HTTP body 中的租户 ID。
     * @param pendingActionId 待审批动作 ID。
     * @return 通过租户校验后的恢复结果。
     */
    public AgentGraphResponse resumeAfterApproval(Long tenantId, Long pendingActionId) {
        CsPendingActionEntity pending = pendingActionMapper.selectById(pendingActionId);
        if (pending == null || !tenantId.equals(pending.getTenantId())) {
            throw new IllegalArgumentException("待审批动作不存在或不属于当前租户 pendingActionId=" + pendingActionId);
        }
        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        if (action == null || !tenantId.equals(action.getTenantId())) {
            throw new IllegalArgumentException("业务动作不存在或不属于当前租户 businessActionId=" + pending.getBusinessActionId());
        }
        CsConversationEntity conversation = conversationMapper.selectById(action.getConversationId());
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw new IllegalArgumentException("动作关联会话不存在或不属于当前租户 conversationId=" + action.getConversationId());
        }
        return resumeAfterApproval(pendingActionId);
    }

    /**
     * 用户确认或主管审批通过后，恢复 AgentGraph 执行。
     *
     * <p>调用时机：{@code BusinessActionExecutor.recordSucceeded} 检测到 business_action 关联的 agent_run
     * 处于 BLOCKED_ON_CONFIRM 时自动回调本方法；或前端调 {@code /chat-graph/resume} 手动触发。</p>
     *
     * <p>恢复流程（复用 workflow 包的 updateState + invoke(null) 模式）：
     * <ol>
     *   <li>从 pendingActionId 反查 business_action 和 agent_run_id。</li>
     *   <li>用 {@code updateState(config, approvalResult, NODE_APPROVAL_GATE)} 把执行结果写回状态，
     *       假装 ApprovalGate 节点刚执行完（这样下一跳自然进入 RagAnswer，不会重新走 ToolExecution）。</li>
     *   <li>用 {@code invoke(null, config)} 从 checkpoint 继续执行（传 null 表示用 checkpoint 状态）。</li>
     *   <li>invoke 结束后读取最终快照，标记 DONE，返回最终响应。</li>
     * </ol>
     * </p>
     *
     * @param pendingActionId 已确认/审批通过的待审批动作 ID。
     * @return 恢复后的图执行响应（通常是 DONE）。
     */
    @Transactional
    public AgentGraphResponse resumeAfterApproval(Long pendingActionId) {
        // 第 1 步：从 pendingAction 反查 business_action 和 agent_run_id。
        CsPendingActionEntity pending = pendingActionMapper.selectById(pendingActionId);
        if (pending == null) {
            throw new IllegalArgumentException("待审批动作不存在 pendingActionId=" + pendingActionId);
        }
        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        if (action == null) {
            throw new IllegalStateException("业务动作不存在 businessActionId=" + pending.getBusinessActionId());
        }
        Long runId = action.getAgentRunId();
        if (runId == null) {
            // 这个动作不是 AgentGraph 发起的（可能是 5.6 的 /chat-with-actions 发起的），直接返回不恢复。
            log.debug("动作 {} 没有关联 agent_run，跳过图恢复", pendingActionId);
            return null;
        }

        // 第 2 步：构造图的 RunnableConfig（threadId = runId，定位 checkpoint）。
        RunnableConfig config = runnableConfig(runId);

        try {
            // 第 3 步：读取当前快照，确认图确实卡在 ApprovalGate。
            StateSnapshot<CustomerServiceAgentState> snapshot = compiledGraph().getState(config);
            if (!NODE_APPROVAL_GATE.equals(snapshot.next())) {
                log.warn("图未卡在 ApprovalGate（当前 next={}），跳过恢复 runId={}", snapshot.next(), runId);
                return buildDoneResponse(runId, snapshot.state().conversationId(), snapshot.state());
            }

            // 第 4 步：构造审批结果，写回状态。
            // updateState 的第三个参数 asNode=ApprovalGate 表示「假装 ApprovalGate 刚执行完」，
            // 这样下一跳自然进入 RagAnswer，而不是重新触发 interruptBefore。
            Map<String, Object> approvalResult = new LinkedHashMap<>();
            approvalResult.put("status", action.getActionStatus());
            approvalResult.put("actionNo", action.getActionNo());
            approvalResult.put("actionType", action.getActionType());
            approvalResult.put("pendingActionId", pendingActionId);

            RunnableConfig updatedConfig = compiledGraph().updateState(
                    config,
                    Map.of(
                            CustomerServiceAgentState.APPROVAL_RESULT, approvalResult,
                            CustomerServiceAgentState.TRACE, appendTrace(snapshot.state().trace(),
                                    NODE_APPROVAL_GATE, "RESUMED", "审批通过，动作 " + action.getActionNo() + " 已执行：" + action.getActionStatus())
                    ),
                    NODE_APPROVAL_GATE
            );

            // 第 5 步：恢复执行（传 null input，从 checkpoint 继续）。
            agentRunService.markRunning(runId);
            compiledGraph().invoke((Map<String, Object>) null, updatedConfig);

            // 第 6 步：读取恢复后的最终快照，标记 DONE。
            StateSnapshot<CustomerServiceAgentState> finishedSnapshot = compiledGraph().getState(config);
            agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, finishedSnapshot.state().finalAnswer(), null);
            if (finishedSnapshot.state().conversationId() != null) {
                touchConversation(finishedSnapshot.state().conversationId());
            }
            return buildDoneResponse(runId, finishedSnapshot.state().conversationId(), finishedSnapshot.state());
        } catch (Exception exception) {
            log.warn("AgentGraph 恢复失败 runId={}", runId, exception);
            agentRunService.markFinished(runId, AgentRunService.STATUS_FAILED, null, exception.getMessage());
            return buildFailedResponse(runId, null, exception.getMessage());
        }
    }

    /**
     * {@link AgentGraphResumeCallback} 的实现：动作执行成功/失败后由 {@code BusinessActionExecutor} 回调。
     *
     * <p>直接委托给 {@link #resumeAfterApproval(Long)}。
     * 该方法<b>不向上抛异常</b>——回调失败由 {@code BusinessActionExecutor.triggerGraphResumeIfNeeded} 兜底记录日志。</p>
     */
    @Override
    public void onActionSucceeded(Long pendingActionId) {
        try {
            resumeAfterApproval(pendingActionId);
        } catch (Exception exception) {
            log.warn("onActionSucceeded 回调恢复图失败 pendingActionId={}（已记录，可手动重试）", pendingActionId, exception);
        }
    }

    // ============================================================
    // 图构建：结构化多意图节点 + 条件边 + interruptBefore
    // ============================================================

    /**
     * 构建客服 AgentGraph。
     *
     * <p>这是 5.7 图在第 9.5 阶段生产化补强后的核心拓扑。普通路径先形成任务总账，再逐项执行：</p>
     * <pre>
     * START → IntentRisk
     * IntentRisk --(escalate)--> TicketEscalation
     * IntentRisk --(normal)----> MemoryLoad → QueryRewrite → ContextLoad
     * ContextLoad → MultiIntentPlanner → TaskCompleteness → TaskDispatch → Plan → ToolExecution
     * ToolExecution → TaskAggregate --(hasPendingActions)--> ApprovalGate  [interruptBefore]
     * TaskAggregate --(noPendingActions)--------------------> RagAnswer
     * ApprovalGate → TaskAggregate（把动作结果回写对应 taskId 后再次检查）
     * RagAnswer → TicketEscalation  (无条件，但节点内部判断是否真的建单)
     * TicketEscalation → FinalAnswer
     * FinalAnswer → END
     * </pre>
     * </p>
     */
    private CompiledGraph<CustomerServiceAgentState> buildGraph() throws org.bsc.langgraph4j.GraphStateException {
        StateGraph<CustomerServiceAgentState> graph = new StateGraph<>(CustomerServiceAgentState::new);

        // 节点 1：意图与风险识别。
        graph.addNode(NODE_INTENT_RISK, AsyncNodeAction.node_async(this::executeIntentRisk));
        // 节点 2（阶段 A 新增）：会话记忆加载。
        // 插在 IntentRisk 之后、ContextLoad 之前，让后续节点都能拿到 activeSlots/memoryContext。
        graph.addNode(NODE_MEMORY_LOAD, AsyncNodeAction.node_async(this::executeMemoryLoad));
        // 节点 2.5（query_rewrite 阶段新增）：Query 改写。
        // 插在 MemoryLoad 之后、ContextLoad 之前。原因：
        //   - 必须在 MemoryLoad 之后：DECOMPRESS 策略需要 memoryContext.summary 消解指代。
        //   - 必须在 ContextLoad 之前：ContextLoad 不依赖改写结果，独立产出 allowedOrderNos。
        //   - 必须在 ToolExecution 之前：改写结果要注入 buildToolUserPrompt 引导模型调工具。
        // 节点内部 fail-open：任何异常都不抛，降级为原句透传，不影响后续节点。
        graph.addNode(NODE_QUERY_REWRITE, AsyncNodeAction.node_async(this::executeQueryRewrite));
        // 节点 3：上下文加载（改造后会读 activeSlots.activeOrderNo 补进 allowedOrderNos）。
        graph.addNode(NODE_CONTEXT_LOAD, AsyncNodeAction.node_async(this::executeContextLoad));
        // 第 9.5 阶段：结构化多意图规划、覆盖门禁和确定性能力路由。
        // 三步拆成独立节点是为了让 trace 明确区分：模型怎么拆、后端补了什么、最终给了哪些工具权限。
        graph.addNode(NODE_MULTI_INTENT_PLANNER, AsyncNodeAction.node_async(this::executeMultiIntentPlanner));
        graph.addNode(NODE_TASK_COMPLETENESS, AsyncNodeAction.node_async(this::executeTaskCompleteness));
        graph.addNode(NODE_TASK_DISPATCH, AsyncNodeAction.node_async(this::executeTaskDispatch));
        // 节点 4：计划生成（LLM）。
        graph.addNode(NODE_PLAN, AsyncNodeAction.node_async(this::executePlan));
        // 节点 5：工具执行（复用 5.5/5.6 工具）。
        graph.addNode(NODE_TOOL_EXECUTION, AsyncNodeAction.node_async(this::executeToolExecution));
        // 第 9.5 阶段：任务终态门禁和部分成功聚合。
        graph.addNode(NODE_TASK_AGGREGATE, AsyncNodeAction.node_async(this::executeTaskAggregate));
        // 节点 6：审批闸门（interruptBefore 此节点）。
        // 节点体是空操作：真正的「执行 pendingActions」发生在图外（BusinessActionExecutor），
        // 本节点只是作为 interrupt 锚点和 resume 时的 asNode 标记。
        graph.addNode(NODE_APPROVAL_GATE, AsyncNodeAction.node_async(state -> Map.of()));
        // 节点 7：RAG 政策回答。
        graph.addNode(NODE_RAG_ANSWER, AsyncNodeAction.node_async(this::executeRagAnswer));
        // 节点 8：工单升级。
        graph.addNode(NODE_TICKET_ESCALATION, AsyncNodeAction.node_async(this::executeTicketEscalation));
        // 节点 9：最终回答（LLM）。阶段 A 在此节点末尾嵌入「写会话记忆」逻辑（不新增 memory_write 节点）。
        graph.addNode(NODE_FINAL_ANSWER, AsyncNodeAction.node_async(this::executeFinalAnswer));

        // 入口边。
        graph.addEdge(GraphDefinition.START, NODE_INTENT_RISK);

        // 条件边 1：IntentRisk 后按风险等级分流。
        // 高风险投诉直接转人工，不进 ToolExecution/ApprovalGate，也不进 MemoryLoad
        // （escalate 路径不需要记忆槽位，直接走工单）。
        graph.addConditionalEdges(
                NODE_INTENT_RISK,
                AsyncEdgeAction.edge_async(state -> Boolean.TRUE.equals(state.shouldEscalate()) ? "escalate" : "normal"),
                Map.of(
                        "escalate", NODE_TICKET_ESCALATION,
                        "normal", NODE_MEMORY_LOAD
                )
        );

        // 固定边：MemoryLoad → QueryRewrite → ContextLoad → Planner → Gate → Dispatch → Plan → ToolExecution。
        // MemoryLoad 必须在 QueryRewrite 之前：DECOMPRESS 需要 memoryContext。
        // QueryRewrite 必须在 ContextLoad 之前：改写结果要给 ToolExecution 用。
        graph.addEdge(NODE_MEMORY_LOAD, NODE_QUERY_REWRITE);
        graph.addEdge(NODE_QUERY_REWRITE, NODE_CONTEXT_LOAD);
        graph.addEdge(NODE_CONTEXT_LOAD, NODE_MULTI_INTENT_PLANNER);
        graph.addEdge(NODE_MULTI_INTENT_PLANNER, NODE_TASK_COMPLETENESS);
        graph.addEdge(NODE_TASK_COMPLETENESS, NODE_TASK_DISPATCH);
        graph.addEdge(NODE_TASK_DISPATCH, NODE_PLAN);
        graph.addEdge(NODE_PLAN, NODE_TOOL_EXECUTION);
        graph.addEdge(NODE_TOOL_EXECUTION, NODE_TASK_AGGREGATE);

        // 条件边 2：聚合后按是否仍有待确认任务分流，而不是只看扁平 pendingActions 列表。
        // 恢复后 TaskAggregate 会先把 approvalResult 写回对应任务，再决定是否可以离开审批屏障。
        graph.addConditionalEdges(
                NODE_TASK_AGGREGATE,
                AsyncEdgeAction.edge_async(state -> hasUnresolvedTaskApproval(state) ? "need_approval" : "skip_approval"),
                Map.of(
                        "skip_approval", NODE_RAG_ANSWER,
                        "need_approval", NODE_APPROVAL_GATE
                )
        );

        // ApprovalGate → TaskAggregate：恢复后必须重新核对 taskId 终态，不能确认一个动作就绕过任务门禁。
        graph.addEdge(NODE_APPROVAL_GATE, NODE_TASK_AGGREGATE);
        // RagAnswer → TicketEscalation（节点内部判断是否真的建单）。
        graph.addEdge(NODE_RAG_ANSWER, NODE_TICKET_ESCALATION);
        // TicketEscalation → FinalAnswer。
        graph.addEdge(NODE_TICKET_ESCALATION, NODE_FINAL_ANSWER);
        // FinalAnswer → END。
        graph.addEdge(NODE_FINAL_ANSWER, GraphDefinition.END);

        // 编译：挂 checkpoint saver，声明 interruptBefore(ApprovalGate)，设递归上限。
        return graph.compile(CompileConfig.builder()
                .checkpointSaver(checkpointSaver)
                .interruptBefore(NODE_APPROVAL_GATE)
                .recursionLimit(RECURSION_LIMIT)
                .graphId("customer-service-agent-graph")
                .build());
    }

    // ============================================================
    // 节点处理器实现
    // ============================================================

    /**
     * 节点 1：意图与风险识别。
     *
     * <p>意图识别已经在 {@link #start(AgentGraphRequest)} 写用户消息前执行一次，本节点只读取可信初始状态
     * 做 trace 和条件路由，不能再次调用模型。历史实现重复识别会造成两次模型结果不一致：数据库消息记录
     * 第一次结果，而 Graph 使用第二次结果。现在统一成“一次计算、多处消费”。</p>
     */
    private Map<String, Object> executeIntentRisk(CustomerServiceAgentState state) {
        String intentCode = String.valueOf(state.intent().getOrDefault("intentCode", "UNKNOWN"));
        return Map.of(CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                NODE_INTENT_RISK, "DONE",
                "意图=" + intentCode + "，风险=" + state.riskLevel() + "，升级=" + state.shouldEscalate()
                        + "（复用入口识别结果）"));
    }

    /**
     * 节点 2（阶段 A 新增）：会话记忆加载。
     *
     * <p>从 {@code cs_conversation_memory} 读取当前会话的结构化槽位（activeOrderNo 等）、
     * 当前主题、最近意图和滚动摘要，写入 state 的 {@link CustomerServiceAgentState#MEMORY_CONTEXT}
     * 和 {@link CustomerServiceAgentState#ACTIVE_SLOTS}。</p>
     *
     * <p><b>为什么插在 IntentRisk 之后、ContextLoad 之前</b>：</p>
     * <ol>
     *   <li>IntentRisk 之前：意图还没识别，无法按意图做精细化召回（阶段 C 向量检索会用到 intent）。</li>
     *   <li>ContextLoad 之前：ContextLoad 要消费 activeSlots.activeOrderNo 补进 allowedOrderNos，
     *       所以必须先加载完记忆。</li>
     *   <li>ToolExecution 之前：prompt 注入需要 activeSlots/memoryContext，必须先于它。</li>
     * </ol>
     *
     * <p><b>容错</b>：loadMemoryContext 内部已做异常兜底（找不到/解析失败返回空 Map），
     * 所以本节点不会因为记忆读库失败而抛异常。最坏情况：降级为无记忆对话（等同阶段 A 之前的行为）。</p>
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> executeMemoryLoad(CustomerServiceAgentState state) {
        // 第 1 步：读会话记忆（阶段 A）。customerAgentMemoryService 内部已做容错，这里不 catch。
        // 包装成 LinkedHashMap：loadMemoryContext 可能返回不可变 Map.of()，下面要 put relatedMemories。
        Map<String, Object> memoryContext = new java.util.LinkedHashMap<>(
                customerAgentMemoryService.loadMemoryContext(state.tenantId(), state.customerId(), state.conversationId()));

        // 第 2 步：从 memoryContext 里单独拎出 activeSlots，写一份到独立的 state key。
        // 原因：ContextLoad 只需要 activeSlots（取 activeOrderNo），不需要 summary/currentTopic；
        // 而 ToolExecution 的 prompt 需要完整 memoryContext。分开两个 key 让消费侧各取所需。
        Map<String, Object> activeSlots = memoryContext.isEmpty()
                ? Map.of()
                : (Map<String, Object>) memoryContext.getOrDefault("activeSlots", Map.of());

        // 第 3 步（阶段 C 新增）：跨会话语义召回 —— 用 userMessage 检索相关历史事件（混合召回）。
        // 这是阶段 C 的核心：让 Agent 能回答"我之前那个质量问题怎么处理了"这种跨会话模糊提问。
        // 召回失败不阻塞主链路（最坏降级为无历史召回，等同阶段 A/B 行为）。
        long recallStartedNanos = System.nanoTime();
        List<Map<String, Object>> relatedMemories;
        try {
            relatedMemories = eventMemoryService.searchRelatedEvents(
                    state.tenantId(), state.customerId(), state.userMessage(), MEMORY_RECALL_TOP_K);
        } catch (Exception e) {
            log.warn("MemoryLoad 跨会话召回失败（不阻塞主链路）：tenantId={}, customer={}",
                    state.tenantId(), state.customerId(), e);
            relatedMemories = List.of();
        }
        int recallMs = (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - recallStartedNanos);
        // 第 3.1 步（阶段 E 新增）：记录召回日志。
        // 注意：这是旁路观测能力，recordMemoryLoadRecall 内部吞异常；
        // 即使日志表缺失或写入失败，也不能影响 chat-graph 主链路。
        memoryRecallLogService.recordMemoryLoadRecall(
                state.tenantId(),
                state.customerId(),
                state.conversationId(),
                state.runId(),
                state.userMessage(),
                MEMORY_RECALL_TOP_K,
                relatedMemories,
                recallMs);
        // 把召回结果也塞进 memoryContext，让 buildToolUserPrompt 注入 prompt（RELATED_MEMORIES 单独存一份给消费侧各取所需）。
        memoryContext.put("relatedMemories", relatedMemories);

        // 第 4 步：组装 partial update。注意 trace 必须追加（项目硬约定，前端按 trace 渲染节点轨迹）。
        Object activeOrderNo = activeSlots.get("activeOrderNo");
        Map<String, Object> memoryObservation = new LinkedHashMap<>();
        memoryObservation.put("loaded", !memoryContext.isEmpty());
        memoryObservation.put("slotCount", activeSlots.size());
        memoryObservation.put("hasActiveOrderNo", activeOrderNo != null);
        memoryObservation.put("relatedMemoryCount", relatedMemories.size());
        memoryObservation.put("recallLatencyMs", recallMs);
        memoryObservation.put("recallTopK", MEMORY_RECALL_TOP_K);
        return Map.of(
                CustomerServiceAgentState.MEMORY_CONTEXT, memoryContext,
                CustomerServiceAgentState.ACTIVE_SLOTS, activeSlots,
                CustomerServiceAgentState.RELATED_MEMORIES, relatedMemories,
                CustomerServiceAgentState.OBSERVABILITY, mergeObservation(state.observability(), "memory", memoryObservation),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_MEMORY_LOAD, "DONE",
                        "加载会话记忆：activeOrderNo=" + (activeOrderNo != null ? activeOrderNo : "无")
                                + "，槽位数=" + activeSlots.size()
                                + (relatedMemories.isEmpty() ? "" : "，召回 " + relatedMemories.size() + " 条相关事件"))
        );
    }

    /**
     * 节点 2.5：Query 改写（query_rewrite 阶段新增）。
     *
     * <p>调 {@link QueryRewriteService} 对 {@code state.userMessage()} 改写：
     * SKIP / REWRITE / DECOMPRESS / DECOMPOSE。改写结果写 {@code state.rewrittenQuery}，
     * 供 {@code buildToolUserPrompt} 注入 prompt 引导模型调 {@code searchCustomerKnowledge} 时用改写后的 query。</p>
     *
     * <h3>为什么有这一层</h3>
     * <p>向量召回吃"语义距离"，但用户口语和知识库书面语经常对不上（"退货的钱多久到" vs "退款到账时效"），
     * 导致召回率下降。改写把口语转成知识库风格，提升 recall。</p>
     *
     * <h3>fail-open 硬约定</h3>
     * <p>本节点<b>永不抛异常</b>。QueryRewriteService 内部已做三防线（超时/异常/熔断），
     * 最坏情况返回 rewrittenQuery=原句。即使 QueryRewriteService 整体崩了（如 Bean 注入失败），
     * 本方法的 try-catch 也会兜底——写入 rewrittenQuery=原句，让后续节点正常执行。</p>
     *
     * <p><b>和 memory_load 的关系</b>：DECOMPRESS 策略需要 memoryContext.summary 消解指代，
     * 所以本节点必须在 memory_load 之后。</p>
     */
    private Map<String, Object> executeQueryRewrite(CustomerServiceAgentState state) {
        RewriteResult rewriteResult;
        try {
            // hasHistory 判定：conversationId 非 null 即视为有历史（memory_load 已加载了历史槽位）。
            // 即使 memoryContext 为空，首轮对话也可能有指代（罕见但允许），交给决策门和 LLM 判断。
            boolean hasHistory = state.conversationId() != null;
            rewriteResult = queryRewriteService.rewrite(
                    state.userMessage(),
                    state.memoryContext(),
                    hasHistory);
        } catch (Exception e) {
            // 终极兜底：QueryRewriteService 自己的 fail-open 都挂了（理论上不该发生）。
            // 写入 rewrittenQuery=原句，让图继续执行，不让改写层拖垮整条链路。
            log.warn("query_rewrite 节点异常兜底（不应该发生）：{}", e.getMessage(), e);
            rewriteResult = RewriteResult.failOpen(state.userMessage(),
                    com.example.aiagent.customer.rag.queryrewrite.dto.RewriteStrategy.REWRITE,
                    0, "节点异常兜底：" + e.getClass().getSimpleName());
        }

        // 构造 trace 文案。改写有效时显示"原句 → 改写结果"；无效时只显示策略。
        String traceSummary = buildRewriteTraceSummary(rewriteResult);
        Map<String, Object> rewriteObservation = new LinkedHashMap<>();
        rewriteObservation.put("strategy", rewriteResult.strategy() == null ? null : rewriteResult.strategy().name());
        rewriteObservation.put("effective", rewriteResult.isEffective());
        rewriteObservation.put("latencyMs", rewriteResult.latencyMs());
        rewriteObservation.put("cacheHit", rewriteResult.cacheHit());
        rewriteObservation.put("failOpen", rewriteResult.failReason() != null);
        rewriteObservation.put("failReason", rewriteResult.failReason());

        return Map.of(
                // 改写结果（永不为 null；fail-open 时 = 原句）。
                CustomerServiceAgentState.REWRITTEN_QUERY, rewriteResult.rewrittenQuery(),
                CustomerServiceAgentState.OBSERVABILITY, mergeObservation(state.observability(), "queryRewrite", rewriteObservation),
                // trace 必须追加（项目硬约定，前端按 trace 渲染节点轨迹）。
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_QUERY_REWRITE, "DONE", traceSummary)
        );
    }

    /** 构造 query_rewrite 节点的 trace 摘要文案。 */
    private String buildRewriteTraceSummary(RewriteResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("策略=").append(r.strategy());
        if (r.cacheHit()) {
            sb.append("（缓存命中）");
        }
        sb.append("，耗时=").append(r.latencyMs()).append("ms");
        if (r.failReason() != null) {
            // fail-open 场景：显示失败原因，方便排查。
            sb.append("，失败兜底：").append(r.failReason());
        } else if (r.isEffective()) {
            // 改写生效：显示原句 → 改写结果对比，最直观的可观测信号。
            sb.append("，改写：").append(truncateForTrace(r.originalQuery()))
              .append(" → ").append(truncateForTrace(r.rewrittenQuery()));
        }
        return sb.toString();
    }

    /** 截断 trace 文本（避免长 query 撑爆 trace summary）。 */
    private String truncateForTrace(String s) {
        if (s == null) return "";
        return s.length() > 40 ? s.substring(0, 40) + "..." : s;
    }

    /**
     * 节点 3：上下文加载。
     *
     * <p>从 messageText 抽取 allowedOrderNos（订单号白名单种子），为后续 ToolExecution 节点做准备。
     * 多轮历史在 ToolExecution 节点内部通过 ChatClient.messages(...) 加载，这里不重复。</p>
     */
    private Map<String, Object> executeContextLoad(CustomerServiceAgentState state) {
        List<String> candidates = resolveAllowedOrderNos(state);
        List<String> allowedOrderNos = new ArrayList<>();

        // 第 1 步：订单号“用户写过”不等于“属于这个客户”。逐项用业务库校验 tenantId + customerId + orderNo。
        // 对不属于当前客户的订单统一不暴露存在性，只从白名单删除，后续对应任务会进入 NEED_CLARIFICATION。
        for (String candidate : candidates) {
            try {
                RetailOrderDetailResponse detail = retailAfterSalesService.getOrderDetail(state.tenantId(), candidate);
                if (detail != null && state.customerId().equals(detail.customerId())) {
                    allowedOrderNos.add(candidate);
                } else {
                    log.warn("ContextLoad 拒绝非当前客户订单：tenantId={}, customerId={}, orderNo={}",
                            state.tenantId(), state.customerId(), candidate);
                }
            } catch (Exception exception) {
                // 查询不到、租户不匹配和依赖失败都不把候选放进私域工具白名单。
                log.warn("ContextLoad 订单授权校验失败，已从白名单移除：tenantId={}, customerId={}, orderNo={}",
                        state.tenantId(), state.customerId(), candidate);
            }
        }
        return Map.of(
                CustomerServiceAgentState.ALLOWED_ORDER_NOS, List.copyOf(allowedOrderNos),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_CONTEXT_LOAD, "DONE",
                        "候选订单 " + candidates.size() + " 个，客户归属校验后授权 " + allowedOrderNos.size() + " 个"
                                + (allowedOrderNos.isEmpty() ? "" : "：" + allowedOrderNos))
        );
    }

    /**
     * 第 9.5 阶段：结构化多意图规划节点。
     *
     * <p>输入是用户原文、Query Normalize 结果、整体意图、会话摘要和已校验订单白名单；输出只是一份
     * {@link CustomerTaskPlan} 候选，不执行 Tool。Planner 超时或结构错误由门面自动降级为规则计划，
     * 因此这里不会因为模型暂时不可用让整条 `/chat-graph` 失败。</p>
     */
    private Map<String, Object> executeMultiIntentPlanner(CustomerServiceAgentState state) {
        String intentCode = String.valueOf(state.intent().getOrDefault("intentCode", "UNKNOWN"));
        String memorySummary = String.valueOf(state.memoryContext().getOrDefault("summary", ""));
        CustomerTaskPlan draft = multiIntentPlanningService.createDraft(
                state.userMessage(),
                state.rewrittenQuery(),
                intentCode,
                memorySummary,
                state.allowedOrderNos()
        );
        return Map.of(
                CustomerServiceAgentState.TASK_PLAN, toMap(draft),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_MULTI_INTENT_PLANNER, "DONE",
                        "候选任务 " + draft.subTasks().size() + " 个，source=" + draft.source())
        );
    }

    /**
     * 第 9.5 阶段：任务完整性门禁节点。
     *
     * <p>合法 JSON 不代表诉求完整。本节点重新从用户原文生成一份规则参考，与 Planner 计划一对一比较；
     * 明显遗漏会补回，无法容纳或低置信内容会转成 NEED_CLARIFICATION，禁止静默消失。</p>
     */
    private Map<String, Object> executeTaskCompleteness(CustomerServiceAgentState state) {
        CustomerTaskPlan draft = fromMap(state.taskPlan(), CustomerTaskPlan.class);
        String intentCode = String.valueOf(state.intent().getOrDefault("intentCode", "UNKNOWN"));
        CustomerTaskPlan ruleReference = multiIntentPlanningService.createRuleReference(
                state.userMessage(), state.rewrittenQuery(), intentCode, state.allowedOrderNos());
        CustomerTaskPlan validated = customerTaskCompletenessGate.validateAndRecover(
                draft, ruleReference, state.allowedOrderNos());

        long clarificationCount = validated.subTasks().stream()
                .filter(task -> task.status() == CustomerTaskStatus.NEED_CLARIFICATION)
                .count();
        Map<String, Object> observation = new LinkedHashMap<>();
        observation.put("taskCount", validated.subTasks().size());
        observation.put("multiIntent", validated.multiIntent());
        observation.put("coverageComplete", validated.coverageComplete());
        observation.put("clarificationCount", clarificationCount);
        observation.put("source", validated.source());

        return Map.of(
                CustomerServiceAgentState.TASK_PLAN, toMap(validated),
                CustomerServiceAgentState.OBSERVABILITY,
                mergeObservation(state.observability(), "multiIntent", observation),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_TASK_COMPLETENESS, "DONE",
                        "任务=" + validated.subTasks().size()
                                + "，覆盖=" + validated.coverageComplete()
                                + "，需追问=" + clarificationCount)
        );
    }

    /**
     * 第 9.5 阶段：确定性 Dispatcher 节点。
     *
     * <p>模型只输出 taskType，本节点用 Java 策略写入 Agent 角色和 Tool 名白名单；执行节点还会重新从
     * Dispatcher 获取真实 ToolCallback，State 里的字符串仅用于 trace，不能授予权限。</p>
     */
    private Map<String, Object> executeTaskDispatch(CustomerServiceAgentState state) {
        CustomerTaskPlan validated = fromMap(state.taskPlan(), CustomerTaskPlan.class);
        CustomerTaskPlan dispatched = customerTaskDispatcher.dispatch(validated);
        String assignments = dispatched.subTasks().stream()
                .map(task -> task.taskId() + "=" + task.agentRole())
                .reduce((left, right) -> left + ", " + right)
                .orElse("无任务");
        return Map.of(
                CustomerServiceAgentState.TASK_PLAN, toMap(dispatched),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_TASK_DISPATCH, "DONE", assignments)
        );
    }

    /**
     * 节点 3：计划生成（规则兜底版）。
     *
     * <p>当前项目为了便于学习和断点调试，没有在 PlanNode 再额外调用一次 LLM，
     * 而是用规则判断本轮是否“可能需要 RAG”。这样做的好处是流程稳定、成本低；
     * 代价是规则如果写得太窄，trace 里会出现“计划层误判”的情况。</p>
     *
     * <p>注意：PlanNode 的产出是<b>提示性</b>的，真正的工具选择仍由 ToolExecution 节点的 ChatClient 决定。
     * 也就是说，即使 needRag=false，ToolExecution 仍可能因为系统提示约束而调用 searchCustomerKnowledge。
     * RagAnswerNode 会从 toolResults 里提取已经发生的 RAG 结果，避免重复检索。</p>
     */
    private Map<String, Object> executePlan(CustomerServiceAgentState state) {
        // 第 1 步：优先从结构化任务判断 RAG，再保留旧关键词规则作为 checkpoint/灰度兼容兜底。
        CustomerTaskPlan taskPlan = fromMap(state.taskPlan(), CustomerTaskPlan.class);
        boolean taskRequiresRag = taskPlan.subTasks().stream().anyMatch(task -> switch (task.taskType()) {
            case KNOWLEDGE_QUERY, REFUND_POLICY, INVOICE_QUERY -> true;
            default -> false;
        });
        boolean needRag = taskRequiresRag || judgeNeedRag(state);
        String planSummary = needRag
                ? "本轮可能涉及政策问题，ToolExecution 后将走 RAG 政策回答"
                : "本轮主要是业务查询/办理，ToolExecution 后直接生成最终回答";

        return Map.of(
                CustomerServiceAgentState.NEED_RAG, needRag,
                CustomerServiceAgentState.PLAN, Map.of(
                        "needRag", needRag,
                        "taskCount", taskPlan.subTasks().size(),
                        "allowedOrderNos", state.allowedOrderNos(),
                        "summary", planSummary
                ),
                CustomerServiceAgentState.OBSERVABILITY, mergeObservation(state.observability(), "plan",
                        Map.of("needRag", needRag)),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_PLAN, "DONE", planSummary)
        );
    }

    /**
     * 第 9.5 阶段：按结构化任务总账逐项执行。
     *
     * <p>历史实现只进行一次 ChatClient 调用并暴露全部工具，模型可能只处理部分诉求。本实现严格遍历
     * {@code taskPlan.subTasks}：每个任务独立设置安全上下文、独立注入 Dispatcher 允许的 ToolCallback、
     * 独立收集结果并生成一个 CustomerTaskResult。这样最终 Aggregator 可以一一核对 taskId。</p>
     *
     * <p>当前审批协议只能安全恢复一个动作，所以本阶段一轮最多创建一个 pending action；第二个动作任务
     * 会明确进入 NEED_CLARIFICATION，提示用户先完成前一个动作，而不是同时创建后在确认一个时提前结束图。
     * 第 9.8 阶段会升级为 taskId→pendingActionId 的多动作审批屏障。</p>
     */
    private Map<String, Object> executeToolExecution(CustomerServiceAgentState state) {
        CustomerTaskPlan taskPlan = fromMap(state.taskPlan(), CustomerTaskPlan.class);
        List<CustomerTaskResult> taskResults = new ArrayList<>();
        List<Map<String, Object>> allToolResults = new ArrayList<>();
        List<Map<String, Object>> allPendingActions = new ArrayList<>();
        boolean actionTaskAlreadyProcessed = false;
        int memoryEventCount = 0;

        // 第 1 步：按 originalIndex 顺序执行。当前阶段先串行保证 ThreadLocal 隔离；并行治理在第 9.7 阶段引入。
        for (CustomerTaskSpec task : taskPlan.subTasks()) {
            if (task.status() == CustomerTaskStatus.NEED_CLARIFICATION) {
                taskResults.add(buildClarificationResult(task));
                continue;
            }
            if (task.requiresApproval() && actionTaskAlreadyProcessed) {
                taskResults.add(new CustomerTaskResult(
                        task.taskId(), task.taskType(), task.agentRole(), CustomerTaskStatus.NEED_CLARIFICATION,
                        "本轮包含多个写操作。为避免一次确认误执行多个动作，请先完成前一个待确认动作，再单独提交本项。",
                        List.of(), List.of(), "MULTIPLE_ACTIONS_DEFERRED", null, 0, 0
                ));
                continue;
            }

            CustomerTaskExecution execution = executeSingleTask(state, task);
            taskResults.add(execution.result());
            allToolResults.addAll(execution.toolResultMaps());
            allPendingActions.addAll(execution.pendingActionMaps());
            memoryEventCount += recordToolResultEvents(execution.rawToolResults(), state);
            if (task.requiresApproval()) {
                actionTaskAlreadyProcessed = true;
            }
        }

        // 第 2 步：只写结构化事实；最终回答由 TaskAggregator 按 taskId 完整性生成。
        Map<String, Object> update = new LinkedHashMap<>();
        update.put(CustomerServiceAgentState.TOOL_RESULTS, List.copyOf(allToolResults));
        update.put(CustomerServiceAgentState.PENDING_ACTIONS, List.copyOf(allPendingActions));
        update.put(CustomerServiceAgentState.TASK_RESULTS, toMapList(taskResults));
        update.put(CustomerServiceAgentState.FINAL_ANSWER, "");
        update.put(CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                NODE_TOOL_EXECUTION, "DONE",
                "逐项执行任务 " + taskResults.size() + " 个，工具结果 " + allToolResults.size()
                        + " 条，待确认动作 " + allPendingActions.size() + " 个"
                        + (memoryEventCount > 0 ? "，记忆事件 " + memoryEventCount + " 条" : "")));
        return update;
    }

    /**
     * 执行一个子任务并保证 ThreadLocal 在成功/失败路径都被清理。
     *
     * <p>每次调用只向模型注入 {@link CustomerTaskDispatcher#callbacksFor(CustomerTaskSpec)} 返回的白名单，
     * 不再把整个 CustomerAgentTools/ActionTools 暴露给所有任务。</p>
     */
    private CustomerTaskExecution executeSingleTask(CustomerServiceAgentState state, CustomerTaskSpec task) {
        long started = System.nanoTime();
        List<CustomerAgentChatResponse.ToolResult> rawToolResults = List.of();
        List<PendingActionSummary> pendingSummaries = List.of();
        String answer = "";
        Exception failure = null;

        customerAgentTools.clearToolResults();
        customerAgentActionTools.clearActionResults();
        CustomerAgentToolContext.set(new CustomerAgentToolContext.Context(
                state.tenantId(), state.customerId(), state.conversationId(), state.knowledgeSpaceId(),
                state.topK(), state.minSimilarity(), state.allowedOrderNos(), state.riskLevel(),
                state.customerName(), state.runId()));
        try {
            // 第 1 步：在真正调用模型前验证任务是否属于已注册的 SpecialistAgent。
            // Dispatcher 的工具白名单解决“能调用什么”；这里解决“这个角色能不能处理该任务”。
            CustomerSpecialistAgentProfile specialistProfile = customerSpecialistAgentRegistry.requireProfile(task);
            List<ToolCallback> callbacks = customerTaskDispatcher.callbacksFor(task);
            ToolCallingChatOptions.Builder<?> options = ToolCallingChatOptions.builder()
                    .toolCallbacks(callbacks)
                    .temperature(0.1);
            answer = buildToolChatClient()
                    .prompt()
                    .user(buildSingleTaskPrompt(state, task, specialistProfile))
                    .options(options)
                    .call()
                    .content();
        } catch (Exception exception) {
            failure = exception;
            log.warn("子任务执行失败 runId={}, taskId={}, taskType={}",
                    state.runId(), task.taskId(), task.taskType(), exception);
        } finally {
            // snapshot 必须发生在 remove 之前；无论模型是否抛错，已经发生的 Tool 调用都要进入审计结果。
            rawToolResults = new ArrayList<>(customerAgentTools.snapshotToolResults());
            rawToolResults.addAll(customerAgentActionTools.snapshotAsToolResults());
            pendingSummaries = customerAgentActionTools.snapshotActionResults();
            customerAgentTools.removeToolResults();
            customerAgentActionTools.removeActionResults();
            CustomerAgentToolContext.clear();
        }

        List<Map<String, Object>> toolMaps = tagToolResults(task.taskId(), rawToolResults);
        List<Map<String, Object>> pendingMaps = tagPendingActions(task.taskId(), pendingSummaries);
        CustomerTaskStatus status;
        String errorCode = null;
        String errorMessage = null;
        String safeAnswer = StringUtils.hasText(answer) ? answer.trim() : "";

        if (failure != null) {
            status = CustomerTaskStatus.FAILED_FINAL;
            errorCode = "TASK_EXECUTION_FAILED";
            errorMessage = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            safeAnswer = "该项任务处理失败，其他事项不受影响；可以稍后重试或转人工。";
        } else if (!pendingMaps.isEmpty()) {
            status = CustomerTaskStatus.PENDING_APPROVAL;
        } else if (!task.toolNames().isEmpty() && rawToolResults.isEmpty()) {
            // 有明确业务工具但模型完全没调用，视为未完成而不是把自然语言回答当成功。
            status = task.requiresApproval() ? CustomerTaskStatus.NEED_CLARIFICATION : CustomerTaskStatus.FAILED_FINAL;
            errorCode = "EXPECTED_TOOL_NOT_CALLED";
            safeAnswer = task.requiresApproval()
                    ? "该动作尚未生成待确认申请，需要补充办理参数或稍后重试。"
                    : "该项没有获得业务系统或知识库结果，系统未将其标记为已完成。";
        } else if (rawToolResults.stream().noneMatch(result -> "SUCCESS".equals(result.status()))
                && !rawToolResults.isEmpty()) {
            status = CustomerTaskStatus.NEED_CLARIFICATION;
            errorCode = "TOOL_REJECTED_OR_SKIPPED";
            safeAnswer = StringUtils.hasText(safeAnswer) ? safeAnswer : "该项缺少必要信息，请补充后继续。";
        } else if (task.taskType() == CustomerTaskType.HUMAN_HANDOFF) {
            status = CustomerTaskStatus.ESCALATED;
            safeAnswer = "该项需要人工客服继续处理。";
        } else {
            status = CustomerTaskStatus.SUCCESS;
            if (!StringUtils.hasText(safeAnswer)) {
                safeAnswer = "该项已完成。";
            }
        }

        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        CustomerTaskResult result = new CustomerTaskResult(
                task.taskId(), task.taskType(), task.agentRole(), status, safeAnswer,
                toolMaps, pendingMaps, errorCode, errorMessage, 1, latencyMs);
        return new CustomerTaskExecution(result, rawToolResults, toolMaps, pendingMaps);
    }

    /** 缺少业务上下文时不调用模型/工具，直接构造可审计追问结果。 */
    private CustomerTaskResult buildClarificationResult(CustomerTaskSpec task) {
        String missing = task.requiredSlots().isEmpty() ? "具体诉求" : String.join("、", task.requiredSlots());
        return new CustomerTaskResult(
                task.taskId(), task.taskType(), task.agentRole(), CustomerTaskStatus.NEED_CLARIFICATION,
                "请补充" + missing + "后，我再继续处理这一项。",
                List.of(), List.of(), "REQUIRED_CONTEXT_MISSING", null, 0, 0
        );
    }

    /** 子任务内部执行产物，不进入 checkpoint；写回前统一转换成纯 Map/List。 */
    private record CustomerTaskExecution(
            CustomerTaskResult result,
            List<CustomerAgentChatResponse.ToolResult> rawToolResults,
            List<Map<String, Object>> toolResultMaps,
            List<Map<String, Object>> pendingActionMaps
    ) {
    }

    /**
     * 阶段 B 辅助方法：扫描 toolResults，按工具名映射成长期事件（嵌入节点末尾模式，非独立节点）。
     *
     * <p>映射规则：</p>
     * <ul>
     *   <li>getRetailOrderDetail → ORDER_QUERIED（orderNo 从 payload.payload.orderNo 解包）。</li>
     *   <li>evaluateReturnEligibility → RETURN_ELIGIBILITY_CHECKED
     *       （工具 payload 没有 orderNo，从 state.allowedOrderNos()[0] 兜底）。</li>
     *   <li>其它工具暂不记事件。</li>
     * </ul>
     *
     * @return 实际写入的事件条数（用于 trace 显示）。
     */
    private int recordToolResultEvents(List<CustomerAgentChatResponse.ToolResult> toolResults,
                                       CustomerServiceAgentState state) {
        int count = 0;
        for (CustomerAgentChatResponse.ToolResult tr : toolResults) {
            // 只记 SUCCESS 的工具调用。SKIPPED（如白名单为空跳过）和 FAILED 不记事件。
            if (!"SUCCESS".equals(tr.status())) {
                continue;
            }
            try {
                switch (tr.toolName()) {
                    case "getRetailOrderDetail" -> {
                        String orderNo = extractOrderNoFromToolPayload(tr.payload());
                        eventMemoryService.recordOrderQueried(
                                state.tenantId(), state.customerId(), state.conversationId(), state.runId(),
                                orderNo, tr.summary());
                        count++;
                    }
                    case "evaluateReturnEligibility" -> {
                        // evaluateReturnEligibility 的 payload 没有 orderNo，从本轮白名单兜底。
                        // writeConversationMemory 也是这么做的（ContextLoad 已合并 messageText + 槽位）。
                        String orderNo = state.allowedOrderNos().isEmpty() ? null : state.allowedOrderNos().get(0);
                        eventMemoryService.recordReturnEligibilityChecked(
                                state.tenantId(), state.customerId(), state.conversationId(), state.runId(),
                                orderNo, tr.summary(), tr.payload());
                        count++;
                    }
                    default -> { /* 其它工具暂不记事件，留给后续阶段扩展 */ }
                }
            } catch (Exception e) {
                // 单条事件写入失败不阻塞其它事件和主链路。
                log.warn("ToolExecution 长期事件写入失败：tool={}", tr.toolName(), e);
            }
        }
        return count;
    }

    /**
     * 从工具结果 payload 解包订单号。payload 结构是 {@code {payload: <业务对象>, startedAt, finishedAt}}，
     * 其中「业务对象」（如 RetailOrderDetailResponse）可能是个 DTO record 而非 Map。
     *
     * <p>所以这里用 {@link ObjectMapper#convertValue} 把内层对象统一转成 Map 再取 orderNo，
     * 兼容 DTO / Map 两种情况。转换失败返回 null（事件 content 会显示"未知"，不阻塞主链路）。</p>
     */
    private String extractOrderNoFromToolPayload(Object payload) {
        if (!(payload instanceof Map<?, ?> envelope)) {
            return null;
        }
        Object inner = envelope.get("payload");
        if (inner == null) {
            return null;
        }
        // inner 可能是 Map 也可能是 DTO record，统一转成 Map 取 orderNo。
        Map<?, ?> business;
        if (inner instanceof Map<?, ?> m) {
            business = m;
        } else {
            try {
                business = objectMapper.convertValue(inner, Map.class);
            } catch (Exception e) {
                log.warn("extractOrderNoFromToolPayload 转换失败：{}", inner.getClass(), e);
                return null;
            }
        }
        Object orderNo = business.get("orderNo");
        return orderNo != null ? orderNo.toString() : null;
    }

    /**
     * 第 9.5 阶段：任务结果聚合与终态完整性门禁。
     *
     * <p>首次从 ToolExecution 进入时，它生成回答骨架并把 PENDING_APPROVAL 保留下来，条件边随后中断。
     * 审批恢复后从 ApprovalGate 再次进入时，它先按 pendingActionId 把执行结果写回对应 taskId，
     * 再检查是否所有任务都有终态。最终回答只能基于这个聚合骨架，不能绕过任务清单。</p>
     */
    private Map<String, Object> executeTaskAggregate(CustomerServiceAgentState state) {
        CustomerTaskPlan taskPlan = fromMap(state.taskPlan(), CustomerTaskPlan.class);
        List<CustomerTaskResult> results = readTaskResults(state.taskResults());

        // 第 1 步：如果本次是审批恢复，把单个动作结果精确关联到包含该 pendingActionId 的任务。
        // 当前数据库尚未持久化 taskId 绑定，所以先使用 checkpoint 中的 taskResult.pendingActions 投影关联。
        if (!state.approvalResult().isEmpty()) {
            results = applyApprovalResult(results, state.approvalResult());
        }

        // 第 2 步：确定性聚合。缺结果或非终态会被转成 FAILED_FINAL，绝不静默消失。
        CustomerTaskAggregation aggregation = customerTaskAggregator.aggregate(taskPlan, results);
        Map<String, Object> observation = new LinkedHashMap<>(aggregation.summary());

        return Map.of(
                CustomerServiceAgentState.TASK_RESULTS, toMapList(aggregation.normalizedResults()),
                CustomerServiceAgentState.TASK_SUMMARY, aggregation.summary(),
                CustomerServiceAgentState.OUTCOME, aggregation.outcome(),
                CustomerServiceAgentState.FINAL_ANSWER, aggregation.answerSkeleton(),
                CustomerServiceAgentState.OBSERVABILITY,
                mergeObservation(state.observability(), "taskExecution", observation),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_TASK_AGGREGATE, "DONE",
                        "outcome=" + aggregation.outcome()
                                + "，terminalComplete=" + aggregation.terminalComplete()
                                + "，total=" + aggregation.normalizedResults().size())
        );
    }

    /** 条件边使用：只要存在 PENDING_APPROVAL 就必须停在 ApprovalGate。 */
    private boolean hasUnresolvedTaskApproval(CustomerServiceAgentState state) {
        return readTaskResults(state.taskResults()).stream()
                .anyMatch(result -> result.status() == CustomerTaskStatus.PENDING_APPROVAL);
    }

    /** 从 checkpoint Map 列表恢复强类型 TaskResult。 */
    private List<CustomerTaskResult> readTaskResults(List<Map<String, Object>> rawResults) {
        List<CustomerTaskResult> results = new ArrayList<>();
        for (Map<String, Object> raw : rawResults == null ? List.<Map<String, Object>>of() : rawResults) {
            results.add(objectMapper.convertValue(raw, CustomerTaskResult.class));
        }
        return results;
    }

    /**
     * 把审批终态写回对应任务。
     *
     * <p>如果找不到 pendingActionId，不猜测第一个动作任务，只记录日志并保留原结果；条件边会继续保持阻塞，
     * 防止错误关联导致另一个动作被视为已执行。</p>
     */
    private List<CustomerTaskResult> applyApprovalResult(List<CustomerTaskResult> results,
                                                         Map<String, Object> approvalResult) {
        long pendingActionId = longValue(approvalResult.get("pendingActionId"));
        String actionStatus = String.valueOf(approvalResult.getOrDefault("status", "UNKNOWN"));
        List<CustomerTaskResult> updated = new ArrayList<>();
        boolean matched = false;
        for (CustomerTaskResult result : results) {
            if (result.status() == CustomerTaskStatus.PENDING_APPROVAL
                    && containsPendingAction(result.pendingActions(), pendingActionId)) {
                matched = true;
                boolean succeeded = "SUCCEEDED".equalsIgnoreCase(actionStatus);
                updated.add(new CustomerTaskResult(
                        result.taskId(), result.taskType(), result.agentRole(),
                        succeeded ? CustomerTaskStatus.SUCCESS : CustomerTaskStatus.FAILED_FINAL,
                        succeeded ? "待确认动作已执行成功。" : "待确认动作执行结果为 " + actionStatus + "，该项未成功。",
                        result.toolResults(), result.pendingActions(),
                        succeeded ? null : "ACTION_" + actionStatus,
                        succeeded ? null : "动作终态=" + actionStatus,
                        result.attempts(), result.latencyMs()
                ));
            } else {
                updated.add(result);
            }
        }
        if (!matched) {
            log.warn("审批结果未匹配到 taskResult，保持审批屏障：pendingActionId={}", pendingActionId);
        }
        return List.copyOf(updated);
    }

    private boolean containsPendingAction(List<Map<String, Object>> pendingActions, long pendingActionId) {
        return pendingActions != null && pendingActions.stream()
                .anyMatch(item -> longValue(item.get("pendingActionId")) == pendingActionId);
    }

    /** Map/JSON 数字安全转 long；无法解析返回 -1，避免错误匹配 ID=0。 */
    private long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return -1L;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return -1L;
        }
    }

    /**
     * 节点 6：RAG 政策回答。
     *
     * <p>本节点<b>不会再次调用 RAG</b>，只负责从 ToolExecution 节点的 toolResults 中提取
     * searchCustomerKnowledge 的结果，写入 state.ragAnswer，方便 FinalAnswer 和前端 trace 观察。
     * 这样能避免“ToolExecution 已经查过知识库，RagAnswer 又重复查一次”的成本浪费。</p>
     */
    private Map<String, Object> executeRagAnswer(CustomerServiceAgentState state) {
        // 第 1 步：先从工具结果里尝试提取 RAG。
        // 这样即使 PlanNode 漏判 needRag=false，只要 ToolExecution 实际调用了 searchCustomerKnowledge，
        // 前端也能在 ragAnswer 字段看到真实 RAG 结果，而不是被误导成“完全没走 RAG”。
        Map<String, Object> ragExtracted = extractRagFromToolResults(state.toolResults());
        boolean hasRagToolResult = !"NOT_CALLED".equals(ragExtracted.get("hitStatus"));

        // 第 2 步：只有“计划不需要 RAG”且“工具也确实没查 RAG”时才跳过。
        if (!state.needRag() && !hasRagToolResult) {
            Map<String, Object> skippedObservation = new LinkedHashMap<>();
            skippedObservation.put("plannedNeedRag", false);
            skippedObservation.put("called", false);
            skippedObservation.put("hitStatus", "NOT_CALLED");
            skippedObservation.put("citationCount", 0);
            return Map.of(
                    CustomerServiceAgentState.OBSERVABILITY, mergeObservation(state.observability(), "rag", skippedObservation),
                    CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                            NODE_RAG_ANSWER, "SKIPPED", "PlanNode 判定不需要 RAG，且 toolResults 中没有 RAG 结果，跳过"));
        }

        // 第 3 步：写入 ragAnswer。
        // 如果 PlanNode 判定需要 RAG，但模型没有调用 searchCustomerKnowledge，hitStatus 会是 NOT_CALLED，
        // 这反而能暴露提示词/工具选择问题，便于面试演示时解释“Planner 和 ToolExecution 是两层”。
        Map<String, Object> ragObservation = new LinkedHashMap<>();
        ragObservation.put("plannedNeedRag", state.needRag());
        ragObservation.put("called", hasRagToolResult);
        ragObservation.put("hitStatus", ragExtracted.get("hitStatus"));
        ragObservation.put("citationCount", intValue(ragExtracted.get("citationCount")));
        ragObservation.put("queryId", ragExtracted.get("queryId"));
        return Map.of(
                CustomerServiceAgentState.RAG_ANSWER, ragExtracted,
                CustomerServiceAgentState.OBSERVABILITY, mergeObservation(state.observability(), "rag", ragObservation),
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_RAG_ANSWER, "DONE",
                        "提取 RAG 答案：hitStatus=" + ragExtracted.get("hitStatus"))
        );
    }

    /**
     * 节点 6：工单升级。
     *
     * <p>触发建单/分流的条件：
     * <ul>
     *   <li>IntentRisk 节点标记 shouldEscalate=true（高风险投诉前置转人工）。</li>
     *   <li>ApprovalGate 有动作被拒绝或失败（approvalResult.status=FAILED/REJECTED）。</li>
     * </ul>
     * 如果都不满足，本节点是空操作（不建单），直接透传到 FinalAnswer。</p>
     */
    private Map<String, Object> executeTicketEscalation(CustomerServiceAgentState state) {
        boolean needTicket = state.shouldEscalate();
        String approvalStatus = state.approvalResult().isEmpty() ? null
                : (String) state.approvalResult().get("status");
        if ("FAILED".equals(approvalStatus) || "REJECTED".equals(approvalStatus)) {
            needTicket = true;
        }
        if (!needTicket) {
            return Map.of(CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                    NODE_TICKET_ESCALATION, "SKIPPED", "无需工单升级"));
        }

        // 复用 5.5 的建单+分流逻辑。
        CsTicketEntity ticket = createTicketIfNeeded(state);
        TicketRouteResponse routeResponse = ticketRoutingService.routeTicket(new TicketRouteRequest(
                state.tenantId(), ticket.getId(), false, null
        ));

        // 阶段 7 新增：接入风险判断，落 risk_event + 创建 complaint_case + risk_escalation。
        // 用 try/catch 包住，风险判断失败不影响工单分流主流程（工单已经建好了，风险审计可以后续补）。
        Long riskEventId = null;
        Long complaintCaseId = null;
        Long escalationId = null;
        try {
            com.example.aiagent.customer.risk.dto.RiskAssessmentResponse riskResponse = riskAssessmentService.assessRisk(
                    new com.example.aiagent.customer.risk.dto.RiskAssessRequest(
                            state.tenantId(), state.userMessage(),
                            state.conversationId(), ticket.getId()
                    )
            );
            riskEventId = riskResponse.riskEventId();
            complaintCaseId = riskResponse.complaintCaseId();
            escalationId = riskResponse.escalationId();
        } catch (Exception exception) {
            // 风险判断失败不阻塞工单分流，只记日志。
            log.warn("AgentGraph TicketEscalation 风险判断失败 ticketId={}（不阻塞工单分流）", ticket.getId(), exception);
        }

        Map<String, Object> ticketInfo = new LinkedHashMap<>();
        ticketInfo.put("ticketId", ticket.getId());
        ticketInfo.put("ticketNo", ticket.getTicketNo());
        ticketInfo.put("queueCode", routeResponse.queueCode());
        ticketInfo.put("routingStatus", routeResponse.routingStatus());
        ticketInfo.put("reason", state.shouldEscalate() ? "高风险投诉前置转人工"
                : ("动作 " + approvalStatus + "，转人工处理"));
        // 阶段 7：把风险判断结果也放进 ticketInfo，让前端能看到 riskEventId。
        ticketInfo.put("riskEventId", riskEventId);
        ticketInfo.put("complaintCaseId", complaintCaseId);
        ticketInfo.put("escalationId", escalationId);

        // 阶段 B 新增：写入 HIGH_RISK_COMPLAINT 长期事件。
        // 走到这里说明是「真正建单」分支（needTicket=true，SKIPPED 分支前面已 return）。
        // eventMemoryService 内部 try/catch 容错，失败只 log.warn，不阻塞工单分流和最终回答。
        String escalationReason = (String) ticketInfo.get("reason");
        try {
            eventMemoryService.recordHighRiskComplaint(
                    ticket.getTenantId(), ticket.getCustomerId(), ticket.getConversationId(),
                    state.runId(), ticket.getId(), ticket.getTicketNo(),
                    escalationReason, state.riskLevel());
        } catch (Exception e) {
            // 双重保险：service 内部已 catch，这里再 catch 防止极端情况拖垮主链路。
            log.warn("TicketEscalation 长期事件写入失败 ticketId={}", ticket.getId(), e);
        }

        return Map.of(
                CustomerServiceAgentState.TICKET_INFO, ticketInfo,
                CustomerServiceAgentState.OUTCOME, "ESCALATED",
                CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                        NODE_TICKET_ESCALATION, "DONE",
                        "建单 " + ticket.getTicketNo() + "，分流到 " + routeResponse.queueCode()
                                + (riskEventId != null ? "，风险事件 " + riskEventId : "")
                                + "，已记录 HIGH_RISK_COMPLAINT 事件")
        );
    }

    /**
     * 节点 7：最终回答（LLM）。
     *
     * <p>基于 toolResults、ragAnswer、approvalResult、ticketInfo 综合生成最终回答。
     * 如果 ToolExecution 已经生成了合适的回答（无 pendingActions 场景），这里会复用并润色；
     * 如果有 ApprovalGate 中断恢复，这里会基于审批结果重新组织回答。</p>
     */
    private Map<String, Object> executeFinalAnswer(CustomerServiceAgentState state) {
        String toolAnswer = state.finalAnswer();
        String finalAnswer;

        // 第 9.5 阶段：有 taskPlan 时，TaskAggregator 的编号骨架就是完整性事实，直接使用。
        // 不能再让一个自由 LLM 重新组织后把失败项/追问项/待审批项润色掉。
        if (!state.taskPlan().isEmpty()) {
            finalAnswer = StringUtils.hasText(toolAnswer) ? toolAnswer
                    : "本轮任务已完成结构化检查，但暂时没有可返回的结果。";
        // 高风险前置路径没有 taskPlan，继续复用原有工单/审批回答生成逻辑。
        } else if (!state.approvalResult().isEmpty() || !state.ticketInfo().isEmpty()) {
            finalAnswer = generateFinalAnswerWithLLM(state, toolAnswer);
        } else {
            finalAnswer = StringUtils.hasText(toolAnswer) ? toolAnswer
                    : "当前问题已记录，建议联系人工客服继续处理。";
        }

        // 写 AI 消息到 cs_message。
        Long aiMessageId = null;
        if (state.conversationId() != null) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("source", "stage-5.7-agent-graph-ai");
            metadata.put("toolResultCount", state.toolResults().size());
            metadata.put("pendingActionCount", state.pendingActions().size());
            metadata.put("hasTicket", !state.ticketInfo().isEmpty());
            CsMessageEntity aiMessage = insertMessage(
                    state.tenantId(), state.conversationId(), SENDER_TYPE_AI, null,
                    finalAnswer, true, state.riskLevel(),
                    state.intent().isEmpty() ? null : (String) state.intent().get("intentCode"),
                    toJson(metadata)
            );
            aiMessageId = aiMessage.getId();
        }

        Map<String, Object> update = new LinkedHashMap<>();
        update.put(CustomerServiceAgentState.FINAL_ANSWER, finalAnswer);
        update.put(CustomerServiceAgentState.AI_MESSAGE_ID, aiMessageId);
        // 阶段 A 新增：在最终回答生成后，写会话记忆（槽位 + 滚动摘要）。
        // 嵌入 FinalAnswer 而非独立 memory_write 节点：①零拓扑改动 ②不打断 trace/response 组装
        // ③writeConversationMemory 内部已做异常兜底，不会让记忆写入失败拖累整轮 DONE。
        String memoryWriteSummary = writeConversationMemory(state, finalAnswer);
        update.put(CustomerServiceAgentState.TRACE, appendTrace(state.trace(),
                NODE_FINAL_ANSWER, "DONE",
                "生成最终回答，长度=" + finalAnswer.length() + "；" + memoryWriteSummary));
        return update;
    }

    /**
     * 写会话记忆（阶段 A 新增，由 executeFinalAnswer 在生成最终回答后调用）。
     *
     * <p><b>职责</b>：把本轮的关键槽位（activeOrderNo）、主题、意图、风险等级，以及 LLM 生成的
     * 一句话摘要，upsert 进 {@code cs_conversation_memory}。供下一轮 MemoryLoad 读回。</p>
     *
     * <p><b>槽位抽取规则</b>：</p>
     * <ul>
     *   <li>{@code activeOrderNo}：取 allowedOrderNos 第一个（ContextLoad 已合并了 messageText 抽取 +
     *       会话记忆槽位，第一个就是最优先的）。空则不写槽位（避免覆盖已有槽位）。</li>
     *   <li>{@code currentTopic}：第一版用 lastIntent 兜底（TODO：阶段 B 引入独立 topic 推断）。</li>
     *   <li>{@code lastIntent}：从 state.intent().intentCode 取。</li>
     * </ul>
     *
     * <p><b>异常容错（对应计划书 §8.7）</b>：try-catch 包整个方法体，失败只 log + 返回 "记忆写入跳过"，
     * <b>绝不抛异常</b>。原因：FinalAnswer 已经把 AI 消息写库、用户即将拿到答案，
     * 此时记忆写挂了不该让整轮 FAILED（那样用户会看到 500，体验断裂）。</p>
     *
     * @return 给 trace 用的简短描述（如「写会话记忆：activeOrderNo=RO-000001」），失败时返回降级描述。
     */
    private String writeConversationMemory(CustomerServiceAgentState state, String finalAnswer) {
        try {
            // 第 1 步：抽取本轮槽位 delta。只放确定有的字段，避免用 null 覆盖已有槽位。
            Map<String, Object> slotsDelta = new LinkedHashMap<>();
            List<String> orderNos = state.allowedOrderNos();
            if (!orderNos.isEmpty()) {
                // allowedOrderNos 已在 ContextLoad 去重 + 校验过格式，第一个就是当前正在处理的订单。
                slotsDelta.put("activeOrderNo", orderNos.get(0));
            }

            // 第 2 步：抽取主题/意图/风险等级。null 表示「不更新该字段」，保留上一轮的值。
            String lastIntent = state.intent().isEmpty() ? null : (String) state.intent().get("intentCode");
            String currentTopic = lastIntent; // 第一版用 intent 兜底，阶段 B 再做独立 topic 推断。
            String lastRiskLevel = state.riskLevel();

            // 第 3 步：用 LLM 生成一句话摘要（覆盖式滚动）。失败则降级用「userMessage 截断」。
            String summary = generateConversationSummary(state.userMessage(), finalAnswer);

            // 第 4 步：upsert 落库。customerAgentMemoryService 内部已合并 slots（delta 覆盖 existing 同名 key）。
            customerAgentMemoryService.upsertSlots(
                    state.tenantId(),
                    state.customerId(),
                    state.conversationId(),
                    slotsDelta,
                    currentTopic,
                    lastIntent,
                    lastRiskLevel,
                    summary);

            Object activeOrderNo = slotsDelta.get("activeOrderNo");
            return "写会话记忆：activeOrderNo=" + (activeOrderNo != null ? activeOrderNo : "无")
                    + "，summary长度=" + (summary != null ? summary.length() : 0);
        } catch (Exception exception) {
            // 容错：记忆写入失败不影响已生成的 finalAnswer，降级返回描述。
            log.warn("会话记忆写入失败，已跳过：tenantId={}, conversationId={}",
                    state.tenantId(), state.conversationId(), exception);
            return "记忆写入跳过（异常）";
        }
    }

    /**
     * 用 LLM 把本轮对话总结成一句话（阶段 A 新增）。
     *
     * <p>摘要用于下一轮 MemoryLoad 注入 prompt，帮助模型快速理解「这个会话聊到哪了」。
     * 失败时降级为「userMessage 前 50 字 + ...」，保证总有值可写。</p>
     */
    private String generateConversationSummary(String userMessage, String finalAnswer) {
        try {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("userMessage", userMessage);
            context.put("finalAnswer", finalAnswer);
            String summary = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服对话摘要器。用一句中文（不超过 60 字）总结本轮客服对话的核心：
                            用户问了什么、系统回答了什么关键结论。只总结事实，不加评价。
                            示例：用户咨询订单 RO-000001 的退货资格，系统告知符合 7 天退货条件。
                            """)
                    .user("对话 JSON：\n" + toJson(context))
                    .call()
                    .content();
            if (summary != null) {
                summary = summary.trim().replaceAll("\\s+", " ");
            }
            return StringUtils.hasText(summary) ? summary : fallbackSummary(userMessage);
        } catch (Exception exception) {
            log.warn("LLM 生成会话摘要失败，降级用 userMessage 截断", exception);
            return fallbackSummary(userMessage);
        }
    }

    /** 摘要降级：userMessage 截断到 50 字。 */
    private String fallbackSummary(String userMessage) {
        if (!StringUtils.hasText(userMessage)) {
            return "";
        }
        return userMessage.length() > 50 ? userMessage.substring(0, 50) + "..." : userMessage;
    }

    // ============================================================
    // 辅助方法
    // ============================================================

    /**
     * 构造 RunnableConfig，threadId = runId（checkpoint 绑定键）。
     */
    private RunnableConfig runnableConfig(Long runId) {
        return RunnableConfig.builder().threadId(runId.toString()).build();
    }

    /**
     * 构造图启动的初始状态。
     */
    private Map<String, Object> buildInitialInput(AgentGraphRequest request, CsConversationEntity conversation,
                                                  CsCustomerEntity customer, IntentAnalysisResponse intent,
                                                  Long runId, Long userMessageId) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put(CustomerServiceAgentState.TENANT_ID, request.tenantId());
        input.put(CustomerServiceAgentState.CUSTOMER_ID, request.customerId());
        input.put(CustomerServiceAgentState.CUSTOMER_NAME, customer.getCustomerName());
        input.put(CustomerServiceAgentState.CONVERSATION_ID, conversation.getId());
        input.put(CustomerServiceAgentState.RUN_ID, runId);
        input.put(CustomerServiceAgentState.USER_MESSAGE, request.messageText());
        // 第 9.5 阶段修复：把 HTTP body 的 orderNo 真正带进 Graph State。
        // 它仍只是候选，ContextLoad 会校验格式、tenantId 和 customerId 后才写入 allowedOrderNos。
        input.put(CustomerServiceAgentState.REQUEST_ORDER_NO,
                StringUtils.hasText(request.orderNo()) ? request.orderNo().trim().toUpperCase(Locale.ROOT) : "");
        // 初始化 REWRITTEN_QUERY = 原句。query_rewrite 节点执行时会覆盖成真正的改写结果；
        // 如果 query_rewrite 节点异常被吞或功能 disabled，state.rewrittenQuery() 会读到这个原句值，
        // 下游 buildToolUserPrompt 拿到的 rewrittenQuery == userMessage，等价于改写功能下线。
        input.put(CustomerServiceAgentState.REWRITTEN_QUERY, request.messageText());
        input.put(CustomerServiceAgentState.KNOWLEDGE_SPACE_ID,
                request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId());
        input.put(CustomerServiceAgentState.TOP_K, request.topK());
        input.put(CustomerServiceAgentState.MIN_SIMILARITY, request.minSimilarity());
        input.put(CustomerServiceAgentState.RISK_LEVEL, intent.riskLevel());
        input.put(CustomerServiceAgentState.INTENT, objectMapper.convertValue(intent, Map.class));
        input.put(CustomerServiceAgentState.SHOULD_ESCALATE, intent.shouldEscalate());
        input.put(CustomerServiceAgentState.USER_MESSAGE_ID, userMessageId);
        input.put(CustomerServiceAgentState.TRACE, new ArrayList<Map<String, Object>>());
        input.put(CustomerServiceAgentState.OBSERVABILITY, new LinkedHashMap<String, Object>());
        input.put(CustomerServiceAgentState.TASK_PLAN, new LinkedHashMap<String, Object>());
        input.put(CustomerServiceAgentState.TASK_RESULTS, new ArrayList<Map<String, Object>>());
        input.put(CustomerServiceAgentState.TASK_SUMMARY, new LinkedHashMap<String, Object>());
        input.put(CustomerServiceAgentState.OUTCOME, "UNKNOWN");
        return input;
    }

    /**
     * 追加一条 trace 记录（不可变 List 的拷贝追加）。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> appendTrace(List<Map<String, Object>> existing,
                                                  String nodeName, String action, String summary) {
        List<Map<String, Object>> updated = new ArrayList<>(existing == null ? List.of() : existing);
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("node", nodeName);
        step.put("action", action);
        step.put("summary", summary);
        step.put("timestamp", LocalDateTime.now().toString());
        updated.add(step);
        return updated;
    }

    /**
     * 合并一个节点的机器可读观测指标。
     *
     * <p>LangGraph4j 节点返回的是 partial update，不能直接修改原 state Map。
     * 因此这里每次都复制一份旧 observability，再把当前节点指标放到固定 key 下。
     * 这样既符合不可变更新风格，也避免多个节点互相覆盖。</p>
     */
    private Map<String, Object> mergeObservation(Map<String, Object> existing,
                                                 String section,
                                                 Map<String, Object> sectionMetrics) {
        Map<String, Object> updated = new LinkedHashMap<>(existing == null ? Map.of() : existing);
        updated.put(section, sectionMetrics == null ? Map.of() : new LinkedHashMap<>(sectionMetrics));
        return updated;
    }

    /** 把 JSON/Map 中的数字安全转成 int，缺失或格式异常时返回 0。 */
    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    /**
     * 解析本轮允许的订单号白名单。
     *
     * <p><b>订单号来源（按优先级合并去重）</b>：</p>
     * <ol>
     *   <li>request.orderNo（HTTP body 显式字段）—— 解决调用方不在自然语言中重复订单号的场景。</li>
     *   <li>userMessage 抽取（{@code RO-\d{6}} 正则）—— 本轮显式提到的订单号，最优先。</li>
     *   <li>activeSlots.activeOrderNo（会话记忆槽位）—— 阶段 A 新增。
     *       解决「这个订单」「刚才那个」等多轮指代：用户第二轮不带订单号时，从记忆槽位继承。</li>
     * </ol>
     *
     * <p><b>安全校验</b>：从槽位取来的订单号同样过 {@link #ORDER_NO_PATTERN_STRICT} 严格正则，
     * 防止槽位被污染成非法字符串（例如有人手工改库）。这里只收集候选，ContextLoad 还会校验订单属于
     * 当前 tenantId + customerId，候选不会直接成为工具授权。</p>
     */
    private List<String> resolveAllowedOrderNos(CustomerServiceAgentState state) {
        Set<String> orderNos = new LinkedHashSet<>();
        // 来源 1：HTTP body 的 orderNo。必须先过严格格式，不能因为字段来自后端 DTO 就跳过校验。
        if (StringUtils.hasText(state.requestOrderNo())) {
            String requestOrderNo = state.requestOrderNo().trim().toUpperCase(Locale.ROOT);
            if (ORDER_NO_PATTERN_STRICT.matcher(requestOrderNo).matches()) {
                orderNos.add(requestOrderNo);
            }
        }
        // 来源 2：从 userMessage 抽取 RO-\d{6}（本轮显式提到的订单号）。
        Matcher matcher = ORDER_NO_IN_TEXT_PATTERN.matcher(state.userMessage());
        while (matcher.find()) {
            orderNos.add(matcher.group().toUpperCase(Locale.ROOT));
        }
        // 来源 3（阶段 A 新增）：从会话记忆槽位继承 activeOrderNo。
        // 解决多轮指代：用户第一轮「查 RO-000001」，第二轮「这个订单还能退吗」时，
        // messageText 里没有订单号，必须从记忆槽位取。
        Object activeOrderNoObj = state.activeSlots().get("activeOrderNo");
        if (activeOrderNoObj instanceof String activeOrderNo && !activeOrderNo.isBlank()) {
            String upper = activeOrderNo.toUpperCase(Locale.ROOT);
            // 严格校验：必须是 RO-\d{6} 格式，防止槽位被污染（手工改库/异常写入）。
            if (ORDER_NO_PATTERN_STRICT.matcher(upper).matches()) {
                orderNos.add(upper);
            }
        }
        return List.copyOf(orderNos);
    }

    /**
     * 判断本轮是否需要 RAG（规则兜底版）。
     *
     * <p>这个方法只决定 trace 里的计划标记，不直接执行检索。
     * 真实检索仍发生在 ToolExecution 节点的 searchCustomerKnowledge 工具里。
     * 这里要特别兼容中文自然表达：用户可能写“超过 7 天”“超过7天”“超过七天”，
     * 也可能把一个问题拆成“还能退吗 + 需要哪些材料”。这些都属于政策依据问题，应该标记 needRag=true。</p>
     */
    private boolean judgeNeedRag(CustomerServiceAgentState state) {
        // 第 1 步：读取意图码。后端规则识别里政策咨询真实取值是 POLICY_CONSULT，不是 POLICY。
        Object intentValue = state.intent().isEmpty() ? "" : state.intent().getOrDefault("intentCode", "");
        String intentCode = String.valueOf(intentValue);
        if ("POLICY_CONSULT".equalsIgnoreCase(intentCode) || "UNKNOWN".equalsIgnoreCase(intentCode)) {
            return true;
        }

        // 第 2 步：归一化用户消息。
        // 去掉空白是为了让“超过 7 天”和“超过7天”走同一套关键词判断。
        String message = (state.userMessage() == null ? "" : state.userMessage())
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "");

        // 第 3 步：政策/规则/材料/条件类问题必须需要 RAG。
        // 这些词不表示要直接办理业务，而是要求回答“依据是什么、材料是什么、条件是什么”。
        return message.contains("政策")
                || message.contains("规则")
                || message.contains("材料")
                || message.contains("条件")
                || message.contains("需要哪些")
                || message.contains("能不能退")
                || message.contains("还能退")
                || message.contains("是否能退")
                || message.contains("超过7天")
                || message.contains("超过七天")
                || message.contains("7天无理由")
                || message.contains("七天无理由")
                || message.contains("质量问题")
                || message.contains("售后政策")
                || message.contains("退货政策")
                || message.contains("退款政策")
                || message.contains("发票规则")
                || message.contains("优惠券规则");
    }

    /**
     * 构造工具调用的 ChatClient（和 5.6 几乎一致的系统提示）。
     */
    private ChatClient buildToolChatClient() {
        return chatClientBuilder
                .defaultSystem("""
                        你是一个生产级智能客服 Agent。
                        你可以自主调用两类工具：
                        1. 只读查询工具：查询知识库、订单、物流、退款资格、工单分流结果。
                        2. 动作请求工具：proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice。

                        必须遵守：
                        1. 只能基于工具结果、知识库引用和用户消息回答，不要编造订单状态、退款资格或政策。
                        2. 动作请求工具只生成「待确认动作」，不会真的执行退款、发券、开票。
                           调用后返回的 JSON 含 pendingActionId、actionNo、confirmToken。
                           你的回复必须如实告诉用户「已生成待确认申请，确认后才会执行」。
                        3. 如果缺少订单号，应先追问订单号；售后/开票工具的 orderNo 必须来自 allowedOrderNos。
                        4. 回复要清晰、简洁，包含下一步建议。
                        """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                .build();
    }

    /**
     * 为单个结构化任务构造执行 Prompt。
     *
     * <p>这里不再把整条用户消息当成“本次要全部处理的任务”，而是明确给出 taskId、taskType、
     * normalizedQuery 和后端授权上下文。模型只能处理当前一项；其它诉求由循环中的其它任务负责。</p>
     */
    private String buildSingleTaskPrompt(CustomerServiceAgentState state,
                                         CustomerTaskSpec task,
                                         CustomerSpecialistAgentProfile specialistProfile) {
        Map<String, Object> taskContext = new LinkedHashMap<>();
        taskContext.put("taskId", task.taskId());
        taskContext.put("taskType", task.taskType().name());
        taskContext.put("agentRole", task.agentRole().name());
        taskContext.put("sourceSpan", task.sourceSpan());
        taskContext.put("normalizedQuery", task.normalizedQuery());
        taskContext.put("businessKeys", task.businessKeys());
        taskContext.put("allowedOrderNos", state.allowedOrderNos());
        taskContext.put("activeSlots", state.activeSlots());
        taskContext.put("relatedMemories", state.relatedMemories());
        taskContext.put("requiresApproval", task.requiresApproval());
        taskContext.put("allowedTools", task.toolNames());
        taskContext.put("specialistAllowedTaskTypes", specialistProfile.supportedTaskTypes());
        return """
                你现在是 %s，只处理下面一个结构化客服子任务，不能顺带处理用户的其它诉求。
                只能使用本次实际下发的工具；allowedTools 只是可读说明，不能要求系统提供其它工具。

                领域角色约束：%s

                执行规则：
                1. 有业务工具的任务必须基于工具结果回答，不能凭记忆编造实时订单、物流或政策事实。
                2. 动作任务只能调用 propose 工具生成待确认申请，绝不能声称已经退款、开票或发券。
                3. 如果工具拒绝或缺少参数，要明确说还缺什么，不要伪装成功。
                4. 回复只写当前任务的结论，不要合并最终总回答。

                任务上下文 JSON：
                %s
                """.formatted(specialistProfile.role(), specialistProfile.executionInstruction(), toJson(taskContext));
    }

    /**
     * 构造工具调用的用户提示（在 5.6 基础上补充会话记忆上下文，阶段 A）。
     *
     * <p>新增注入 {@code activeSlots} 和 {@code memoryContext}，让模型能识别多轮指代
     * （「这个订单」「刚才那个售后」），并补充 prompt 指引说明何时参考记忆槽位。</p>
     */
    private String buildToolUserPrompt(CustomerServiceAgentState state) {
        Map<String, Object> promptContext = new LinkedHashMap<>();
        promptContext.put("userMessage", state.userMessage());
        // query_rewrite 阶段新增：注入改写后的 query。
        // 让模型在调 searchCustomerKnowledge 时优先用改写后的 query（更贴近知识库表达，召回率更高）。
        // fail-open 或 SKIP 时 rewrittenQuery 等于 userMessage，模型行为退化到改写功能下线。
        promptContext.put("rewrittenQuery", state.rewrittenQuery());
        promptContext.put("allowedOrderNos", state.allowedOrderNos());
        promptContext.put("intentCode", state.intent().isEmpty() ? null : state.intent().get("intentCode"));
        promptContext.put("riskLevel", state.riskLevel());
        promptContext.put("shouldEscalate", state.shouldEscalate());
        // 阶段 A 新增：注入会话记忆槽位和完整上下文。
        // activeSlots 主要给模型看「当前正在处理哪个订单/售后」，memoryContext 包含摘要和历史主题。
        promptContext.put("activeSlots", state.activeSlots());
        promptContext.put("memoryContext", state.memoryContext());
        // 阶段 C 新增：注入跨会话召回的相关历史事件（混合召回：向量 + SQL）。
        promptContext.put("relatedMemories", state.relatedMemories());
        return """
                请处理以下客服消息。你可以自主决定是否调用工具。
                如果用户询问政策、规则、材料、条件、能否退、超过七天、质量问题等，必须先调用 searchCustomerKnowledge 后再回答。
                如果用户明确要求退货、退款、换货，且 allowedOrderNos 非空，可以调用 proposeCreateAfterSales 生成待确认售后申请。
                如果用户要求补开发票，且 allowedOrderNos 非空，可以调用 proposeCreateInvoice 生成待确认开票申请。
                注意：propose 系列工具只是「提议」，不会真的执行。回复用户时必须说明动作编号和「确认后才执行」。
                如果 allowedOrderNos 为空但用户想做售后/开票，必须先追问订单号。

                【多轮指代消解】当用户使用「这个订单」「刚才那个单」「继续处理」「那还需要什么材料」等指代表达，
                且 messageText 里没有显式订单号时，参考 activeSlots.activeOrderNo（系统已从会话记忆加载到 allowedOrderNos）。
                但涉及订单实时状态（发货、退款到账等）必须调用 getRetailOrderDetail 等工具重新确认，不能只凭记忆。

                【跨会话历史召回】relatedMemories 是向量召回的跨会话历史事件（带 score/confidence/source）。
                当用户用「我之前那个...」「上次那个问题」等模糊表达提到历史时，参考其中 score 高的事件理解客户意图。
                同样适用「读时确认」：长期记忆只作为历史上下文，涉及订单/售后实时状态必须调工具确认（记忆可能过期）。

                【检索优化】rewrittenQuery 是系统对用户消息的规范化改写（如口语→书面语："退货的钱多久到" → "退款到账时效"）。
                调用 searchCustomerKnowledge 工具时，如果 rewrittenQuery 非空且与 userMessage 不同，
                优先用 rewrittenQuery 作为 question 参数——它能显著提升知识库召回率。
                回复用户时仍然基于 userMessage 的原始语境，不要让用户感觉到你用了改写后的表达。

                上下文 JSON：
                %s
                """.formatted(toJson(promptContext));
    }

    /**
     * 加载最近 N 条会话消息（和 5.5/5.6 一致）。
     */
    private List<Message> loadRecentMessages(Long conversationId) {
        if (conversationId == null) {
            return new ArrayList<>();
        }
        List<CsMessageEntity> records = messageMapper.selectList(new LambdaQueryWrapper<CsMessageEntity>()
                .eq(CsMessageEntity::getConversationId, conversationId)
                .orderByDesc(CsMessageEntity::getCreatedAt)
                .orderByDesc(CsMessageEntity::getId)
                .last("LIMIT " + DEFAULT_HISTORY_LIMIT));
        List<Message> messages = new ArrayList<>();
        for (int i = records.size() - 1; i >= 0; i--) {
            CsMessageEntity message = records.get(i);
            if (SENDER_TYPE_AI.equals(message.getSenderType())) {
                messages.add(new AssistantMessage(message.getContentText()));
            } else if (SENDER_TYPE_CUSTOMER.equals(message.getSenderType())) {
                messages.add(new UserMessage(message.getContentText()));
            }
        }
        return messages;
    }

    /**
     * 从 toolResults 提取 RAG 答案（如果模型调了 searchCustomerKnowledge）。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> extractRagFromToolResults(List<Map<String, Object>> toolResults) {
        for (Map<String, Object> toolResult : toolResults) {
            if ("searchCustomerKnowledge".equals(toolResult.get("toolName"))) {
                Object payload = toolResult.get("payload");
                if (payload instanceof Map<?, ?> map && map.get("payload") instanceof Map<?, ?> ragPayload) {
                    return (Map<String, Object>) ragPayload;
                }
            }
        }
        return Map.of("hitStatus", "NOT_CALLED");
    }

    /**
     * 用 LLM 生成最终回答（有审批结果或工单时）。
     */
    private String generateFinalAnswerWithLLM(CustomerServiceAgentState state, String toolAnswer) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("userMessage", state.userMessage());
        context.put("toolAnswer", toolAnswer);
        context.put("approvalResult", state.approvalResult());
        context.put("ticketInfo", state.ticketInfo());
        context.put("ragAnswer", state.ragAnswer());
        try {
            String answer = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服最终回答生成器。基于以下上下文 JSON 生成给用户的最终回答。
                            要求：
                            1. 如果 approvalResult.status=SUCCEEDED，告知用户动作已执行成功。
                            2. 如果 approvalResult.status=FAILED，告知用户动作执行失败并说明已转人工。
                            3. 如果有 ticketInfo，告知用户已创建工单并转人工。
                            4. 回复要清晰、简洁、有同理心。
                            """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                    .user("上下文 JSON：\n" + toJson(context))
                    .call()
                    .content();
            return StringUtils.hasText(answer) ? answer : toolAnswer;
        } catch (Exception exception) {
            log.warn("LLM 生成最终回答失败，降级用 toolAnswer", exception);
            return StringUtils.hasText(toolAnswer) ? toolAnswer : "当前问题已记录，建议联系人工客服。";
        }
    }

    /**
     * 把 ToolResult 列表转成 Map 列表（用于写入图状态）。
     */
    private List<Map<String, Object>> convertToolResultsToMaps(List<CustomerAgentChatResponse.ToolResult> toolResults) {
        return objectMapper.convertValue(toolResults, List.class);
    }

    /** 给扁平 ToolResult 增加 taskId，兼容旧响应的同时支持逐任务审计。 */
    private List<Map<String, Object>> tagToolResults(String taskId,
                                                    List<CustomerAgentChatResponse.ToolResult> toolResults) {
        List<Map<String, Object>> tagged = new ArrayList<>();
        for (Map<String, Object> raw : convertToolResultsToMaps(toolResults)) {
            Map<String, Object> item = new LinkedHashMap<>(raw);
            item.put("taskId", taskId);
            tagged.add(item);
        }
        return List.copyOf(tagged);
    }

    /** 给 pending action 响应投影增加 taskId；数据库级绑定将在第 9.8 阶段落表。 */
    private List<Map<String, Object>> tagPendingActions(String taskId,
                                                       List<PendingActionSummary> pendingActions) {
        List<Map<String, Object>> tagged = new ArrayList<>();
        for (PendingActionSummary summary : pendingActions) {
            Map<String, Object> item = new LinkedHashMap<>(toMap(summary));
            item.put("taskId", taskId);
            tagged.add(item);
        }
        return List.copyOf(tagged);
    }

    /** 把 record 列表转换成 checkpoint 可安全序列化的 List&lt;Map&gt;。 */
    private List<Map<String, Object>> toMapList(List<?> values) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object value : values == null ? List.of() : values) {
            result.add(toMap(value));
        }
        return List.copyOf(result);
    }

    /** 把 record/DTO 转成 Graph State 使用的纯 Map。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object value) {
        return objectMapper.convertValue(value, Map.class);
    }

    /** 从 checkpoint 的 Map 恢复强类型对象；字段缺失由 record 默认转换规则处理。 */
    private <T> T fromMap(Map<String, Object> value, Class<T> type) {
        if (value == null || value.isEmpty()) {
            if (type == CustomerTaskPlan.class) {
                return type.cast(new CustomerTaskPlan("v1", "", false, "EMPTY", 0.0,
                        false, List.of("旧 checkpoint 没有 taskPlan"), List.of()));
            }
            throw new IllegalArgumentException("无法从空 Map 恢复 " + type.getSimpleName());
        }
        return objectMapper.convertValue(value, type);
    }

    /**
     * 建单逻辑（复用 5.5 模式）。
     */
    private CsTicketEntity createTicketIfNeeded(CustomerServiceAgentState state) {
        // 先查是否已有未关单的工单。
        CsTicketEntity existing = ticketMapper.selectOne(new LambdaQueryWrapper<CsTicketEntity>()
                .eq(CsTicketEntity::getTenantId, state.tenantId())
                .eq(CsTicketEntity::getConversationId, state.conversationId())
                .in(CsTicketEntity::getTicketStatus, "OPEN", "ASSIGNED", "PENDING_CUSTOMER", "PENDING_INTERNAL")
                .orderByDesc(CsTicketEntity::getId)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing;
        }
        LocalDateTime now = LocalDateTime.now();
        String intentCode = state.intent().isEmpty() ? "UNKNOWN" : (String) state.intent().getOrDefault("intentCode", "UNKNOWN");
        CsTicketEntity ticket = new CsTicketEntity();
        ticket.setTenantId(state.tenantId());
        ticket.setTicketNo("TK-GRAPH-" + state.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        ticket.setCustomerId(state.customerId());
        ticket.setConversationId(state.conversationId());
        ticket.setTicketType(intentCode);
        ticket.setTicketStatus(STATUS_OPEN);
        ticket.setPriority("HIGH");
        ticket.setRiskLevel(state.riskLevel());
        ticket.setSentiment(DEFAULT_SENTIMENT);
        ticket.setTitle("AgentGraph 转人工：" + intentCode);
        ticket.setDescription("用户原文：" + state.userMessage());
        ticket.setEscalated(state.shouldEscalate());
        ticket.setMetadata(toJson(Map.of("source", "stage-5.7-agent-graph")));
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);
        ticketMapper.insert(ticket);
        return ticket;
    }

    // ============================================================
    // 响应构造 + 数据库写入辅助
    // ============================================================

    private AgentGraphResponse buildDoneResponse(Long runId, Long conversationId, CustomerServiceAgentState state) {
        return new AgentGraphResponse(
                state.finalAnswer(),
                conversationId,
                runId,
                AgentGraphResponse.STATUS_DONE,
                state.intent(),
                state.toolResults(),
                state.pendingActions(),
                state.ragAnswer(),
                state.ticketInfo(),
                state.trace(),
                state.observability(),
                state.taskPlan(),
                state.taskResults(),
                state.taskSummary(),
                state.outcome(),
                null,
                null
        );
    }

    private AgentGraphResponse buildBlockedResponse(Long runId, Long conversationId,
                                                    CustomerServiceAgentState state, String blockedAtNode) {
        return new AgentGraphResponse(
                "本轮已生成 " + state.pendingActions().size() + " 个待确认动作，请调用 /api/v1/cs/pending-actions/{id}/confirm 确认后继续。",
                conversationId,
                runId,
                AgentGraphResponse.STATUS_BLOCKED,
                state.intent(),
                state.toolResults(),
                state.pendingActions(),
                state.ragAnswer(),
                state.ticketInfo(),
                state.trace(),
                state.observability(),
                state.taskPlan(),
                state.taskResults(),
                state.taskSummary(),
                "PENDING_APPROVAL",
                blockedAtNode,
                null
        );
    }

    private AgentGraphResponse buildFailedResponse(Long runId, Long conversationId, String errorMessage) {
        return new AgentGraphResponse(
                null, conversationId, runId, AgentGraphResponse.STATUS_FAILED,
                Map.of(), List.of(), List.of(), Map.of(), Map.of(), List.of(),
                Map.of("graph", Map.of("failed", true, "errorMessage", errorMessage)),
                Map.of(), List.of(), Map.of("outcome", "FAILED"), "FAILED",
                null, errorMessage
        );
    }

    private CsConversationEntity findOrCreateConversation(AgentGraphRequest request, CsCustomerEntity customer) {
        if (request.conversationId() != null) {
            CsConversationEntity conversation = conversationMapper.selectById(request.conversationId());
            if (conversation == null
                    || !request.tenantId().equals(conversation.getTenantId())
                    || !customer.getId().equals(conversation.getCustomerId())) {
                throw new IllegalArgumentException("会话不存在或不属于当前租户/客户 conversationId=" + request.conversationId());
            }
            return conversation;
        }
        LocalDateTime now = LocalDateTime.now();
        CsConversationEntity conversation = new CsConversationEntity();
        conversation.setTenantId(request.tenantId());
        conversation.setConversationNo("CV-GRAPH-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        conversation.setCustomerId(customer.getId());
        conversation.setChannelType(normalizeUpperOrDefault(request.channelType(), DEFAULT_CHANNEL_TYPE));
        conversation.setConversationStatus(STATUS_OPEN);
        conversation.setSentiment(DEFAULT_SENTIMENT);
        conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
        conversation.setLastMessageAt(now);
        conversation.setMetadata(toJson(Map.of("source", "stage-5.7-agent-graph")));
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);
        conversationMapper.insert(conversation);
        return conversation;
    }

    private CsMessageEntity insertMessage(Long tenantId, Long conversationId, String senderType, Long senderId,
                                          String contentText, boolean llmGenerated, String riskLevel,
                                          String intentCode, String metadata) {
        CsMessageEntity message = new CsMessageEntity();
        message.setTenantId(tenantId);
        message.setConversationId(conversationId);
        message.setSenderType(senderType);
        message.setSenderId(senderId);
        message.setMessageType(MESSAGE_TYPE_TEXT);
        message.setContentText(contentText);
        message.setContentJson(EMPTY_JSON);
        message.setLlmGenerated(llmGenerated);
        message.setRiskLevel(riskLevel);
        message.setIntentCode(intentCode);
        message.setMetadata(metadata);
        message.setCreatedAt(LocalDateTime.now());
        messageMapper.insert(message);
        return message;
    }

    private void updateConversationAnalysis(CsConversationEntity conversation, IntentAnalysisResponse intent) {
        conversation.setCurrentIntent(intent.intentCode());
        conversation.setSentiment(intent.sentiment());
        conversation.setRiskLevel(intent.riskLevel());
        conversation.setMetadata(toJson(Map.of(
                "source", "stage-5.7-agent-graph",
                "intentAnalysis", intent
        )));
        conversation.setUpdatedAt(LocalDateTime.now());
        conversationMapper.updateById(conversation);
    }

    private void touchConversation(Long conversationId) {
        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        conversation.setLastMessageAt(now);
        conversation.setUpdatedAt(now);
        conversationMapper.updateById(conversation);
    }

    private CsTenantEntity requireTenantExists(Long tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        CsTenantEntity tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw new IllegalArgumentException("租户不存在 tenantId=" + tenantId);
        }
        return tenant;
    }

    private CsCustomerEntity requireCustomerInTenant(Long tenantId, Long customerId) {
        if (customerId == null) {
            throw new IllegalArgumentException("customerId 不能为空");
        }
        CsCustomerEntity customer = customerMapper.selectById(customerId);
        if (customer == null || !tenantId.equals(customer.getTenantId())) {
            throw new IllegalArgumentException("客户不存在或不属于当前租户 customerId=" + customerId);
        }
        return customer;
    }

    private String normalizeUpperOrDefault(String value, String defaultValue) {
        if (!StringUtils.hasText(value)) {
            return defaultValue;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            return EMPTY_JSON;
        }
    }
}
