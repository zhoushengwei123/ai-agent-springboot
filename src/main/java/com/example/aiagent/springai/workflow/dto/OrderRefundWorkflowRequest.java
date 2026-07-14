package com.example.aiagent.springai.workflow.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 第七阶段“订单退款工作流”请求体。
 *
 * <p>为什么同时保留 `orderNo` 和 `userMessage`：
 * `orderNo` 让 Workflow 主流程保持确定性，不把“订单号提取”也塞给模型；
 * `userMessage` 则保留原始业务语境，供 ChatClient 在“是否满足退款条件 / 如何总结结果”这些
 * 局部智能节点里参考。</p>
 *
 * @param conversationId 继续已有会话时传入；首次调用可为空
 * @param orderNo 订单号，例如 `O1001`
 * @param userMessage 用户原始请求；为空时后端会生成一条默认文案
 */
public record OrderRefundWorkflowRequest(
        /**
         * 已有会话 ID。
         *
         * 首次发起工作流时通常为空；
         * 如果是在已有对话里继续追问，则传入原 conversationId，让聊天上下文连续。
         */
        String conversationId,

        /**
         * 目标订单号。
         *
         * 这是工作流真正的确定性主键，必须明确传入，
         * 不把“从自然语言里猜订单号”作为本阶段重点。
         */
        @NotBlank(message = "orderNo 不能为空")
        String orderNo,

        /**
         * 用户原始话术。
         *
         * 它主要给 LLM 判断资格、总结回复时参考。
         * 为空时后端会自动补一条默认提示语，不会阻塞工作流启动。
         */
        String userMessage
) {
}
