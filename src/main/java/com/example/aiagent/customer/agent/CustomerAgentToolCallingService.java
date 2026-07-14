package com.example.aiagent.customer.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatRequest;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.agent.dto.CustomerAgentToolCallingResponse;
import com.example.aiagent.customer.agent.tool.CustomerAgentToolContext;
import com.example.aiagent.customer.agent.tool.CustomerAgentTools;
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
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阶段 5.5 Spring AI Tool Calling 版客服 Agent。
 *
 * <p>这个类负责把 {@code /api/v1/cs/agent/chat-tool-calling} 从阶段 4.5 的 if/else 规则编排，
 * 升级为 Spring AI {@link ChatClient} + ToolCallingAdvisor 的自主工具编排：
 * 模型可以在受控工具集合中自主选择 RAG、订单、物流、退款资格、工单分流等工具。</p>
 *
 * <p>它不负责直接执行退款、发券、开票、创建售后单等有副作用动作。
 * 这些动作必须进入阶段 5.6 pending_action/Human Approval。
 * 本阶段允许的工具都是只读查询或低风险工单接管。</p>
 *
 * <p>为什么仍然保留前置意图和风险识别：
 * Tool Calling 解决“模型会不会选工具”，但不应该替代风控。
 * 高风险投诉、监管威胁、起诉等场景必须先创建并分流工单，再让模型基于安全边界回复，
 * 不能让模型自己决定是否忽略风险。</p>
 */
@Service
@RequiredArgsConstructor
public class CustomerAgentToolCallingService {

    private static final String MODE = "SPRING_AI_TOOL_CALLING";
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
    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final CsTenantMapper tenantMapper;
    private final CsCustomerMapper customerMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsTicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    /**
     * 执行 Spring AI Tool Calling 版客服 Agent Chat。
     *
     * <p>调用时机：前端或 Apifox 调用 {@code POST /api/v1/cs/agent/chat-tool-calling}。
     * request 中的 tenantId/customerId/conversationId/messageText 是安全上下文和用户输入。
     * 返回值包含模型最终回答、消息 ID、意图、工具摘要和 trace。
     * 关键副作用：写用户消息、写 AI 消息；高风险时创建并自动分流工单；工具内部可能写 RAG 检索日志或工单路由日志。</p>
     */
    @Transactional
    public CustomerAgentToolCallingResponse chat(CustomerAgentChatRequest request) {
        // 第 1 步：校验租户和客户。
        // Tool Calling 的工具参数由模型生成，但租户和客户边界必须来自后端校验过的请求。
        requireTenantExists(request.tenantId());
        CsCustomerEntity customer = requireCustomerInTenant(request.tenantId(), request.customerId());

        // 第 2 步：获取或创建会话。
        // 后续要读取多轮上下文，也要把本轮 user/assistant 消息写回同一个 conversationId。
        CsConversationEntity conversation = findOrCreateConversation(request, customer);

        // 第 3 步：执行前置意图识别。
        // 风险识别不交给 ToolCallingAdvisor，因为高风险接管是安全规则，不是模型偏好。
        IntentAnalysisResponse intent = intentAnalysisService.analyzeText(request.tenantId(), request.messageText());

        // 第 4 步：写入用户消息。
        // 先落库再调用模型，保证即使模型调用失败，用户原始输入仍可审计。
        CsMessageEntity userMessage = insertMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_CUSTOMER,
                customer.getId(),
                request.messageText(),
                false,
                intent.riskLevel(),
                intent.intentCode(),
                toJson(Map.of("intentAnalysis", intent, "source", "stage-5.5-tool-calling-user"))
        );

        // 第 5 步：更新会话主状态。
        // 会话列表要能看到本轮意图、情绪和风险。
        updateConversationAnalysis(conversation, intent);

        // 第 6 步：高风险先创建并分流工单。
        // 这是“AI 自主”之前的生产护栏：模型不能绕过投诉升级。
        CsTicketEntity handoffTicket = null;
        TicketRouteResponse routeResponse = null;
        if (intent.shouldEscalate()) {
            handoffTicket = createTicketIfNeeded(request, conversation, intent, "阶段 5.5 前置风控：高风险客服问题需要人工接管");
            routeResponse = ticketRoutingService.routeTicket(new TicketRouteRequest(
                    request.tenantId(),
                    handoffTicket.getId(),
                    false,
                    null
            ));
        }

