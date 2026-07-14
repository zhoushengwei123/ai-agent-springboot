package com.example.aiagent.customer.agent.graph;

import org.bsc.langgraph4j.state.AgentState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 5.7 客服 AgentGraph 的状态对象。
 *
 * <p>这个类是 LangGraph4j StateGraph 的「显式状态机」：把图执行过程中需要跨节点传递的所有字段
 * 集中定义，让阅读代码时一眼看出哪些数据属于图状态、哪些只是局部变量。</p>
 *
 * <p>继承 {@link AgentState}（而非自定义独立对象）的原因：
 * LangGraph4j 的 Checkpoint / Resume / updateState 都围绕 {@code Map<String,Object>} 运作，
 * 我们做的是「在 Map 之上加可读性」，而不是绕开框架约定。
 * 每个状态字段是一个 {@code public static final String} 常量（key），值通过继承的 {@code value(KEY)} 读取。</p>
 *
 * <p>和阶段 7 workflow 包的 {@code OrderRefundWorkflowState} 的区别：
 * workflow 是固定 8 步退款流水线，状态字段是「每一步的产物」（orderInfo/refundDecision 等）；
 * 5.7 的 AgentGraph（第 9.5 阶段已补强结构化多意图节点）按「客服业务语义」组织状态字段
 * （意图、计划、工具结果、待确认动作、RAG 答案、工单、最终回答），
 * 因为客服场景的工具组合是动态的，不是固定流水线。</p>
 *
 * <p>关键字段分组：
 * <ul>
 *   <li>身份与上下文：tenantId/customerId/conversationId/runId/userMessage/allowedOrderNos</li>
 *   <li>风控：intent/riskLevel/shouldEscalate</li>
 *   <li>编排：plan/needRag/taskPlan/taskResults/taskSummary</li>
 *   <li>执行产物：toolResults/pendingActions/ragAnswer</li>
 *   <li>工单与回答：ticketInfo/finalAnswer</li>
 *   <li>审计：trace（每节点追加一条）</li>
 * </ul>
 * </p>
 */
public class CustomerServiceAgentState extends AgentState {

    // ============================================================
    // 身份与上下文
    // ============================================================

    /** 当前租户 ID（多租户隔离边界，由后端注入，不由模型传入）。 */
    public static final String TENANT_ID = "tenantId";

    /** 当前客户 ID（由后端校验，工具层用它发券/建售后单）。 */
    public static final String CUSTOMER_ID = "customerId";

    /** 客户名（可选，给发券等动作摘要展示用）。 */
    public static final String CUSTOMER_NAME = "customerName";

    /** 当前会话 ID（cs_conversation 主键，多轮上下文挂载点）。 */
    public static final String CONVERSATION_ID = "conversationId";

    /** 当前 agent_run 主键（threadId↔runId 映射的核心，checkpoint 绑定它）。 */
    public static final String RUN_ID = "runId";

    /** 用户本轮原始消息文本。 */
    public static final String USER_MESSAGE = "userMessage";

    /** 本轮显式授权的订单号白名单（来自 request.orderNo + messageText 抽取）。 */
    public static final String ALLOWED_ORDER_NOS = "allowedOrderNos";

    /**
     * HTTP body 显式传入的订单号种子。
     *
     * <p>历史实现虽然在 AgentGraphRequest 暴露了 orderNo，却没有写入 Graph State，导致用户只在 JSON
     * 字段传订单号、正文不重复订单号时，工具白名单为空。本字段把请求值保留到 ContextLoad，仍需经过
     * 格式校验和租户/客户归属校验后才能进入 ALLOWED_ORDER_NOS。</p>
     */
    public static final String REQUEST_ORDER_NO = "requestOrderNo";

    /**
     * 会话记忆上下文（阶段 A，MemoryLoadNode 产出）。
     * <p>含 activeSlots / currentTopic / lastIntent / summary，整体注入 ToolExecution 的 prompt。</p>
     * <p>注意：MEMORY_CONTEXT 包含 ACTIVE_SLOTS，二者有重叠 —— 分开两个 key 是因为
     * ACTIVE_SLOTS 还要被 ContextLoad 单独消费（取 activeOrderNo 补进 allowedOrderNos），
     * 而 MEMORY_CONTEXT 给 prompt 用整体。这是有意的冗余，便于不同节点按需读取。</p>
     */
    public static final String MEMORY_CONTEXT = "memoryContext";

