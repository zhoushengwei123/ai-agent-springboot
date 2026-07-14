package com.example.aiagent.customer.quality.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 质检结果响应。
 * @param runId 质检任务 ID。
 * @param runNo 任务编号。
 * @param runStatus 任务状态。
 * @param checkedCount 检查的会话数。
 * @param issueCount 发现的问题数。
 * @param avgQualityScore 平均质检分数。
 * @param issues 问题明细列表。
 */
public record QualityCheckResponse(
        Long runId,
        String runNo,
        String runStatus,
        int checkedCount,
        int issueCount,
        BigDecimal avgQualityScore,
        List<QualityIssue> issues
) {
    public record QualityIssue(Long itemId, Long conversationId, String issueType,
                                String issueSummary, BigDecimal qualityScore, String suggestion) {}
}