        // 第 7 步：抽取本轮允许订单号。
        // 订单、物流、退款资格工具只能查询当前请求显式给出的订单号。
        // 这样即使模型幻觉生成 RO-000001，工具层也会拒绝，避免用户私域数据越权泄露。
        List<String> allowedOrderNos = resolveAllowedOrderNos(request);

        // 第 8 步：构造 trace。
        // trace 用于解释本轮是 Tool Calling 模式、是否前置分流、用了哪个知识库。
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("stage", "stage-5.5-tool-calling-agent-chat");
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
        // 工具方法会从 ThreadLocal 读取 tenantId 等上下文，模型不能伪造这些字段。
        customerAgentTools.clearToolResults();
        // 阶段 5.6 给 CustomerAgentToolContext 增加了 riskLevel 和 customerName 两个字段（只增不删）。
        // 这里 5.5 已验收的只读场景通过 forReadOnly 兼容工厂构造，避免改动 5.5 已有的安全边界。
        CustomerAgentToolContext.set(CustomerAgentToolContext.forReadOnly(
                request.tenantId(),
                request.customerId(),
                conversation.getId(),
                request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId(),
                request.topK(),
                request.minSimilarity(),
                allowedOrderNos
        ));

        String answer;
        try {
            // 第 10 步：调用 Spring AI ChatClient + @Tool 工具集合。
            // .tools(customerAgentTools) 会让 ToolCallingAdvisor 自动管理：
            // 模型选择工具 -> 执行 @Tool -> 工具结果喂回模型 -> 再次生成，直到最终回答。
            answer = buildChatClient()
                    .prompt()
                    .messages(loadRecentMessages(conversation.getId()))
                    .user(buildUserPrompt(request, intent, handoffTicket, routeResponse, allowedOrderNos))
                    .tools(customerAgentTools)
                    .call()
                    .content();
        } finally {
            // 第 11 步：必须清理工具安全上下文。
            // Tomcat 线程会复用，如果不清理，下一次请求可能拿到上一个租户上下文。
            CustomerAgentToolContext.clear();
        }

        // 第 12 步：兜底最终回答。
        // 极端情况下模型返回空文本时，不能把空回答写给用户。
        if (!StringUtils.hasText(answer)) {
            answer = "当前问题已记录。由于模型没有生成有效回复，建议转人工客服继续处理。";
        }

        // 第 13 步：写入 AI 消息。
        // metadata 保存 Tool Calling 模式和工具摘要，方便会话回放。
        List<CustomerAgentChatResponse.ToolResult> toolResults = customerAgentTools.snapshotToolResults();
        customerAgentTools.removeToolResults();
        Map<String, Object> aiMessageMetadata = new LinkedHashMap<>();
        aiMessageMetadata.put("source", "stage-5.5-tool-calling-ai");
        aiMessageMetadata.put("mode", MODE);
        aiMessageMetadata.put("toolResultCount", toolResults.size());
        // handoffTicketId 在普通自助场景下允许为空；不能用 Map.of，因为 Map.of 不允许 value 为 null。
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

        // 第 14 步：更新会话最后消息时间。
        touchConversation(conversation.getId());