    /**
     * 当前会话激活的槽位（阶段 A，MemoryLoadNode 产出，ContextLoad 消费）。
     * <p>典型 key：activeOrderNo、lastPendingActionId、lastActionType。
     * 值类型 Map&lt;String,Object&gt;，从 cs_conversation_memory.slots_json 反序列化来。</p>
     */
    public static final String ACTIVE_SLOTS = "activeSlots";

    /**
     * 跨会话召回的相关历史事件（阶段 C，MemoryLoadNode 产出，ToolExecution prompt 消费）。
     * <p>值类型 List&lt;Map&gt;，每条含 eventType/content/score/sourceType/confidence/source(VECTOR/SQL)。
     * 由向量召回（importance≥0.4 的事件）+ SQL 结构化召回（importance&lt;0.4）混合而成。</p>
     */
    public static final String RELATED_MEMORIES = "relatedMemories";

    /**
     * 改写后的 query（query_rewrite 节点产出）。
     *
     * <p>由 query_rewrite 节点写入，用于：</p>
     * <ul>
     *   <li>{@code buildToolUserPrompt} 注入 prompt，引导模型调 searchCustomerKnowledge 时用改写后的 query</li>
     *   <li>trace 显示原句 vs 改写结果对比</li>
     *   <li>落 {@code cs_knowledge_retrieval_log.rewritten_query}（已在 schema 预留）</li>
     * </ul>
     * <p>Skip 或 fail-open 时等于 {@link #USER_MESSAGE}（原句）。</p>
     */
    public static final String REWRITTEN_QUERY = "rewrittenQuery";

    /** 知识库空间 ID（RAG 节点用）。 */
    public static final String KNOWLEDGE_SPACE_ID = "knowledgeSpaceId";

    /** RAG topK。 */
    public static final String TOP_K = "topK";

    /** RAG 低置信度阈值。 */
    public static final String MIN_SIMILARITY = "minSimilarity";

    // ============================================================
    // 风控（IntentRiskNode 产出）
    // ============================================================

    /** 意图识别结果（IntentAnalysisResponse 序列化后的 Map）。 */
    public static final String INTENT = "intent";

    /** 本轮风险等级（NONE/LOW/MEDIUM/HIGH/CRITICAL）。 */
    public static final String RISK_LEVEL = "riskLevel";

    /** 是否需要人工接管（高风险投诉=true 时条件边直接路由到 TicketEscalation）。 */
    public static final String SHOULD_ESCALATE = "shouldEscalate";

    // ============================================================
    // 编排（PlanNode 产出）
    // ============================================================

    /** LLM 生成的执行计划（含需要调哪些工具、是否 propose 动作的提示词）。 */
    public static final String PLAN = "plan";

    /** 是否需要 RAG 政策解答（PlanNode 判断，RagAnswerNode 据此决定是否执行）。 */
    public static final String NEED_RAG = "needRag";

    // ============================================================
    // 第 9.5 阶段：结构化多意图任务总账
    // ============================================================

    /**
     * 已通过 Planner、完整性门禁和 Dispatcher 的结构化任务计划。
     * <p>Checkpoint JSON 反序列化后是 Map/List，不在 State 中保存 Java record，避免恢复时类型不兼容。</p>
     */
    public static final String TASK_PLAN = "taskPlan";

    /** 每个 taskId 对应的独立执行结果；最终聚合前必须与 TASK_PLAN 一一对应。 */
    public static final String TASK_RESULTS = "taskResults";

    /** TaskAggregator 生成的成功/待确认/失败计数和 terminalComplete。 */
    public static final String TASK_SUMMARY = "taskSummary";

    /** 整轮业务结果，和 Graph 技术状态分离：SUCCESS/PARTIAL_SUCCESS/NEED_CLARIFICATION 等。 */
    public static final String OUTCOME = "outcome";

    // ============================================================
    // 执行产物（ToolExecutionNode 产出）
    // ============================================================

    /** 工具调用结果摘要列表（含只读工具和动作提议）。 */
    public static final String TOOL_RESULTS = "toolResults";

