package com.example.aiagent.customer.quality.dto;

import java.util.List;

/**
 * 知识库缺口响应。
 */
public record KnowledgeGapResponse(
        int totalGaps, int openGaps, int assignedGaps, int resolvedGaps,
        List<GapDetail> gaps
) {
    public record GapDetail(Long gapId, String gapNo, String gapType, String gapStatus,
                            String userQuery, String suggestedTopic) {}
}
