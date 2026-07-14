package com.example.aiagent.springai.multiagent.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 第九阶段最小 supervisor 模式请求体。
 *
 * <p>为什么仍然显式保留 `orderNo`：
 * 第九阶段重点是理解多 Agent 协作和 supervisor 路由，不是训练模型先从自然语言里抽取订单号。
 * 所以这里继续沿用“结构化主键 + 原始业务话术并存”的方式：
 * - `orderNo` 保证主流程输入稳定
 * - `userMessage` 保留用户原始语境，供 planner / reviewer 参考
 *
 * @param conversationId 继续已有会话时传入；首次发起可为空
 * @param orderNo 订单号，例如 `O1001`
 * @param userMessage 用户原始请求。为空时后端会补默认文案
 */
public record MultiAgentSupervisorRequest(
        String conversationId,

        @NotBlank(message = "orderNo 不能为空")
        String orderNo,

        String userMessage
) {
}
