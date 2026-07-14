package com.example.aiagent.customer.copilot.controller;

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
import com.example.aiagent.customer.copilot.service.CopilotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段 6 客服 Copilot HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/copilot/**}，
 * 给人工客服工作台提供 6 项 AI 辅助能力。</p>
 *
 * <p>和前面阶段 Controller 的区别：
 * 前面阶段的接口服务终端用户（AI 直接回复客户）；
 * Copilot 的接口服务人工客服（AI 生成建议给客服看，客服决定是否采纳）。
 * 因此每个建议都会落 cs_copilot_suggestion 并返回 suggestionId，支持后续反馈闭环。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/copilot", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CopilotController {

    private final CopilotService copilotService;

    /**
     * 会话摘要。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/summaries</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "conversationId": 100,
     *   "agentId": 1001,
     *   "messageLimit": 20
     * }
     * }</pre>
     */
    @PostMapping(value = "/summaries", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotSummaryResponse summarize(@Valid @RequestBody CopilotSummaryRequest request) {
        // 调 Service 生成摘要并落 cs_conversation_summary + cs_copilot_suggestion。
        return copilotService.generateSummary(request);
    }

    /**
     * 推荐回复（含知识引用）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/replies</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "conversationId": 100,
     *   "agentId": 1001,
     *   "knowledgeSpaceId": 12
     * }
     * }</pre>
     */
    @PostMapping(value = "/replies", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotReplyResponse recommendReply(@Valid @RequestBody CopilotReplyRequest request) {
        // Service 内部先调 RAG 拿引用，再基于引用 + 会话上下文生成回复草稿。
        return copilotService.recommendReply(request);
    }

    /**
     * 知识引用（纯 RAG 检索，不生成回复）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/knowledge</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "knowledgeSpaceId": 12,
     *   "question": "超过七天质量问题还能退吗"
     * }
     * }</pre>
     */
    @PostMapping(value = "/knowledge", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotKnowledgeResponse retrieveKnowledge(@Valid @RequestBody CopilotKnowledgeRequest request) {
        // 复用 CustomerKnowledgeRagService（conversationId=null），不污染会话。
        return copilotService.retrieveKnowledge(request);
    }

    /**
     * 下一步动作建议。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/actions</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "conversationId": 100,
     *   "ticketId": 50,
     *   "agentId": 1001
     * }
     * }</pre>
     */
    @PostMapping(value = "/actions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotActionResponse suggestAction(@Valid @RequestBody CopilotActionRequest request) {
        // Service 基于 会话上下文 + 意图/风险/工单状态 生成动作建议。
        return copilotService.suggestNextAction(request);
    }

    /**
     * 相似工单。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/similar-tickets/{ticketId}?tenantId=1&topK=5</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/similar-tickets/{ticketId}")
    public CopilotSimilarTicketResponse similarTickets(@PathVariable("ticketId") Long ticketId,
                                                       @RequestParam("tenantId") Long tenantId,
                                                       @RequestParam(value = "topK", required = false) Integer topK) {
        // 规则匹配（同类型 + 同风险等级），不调 LLM。
        return copilotService.findSimilarTickets(tenantId, ticketId, topK);
    }

    /**
     * 反馈闭环（采纳/编辑/拒绝）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/copilot/feedback</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "suggestionId": 1001,
     *   "tenantId": 1,
     *   "agentId": 1001,
     *   "feedbackType": "EDITED",
     *   "editedText": "亲爱的客户，您的退款已处理...",
     *   "reason": "调整了称呼和语气"
     * }
     * }</pre>
     */
    @PostMapping(value = "/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotFeedbackResponse feedback(@Valid @RequestBody CopilotFeedbackRequest request) {
        // 落 cs_copilot_feedback + 更新 cs_copilot_suggestion.suggestion_status。
        return copilotService.recordFeedback(request);
    }
}