    /** 本轮生成的待确认动作列表（PendingActionSummary）。非空时条件边路由到 ApprovalGate。 */
    public static final String PENDING_ACTIONS = "pendingActions";

    // ============================================================
    // RAG 与审批产物
    // ============================================================

    /** RAG 政策答案（RagAnswerNode 产出，可能为空）。 */
    public static final String RAG_ANSWER = "ragAnswer";

    /** ApprovalGate 节点恢复后的执行结果摘要（动作是否成功/失败/拒绝）。 */
    public static final String APPROVAL_RESULT = "approvalResult";

    // ============================================================
    // 工单与最终回答
    // ============================================================

    /** 工单信息（TicketEscalationNode 产出，可能为空）。 */
    public static final String TICKET_INFO = "ticketInfo";

    /** 最终给用户的回答（FinalAnswerNode 产出）。 */
    public static final String FINAL_ANSWER = "finalAnswer";

    /** 用户消息 ID（写库后回填，便于响应引用）。 */
    public static final String USER_MESSAGE_ID = "userMessageId";

    /** AI 消息 ID（写库后回填）。 */
    public static final String AI_MESSAGE_ID = "aiMessageId";

    // ============================================================
    // 审计 trace（每节点追加一条）
    // ============================================================

    /** 节点执行轨迹列表（每条含 nodeName/action/summary）。 */
    public static final String TRACE = "trace";

    /**
     * 机器可读观测指标。
     *
     * <p>trace 是给人排查用的自然语言摘要，适合前端展示和 debug；
     * observability 是给评估系统、监控看板和发布门禁消费的结构化 Map。
     * 例如 memory.slotCount、queryRewrite.strategy、rag.hitStatus 这些字段如果只写在 trace 文案里，
     * 后续统计就只能靠字符串解析，生产环境不可维护。</p>
     */
    public static final String OBSERVABILITY = "observability";

    // ============================================================
    // 构造与访问器
    // ============================================================

    /**
     * 构造方法，遵循 LangGraph4j 框架约定。
     *
     * <p>这个构造器会作为方法引用传给 {@code new StateGraph<>(CustomerServiceAgentState::new)}。
     * initData 是图启动时的初始状态 Map，或节点返回的 partial update 合并后的 Map。</p>
     *
     * @param initData 初始状态数据。
     */
    public CustomerServiceAgentState(Map<String, Object> initData) {
        super(initData);
    }

