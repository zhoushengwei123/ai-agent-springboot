package com.example.aiagent.customer.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.customer.agent.dto.CustomerAgentActionChatResponse;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatRequest;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.agent.tool.CustomerAgentActionTools;
import com.example.aiagent.customer.agent.tool.CustomerAgentToolContext;
import com.example.aiagent.customer.agent.tool.CustomerAgentTools;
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
import com.example.aiagent.customer.ticket.dto.TicketRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketRouteResponse;
import com.example.aiagent.customer.ticket.service.TicketRoutingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阶段 5.6 Human Approval 版客服 Agent Chat。
 *
 * <p>这个类在阶段 5.5 的 {@link CustomerAgentToolCallingService} 基础上，挂载了「动作请求工具」
 * （{@link CustomerAgentActionTools}），让模型不仅能自主查询知识库、订单、物流，
 * 还能在用户表达退款、发券、开票、退货等需求时，自主「提议」一个待确认动作。</p>
 *
 * <p>核心安全契约（这是阶段 5.6 的灵魂）：
 * <ul>
 *   <li>模型只能通过 {@code proposeXxx} 工具「提议」动作，工具内部只生成 cs_business_action + cs_pending_action，绝不执行业务 Service。</li>
 *   <li>真正执行要等用户确认（{@code PendingActionController#confirm}）或主管审批（{@code PendingActionController#approve}）后，由 {@code BusinessActionExecutor} 触发。</li>
 *   <li>租户/客户/会话上下文由后端注入，订单号仍受 allowedOrderNos 白名单约束。</li>
 *   <li>高风险投诉场景仍然走 5.5 的前置工单分流，模型不能绕过风控。</li>
 * </ul>
 * </p>
 *
 * <p>它不负责：
 * <ul>
 *   <li>真正的业务执行 —— 那是 {@code BusinessActionExecutor} + {@code RetailAfterSalesService} 的职责。</li>
 *   <li>审批状态机推进 —— 那是 {@code BusinessActionService} 的职责。</li>
 *   <li>HTTP 协议 —— 那是 {@code CustomerAgentChatController} 的职责。</li>
 * </ul>
 * </p>
 */
@Service
@RequiredArgsConstructor
public class CustomerAgentActionChatService {

    private static final String MODE = "SPRING_AI_TOOL_CALLING_WITH_ACTIONS";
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

    private final IntentAnalysisService intentAnalysisService;
    private final TicketRoutingService ticketRoutingService;
    private final CustomerAgentTools customerAgentTools;
    private final CustomerAgentActionTools customerAgentActionTools;
    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final CsTenantMapper tenantMapper;
    private final CsCustomerMapper customerMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsTicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    /**
     * 执行阶段 5.6 Human Approval 版客服 Agent Chat。
     *
     * <p>调用时机：前端或 Apifox 调用 {@code POST /api/v1/cs/agent/chat-with-actions}。
     * request 中的 tenantId/customerId/conversationId/messageText 是安全上下文和用户输入。
     * 返回值包含模型最终回答、消息 ID、意图、工具摘要、本轮生成的待确认动作列表和 trace。
     * 关键副作用：写用户消息、写 AI 消息；高风险时创建并分流工单；只读工具可能写 RAG/工单日志；
     * 动作工具会写 cs_business_action + cs_pending_action + cs_action_audit（但不会执行业务 Service）。</p>
     */
    @Transactional
    public CustomerAgentActionChatResponse chat(CustomerAgentChatRequest request) {
        // 第 1 步：校验租户和客户。
        // 和 5.5 一致：工具参数由模型生成，但租户和客户边界必须来自后端校验过的请求。
        requireTenantExists(request.tenantId());
        CsCustomerEntity customer = requireCustomerInTenant(request.tenantId(), request.customerId());

        // 第 2 步：获取或创建会话。
        CsConversationEntity conversation = findOrCreateConversation(request, customer);

        // 第 3 步：执行前置意图识别。
        // 风险识别不交给模型，因为高风险接管是安全规则，不是模型偏好。
        IntentAnalysisResponse intent = intentAnalysisService.analyzeText(request.tenantId(), request.messageText());

        // 第 4 步：写入用户消息。
        CsMessageEntity userMessage = insertMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_CUSTOMER,
                customer.getId(),
                request.messageText(),
                false,
                intent.riskLevel(),
                intent.intentCode(),
                toJson(Map.of("intentAnalysis", intent, "source", "stage-5.6-action-chat-user"))
        );

        // 第 5 步：更新会话主状态。
        updateConversationAnalysis(conversation, intent);

        // 第 6 步：高风险先创建并分流工单。
        // 和 5.5 一致：这是「AI 自主」之前的生产护栏。
        CsTicketEntity handoffTicket = null;
        TicketRouteResponse routeResponse = null;
        if (intent.shouldEscalate()) {
            handoffTicket = createTicketIfNeeded(request, conversation, intent, "阶段 5.6 前置风控：高风险客服问题需要人工接管");
            routeResponse = ticketRoutingService.routeTicket(new TicketRouteRequest(
                    request.tenantId(),
                    handoffTicket.getId(),
                    false,
                    null
            ));
        }

        // 第 7 步：抽取本轮允许订单号。
        List<String> allowedOrderNos = resolveAllowedOrderNos(request);

        // 第 8 步：构造 trace。
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("stage", "stage-5.6-action-chat");
        trace.put("mode", MODE);
        trace.put("tenantId", request.tenantId());
        trace.put("customerId", request.customerId());
        trace.put("conversationId", conversation.getId());
        trace.put("intentCode", intent.intentCode());
        trace.put("riskLevel", intent.riskLevel());
        trace.put("shouldEscalate", intent.shouldEscalate());
        trace.put("handoffTicketId", handoffTicket == null ? null : handoffTicket.getId());
        trace.put("handoffRoutingStatus", routeResponse == null ? null : routeResponse.routingStatus());
        trace.put("allowedOrderNos", allowedOrderNos);

        // 第 9 步：清空本轮工具摘要并写入工具安全上下文。
        // 这里比 5.5 多了一步：同时清空动作请求工具的摘要。
        customerAgentTools.clearToolResults();
        customerAgentActionTools.clearActionResults();
        // 阶段 5.6 在 5.5 的上下文基础上额外传入 riskLevel（用于动作风险覆盖）和 customerName。
        // agentRunId 留空（5.6 的 /chat-with-actions 不走 AgentGraph，不需要图恢复回调）。
        CustomerAgentToolContext.set(new CustomerAgentToolContext.Context(
                request.tenantId(),
                request.customerId(),
                conversation.getId(),
                request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId(),
                request.topK(),
                request.minSimilarity(),
                allowedOrderNos,
                intent.riskLevel(),
                customer.getCustomerName(),
                null
        ));

        String answer;
        try {
            // 第 10 步：调用 Spring AI ChatClient + 只读工具 + 动作请求工具。
            // .tools(customerAgentTools, customerAgentActionTools) 把两类工具一起注册给 ToolCallingAdvisor，
            // 模型可以自主决定调用查询类工具还是提议类工具。
            answer = buildChatClient()
                    .prompt()
                    .messages(loadRecentMessages(conversation.getId()))
                    .user(buildUserPrompt(request, intent, handoffTicket, routeResponse, allowedOrderNos))
                    .tools(customerAgentTools, customerAgentActionTools)
                    .call()
                    .content();
        } finally {
            // 第 11 步：必须清理工具安全上下文。
            CustomerAgentToolContext.clear();
        }

        // 第 12 步：兜底最终回答。
        if (!StringUtils.hasText(answer)) {
            answer = "当前问题已记录。由于模型没有生成有效回复，建议转人工客服继续处理。";
        }

        // 第 13 步：收集工具结果和动作摘要。
        List<CustomerAgentChatResponse.ToolResult> toolResults = new ArrayList<>(customerAgentTools.snapshotToolResults());
        // 动作提议也转成 ToolResult 形式追加到 toolResults，方便前端统一展示工具调用链。
        toolResults.addAll(customerAgentActionTools.snapshotAsToolResults());
        customerAgentTools.removeToolResults();
        List<PendingActionSummary> pendingActions = customerAgentActionTools.snapshotActionResults();
        customerAgentActionTools.removeActionResults();

        // 第 14 步：写入 AI 消息。
        Map<String, Object> aiMessageMetadata = new LinkedHashMap<>();
        aiMessageMetadata.put("source", "stage-5.6-action-chat-ai");
        aiMessageMetadata.put("mode", MODE);
        aiMessageMetadata.put("toolResultCount", toolResults.size());
        aiMessageMetadata.put("pendingActionCount", pendingActions.size());
        aiMessageMetadata.put("pendingActionIds", pendingActions.stream().map(PendingActionSummary::pendingActionId).toList());
        aiMessageMetadata.put("handoffTicketId", handoffTicket == null ? null : handoffTicket.getId());
        CsMessageEntity aiMessage = insertMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_AI,
                null,
                answer,
                true,
                intent.riskLevel(),
                intent.intentCode(),
                toJson(aiMessageMetadata)
        );

        // 第 15 步：更新会话最后消息时间。
        touchConversation(conversation.getId());

        // 第 16 步：返回阶段 5.6 响应。
        trace.put("toolResultCount", toolResults.size());
        trace.put("pendingActionCount", pendingActions.size());
        return new CustomerAgentActionChatResponse(
                answer,
                conversation.getId(),
                userMessage.getId(),
                aiMessage.getId(),
                intent,
                MODE,
                intent.shouldEscalate(),
                toolResults,
                pendingActions,
                trace
        );
    }

    /**
     * 构造阶段 5.6 的 ChatClient，含强化后的系统提示。
     *
     * <p>和 5.5 的差异：系统提示明确告诉模型「动作请求工具只生成待确认动作，
     * 不能声称已经退款/发券/开票；必须告知用户动作编号和确认方式」。</p>
     */
    private ChatClient buildChatClient() {
        return chatClientBuilder
                .defaultSystem("""
                        你是一个生产级智能客服 Agent。
                        你可以自主调用两类工具：
                        1. 只读查询工具：查询知识库、订单、物流、退款资格、工单分流结果。
                        2. 动作请求工具：proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice。

                        必须遵守：
                        1. 只能基于工具结果、知识库引用和用户消息回答，不要编造订单状态、退款资格或政策。
                        1.1 只要用户询问售后政策、退货条件、退款材料、物流异常规则、发票规则、优惠券补偿规则，
                            必须先调用 searchCustomerKnowledge，不能凭常识直接回答。
                        2. ★ 动作请求工具只生成「待确认动作」，不会真的执行退款、发券、开票、创建售后单。
                           调用后返回的 JSON 含 pendingActionId、actionNo、confirmToken 和 replyHint。
                           你的回复必须如实告诉用户：「已生成待确认申请，编号 XX，确认后才会执行」，
                           不能说成「已经退款」「已经发券」「已经开票」。
                        3. 如果工具返回 requiresHumanApproval=true，必须告诉用户该动作需要人工审批，主管审批通过后才会执行。
                        4. 高风险投诉已经由系统前置创建/分流工单时，要告知用户已进入人工接管，不要承诺赔偿或处罚。
                        5. 如果缺少订单号，应先追问订单号；售后/开票工具的 orderNo 必须来自 allowedOrderNos。
                        6. 回复要清晰、简洁，包含下一步建议。
                        """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                .build();
    }

    /**
     * 构造本轮用户提示。和 5.5 基本一致，但补充了动作请求工具的使用指引。
     */
    private String buildUserPrompt(CustomerAgentChatRequest request,
                                   IntentAnalysisResponse intent,
                                   CsTicketEntity handoffTicket,
                                   TicketRouteResponse routeResponse,
                                   List<String> allowedOrderNos) {
        Map<String, Object> promptContext = new LinkedHashMap<>();
        promptContext.put("userMessage", request.messageText());
        promptContext.put("allowedOrderNos", allowedOrderNos);
        promptContext.put("intentCode", intent.intentCode());
        promptContext.put("riskLevel", intent.riskLevel());
        promptContext.put("sentiment", intent.sentiment());
        promptContext.put("businessType", intent.businessType());
        promptContext.put("shouldEscalate", intent.shouldEscalate());
        promptContext.put("handoffTicketId", handoffTicket == null ? null : handoffTicket.getId());
        promptContext.put("handoffTicketNo", handoffTicket == null ? null : handoffTicket.getTicketNo());
        promptContext.put("handoffQueueCode", routeResponse == null ? null : routeResponse.queueCode());
        return """
                请处理以下客服消息。你可以自主决定是否调用工具。
                如果用户询问政策、规则、材料、条件、能否退、超过七天、质量问题等，必须先调用 searchCustomerKnowledge 后再回答。
                如果用户明确要求退货、退款、换货，且 allowedOrderNos 非空，可以调用 proposeCreateAfterSales 生成待确认售后申请。
                如果用户要求补开发票，且 allowedOrderNos 非空，可以调用 proposeCreateInvoice 生成待确认开票申请。
                如果是物流延迟、服务体验差等安抚场景，可以调用 proposeIssueCoupon 生成待确认优惠券补偿。
                注意：propose 系列工具只是「提议」，不会真的执行。回复用户时必须说明动作编号和「确认后才执行」。
                如果 allowedOrderNos 为空但用户想做售后/开票，必须先追问订单号，不能猜测订单号。
                如果系统已经提供 handoffTicketId，说明高风险工单已创建并分流，回复时要明确人工接管。

                上下文 JSON：
                %s
                """.formatted(toJson(promptContext));
    }

    /**
     * 解析当前请求显式授权给工具使用的订单号。
     *
     * <p>逻辑和 {@link CustomerAgentToolCallingService#resolveAllowedOrderNos} 完全一致；
     * 复制而不是抽公共方法，是为了不改动阶段 5.5 已验收的 Service 结构（双轨并存，只增不删原则）。</p>
     */
    private List<String> resolveAllowedOrderNos(CustomerAgentChatRequest request) {
        Set<String> orderNos = new LinkedHashSet<>();
        if (StringUtils.hasText(request.orderNo())) {
            orderNos.add(request.orderNo().trim().toUpperCase(Locale.ROOT));
        }
        Matcher matcher = ORDER_NO_IN_TEXT_PATTERN.matcher(request.messageText());
        while (matcher.find()) {
            orderNos.add(matcher.group().toUpperCase(Locale.ROOT));
        }
        return List.copyOf(orderNos);
    }

    private List<Message> loadRecentMessages(Long conversationId) {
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

    private CsConversationEntity findOrCreateConversation(CustomerAgentChatRequest request, CsCustomerEntity customer) {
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
        conversation.setConversationNo("CV-ACT-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        conversation.setCustomerId(customer.getId());
        conversation.setChannelType(normalizeUpperOrDefault(request.channelType(), DEFAULT_CHANNEL_TYPE));
        conversation.setConversationStatus(STATUS_OPEN);
        conversation.setSentiment(DEFAULT_SENTIMENT);
        conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
        conversation.setLastMessageAt(now);
        conversation.setMetadata(toJson(Map.of("source", "stage-5.6-action-chat")));
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);
        conversationMapper.insert(conversation);
        return conversation;
    }

    private CsTicketEntity createTicketIfNeeded(CustomerAgentChatRequest request,
                                                CsConversationEntity conversation,
                                                IntentAnalysisResponse intent,
                                                String description) {
        CsTicketEntity existing = ticketMapper.selectOne(new LambdaQueryWrapper<CsTicketEntity>()
                .eq(CsTicketEntity::getTenantId, request.tenantId())
                .eq(CsTicketEntity::getConversationId, conversation.getId())
                .in(CsTicketEntity::getTicketStatus, "OPEN", "ASSIGNED", "PENDING_CUSTOMER", "PENDING_INTERNAL")
                .orderByDesc(CsTicketEntity::getId)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing;
        }

        LocalDateTime now = LocalDateTime.now();
        CsTicketEntity ticket = new CsTicketEntity();
        ticket.setTenantId(request.tenantId());
        ticket.setTicketNo("TK-ACT-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        ticket.setCustomerId(request.customerId());
        ticket.setConversationId(conversation.getId());
        ticket.setTicketType(intent.intentCode());
        ticket.setTicketStatus(STATUS_OPEN);
        ticket.setPriority("HIGH");
        ticket.setRiskLevel(intent.riskLevel());
        ticket.setSentiment(intent.sentiment());
        ticket.setTitle("Action Chat Agent 转人工：" + intent.intentCode());
        ticket.setDescription(description + "\n用户原文：" + request.messageText());
        ticket.setEscalated(intent.shouldEscalate());
        ticket.setMetadata(toJson(Map.of(
                "source", "stage-5.6-action-chat",
                "routeTarget", intent.routeTarget(),
                "matchedKeywords", intent.matchedKeywords()
        )));
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);
        ticketMapper.insert(ticket);
        return ticket;
    }

    private CsMessageEntity insertMessage(Long tenantId,
                                          Long conversationId,
                                          String senderType,
                                          Long senderId,
                                          String contentText,
                                          boolean llmGenerated,
                                          String riskLevel,
                                          String intentCode,
                                          String metadata) {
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
                "source", "stage-5.6-action-chat",
                "intentAnalysis", intent,
                "updatedAt", LocalDateTime.now().toString()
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
