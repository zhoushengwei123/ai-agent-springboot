package com.example.aiagent.customer.agent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 统一客服 Agent Chat 请求。
 *
 * <p>这个 DTO 是阶段 4.5 的统一入口请求模型。
 * 它负责把终端用户的一句话、租户、客户、可选会话、可选订单号和知识空间 ID 传入 Agent 编排层。
 * 它不直接代表数据库表；真正的会话、消息、工单、RAG 日志会由 Service 根据编排结果写入。</p>
 *
 * @param tenantId 当前租户 ID，来自 HTTP body，是所有会话、订单、知识库、工单查询的多租户边界。
 * @param customerId 当前客户 ID，来自 HTTP body；没有 conversationId 时用于创建新会话，发券/工单也需要它。
 * @param conversationId 可选会话 ID；传入时表示把本次 Agent 对话追加到已有会话。
 * @param channelType 渠道类型，例如 WEB、APP、WECHAT；创建新会话时会写入 cs_conversation。
 * @param messageText 用户原始消息文本，是意图识别、RAG 检索、订单号抽取和最终回答的核心输入。
 * @param knowledgeSpaceId 可选知识空间 ID；政策/售后规则类问题会调用客服 RAG，默认可由调用方传 12。
 * @param orderNo 可选订单号；订单、物流、退款资格类问题优先用它，不传时 Service 会尝试从 messageText 中抽取。
 * @param topK 可选 RAG topK；不传则由 RAG 服务使用默认值。
 * @param minSimilarity 可选 RAG 低置信度阈值；不传则由 RAG 服务使用默认值。
 */
public record CustomerAgentChatRequest(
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