    /**
     * 读取租户 ID。
     *
     * @return 租户 ID；未设置时返回 null。
     */
    public Long tenantId() {
        return value(TENANT_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /**
     * 读取客户 ID。
     *
     * @return 客户 ID；未设置时返回 null。
     */
    public Long customerId() {
        return value(CUSTOMER_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取客户名；未设置时返回 null。 */
    public String customerName() {
        return value(CUSTOMER_NAME).map(Object::toString).orElse(null);
    }

    /** 读取会话 ID；未设置时返回 null。 */
    public Long conversationId() {
        return value(CONVERSATION_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取 agent_run ID（threadId）；未设置时返回 null。 */
    public Long runId() {
        return value(RUN_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取用户原始消息；未设置时返回空串。 */
    public String userMessage() {
        return value(USER_MESSAGE).map(Object::toString).orElse("");
    }

    /** 读取 HTTP body 显式订单号；未传时返回空串。 */
    public String requestOrderNo() {
        return value(REQUEST_ORDER_NO).map(Object::toString).orElse("");
    }

    /**
     * 读取改写后的 query；未设置时回退到 {@link #userMessage()}（原句）。
     *
     * <p>这个 fallback 行为是 fail-open 的体现——即使 query_rewrite 节点因为某种原因没写
     * REWRITTEN_QUERY（比如节点本身异常被图吞了），下游也能拿到原句继续执行。</p>
     */
    public String rewrittenQuery() {
        return value(REWRITTEN_QUERY).map(Object::toString).orElse(userMessage());
    }

    /** 读取订单号白名单；未设置时返回空 List。 */
    @SuppressWarnings("unchecked")
    public List<String> allowedOrderNos() {
        return value(ALLOWED_ORDER_NOS).map(v -> (List<String>) v).orElse(List.of());
    }

    /**
     * 读取会话记忆上下文（含 activeSlots/currentTopic/summary）；未设置时返回空 Map。
     * <p>容错返回空 Map 是约定：MemoryLoad 节点必须保证即使读库失败也不抛异常，
     * 让图能继续跑（降级为无记忆对话）。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> memoryContext() {
        return value(MEMORY_CONTEXT).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取当前激活槽位（activeOrderNo 等）；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> activeSlots() {
        return value(ACTIVE_SLOTS).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取召回的相关历史事件；未设置时返回空 List（阶段 C）。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> relatedMemories() {
        return value(RELATED_MEMORIES).map(v -> (List<Map<String, Object>>) v).orElse(new ArrayList<>());
    }

    /** 读取知识库空间 ID；未设置时返回 null。 */
    public Long knowledgeSpaceId() {
        return value(KNOWLEDGE_SPACE_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取 RAG topK；未设置时返回 null。 */
    public Integer topK() {
        return value(TOP_K).map(v -> ((Number) v).intValue()).orElse(null);
    }

    /** 读取 RAG 低置信度阈值；未设置时返回 null。 */
    public Double minSimilarity() {
        return value(MIN_SIMILARITY).map(v -> ((Number) v).doubleValue()).orElse(null);
    }

    /** 读取意图识别结果 Map；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> intent() {
        return value(INTENT).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取风险等级；未设置时返回 "NONE"。 */
    public String riskLevel() {
        return value(RISK_LEVEL).map(Object::toString).orElse("NONE");
    }

    /** 读取是否需要人工接管；未设置时返回 false。 */
    public boolean shouldEscalate() {
        return value(SHOULD_ESCALATE).map(v -> Boolean.parseBoolean(v.toString())).orElse(false);
    }

    /** 读取执行计划 Map；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> plan() {
        return value(PLAN).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取是否需要 RAG；未设置时返回 false。 */
    public boolean needRag() {
        return value(NEED_RAG).map(v -> Boolean.parseBoolean(v.toString())).orElse(false);
    }

    /** 读取结构化任务计划 Map；旧 checkpoint 没有该字段时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> taskPlan() {
        return value(TASK_PLAN).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取任务执行结果列表；旧 checkpoint 没有该字段时返回空列表。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> taskResults() {
        return value(TASK_RESULTS).map(v -> (List<Map<String, Object>>) v).orElse(new ArrayList<>());
    }

    /** 读取任务聚合摘要。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> taskSummary() {
        return value(TASK_SUMMARY).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取整轮业务 outcome；旧链路默认 UNKNOWN。 */
    public String outcome() {
        return value(OUTCOME).map(Object::toString).orElse("UNKNOWN");
    }

    /** 读取工具结果列表；未设置时返回空 List。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> toolResults() {
        return value(TOOL_RESULTS).map(v -> (List<Map<String, Object>>) v).orElse(new ArrayList<>());
    }

    /** 读取待确认动作列表；未设置时返回空 List。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> pendingActions() {
        return value(PENDING_ACTIONS).map(v -> (List<Map<String, Object>>) v).orElse(new ArrayList<>());
    }

    /** 读取 RAG 答案 Map；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> ragAnswer() {
        return value(RAG_ANSWER).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取审批结果 Map；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> approvalResult() {
        return value(APPROVAL_RESULT).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取工单信息 Map；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> ticketInfo() {
        return value(TICKET_INFO).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }

    /** 读取最终回答；未设置时返回空串。 */
    public String finalAnswer() {
        return value(FINAL_ANSWER).map(Object::toString).orElse("");
    }

    /** 读取用户消息 ID；未设置时返回 null。 */
    public Long userMessageId() {
        return value(USER_MESSAGE_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取 AI 消息 ID；未设置时返回 null。 */
    public Long aiMessageId() {
        return value(AI_MESSAGE_ID).map(v -> ((Number) v).longValue()).orElse(null);
    }

    /** 读取 trace 列表；未设置时返回空 List。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> trace() {
        return value(TRACE).map(v -> (List<Map<String, Object>>) v).orElse(new ArrayList<>());
    }

    /** 读取机器可读观测指标；未设置时返回空 Map。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> observability() {
        return value(OBSERVABILITY).map(v -> (Map<String, Object>) v).orElse(Map.of());
    }
}
