package com.example.aiagent.customer.risk.dto;

/**
 * 投诉案件详情响应。
 *
 * @param complaintCaseId 投诉案件 ID。
 * @param complaintNo 投诉案件号。
 * @param complaintChannel 投诉渠道。
 * @param complaintType 投诉类型。
 * @param complaintStatus 投诉状态。
 * @param riskLevel 风险等级。
 * @param complaintSummary 投诉摘要。
 * @param resolutionSummary 处理结果摘要。
 * @param ticketId 关联工单 ID。
 * @param createdAt 创建时间。
 */
public record ComplaintCaseResponse(
        Long complaintCaseId,
        String complaintNo,
        String complaintChannel,
        String complaintType,
        String complaintStatus,
        String riskLevel,
        String complaintSummary,
        String resolutionSummary,
        Long ticketId,
        String createdAt
) {
}
