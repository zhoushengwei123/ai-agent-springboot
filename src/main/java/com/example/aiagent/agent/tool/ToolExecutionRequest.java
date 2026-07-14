package com.example.aiagent.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 工具执行请求（第 2 阶段 ToolGateway 治理体系）。
 *
 * 职责：
 *   封装一次工具调用所需的全部上下文，传给 ToolGateway.execute()。
 *
 * 为什么用一个专门的请求对象，而不是散参数（toolName, arguments, ...）：
 *   - 散参数超过 3 个就难维护，加字段要改所有调用点签名
 *   - 请求对象可以扩展（后续加 userId 权限校验、runId 审计等），不改签名
 *   - 企业项目标准做法：网关/服务层入口都用请求对象封装
 *
 * 字段对照主纲 V2 第 2 阶段定义：
 *   toolCallId     OpenAI tool_calls 里的 id（用于配对 tool 消息）
 *   toolName       工具名（模型返回的 function.name）
 *   arguments      工具参数（模型返回的 function.arguments，已解析成 JsonNode）
 *   conversationId 会话 ID（预留：审计、按会话隔离）
 *   runId          Agent 运行 ID（预留：审计、按 run 回放）
 *   userId         用户 ID（预留：权限校验）
 *
 * @param toolCallId     工具调用 ID（OpenAI 协议要求 tool 消息配对）
 * @param toolName       工具名
 * @param arguments      工具参数（JsonNode）
 * @param conversationId 会话 ID（可空，审计用）
 * @param runId          运行 ID（可空，审计用）
 * @param userId         用户 ID（可空，权限校验用）
 */
public record ToolExecutionRequest(
        String toolCallId,
        String toolName,
        JsonNode arguments,
        String conversationId,
        String runId,
        String userId
) {
}
