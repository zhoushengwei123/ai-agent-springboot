package com.example.aiagent.customer.agent.dto;

import com.example.aiagent.customer.intent.IntentAnalysisResponse;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;

import java.util.List;
import java.util.Map;

/**
 * 统一客服 Agent Chat 响应。
 *
 * <p>这个 DTO 是阶段 4.5 的统一出口：调用方不需要关心内部到底走了意图识别、RAG、订单查询、
 * 物流查询、资格判断还是工单升级，只看这一个响应即可。
 * 它不保存数据库状态；数据库状态由 Service 中的会话、消息、工单写入动作完成。</p>
 *
 * @param answer 最终给用户或客服前台展示的回答。
 * @param conversationId 本次对话绑定的会话 ID；如果请求没有传，会由 Service 创建新会话。
 * @param userMessageId 本次写入的用户消息 ID。
 * @param aiMessageId 本次写入的 AI 消息 ID。
 * @param intent 意图识别结果，包含 intentCode、businessType、riskLevel、routeTarget 等。
 * @param routeDecision Agent 编排决策，例如 RAG_POLICY、RETAIL_LOGISTICS、HANDOFF_TICKET。
 * @param handoffRequired 是否需要人工接管。
 * @param ticketId 如果本次创建或命中工单，返回工单 ID；没有工单时为空。
 * @param ticketNo 如果本次创建或命中工单，返回工单业务编号；没有工单时为空。
 * @param ragQueryId 如果走了 RAG，返回 RAG 检索日志 queryId；没走 RAG 时为空。
 * @param ragHitStatus 如果走了 RAG，返回 HIT、LOW_CONFIDENCE 或 NO_HIT；没走 RAG 时为空。
 * @param citations 如果走了 RAG 且 HIT，返回答案引用来源；没走 RAG 或低置信度时为空列表。
 * @param toolResults 本次调用的业务工具结果列表，例如订单查询、物流查询、资格判断。
 * @param trace 编排 trace，记录每一步为什么这样路由，便于调试和面试讲解。
 */
public record CustomerAgentChatResponse(
        String answer,
        Long conversationId,
        Long userMessageId,
        Long aiMessageId,
        IntentAnalysisResponse intent,
        String routeDecision,
        boolean handoffRequired,
        Long ticketId,
        String ticketNo,
        String ragQueryId,
        String ragHitStatus,
        List<CustomerRagChatResponse.Citation> citations,
        List<ToolResult> toolResults,
        Map<String, Object> trace
) {

    /**
     * Agent 内部工具调用结果。
     *
     * <p>这里的“工具”不是 Spring AI ToolCallback，而是阶段 4.5 统一入口对业务 Service 的编排调用。
     * 后续引入 Spring AI Tool Calling 或 LangGraph4j 时，可以把这个结构升级为真正的 tool trace。</p>
     *
     * @param toolName 工具名，例如 RETAIL_ORDER_DETAIL、RETAIL_LOGISTICS、CUSTOMER_RAG。
     * @param status SUCCESS、SKIPPED、FAILED。
     * @param summary 给人看的结果摘要，避免前端必须解析完整 payload 才能调试。
     * @param payload 原始业务响应对象，例如订单详情、物流列表、资格判断结果。
     */
    public record ToolResult(
            String toolName,
            String status,
            String summary,
            Object payload
    ) {
    }
}