        // 第 15 步：返回 Tool Calling 响应。
        trace.put("toolResultCount", toolResults.size());
        return new CustomerAgentToolCallingResponse(
                answer,
                conversation.getId(),
                userMessage.getId(),
                aiMessage.getId(),
                intent,
                MODE,
                intent.shouldEscalate(),
                toolResults,
                trace
        );
    }

    private ChatClient buildChatClient() {
        return chatClientBuilder
                .defaultSystem("""
                        你是一个生产级智能客服 Agent。
                        你可以自主调用工具查询知识库、订单、物流、退款资格和工单分流结果。
                        必须遵守：
                        1. 只能基于工具结果、知识库引用和用户消息回答，不要编造订单状态、退款资格或政策。
                        1.1 只要用户询问售后政策、退货条件、退款材料、物流异常规则、发票规则、优惠券补偿规则，
                            必须先调用 searchCustomerKnowledge，不能凭常识直接回答。
                        2. 遇到退款、发券、开票、创建售后单等有副作用动作时，只能说明需要用户确认或人工审批，不能声称已经执行。
                        3. 高风险投诉已经由系统前置创建/分流工单时，要告知用户已进入人工接管，不要承诺赔偿或处罚。
                        4. 如果缺少订单号，应先追问订单号；如果是政策问题，可以调用知识库工具回答。
                        4.1 订单详情、物流、退款资格工具只能使用上下文 JSON 的 allowedOrderNos 中列出的订单号。
                            allowedOrderNos 为空时，禁止调用订单类工具，禁止编造 RO-000001 这类订单号。
                        5. 回复要清晰、简洁，包含下一步建议。
                        """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                .build();
    }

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
                如果用户询问政策、规则、材料、条件、能否退、超过七天、质量问题等，必须调用 searchCustomerKnowledge 后再回答。
                如果需要查询订单详情，只有 allowedOrderNos 非空时才能调用 getRetailOrderDetail，且 orderNo 必须来自 allowedOrderNos。
                如果需要查询物流，只有 allowedOrderNos 非空时才能调用 getRetailLogistics，且 orderNo 必须来自 allowedOrderNos。
                如果需要判断退款资格，只有 allowedOrderNos 非空时才能调用 evaluateReturnEligibility，且 orderNo 必须来自 allowedOrderNos。
                如果 allowedOrderNos 为空，说明用户本轮没有提供订单号，你必须追问订单号，不能猜测订单号。
                如果系统已经提供 handoffTicketId，说明高风险工单已创建并分流，回复时要明确人工接管。

                上下文 JSON：
                %s
                """.formatted(toJson(promptContext));
    }

    /**
     * 解析当前请求显式授权给工具使用的订单号。
     *
     * <p>调用时机：写入 Tool Context 之前。
     * request.orderNo 是结构化订单号；messageText 是用户自然语言里可能出现的订单号。
     * 返回值只表示“模型本轮可以拿这些订单号调用订单工具”，不代表订单一定存在。</p>
     */
    private List<String> resolveAllowedOrderNos(CustomerAgentChatRequest request) {
        // 第 1 步：使用 LinkedHashSet 去重并保持顺序。
        // 保持顺序的原因是 trace 和 prompt 更容易读，去重是为了避免同一个订单号重复出现在工具白名单。
        Set<String> orderNos = new LinkedHashSet<>();

        // 第 2 步：优先接收结构化入参 orderNo。
        // 前端如果已经有订单上下文，应通过这个字段传递，比让模型从自然语言里猜更稳定。
        if (StringUtils.hasText(request.orderNo())) {
            orderNos.add(request.orderNo().trim().toUpperCase(Locale.ROOT));
        }

        // 第 3 步：从用户原文中抽取形如 RO-000001 的订单号。
        // 这里不做数据库存在性校验，因为工具调用时会在业务 Service 层查租户内订单。
        Matcher matcher = ORDER_NO_IN_TEXT_PATTERN.matcher(request.messageText());
        while (matcher.find()) {
            orderNos.add(matcher.group().toUpperCase(Locale.ROOT));
        }

        // 第 4 步：转成不可变快照。
        // Tool Context 会跨到 @Tool 执行阶段使用，避免后续代码误改集合导致工具授权边界变化。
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
        conversation.setConversationNo("CV-TOOL-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        conversation.setCustomerId(customer.getId());
        conversation.setChannelType(normalizeUpperOrDefault(request.channelType(), DEFAULT_CHANNEL_TYPE));
        conversation.setConversationStatus(STATUS_OPEN);
        conversation.setSentiment(DEFAULT_SENTIMENT);
        conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
        conversation.setLastMessageAt(now);
        conversation.setMetadata(toJson(Map.of("source", "stage-5.5-tool-calling-agent-chat")));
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
        ticket.setTicketNo("TK-TOOL-" + request.tenantId() + "-" + BUSINESS_NO_TIME_FORMATTER.format(now));
        ticket.setCustomerId(request.customerId());
        ticket.setConversationId(conversation.getId());
        ticket.setTicketType(intent.intentCode());
        ticket.setTicketStatus(STATUS_OPEN);
        ticket.setPriority("HIGH");
        ticket.setRiskLevel(intent.riskLevel());
        ticket.setSentiment(intent.sentiment());
        ticket.setTitle("Tool Calling Agent 转人工：" + intent.intentCode());
        ticket.setDescription(description + "\n用户原文：" + request.messageText());
        ticket.setEscalated(intent.shouldEscalate());
        ticket.setMetadata(toJson(Map.of(
                "source", "stage-5.5-tool-calling-agent-chat",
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
                "source", "stage-5.5-tool-calling-agent-chat",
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
