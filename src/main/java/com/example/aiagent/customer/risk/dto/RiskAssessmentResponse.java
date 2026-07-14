package com.example.aiagent.customer.risk.dto;

import java.util.List;

/**
 * 风险判断响应（规则+LLM 两层结果）。
 *
 * @param riskLevel 最终风险等级（NONE/LOW/MEDIUM/HIGH/CRITICAL）。
 * @param riskSource 判断来源（RULE/LLM/RULE+LLM）。
 * @param riskType 风险类型（COMPLAINT/ABUSE/LEGAL_THREAT/REGULATORY）。
 * @param matchedKeywords 规则命中的关键词。
 * @param llmReason LLM 判断原因（LLM 层触发时有值）。
 * @param shouldEscalate 是否需要升级。
 * @param riskEventId 落库的 risk_event ID。
 * @param complaintCaseId 自动创建的 complaint_case ID（高风险时）。
 * @param escalationId 自动创建的 risk_escalation ID（高风险时）。
 */
public record RiskAssessmentResponse(
        String riskLevel,
        String riskSource,
        String riskType,
        List<String> matchedKeywords,
        String llmReason,
        boolean shouldEscalate,
        Long riskEventId,
        Long complaintCaseId,
        Long escalationId
) {
}
