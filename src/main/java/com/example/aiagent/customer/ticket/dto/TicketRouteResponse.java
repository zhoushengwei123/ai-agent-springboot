package com.example.aiagent.customer.ticket.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 工单自动分流响应。
 *
 * <p>这个 DTO 是阶段 5 的核心验收结果：它告诉调用方工单是否被路由、命中哪条规则、进入哪个队列、
 * 分配给哪个客服、生成了哪些 SLA。</p>
 *
 * @param ticketId 工单 ID。
 * @param ticketNo 工单业务编号。
 * @param routingStatus 路由状态：ROUTED、SKIPPED、FAILED。
 * @param fromStatus 路由前工单状态。
 * @param toStatus 路由后工单状态。
 * @param matchedRuleId 命中的分流规则 ID；没有命中规则但走兜底策略时为空。
 * @param matchedRuleCode 命中的分流规则编码。
 * @param queueId 目标队列 ID。
 * @param queueCode 目标队列编码。
 * @param queueName 目标队列名称。
 * @param agentId 目标客服 ID。
 * @param agentName 目标客服展示名。
 * @param priority 路由后的工单优先级。
 * @param riskLevel 路由后的风险等级。
 * @param firstResponseDueAt 首响 SLA 截止时间。
 * @param resolutionDueAt 解决 SLA 截止时间。
 * @param reason 分流原因摘要。
 * @param trace 调试 trace，记录输入和关键决策。
 */
public record TicketRouteResponse(
        Long ticketId,
        String ticketNo,
        String routingStatus,
        String fromStatus,
        String toStatus,
        Long matchedRuleId,
        String matchedRuleCode,
        Long queueId,
        String queueCode,
        String queueName,
        Long agentId,
        String agentName,
        String priority,
        String riskLevel,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime firstResponseDueAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime resolutionDueAt,
        String reason,
        Map<String, Object> trace
) {
}
