package com.example.aiagent.customer.copilot.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.customer.copilot.dto.CopilotActionRequest;
import com.example.aiagent.customer.copilot.dto.CopilotActionResponse;
import com.example.aiagent.customer.copilot.dto.CopilotFeedbackRequest;
import com.example.aiagent.customer.copilot.dto.CopilotFeedbackResponse;
import com.example.aiagent.customer.copilot.dto.CopilotKnowledgeRequest;
import com.example.aiagent.customer.copilot.dto.CopilotKnowledgeResponse;
import com.example.aiagent.customer.copilot.dto.CopilotReplyRequest;
import com.example.aiagent.customer.copilot.dto.CopilotReplyResponse;
import com.example.aiagent.customer.copilot.dto.CopilotSimilarTicketResponse;
import com.example.aiagent.customer.copilot.dto.CopilotSummaryRequest;
import com.example.aiagent.customer.copilot.dto.CopilotSummaryResponse;
import com.example.aiagent.customer.copilot.entity.CsConversationSummaryEntity;
import com.example.aiagent.customer.copilot.entity.CsCopilotFeedbackEntity;
import com.example.aiagent.customer.copilot.entity.CsCopilotSuggestionEntity;
import com.example.aiagent.customer.copilot.entity.CsSimilarTicketMatchEntity;
import com.example.aiagent.customer.copilot.mapper.CsConversationSummaryMapper;
import com.example.aiagent.customer.copilot.mapper.CsCopilotFeedbackMapper;
import com.example.aiagent.customer.copilot.mapper.CsCopilotSuggestionMapper;
import com.example.aiagent.customer.copilot.mapper.CsSimilarTicketMatchMapper;
import com.example.aiagent.customer.entity.CsConversationEntity;
import com.example.aiagent.customer.entity.CsMessageEntity;
import com.example.aiagent.customer.entity.CsTicketEntity;
import com.example.aiagent.customer.mapper.CsConversationMapper;
import com.example.aiagent.customer.mapper.CsMessageMapper;
import com.example.aiagent.customer.mapper.CsTicketMapper;
import com.example.aiagent.customer.rag.CustomerKnowledgeRagService;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 阶段 6 客服 Copilot 核心服务。
 *
 * <p>这个类给人工客服工作台提供 6 项 AI 辅助能力：
 * <ol>
 *   <li>{@link #generateSummary} 会话摘要</li>
 *   <li>{@link #recommendReply} 推荐回复（含知识引用）</li>
 *   <li>{@link #retrieveKnowledge} 知识引用（纯 RAG 检索）</li>
 *   <li>{@link #suggestNextAction} 下一步动作建议</li>
 *   <li>{@link #findSimilarTickets} 相似工单</li>
 *   <li>{@link #recordFeedback} 反馈闭环</li>
 * </ol>
 * </p>
 *
 * <h3>和前面阶段的本质区别</h3>
 * <p>前面阶段（4.5/5.5/5.6/5.7）服务<b>终端用户</b>——AI 直接回复客户。
 * 阶段 6 服务<b>人工客服</b>——AI 生成建议给客服看，客服决定是否采纳。
 * 因此 Copilot 的建议都落 {@code cs_copilot_suggestion} 并带 {@code suggestionStatus}，
 * 支持后续反馈闭环和质检分析。</p>
 *
 * <h3>LLM 调用策略（多次独立）</h3>
 * <p>每个能力一次独立 LLM 调用，各有专属 system prompt，失败有降级文案。
 * 知识引用复用 {@link CustomerKnowledgeRagService}（不额外调 LLM 生成），
 * 相似工单用规则匹配（不调 LLM）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CopilotService {

    // 建议类型常量（对齐 cs_copilot_suggestion.suggestion_type 注释枚举）。
    private static final String SUGGESTION_TYPE_REPLY = "REPLY";
    private static final String SUGGESTION_TYPE_SUMMARY = "SUMMARY";
    private static final String SUGGESTION_TYPE_NEXT_ACTION = "NEXT_ACTION";
    private static final String SUGGESTION_TYPE_KNOWLEDGE = "KNOWLEDGE_REFERENCE";

    // 建议状态常量。
    private static final String STATUS_GENERATED = "GENERATED";
    private static final String STATUS_ACCEPTED = "ACCEPTED";
    private static final String STATUS_EDITED = "EDITED";
    private static final String STATUS_REJECTED = "REJECTED";

    // 摘要相关常量。
    private static final String SUMMARY_TYPE_AUTO = "AUTO";
    private static final String CREATED_BY_AI = "AI";

    private static final long DEFAULT_KNOWLEDGE_SPACE_ID = 12L;
    private static final int DEFAULT_MESSAGE_LIMIT = 20;
    private static final int DEFAULT_SIMILAR_TOP_K = 5;

    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final CustomerKnowledgeRagService ragService;
    private final CsMessageMapper messageMapper;
    private final CsConversationMapper conversationMapper;
    private final CsTicketMapper ticketMapper;
    private final CsCopilotSuggestionMapper suggestionMapper;
    private final CsCopilotFeedbackMapper feedbackMapper;
    private final CsConversationSummaryMapper summaryMapper;
    private final CsSimilarTicketMatchMapper similarMatchMapper;
    private final ObjectMapper objectMapper;

    // ============================================================
    // 能力 1：会话摘要
    // ============================================================

    /**
     * 为指定会话生成 AI 摘要。
     *
     * <p>调用时机：客服在工单详情页点击「生成摘要」，或转人工/结单时自动触发。
     * 关键副作用：写 cs_conversation_summary（AUTO/AI）+ cs_copilot_suggestion（SUMMARY）。</p>
     */
    @Transactional
    public CopilotSummaryResponse generateSummary(CopilotSummaryRequest request) {
        // 第 1 步：校验会话归属。
        CsConversationEntity conversation = requireConversation(request.tenantId(), request.conversationId());

        // 第 2 步：加载最近 N 条消息。
        int limit = request.messageLimit() == null ? DEFAULT_MESSAGE_LIMIT : request.messageLimit();
        List<CsMessageEntity> messages = loadMessages(request.tenantId(), request.conversationId(), limit);

        // 第 3 步：构造消息文本（给 LLM 看）。
        String dialogueText = formatMessagesForLlm(messages);

        // 第 4 步：调 LLM 生成摘要（失败有降级文案）。
        String summaryText;
        String riskSummary = null;
        List<String> keyIntents = List.of();
        try {
            String raw = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服会话摘要助手。基于对话内容生成结构化摘要。
                            要求：
                            1. 用「用户诉求」+「已处理情况」+「待解决问题」三段式输出。
                            2. 简洁，不超过 200 字。
                            3. 如果有投诉/风险迹象，在末尾加一行「风险提示：...」。
                            """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                    .user("会话记录：\n" + dialogueText)
                    .call()
                    .content();
            summaryText = StringUtils.hasText(raw) ? raw : "摘要生成失败，请手动查看对话。";
            // 从摘要文本里简单提取风险提示行。
            if (summaryText.contains("风险提示：")) {
                int idx = summaryText.indexOf("风险提示：");
                riskSummary = summaryText.substring(idx).replace("风险提示：", "").trim();
            }
            // 从会话消息的 intentCode 提取关键意图。
            keyIntents = extractKeyIntents(messages);
        } catch (Exception exception) {
            log.warn("Copilot 摘要生成失败 conversationId={}", request.conversationId(), exception);
            summaryText = "摘要生成失败，请手动查看对话。";
        }

        // 第 5 步：落 cs_conversation_summary。
        CsConversationSummaryEntity summary = new CsConversationSummaryEntity();
        summary.setTenantId(request.tenantId());
        summary.setConversationId(request.conversationId());
        summary.setSummaryType(SUMMARY_TYPE_AUTO);
        summary.setSummaryText(summaryText);
        summary.setKeyIntents(toJson(keyIntents));
        summary.setRiskSummary(riskSummary);
        summary.setCreatedByType(CREATED_BY_AI);
        summary.setCreatedBy(request.agentId());
        summary.setCreatedAt(LocalDateTime.now());
        summaryMapper.insert(summary);

        // 第 6 步：落 cs_copilot_suggestion（SUMMARY 类型）。
        CsCopilotSuggestionEntity suggestion = insertSuggestion(
                request.tenantId(), request.conversationId(), null, request.agentId(),
                SUGGESTION_TYPE_SUMMARY, summaryText, List.of(), null);

        return new CopilotSummaryResponse(suggestion.getId(), request.conversationId(), summaryText, keyIntents, riskSummary);
    }

    // ============================================================
    // 能力 2：推荐回复（含知识引用）
    // ============================================================

    /**
     * 为客服生成推荐回复。
     *
     * <p>调用时机：客服在会话窗口点击「推荐回复」。
     * 流程：先调 RAG 拿知识引用 → 再基于引用 + 会话上下文生成回复草稿。
     * 关键副作用：写 cs_copilot_suggestion（REPLY），citation_json 存 RAG 引用。</p>
     */
    @Transactional
    public CopilotReplyResponse recommendReply(CopilotReplyRequest request) {
        // 第 1 步：校验会话归属。
        requireConversation(request.tenantId(), request.conversationId());

        // 第 2 步：确定客户问题（用入参或会话最后一条客户消息）。
        String customerQuestion = StringUtils.hasText(request.customerQuestion())
                ? request.customerQuestion()
                : getLastCustomerMessage(request.tenantId(), request.conversationId());
        if (!StringUtils.hasText(customerQuestion)) {
            customerQuestion = "（客户暂无明确问题）";
        }

        // 第 3 步：调 RAG 拿知识引用（conversationId=null，不污染会话）。
        long spaceId = request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId();
        CustomerRagChatResponse ragResponse = ragService.chat(new CustomerRagChatRequest(
                request.tenantId(), spaceId, null, customerQuestion, 3, null, List.of()
        ));
        List<CustomerRagChatResponse.Citation> ragCitations = ragResponse.citations();

        // 第 4 步：基于引用 + 会话上下文生成回复草稿（失败有降级）。
        String dialogueText = formatMessagesForLlm(
                loadMessages(request.tenantId(), request.conversationId(), 10));
        String replyDraft;
        try {
            String citationContext = formatCitationsForLlm(ragCitations);
            String raw = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服回复助手。基于会话上下文和知识库引用，为客服生成一条可以直接发给客户的回复草稿。
                            要求：
                            1. 语气专业、有同理心。
                            2. 只基于知识库引用回答，不编造政策。
                            3. 如果引用为空或不确定，建议转人工。
                            4. 不超过 150 字。
                            """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                    .user("会话上下文：\n" + dialogueText + "\n\n知识库引用：\n" + citationContext)
                    .call()
                    .content();
            replyDraft = StringUtils.hasText(raw) ? raw : "建议转人工客服处理此问题。";
        } catch (Exception exception) {
            log.warn("Copilot 推荐回复生成失败 conversationId={}", request.conversationId(), exception);
            replyDraft = "建议转人工客服处理此问题。";
        }

        // 第 5 步：落 cs_copilot_suggestion（REPLY，citation_json 存引用）。
        CsCopilotSuggestionEntity suggestion = insertSuggestion(
                request.tenantId(), request.conversationId(), null, request.agentId(),
                SUGGESTION_TYPE_REPLY, replyDraft, convertCitations(ragCitations),
                new BigDecimal("0.80"));

        return new CopilotReplyResponse(suggestion.getId(), replyDraft, 0.80, convertCitationsToDto(ragCitations));
    }

    // ============================================================
    // 能力 3：知识引用（纯 RAG 检索）
    // ============================================================

    /**
     * 为客服检索知识库引用（不生成回复）。
     *
     * <p>调用时机：客服想自己查政策/规则，不需要 Copilot 帮写回复。
     * 复用 {@link CustomerKnowledgeRagService#chat}（conversationId=null）。</p>
     */
    @Transactional
    public CopilotKnowledgeResponse retrieveKnowledge(CopilotKnowledgeRequest request) {
        long spaceId = request.knowledgeSpaceId() == null ? DEFAULT_KNOWLEDGE_SPACE_ID : request.knowledgeSpaceId();
        CustomerRagChatResponse ragResponse = ragService.chat(new CustomerRagChatRequest(
                request.tenantId(), spaceId, null, request.question(), 5, null, List.of()
        ));

        // 落 cs_copilot_suggestion（KNOWLEDGE_REFERENCE）。
        CsCopilotSuggestionEntity suggestion = insertSuggestion(
                request.tenantId(), null, null, null,
                SUGGESTION_TYPE_KNOWLEDGE,
                StringUtils.hasText(ragResponse.answer()) ? ragResponse.answer() : "（无匹配知识）",
                convertCitations(ragResponse.citations()), null);

        return new CopilotKnowledgeResponse(suggestion.getId(), ragResponse.hitStatus(),
                ragResponse.answer(), convertCitationsToKnowledgeDto(ragResponse.citations()));
    }

    // ============================================================
    // 能力 4：下一步动作建议
    // ============================================================

    /**
     * 为客服建议下一步动作。
     *
     * <p>调用时机：客服在会话/工单页面点击「下一步建议」。
     * 基于 会话上下文 + 意图/风险/工单状态，用 LLM 生成动作建议。</p>
     */
    @Transactional
    public CopilotActionResponse suggestNextAction(CopilotActionRequest request) {
        // 第 1 步：加载上下文。
        StringBuilder context = new StringBuilder();
        if (request.conversationId() != null) {
            requireConversation(request.tenantId(), request.conversationId());
            List<CsMessageEntity> messages = loadMessages(request.tenantId(), request.conversationId(), 10);
            context.append("会话上下文：\n").append(formatMessagesForLlm(messages)).append("\n");
            CsConversationEntity conv = conversationMapper.selectById(request.conversationId());
            if (conv != null) {
                context.append("会话意图：").append(conv.getCurrentIntent()).append("\n");
                context.append("风险等级：").append(conv.getRiskLevel()).append("\n");
            }
        }
        if (request.ticketId() != null) {
            CsTicketEntity ticket = ticketMapper.selectById(request.ticketId());
            if (ticket != null && request.tenantId().equals(ticket.getTenantId())) {
                context.append("工单状态：").append(ticket.getTicketStatus()).append("\n");
                context.append("工单类型：").append(ticket.getTicketType()).append("\n");
                context.append("工单优先级：").append(ticket.getPriority()).append("\n");
            }
        }

        // 第 2 步：调 LLM 生成动作建议（失败有降级）。
        String nextAction;
        String reason;
        List<String> alternatives = List.of();
        try {
            String raw = chatClientBuilder.build()
                    .prompt()
                    .system("""
                            你是客服动作顾问。基于当前会话/工单状态，建议客服下一步最该做什么。
                            要求：
                            1. 用一句话给出主建议（如「建议退款并补偿优惠券」「建议转主管审批」）。
                            2. 说明理由。
                            3. 列 2-3 个备选动作。
                            输出格式：
                            建议：...
                            原因：...
                            备选：1. ... 2. ...
                            """ + "\n\n基础系统提示：\n" + chatModelProperties.systemPrompt())
                    .user(context.toString())
                    .call()
                    .content();
            if (StringUtils.hasText(raw)) {
                nextAction = extractLine(raw, "建议", "建议查看历史工单并转主管处理");
                reason = extractLine(raw, "原因", "基于当前会话状态判断");
                alternatives = extractAlternatives(raw);
            } else {
                nextAction = "建议查看历史工单并转主管处理";
                reason = "LLM 未返回有效建议";
            }
        } catch (Exception exception) {
            log.warn("Copilot 动作建议生成失败", exception);
            nextAction = "建议查看历史工单并转主管处理";
            reason = "动作建议生成失败，请人工判断";
        }

        // 第 3 步：落库。
        String fullText = "建议：" + nextAction + "\n原因：" + reason;
        CsCopilotSuggestionEntity suggestion = insertSuggestion(
                request.tenantId(), request.conversationId(), request.ticketId(), request.agentId(),
                SUGGESTION_TYPE_NEXT_ACTION, fullText, List.of(), null);

        return new CopilotActionResponse(suggestion.getId(), nextAction, reason, alternatives);
    }

    // ============================================================
    // 能力 5：相似工单（规则匹配，不调 LLM）
    // ============================================================

    /**
     * 为指定工单找相似历史工单。
     *
     * <p>匹配规则（和种子数据一致）：
     * 同租户 + 同 ticketType + 状态 RESOLVED/CLOSED，按 riskLevel 匹配度打分。</p>
     */
    @Transactional
    public CopilotSimilarTicketResponse findSimilarTickets(Long tenantId, Long ticketId, Integer topK) {
        int limit = topK == null ? DEFAULT_SIMILAR_TOP_K : topK;
        CsTicketEntity source = ticketMapper.selectById(ticketId);
        if (source == null || !tenantId.equals(source.getTenantId())) {
            throw new IllegalArgumentException("工单不存在或不属于当前租户 ticketId=" + ticketId);
        }

        // 查同租户 + 同类型 + 已解决/关闭的历史工单（排除自己）。
        List<CsTicketEntity> candidates = ticketMapper.selectList(new LambdaQueryWrapper<CsTicketEntity>()
                .eq(CsTicketEntity::getTenantId, tenantId)
                .eq(CsTicketEntity::getTicketType, source.getTicketType())
                .in(CsTicketEntity::getTicketStatus, "RESOLVED", "CLOSED")
                .ne(CsTicketEntity::getId, ticketId)
                .orderByDesc(CsTicketEntity::getId)
                .last("LIMIT " + (limit * 4))); // 多查一些用于打分排序

        // 打分：riskLevel 完全匹配 +0.2，部分匹配 +0.1，基础分 0.6。
        List<CopilotSimilarTicketResponse.SimilarTicketMatch> matches = new ArrayList<>();
        for (CsTicketEntity candidate : candidates) {
            double score = 0.60;
            String matchReason = "同类型工单(" + source.getTicketType() + ")";
            if (source.getRiskLevel() != null && source.getRiskLevel().equals(candidate.getRiskLevel())) {
                score += 0.20;
                matchReason += "，同风险等级(" + candidate.getRiskLevel() + ")";
            } else if (candidate.getRiskLevel() != null) {
                score += 0.05;
            }
            // id 越接近（时间越近）略微加分。
            long idDiff = Math.abs(candidate.getId() - ticketId);
            if (idDiff < 100) {
                score += 0.05;
                matchReason += "，时间接近";
            }
            matches.add(new CopilotSimilarTicketResponse.SimilarTicketMatch(
                    candidate.getId(), candidate.getTicketNo(), candidate.getTicketType(),
                    candidate.getTicketStatus(), candidate.getTitle(),
                    BigDecimal.valueOf(score).setScale(6, RoundingMode.HALF_UP).doubleValue(),
                    matchReason));
        }
        // 按分数降序取 topK。
        matches.sort((a, b) -> Double.compare(b.matchScore(), a.matchScore()));
        if (matches.size() > limit) {
            matches = matches.subList(0, limit);
        }

        // 落 cs_similar_ticket_match。
        for (CopilotSimilarTicketResponse.SimilarTicketMatch match : matches) {
            CsSimilarTicketMatchEntity entity = new CsSimilarTicketMatchEntity();
            entity.setTenantId(tenantId);
            entity.setSourceTicketId(ticketId);
            entity.setMatchedTicketId(match.matchedTicketId());
            entity.setMatchScore(BigDecimal.valueOf(match.matchScore()));
            entity.setMatchReason(match.matchReason());
            entity.setCreatedAt(LocalDateTime.now());
            similarMatchMapper.insert(entity);
        }

        return new CopilotSimilarTicketResponse(ticketId, matches);
    }

    // ============================================================
    // 能力 6：反馈闭环
    // ============================================================

    /**
     * 记录客服对 Copilot 建议的反馈。
     *
     * <p>调用时机：客服点击「采纳」「编辑」「拒绝」。
     * 关键副作用：写 cs_copilot_feedback + 更新 cs_copilot_suggestion.suggestion_status。</p>
     */
    @Transactional
    public CopilotFeedbackResponse recordFeedback(CopilotFeedbackRequest request) {
        // 第 1 步：校验建议归属。
        CsCopilotSuggestionEntity suggestion = suggestionMapper.selectById(request.suggestionId());
        if (suggestion == null || !request.tenantId().equals(suggestion.getTenantId())) {
            throw new IllegalArgumentException("建议不存在或不属于当前租户 suggestionId=" + request.suggestionId());
        }

        String feedbackType = request.feedbackType().trim().toUpperCase(Locale.ROOT);

        // 第 2 步：写 cs_copilot_feedback。
        CsCopilotFeedbackEntity feedback = new CsCopilotFeedbackEntity();
        feedback.setTenantId(request.tenantId());
        feedback.setSuggestionId(request.suggestionId());
        feedback.setAgentId(request.agentId());
        feedback.setFeedbackType(feedbackType);
        feedback.setEditedText("EDITED".equals(feedbackType) ? request.editedText() : null);
        feedback.setFeedbackReason(request.reason());
        feedback.setCreatedAt(LocalDateTime.now());
        feedbackMapper.insert(feedback);

        // 第 3 步：更新建议状态。
        String newStatus = switch (feedbackType) {
            case STATUS_ACCEPTED -> STATUS_ACCEPTED;
            case STATUS_EDITED -> STATUS_EDITED;
            case STATUS_REJECTED -> STATUS_REJECTED;
            default -> throw new IllegalArgumentException("feedbackType 必须是 ACCEPTED/EDITED/REJECTED，实际=" + feedbackType);
        };
        suggestion.setSuggestionStatus(newStatus);
        suggestionMapper.updateById(suggestion);

        String message = switch (newStatus) {
            case STATUS_ACCEPTED -> "建议已采纳";
            case STATUS_EDITED -> "建议已编辑";
            case STATUS_REJECTED -> "建议已拒绝";
            default -> "反馈已记录";
        };
        return new CopilotFeedbackResponse(feedback.getId(), request.suggestionId(), newStatus, message);
    }

    // ============================================================
    // 辅助方法
    // ============================================================

    /**
     * 插入一条 Copilot 建议。
     */
    private CsCopilotSuggestionEntity insertSuggestion(Long tenantId, Long conversationId, Long ticketId,
                                                        Long agentId, String type, String text,
                                                        List<?> citations, BigDecimal confidence) {
        CsCopilotSuggestionEntity entity = new CsCopilotSuggestionEntity();
        entity.setTenantId(tenantId);
        entity.setConversationId(conversationId);
        entity.setTicketId(ticketId);
        entity.setAgentId(agentId);
        entity.setSuggestionType(type);
        entity.setSuggestionText(text);
        entity.setCitationJson(toJson(citations));
        entity.setConfidence(confidence);
        entity.setSuggestionStatus(STATUS_GENERATED);
        entity.setCreatedAt(LocalDateTime.now());
        suggestionMapper.insert(entity);
        return entity;
    }

    /**
     * 加载会话最近 N 条消息（按时间升序）。
     */
    private List<CsMessageEntity> loadMessages(Long tenantId, Long conversationId, int limit) {
        List<CsMessageEntity> records = messageMapper.selectList(new LambdaQueryWrapper<CsMessageEntity>()
                .eq(CsMessageEntity::getTenantId, tenantId)
                .eq(CsMessageEntity::getConversationId, conversationId)
                .orderByDesc(CsMessageEntity::getCreatedAt)
                .orderByDesc(CsMessageEntity::getId)
                .last("LIMIT " + limit));
        // 反转成时间升序。
        List<CsMessageEntity> chronological = new ArrayList<>(records);
        java.util.Collections.reverse(chronological);
        return chronological;
    }

    /**
     * 把消息列表格式化成 LLM 可读的对话文本。
     */
    private String formatMessagesForLlm(List<CsMessageEntity> messages) {
        if (messages == null || messages.isEmpty()) {
            return "（暂无会话记录）";
        }
        StringBuilder sb = new StringBuilder();
        for (CsMessageEntity msg : messages) {
            String role = switch (msg.getSenderType()) {
                case "CUSTOMER" -> "客户";
                case "AI" -> "AI客服";
                case "AGENT" -> "人工客服";
                default -> msg.getSenderType();
            };
            sb.append(role).append("：").append(msg.getContentText()).append("\n");
        }
        return sb.toString();
    }

    /**
     * 获取会话最后一条客户消息。
     */
    private String getLastCustomerMessage(Long tenantId, Long conversationId) {
        List<CsMessageEntity> records = messageMapper.selectList(new LambdaQueryWrapper<CsMessageEntity>()
                .eq(CsMessageEntity::getTenantId, tenantId)
                .eq(CsMessageEntity::getConversationId, conversationId)
                .eq(CsMessageEntity::getSenderType, "CUSTOMER")
                .orderByDesc(CsMessageEntity::getId)
                .last("LIMIT 1"));
        return records.isEmpty() ? null : records.get(0).getContentText();
    }

    /**
     * 从消息列表提取关键意图（去重的 intentCode）。
     */
    private List<String> extractKeyIntents(List<CsMessageEntity> messages) {
        return messages.stream()
                .map(CsMessageEntity::getIntentCode)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    /**
     * 把 RAG Citation 列表格式化成 LLM 可读文本。
     */
    private String formatCitationsForLlm(List<CustomerRagChatResponse.Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return "（无知识库引用）";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < citations.size(); i++) {
            CustomerRagChatResponse.Citation c = citations.get(i);
            sb.append("[").append(i + 1).append("] ")
                    .append(c.documentTitle()).append(" - ").append(c.sectionTitle())
                    .append("：").append(c.citationText() == null ? "" : c.citationText()).append("\n");
        }
        return sb.toString();
    }

    /**
     * 把 RAG Citation 转成 Map 列表（用于落库 citation_json）。
     */
    private List<Map<String, Object>> convertCitations(List<CustomerRagChatResponse.Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (CustomerRagChatResponse.Citation c : citations) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("chunkId", c.chunkId());
            map.put("documentTitle", c.documentTitle());
            map.put("sectionTitle", c.sectionTitle());
            map.put("score", c.score());
            map.put("citationText", c.citationText());
            result.add(map);
        }
        return result;
    }

    /**
     * 把 RAG Citation 转成 CopilotReplyResponse 的 Citation。
     */
    private List<CopilotReplyResponse.Citation> convertCitationsToDto(List<CustomerRagChatResponse.Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        return citations.stream()
                .map(c -> new CopilotReplyResponse.Citation(c.chunkId(), c.documentTitle(),
                        c.sectionTitle(), c.score(), c.citationText()))
                .toList();
    }

    /**
     * 把 RAG Citation 转成 CopilotKnowledgeResponse 的 Citation。
     *
     * <p>和 {@link #convertCitationsToDto} 字段相同，但因为两个响应 DTO 各自定义了 Citation 嵌套 record，
     * 类型不兼容，必须分开转换。</p>
     */
    private List<CopilotKnowledgeResponse.Citation> convertCitationsToKnowledgeDto(List<CustomerRagChatResponse.Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        return citations.stream()
                .map(c -> new CopilotKnowledgeResponse.Citation(c.chunkId(), c.documentTitle(),
                        c.sectionTitle(), c.score(), c.citationText()))
                .toList();
    }

    /**
     * 从 LLM 输出里提取某前缀的行内容。
     */
    private String extractLine(String text, String prefix, String fallback) {
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(prefix + "：") || trimmed.startsWith(prefix + ":")) {
                return trimmed.substring(prefix.length() + 1).trim();
            }
        }
        return fallback;
    }

    /**
     * 从 LLM 输出里提取备选动作列表。
     */
    private List<String> extractAlternatives(String text) {
        List<String> alternatives = new ArrayList<>();
        boolean inAlternatives = false;
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("备选")) {
                inAlternatives = true;
                continue;
            }
            if (inAlternatives && trimmed.matches("^\\d+[.、)].*")) {
                alternatives.add(trimmed.replaceAll("^\\d+[.、)]\\s*", ""));
            }
        }
        return alternatives;
    }

    /**
     * 校验会话归属（租户隔离）。
     */
    private CsConversationEntity requireConversation(Long tenantId, Long conversationId) {
        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw new IllegalArgumentException("会话不存在或不属于当前租户 conversationId=" + conversationId);
        }
        return conversation;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            return "[]";
        }
    }
}
