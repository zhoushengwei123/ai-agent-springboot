package com.example.aiagent.customer.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatRequest;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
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
import com.example.aiagent.customer.rag.CustomerKnowledgeRagService;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;
import com.example.aiagent.customer.retail.dto.RetailLogisticsResponse;
import com.example.aiagent.customer.retail.dto.RetailOrderDetailResponse;
import com.example.aiagent.customer.retail.dto.ReturnEligibilityResponse;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阶段 4.5 统一客服 Agent Chat 编排服务。
 *
 * <p>这个类负责把前面阶段已经完成的能力串成一个真实客服入口：
 * 阶段 2 的 {@link IntentAnalysisService} 负责识别意图、情绪和风险；
 * 阶段 3 的 {@link CustomerKnowledgeRagService} 负责政策/规则类 grounded answer；
 * 阶段 4 的 {@link RetailAfterSalesService} 负责电商订单、物流、退货资格等业务查询；
 * 基础域 Mapper 负责写入会话消息和最小工单。</p>
 *
 * <p>它不负责完整 LangGraph4j 图编排，不直接执行退款、发券、补开发票等有副作用动作，
 * 也不负责工单 SLA、队列分配和客服组调度。原因是阶段 4.5 的目标是先把“统一入口”跑通，
 * 高风险动作和完整工单自动分流会在后续阶段继续做成独立 Workflow。</p>
 *
 * <p>为什么当前阶段不直接调用 {@code CustomerFoundationService#addMessage}：
 * addMessage 会在每条消息写入后自动触发一次意图分析。Agent Chat 自己已经在第一步做了意图分析；
 * 如果继续复用 addMessage，会造成同一条用户消息被重复分析、重复更新会话状态。
 * 因此本类直接写 {@code cs_message}，并在同一个事务中显式更新会话状态。</p>
 */
@Service
@RequiredArgsConstructor
public class CustomerAgentChatService {

    private static final String STATUS_OPEN = "OPEN";
    private static final String SENDER_TYPE_CUSTOMER = "CUSTOMER";
    private static final String SENDER_TYPE_AI = "AI";
    private static final String MESSAGE_TYPE_TEXT = "TEXT";
    private static final String DEFAULT_CHANNEL_TYPE = "WEB";
    private static final String DEFAULT_RISK_LEVEL = "NONE";
    private static final String DEFAULT_SENTIMENT = "NEUTRAL";
    private static final String EMPTY_JSON = "{}";
    private static final String ROUTE_RAG_POLICY = "RAG_POLICY";
    private static final String ROUTE_RETAIL_ORDER = "RETAIL_ORDER";
    private static final String ROUTE_RETAIL_LOGISTICS = "RETAIL_LOGISTICS";
    private static final String ROUTE_RETAIL_REFUND_ADVICE = "RETAIL_REFUND_ADVICE";
    private static final String ROUTE_HANDOFF_TICKET = "HANDOFF_TICKET";
    private static final String ROUTE_UNSUPPORTED = "UNSUPPORTED";
    private static final String TOOL_SUCCESS = "SUCCESS";
    private static final String TOOL_SKIPPED = "SKIPPED";
    private static final String TOOL_FAILED = "FAILED";
    private static final long DEFAULT_KNOWLEDGE_SPACE_ID = 12L;
    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("\\bRO-\\d{6}\\b", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter BUSINESS_NO_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final IntentAnalysisService intentAnalysisService;
    private final CustomerKnowledgeRagService ragService;
    private final RetailAfterSalesService retailAfterSalesService;
    private final CsTenantMapper tenantMapper;
    private final CsCustomerMapper customerMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsTicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    /**
     * 执行统一客服 Agent Chat。
     *
     * <p>调用时机：前端或 Apifox 调用 {@code POST /api/v1/cs/agent/chat} 时进入。
     * request 包含租户、客户、用户消息、可选会话、可选订单号和可选知识空间。
     * 返回值是统一 Agent 响应，包含最终回答、意图、工具结果、RAG citation、工单信息和 trace。
     * 关键副作用：会创建或复用会话，写入用户消息和 AI 消息；高风险/未知/无法自动处理时会创建最小工单。</p>
     */
    @Transactional
    public CustomerAgentChatResponse chat(CustomerAgentChatRequest request) {
        // 第 1 步：校验租户存在。
        // tenantId 来自 HTTP body，是本次 Agent 所有数据库读写的硬边界；
        // 这里先校验，是为了避免后续订单、RAG、工单查询在错误租户下执行。
        requireTenantExists(request.tenantId());

        // 第 2 步：校验客户属于当前租户。
        // customerId 来自 HTTP body；没有这个校验，创建会话或工单时可能把其它租户客户挂进来。
        CsCustomerEntity customer = requireCustomerInTenant(request.tenantId(), request.customerId());

        // 第 3 步：获取或创建会话。
        // conversationId 不为空表示续聊；为空表示本次 Agent 需要创建新会话，承接后续消息和工单。
        CsConversationEntity conversation = findOrCreateConversation(request, customer);

        // 第 4 步：先做意图识别。
        // 这里直接分析 messageText，不依赖消息已入库；这样后续写用户消息时可以直接带上 intent/risk。
        IntentAnalysisResponse intent = intentAnalysisService.analyzeText(request.tenantId(), request.messageText());

        // 第 5 步：创建 trace 容器。
        // trace 是本阶段非常重要的调试产物，用于解释 Agent 为什么走 RAG、为什么走订单查询、为什么转人工。
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("stage", "stage-4.5-agent-chat");
        trace.put("tenantId", request.tenantId());
        trace.put("customerId", request.customerId());
        trace.put("conversationId", conversation.getId());
        trace.put("intentCode", intent.intentCode());
        trace.put("riskLevel", intent.riskLevel());
        trace.put("routeTarget", intent.routeTarget());
        trace.put("shouldEscalate", intent.shouldEscalate());

        // 第 6 步：写入用户消息。
        // 这一步不用 CustomerFoundationService#addMessage，原因见类注释：Agent 已经做过意图分析，不能重复触发。
        CsMessageEntity userMessage = insertMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_CUSTOMER,
                customer.getId(),
                request.messageText(),
                false,
                intent.riskLevel(),
                intent.intentCode(),
                toJson(Map.of("intentAnalysis", intent, "source", "agent-chat-user"))
        );

        // 第 7 步：把意图、情绪、风险写回会话主状态。
        // 会话列表要能直接看到当前意图和风险等级，不能只把结果放在响应里。
        updateConversationAnalysis(conversation, intent);

        // 第 8 步：初始化工具调用结果列表。
        // 每一次业务能力调用都会放入 toolResults，方便前端和阅读指南观察编排链路。
        List<CustomerAgentChatResponse.ToolResult> toolResults = new ArrayList<>();

        // 第 9 步：抽取订单号。
        // 用户可能显式传 orderNo，也可能在自然语言里写“RO-000001”；Agent 统一解析后传给 retail service。
        String orderNo = resolveOrderNo(request);
        trace.put("resolvedOrderNo", orderNo);

        // 第 10 步：按意图和风险路由。
        // routeResult 保存最终回答、routeDecision、RAG 结果、工单信息等，避免 chat 方法变成多层 if 的长返回。
        AgentRouteResult routeResult = routeAndExecute(request, conversation, intent, orderNo, toolResults, trace);

        // 第 11 步：写入 AI 消息。
        // AI 消息是最终用户可见回答；metadata 中保存 routeDecision 和是否需要人工接管，便于会话回放。
        CsMessageEntity aiMessage = insertMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_AI,
                null,
                routeResult.answer(),
                true,
                intent.riskLevel(),
                intent.intentCode(),
                buildAiMessageMetadata(routeResult)
        );

        // 第 12 步：更新会话最后消息时间。
        // 用户消息和 AI 消息都已写入，此时把 lastMessageAt 推到最新，客服工作台排序才正确。
        touchConversation(conversation.getId());

        // 第 13 步：组装统一响应。
        // 响应把 answer、intent、toolResults、ragResult、ticket、trace 一起返回，调用方只需要消费一个接口。
        return new CustomerAgentChatResponse(
                routeResult.answer(),
                conversation.getId(),
                userMessage.getId(),
                aiMessage.getId(),
                intent,
                routeResult.routeDecision(),
                routeResult.handoffRequired(),
                routeResult.ticketId(),
                routeResult.ticketNo(),
                routeResult.ragQueryId(),
                routeResult.ragHitStatus(),
                routeResult.citations(),
                toolResults,
                trace
        );
    }

    /**
     * 根据意图和风险执行最小编排。
     *
     * <p>request 是原始 Agent 请求；conversation 是已校验或新建的会话；
     * intent 是阶段 2 识别结果；orderNo 是解析出的订单号；toolResults 用于收集工具调用明细；
     * trace 用于记录路由原因。
     * 返回值是内部路由结果，供 chat 方法写 AI 消息和组装响应。</p>
     */
    private AgentRouteResult routeAndExecute(CustomerAgentChatRequest request,
                                             CsConversationEntity conversation,
                                             IntentAnalysisResponse intent,
                                             String orderNo,
                                             List<CustomerAgentChatResponse.ToolResult> toolResults,
                                             Map<String, Object> trace) {
        // 第 1 步：高风险优先拦截。
        // 投诉、12315、监管、起诉等场景不能让 Agent 继续自动办理退款、发券等动作，必须进入人工接管。
        if (intent.shouldEscalate()) {
            CsTicketEntity ticket = createTicketIfNeeded(request, conversation, intent, "高风险客服问题需要人工接管");
            trace.put("routeReason", "intent.shouldEscalate=true");
            return new AgentRouteResult(
                    buildHandoffAnswer(intent, "已识别到高风险投诉或监管关键词，系统已建议人工接管。"),
                    ROUTE_HANDOFF_TICKET,
                    true,
                    ticket.getId(),
                    ticket.getTicketNo(),
                    null,
                    null,
                    List.of()
            );
        }

        // 第 2 步：根据主意图路由电商物流查询。
        // 物流问题优先查业务系统，因为用户通常关心具体订单轨迹，而不是泛泛政策。
        if ("LOGISTICS".equals(intent.intentCode())) {
            return handleLogistics(request, orderNo, toolResults, trace);
        }

        // 第 3 步：退款/退货/售后问题先看是否有订单号。
        // 有订单号就查资格；没有订单号就走 RAG 售后政策回答，告诉用户条件和材料。
        if ("REFUND".equals(intent.intentCode())) {
            return handleRefund(request, orderNo, toolResults, trace);
        }

        // 第 4 步：发票和优惠券都属于有潜在副作用的业务。
        // 当前阶段只返回政策/办理建议，不直接创建发票申请或发券；真正动作后续接 pending_action。
        if ("INVOICE".equals(intent.intentCode()) || "COUPON".equals(intent.intentCode())) {
            return handlePolicyWithRag(request, intent.intentCode(), toolResults, trace);
        }

        // 第 5 步：政策咨询、政务、主动提醒等可优先走 RAG。
        // 本项目当前真实知识库是售后政策库，因此政策类问题先用 knowledgeSpaceId 回答。
        if ("POLICY_CONSULT".equals(intent.intentCode()) || "PROACTIVE_NOTICE".equals(intent.intentCode())) {
            return handlePolicyWithRag(request, intent.intentCode(), toolResults, trace);
        }

        // 第 6 步：未知或暂未接入行业能力，创建最小工单并转人工。
        // 这避免 Agent 胡乱回答 SaaS、保险、预约等尚未开发完成的行业问题。
        CsTicketEntity ticket = createTicketIfNeeded(request, conversation, intent, "当前 Agent 尚未接入该业务自动处理能力");
        trace.put("routeReason", "unsupported intent");
        return new AgentRouteResult(
                buildHandoffAnswer(intent, "当前问题需要人工客服继续处理，系统已生成待跟进工单。"),
                ROUTE_UNSUPPORTED,
                true,
                ticket.getId(),
                ticket.getTicketNo(),
                null,
                null,
                List.of()
        );
    }

    /**
     * 处理物流意图。
     *
     * <p>request 是原始请求；orderNo 是解析出的订单号；toolResults 和 trace 用于记录工具调用和路由。
     * 返回值是物流查询路由结果。如果缺少订单号，会退回 RAG 政策回答。</p>
     */
    private AgentRouteResult handleLogistics(CustomerAgentChatRequest request,
                                             String orderNo,
                                             List<CustomerAgentChatResponse.ToolResult> toolResults,
                                             Map<String, Object> trace) {
        // 第 1 步：没有订单号时不能查具体物流。
        // 这时走 RAG 售后政策，回答“物流 48/72 小时未更新怎么处理”，并提示补充订单号。
        if (!StringUtils.hasText(orderNo)) {
            AgentRouteResult ragResult = handlePolicyWithRag(request, "LOGISTICS_POLICY", toolResults, trace);
            trace.put("routeReason", "logistics without orderNo -> rag policy");
            return ragResult.withAnswer(ragResult.answer() + "\n\n请补充订单号，例如 RO-000001，我可以继续查询具体物流轨迹。");
        }

        try {
            // 第 2 步：调用阶段 4 物流查询 Service。
            // getLogistics 是只读查询，不会修改订单、售后或工单状态，适合 Agent 自动调用。
            List<RetailLogisticsResponse> logistics = retailAfterSalesService.getLogistics(request.tenantId(), orderNo);

            // 第 3 步：记录工具调用结果。
            // payload 保留完整物流列表；summary 给人快速判断是否查到轨迹。
            toolResults.add(new CustomerAgentChatResponse.ToolResult(
                    "RETAIL_LOGISTICS",
                    TOOL_SUCCESS,
                    "查询到 " + logistics.size() + " 条物流记录",
                    logistics
            ));
            trace.put("routeReason", "LOGISTICS with orderNo");

            // 第 4 步：生成可读物流回答。
            // 这里不调用 LLM，避免把物流状态解释错；直接基于结构化字段生成稳定回复。
            return new AgentRouteResult(
                    buildLogisticsAnswer(orderNo, logistics),
                    ROUTE_RETAIL_LOGISTICS,
                    false,
                    null,
                    null,
                    null,
                    null,
                    List.of()
            );
        } catch (ResponseStatusException exception) {
            // 第 5 步：业务查询失败时返回人工接管建议。
            // 失败原因可能是订单号不存在或不属于当前租户，不能继续编造物流状态。
            toolResults.add(new CustomerAgentChatResponse.ToolResult(
                    "RETAIL_LOGISTICS",
                    TOOL_FAILED,
                    exception.getReason(),
                    Map.of("orderNo", orderNo)
            ));
            trace.put("routeReason", "logistics query failed");
            return new AgentRouteResult(
                    "没有查到该订单的物流信息，请确认订单号是否正确，或转人工客服核实。",
                    ROUTE_RETAIL_LOGISTICS,
                    true,
                    null,
                    null,
                    null,
                    null,
                    List.of()
            );
        }
    }

    /**
     * 处理退款/退货/售后意图。
     *
     * <p>有订单号时调用阶段 4 资格判断；无订单号时调用 RAG 售后政策。
     * 本方法不会自动创建售后单，因为创建售后单属于有副作用动作，后续必须接人工确认或 pending_action。</p>
     */
    private AgentRouteResult handleRefund(CustomerAgentChatRequest request,
                                          String orderNo,
                                          List<CustomerAgentChatResponse.ToolResult> toolResults,
                                          Map<String, Object> trace) {
        // 第 1 步：没有订单号时走 RAG 政策回答。
        // 用户问“能不能退”但没给订单号时，只能回答政策条件，不能判断具体订单。
        if (!StringUtils.hasText(orderNo)) {
            AgentRouteResult ragResult = handlePolicyWithRag(request, "REFUND_POLICY", toolResults, trace);
            trace.put("routeReason", "refund without orderNo -> rag policy");
            return ragResult.withAnswer(ragResult.answer() + "\n\n请补充订单号，例如 RO-000001，我可以继续判断该订单是否满足退货/退款条件。");
        }

        try {
            // 第 2 步：查询订单详情。
            // 订单详情能告诉用户当前订单状态、支付状态、履约状态，是资格判断前的事实依据。
            RetailOrderDetailResponse order = retailAfterSalesService.getOrderDetail(request.tenantId(), orderNo);
            toolResults.add(new CustomerAgentChatResponse.ToolResult(
                    "RETAIL_ORDER_DETAIL",
                    TOOL_SUCCESS,
                    "已查询订单 " + orderNo,
                    order
            ));

            // 第 3 步：调用阶段 4 退货/退款资格判断。
            // evaluateReturnEligibility 是只读判断，不会创建售后单，适合 Agent 自动执行。
            ReturnEligibilityResponse eligibility = retailAfterSalesService.evaluateReturnEligibility(request.tenantId(), orderNo);
            toolResults.add(new CustomerAgentChatResponse.ToolResult(
                    "RETAIL_RETURN_ELIGIBILITY",
                    TOOL_SUCCESS,
                    eligibility.eligible() ? "订单满足售后申请条件" : "订单不满足售后申请条件",
                    eligibility
            ));
            trace.put("routeReason", "REFUND with orderNo");

            // 第 4 步：返回资格判断回答。
            // 即使 eligible=true，也只建议“可申请”，不自动创建售后单，防止跳过人工确认。
            return new AgentRouteResult(
                    buildRefundAnswer(orderNo, order, eligibility),
                    ROUTE_RETAIL_REFUND_ADVICE,
                    !eligibility.eligible(),
                    null,
                    null,
                    null,
                    null,
                    List.of()
            );
        } catch (ResponseStatusException exception) {
            // 第 5 步：订单不存在或查询失败时记录工具失败。
            toolResults.add(new CustomerAgentChatResponse.ToolResult(
                    "RETAIL_RETURN_ELIGIBILITY",
                    TOOL_FAILED,
                    exception.getReason(),
                    Map.of("orderNo", orderNo)
            ));
            trace.put("routeReason", "refund query failed");
            return new AgentRouteResult(
                    "没有查到该订单，暂时无法判断退款资格。请确认订单号是否正确，或转人工客服核实。",
                    ROUTE_RETAIL_REFUND_ADVICE,
                    true,
                    null,
                    null,
                    null,
                    null,
                    List.of()
            );
        }
    }

    /**
     * 使用 RAG 处理政策/规则类问题。
     *
     * <p>request 是原始请求；scenario 是调用场景标签；toolResults 和 trace 用于记录 RAG 调用结果。
     * 返回值包含 RAG answer、citation 和是否需要人工接管。</p>
     */
    private AgentRouteResult handlePolicyWithRag(CustomerAgentChatRequest request,
                                                 String scenario,
                                                 List<CustomerAgentChatResponse.ToolResult> toolResults,
                                                 Map<String, Object> trace) {
        // 第 1 步：确定知识空间 ID。
        // 调用方没传时默认使用本次补强后的真实售后政策库 12；生产应改为租户配置或业务路由表。
        Long knowledgeSpaceId = request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId();

        // 第 2 步：构造 RAG 请求。
        // conversationId 这里故意传 null，避免 RAG 服务重复写用户消息和 AI 消息；
        // Agent Chat 自己负责统一会话消息落库。
        CustomerRagChatRequest ragRequest = new CustomerRagChatRequest(
                request.tenantId(),
                knowledgeSpaceId,
                null,
                request.messageText(),
                request.topK(),
                request.minSimilarity(),
                List.of("policy_clause")
        );

        // 第 3 步：调用阶段 3 RAG 服务。
        // ragService 会完成混合检索、RRF、Rerank、Spring AI grounded answer 和 retrieval_log 落库。
        CustomerRagChatResponse ragResponse = ragService.chat(ragRequest);

        // 第 4 步：记录 RAG 工具结果。
        // HIT 表示有可靠引用；LOW_CONFIDENCE/NO_HIT 表示需要转人工或补知识库。
        toolResults.add(new CustomerAgentChatResponse.ToolResult(
                "CUSTOMER_RAG",
                "HIT".equals(ragResponse.hitStatus()) ? TOOL_SUCCESS : TOOL_SKIPPED,
                "RAG hitStatus=" + ragResponse.hitStatus() + "，citations=" + ragResponse.citations().size(),
                buildRagToolPayload(ragResponse)
        ));
        trace.put("routeReason", "policy scenario=" + scenario);
        trace.put("ragHitStatus", ragResponse.hitStatus());
        trace.put("knowledgeSpaceId", knowledgeSpaceId);

        // 第 5 步：RAG 低置信度时要求人工接管。
        // 这是 grounded answer 的核心约束：检索不足时不能让 Agent 自己补答案。
        boolean handoffRequired = !"HIT".equals(ragResponse.hitStatus());
        return new AgentRouteResult(
                ragResponse.answer(),
                ROUTE_RAG_POLICY,
                handoffRequired,
                null,
                null,
                ragResponse.queryId(),
                ragResponse.hitStatus(),
                ragResponse.citations()
        );
    }

    /**
     * 构造 Agent 响应中的 RAG 工具摘要。
     *
     * <p>ragResponse 是阶段 3 RAG 的完整响应，内部包含 retrievedChunks 和完整 trace。
     * 返回值只保留 queryId、hitStatus、citationCount、retrievedCount 这些摘要字段。
     * 关键原因：统一 agent/chat 是面向业务调用的入口，不能默认把 RAG 候选池和完整 trace 全量吐给前端；
     * 完整 trace 已经通过 queryId 写入 {@code cs_knowledge_retrieval_log.trace_json}，需要排查时再查日志。</p>
     */
    private Map<String, Object> buildRagToolPayload(CustomerRagChatResponse ragResponse) {
        // 第 1 步：使用 LinkedHashMap 保持字段展示顺序稳定。
        Map<String, Object> payload = new LinkedHashMap<>();

        // 第 2 步：写入 RAG 检索链路 ID。
        // queryId 是后续查完整 retrieval_log 和 citation 的关键字段。
        payload.put("queryId", ragResponse.queryId());

        // 第 3 步：写入命中状态。
        // HIT 才表示资料足以支撑回答；LOW_CONFIDENCE/NO_HIT 必须走兜底或人工。
        payload.put("hitStatus", ragResponse.hitStatus());

        // 第 4 步：写入引用数量。
        // citationCount 用于快速判断回答是否有来源，不需要展开全部 trace。
        payload.put("citationCount", ragResponse.citations().size());

        // 第 5 步：写入召回摘要数量。
        // retrievedCount 用于判断检索是否有候选，但不把每个候选正文默认返回。
        payload.put("retrievedCount", ragResponse.retrievedChunks().size());
        return payload;
    }

    /**
     * 创建最小工单。
     *
     * <p>当前阶段只做“有工单可追踪”，不做自动分配、SLA、事件流。
     * 这些能力属于阶段 5 工单自动分流，不能在阶段 4.5 偷偷做成半套。</p>
     */
    private CsTicketEntity createTicketIfNeeded(CustomerAgentChatRequest request,
                                                CsConversationEntity conversation,
                                                IntentAnalysisResponse intent,
                                                String description) {
        // 第 1 步：先查当前会话是否已经有未关闭工单。
        // 避免用户连续发多条高风险消息时，每条消息都创建一个重复工单。
        CsTicketEntity existing = ticketMapper.selectOne(new LambdaQueryWrapper<CsTicketEntity>()
                .eq(CsTicketEntity::getTenantId, request.tenantId())
                .eq(CsTicketEntity::getConversationId, conversation.getId())
                .in(CsTicketEntity::getTicketStatus, "OPEN", "ASSIGNED", "PENDING_CUSTOMER", "PENDING_INTERNAL")
                .orderByDesc(CsTicketEntity::getId)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing;
        }

        // 第 2 步：构造新工单。
        // ticketStatus 先置 OPEN，不直接 ASSIGNED，因为阶段 5 才会做队列分配和客服组路由。
        LocalDateTime now = LocalDateTime.now();
        CsTicketEntity ticket = new CsTicketEntity();
        ticket.setTenantId(request.tenantId());
        ticket.setTicketNo("TK-AGENT-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        ticket.setCustomerId(request.customerId());
        ticket.setConversationId(conversation.getId());
        ticket.setTicketType(intent.intentCode());
        ticket.setTicketStatus(STATUS_OPEN);
        ticket.setPriority(intent.shouldEscalate() ? "HIGH" : "NORMAL");
        ticket.setRiskLevel(intent.riskLevel());
        ticket.setSentiment(intent.sentiment());
        ticket.setTitle("Agent Chat 转人工：" + intent.intentCode());
        ticket.setDescription(description + "\n用户原文：" + request.messageText());
        ticket.setEscalated(intent.shouldEscalate());
        ticket.setMetadata(toJson(Map.of(
                "source", "stage-4.5-agent-chat",
                "routeTarget", intent.routeTarget(),
                "matchedKeywords", intent.matchedKeywords()
        )));
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);

        // 第 3 步：写入工单主表。
        // 后续阶段会补 ticket_event、assignment、SLA；当前先保证问题有可追踪承接对象。
        ticketMapper.insert(ticket);
        return ticket;
    }

    /**
     * 获取或创建会话。
     *
     * <p>如果 request.conversationId 不为空，就校验该会话属于当前租户和客户；
     * 如果为空，就创建一个新会话并返回。</p>
     */
    private CsConversationEntity findOrCreateConversation(CustomerAgentChatRequest request, CsCustomerEntity customer) {
        // 第 1 步：已有 conversationId 时按 ID 查询并校验归属。
        // 既要校验 tenantId，也要校验 customerId，防止把客户 A 的消息追加到客户 B 的会话。
        if (request.conversationId() != null) {
            CsConversationEntity conversation = conversationMapper.selectById(request.conversationId());
            if (conversation == null
                    || !request.tenantId().equals(conversation.getTenantId())
                    || !customer.getId().equals(conversation.getCustomerId())) {
                throw new IllegalArgumentException("会话不存在或不属于当前租户/客户 conversationId=" + request.conversationId());
            }
            return conversation;
        }

        // 第 2 步：没有 conversationId 时创建新会话。
        // 统一 Agent 入口必须能从一条用户消息直接开始，不要求调用方先调 foundation/conversations。
        LocalDateTime now = LocalDateTime.now();
        CsConversationEntity conversation = new CsConversationEntity();
        conversation.setTenantId(request.tenantId());
        conversation.setConversationNo("CV-AGENT-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        conversation.setCustomerId(customer.getId());
        conversation.setChannelType(normalizeUpperOrDefault(request.channelType(), DEFAULT_CHANNEL_TYPE));
        conversation.setConversationStatus(STATUS_OPEN);
        conversation.setSentiment(DEFAULT_SENTIMENT);
        conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
        conversation.setLastMessageAt(now);
        conversation.setMetadata(toJson(Map.of("source", "stage-4.5-agent-chat")));
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);
        conversationMapper.insert(conversation);
        return conversation;
    }

    /**
     * 写入一条会话消息。
     *
     * <p>tenantId、conversationId、senderType、senderId、contentText 等参数共同决定消息事实。
     * 返回值是已插入并带数据库 ID 的消息实体。</p>
     */
    private CsMessageEntity insertMessage(Long tenantId,
                                          Long conversationId,
                                          String senderType,
                                          Long senderId,
                                          String contentText,
                                          boolean llmGenerated,
                                          String riskLevel,
                                          String intentCode,
                                          String metadata) {
        // 第 1 步：构造消息实体。
        // contentJson 当前为空 JSON，后续如果支持卡片、附件、结构化工具结果，可以写到 contentJson。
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

        // 第 2 步：写入消息表。
        // 这是 Agent Chat 的审计事实：用户问了什么、AI 回了什么，都必须可回放。
        messageMapper.insert(message);
        return message;
    }

    /**
     * 把意图分析结果写回会话。
     *
     * <p>conversation 是当前会话；intent 是本次用户消息的意图识别结果。
     * 副作用：更新 cs_conversation 的 currentIntent、sentiment、riskLevel、metadata 和 updatedAt。</p>
     */
    private void updateConversationAnalysis(CsConversationEntity conversation, IntentAnalysisResponse intent) {
        conversation.setCurrentIntent(intent.intentCode());
        conversation.setSentiment(intent.sentiment());
        conversation.setRiskLevel(intent.riskLevel());
        conversation.setMetadata(toJson(Map.of(
                "source", "stage-4.5-agent-chat",
                "intentAnalysis", intent,
                "updatedAt", LocalDateTime.now().toString()
        )));
        conversation.setUpdatedAt(LocalDateTime.now());
        conversationMapper.updateById(conversation);
    }

    /**
     * 更新会话最后消息时间。
     *
     * <p>conversationId 是当前会话 ID。
     * 副作用：更新 cs_conversation.last_message_at 和 updated_at。</p>
     */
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

    private String buildLogisticsAnswer(String orderNo, List<RetailLogisticsResponse> logistics) {
        if (logistics.isEmpty()) {
            return "订单 " + orderNo + " 暂未查询到物流记录，请转人工核实是否尚未发货或物流信息未同步。";
        }
        RetailLogisticsResponse latest = logistics.get(0);
        // 第 1 步：清理物流节点结尾标点。
        // 种子数据里的 latestNode 可能已经带句号，下面回答模板也会补句号；
        // 如果不清理，会出现“用户已签收。。”这种低质量回复。
        String latestNode = trimEndingPunctuation(latest.latestNode());
        return "订单 " + orderNo + " 当前物流状态为：" + latest.logisticsStatus()
                + "。最新节点：" + latestNode
                + "。承运商：" + latest.carrierName()
                + "，运单号：" + latest.logisticsNo()
                + "。如果物流超过 72 小时未更新，可发起物流异常工单并按政策考虑安抚补偿。";
    }

    private String buildRefundAnswer(String orderNo, RetailOrderDetailResponse order, ReturnEligibilityResponse eligibility) {
        if (eligibility.eligible()) {
            return "订单 " + orderNo + " 当前满足售后申请条件。订单状态：" + order.orderStatus()
                    + "，支付状态：" + order.paymentStatus()
                    + "，履约状态：" + order.fulfillmentStatus()
                    + "。最大可退金额：" + eligibility.maxRefundAmount()
                    + "，可退数量：" + eligibility.totalRefundableQty()
                    + "。当前阶段不会自动创建退款单，需要用户确认后进入人工审批或后续 pending_action。";
        }
        return "订单 " + orderNo + " 当前不满足自动售后申请条件。阻断原因："
                + String.join("；", eligibility.reasons())
                + "。建议转人工客服核实是否存在质量问题、物流异常或其它特殊政策。";
    }

    private String buildHandoffAnswer(IntentAnalysisResponse intent, String reason) {
        return reason + "\n识别结果：意图=" + intent.intentCode()
                + "，风险=" + intent.riskLevel()
                + "，情绪=" + intent.sentiment()
                + "。AI 不会在该场景直接承诺退款、赔偿或处罚，会交由人工继续处理。";
    }

    /**
     * 构造 AI 消息 metadata。
     *
     * <p>routeResult 表示本次 Agent 路由结果。
     * 返回值是可以写入 {@code cs_message.metadata} 的 JSON 字符串。
     * 关键原因：不能用 {@link Map#of(Object, Object)} 构造这个 metadata，
     * 因为正常自助查询场景下 ticketId/ticketNo 可能为 null，而 Map.of 不允许 key 或 value 为 null；
     * 如果直接使用 Map.of，会在物流查询、RAG 自助回答这类无工单场景抛 {@link NullPointerException}。</p>
     */
    private String buildAiMessageMetadata(AgentRouteResult routeResult) {
        // 第 1 步：使用 LinkedHashMap。
        // LinkedHashMap 允许 value 为 null，并且字段顺序稳定，便于调试数据库 JSONB 内容。
        Map<String, Object> metadata = new LinkedHashMap<>();

        // 第 2 步：写入路由决策。
        // routeDecision 用于后续会话回放时判断 AI 回复来自 RAG、订单查询、物流查询还是转人工。
        metadata.put("routeDecision", routeResult.routeDecision());

        // 第 3 步：写入是否需要人工接管。
        // handoffRequired 是前端展示“转人工”按钮和后续工单流转的关键字段。
        metadata.put("handoffRequired", routeResult.handoffRequired());

        // 第 4 步：写入工单信息。
        // 自助成功场景下 ticketId/ticketNo 可以为空；这就是本方法不能用 Map.of 的原因。
        metadata.put("ticketId", routeResult.ticketId());
        metadata.put("ticketNo", routeResult.ticketNo());

        // 第 5 步：写入来源标记。
        // source 让后续排查能区分普通 RAG 回复、Agent Chat 回复、人工客服消息。
        metadata.put("source", "agent-chat-ai");

        // 第 6 步：序列化成 JSONB 字符串。
        return toJson(metadata);
    }

    private String resolveOrderNo(CustomerAgentChatRequest request) {
        if (StringUtils.hasText(request.orderNo())) {
            return request.orderNo().trim().toUpperCase(Locale.ROOT);
        }
        Matcher matcher = ORDER_NO_PATTERN.matcher(request.messageText());
        if (matcher.find()) {
            return matcher.group().toUpperCase(Locale.ROOT);
        }
        return null;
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

    /**
     * 去掉字符串末尾的中文/英文句号。
     *
     * <p>value 表示来自数据库或外部系统的展示文本。
     * 返回值只去掉末尾连续句号，不改变文本主体。
     * 副作用：无；这个方法用于生成自然语言回答前的轻量清洗，避免模板拼接产生重复标点。</p>
     */
    private String trimEndingPunctuation(String value) {
        // 第 1 步：空文本直接返回空字符串。
        // 这样上层模板不需要处理 null，避免 NPE。
        if (!StringUtils.hasText(value)) {
            return "";
        }

        // 第 2 步：使用正则去掉末尾连续中英文句号。
        // 只处理末尾，不删除中间标点，避免破坏物流节点原文。
        return value.trim().replaceAll("[。\\.]+$", "");
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            return EMPTY_JSON;
        }
    }

    private record AgentRouteResult(
            String answer,
            String routeDecision,
            boolean handoffRequired,
            Long ticketId,
            String ticketNo,
            String ragQueryId,
            String ragHitStatus,
            List<CustomerRagChatResponse.Citation> citations
    ) {
        private AgentRouteResult withAnswer(String newAnswer) {
            return new AgentRouteResult(newAnswer, routeDecision, handoffRequired, ticketId, ticketNo, ragQueryId, ragHitStatus, citations);
        }
    }
}
