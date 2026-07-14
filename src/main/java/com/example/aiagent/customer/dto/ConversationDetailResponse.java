package com.example.aiagent.customer.dto;

import java.util.List;

/**
 * 会话详情响应。
 *
 * <p>详情接口组合会话主表和最近消息列表。
 * 它不组合工单、引用、Agent Run，是为了保持阶段 1 的职责边界清晰；复杂联动留到后续阶段。</p>
 */
public record ConversationDetailResponse(
        CsConversationResponse conversation,
        List<CsMessageResponse> recentMessages
) {
}
