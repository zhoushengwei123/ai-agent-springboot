package com.example.aiagent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Agent 接口请求体。
 *
 * 对应接口：POST /api/agent/chat
 *
 * 设计取舍：
 *   复用 ChatRequest 的字段名（conversationId / message），
 *   是为了 Apifox 里"切换接口"时只改 URL 不改 Body，降低你的调试成本。
 */
public record AgentRequest(

        /**
         * 会话 ID。
         *
         * 第一次对话可以不传或传空字符串，后端会创建新会话。
         * 多轮对话时必须传上一次返回的 conversationId。
         */
        String conversationId,

        /**
         * 用户本次输入。
         *
         * 这是 Agent 的"任务描述"。例如：
         *   "查一下订单 10086 的状态，如果已发货就通知张三"
         *
         * Agent 会自己拆成多步工具调用。
         */
        @NotBlank(message = "message 不能为空")
        @Size(max = 2000, message = "message 不能超过 2000 字符")
        String message
) {
}
