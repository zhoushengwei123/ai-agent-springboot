package com.example.aiagent.customer.agent.graph.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 阶段 5.7 AgentGraph 启动请求。
 *
 * <p>这个 DTO 是 {@code POST /api/v1/cs/agent/chat-graph} 的请求体。
 * 字段含义和阶段 5.5/5.6 的 {@code CustomerAgentChatRequest} 几乎一致，
 * 这样调用方可以无缝从 chat-with-actions 切到 chat-graph 做对比。</p>
 *
 * <p>为什么单独建一个 DTO 而不直接复用 {@code CustomerAgentChatRequest}：
 * AgentGraph 后续可能增加图专属参数（如 maxRounds、是否强制走 PlanNode），
 * 提前独立出来避免回头改 5.5/5.6 的接口签名。</p>
 *
 * @param tenantId 当前租户 ID，多租户隔离边界。
 * @param customerId 当前客户 ID。
 * @param conversationId 可选会话 ID；不传则创建新会话。
 * @param channelType 渠道类型，例如 WEB/APP/WECHAT。
 * @param messageText 用户原始消息文本。
 * @param knowledgeSpaceId 可选知识空间 ID，默认 12。
 * @param orderNo 可选订单号；用于订单工具白名单种子。
 * @param topK 可选 RAG topK。
 * @param minSimilarity 可选 RAG 低置信度阈值。
 */
public record AgentGraphRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,

        @NotNull(message = "customerId 不能为空")
        Long customerId,

        Long conversationId,

        String channelType,

        @NotBlank(message = "messageText 不能为空")
        String messageText,

        Long knowledgeSpaceId,

        String orderNo,

        Integer topK,

        Double minSimilarity
) {
}
