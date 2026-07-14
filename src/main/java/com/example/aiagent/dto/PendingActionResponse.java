package com.example.aiagent.dto;

import java.time.LocalDateTime;

/**
 * 待确认动作的响应 DTO。
 *
 * ============ 为什么不直接返回 Entity ============
 *
 * 1. 解耦：Entity 的字段结构跟随数据库表变化，DTO 跟随 API 接口变化。
 *    数据库加字段不会自动暴露给前端。
 *
 * 2. 安全：Entity 可能有内部字段（如以后加的 createdBy、updatedBy），
 *    不应该暴露给用户。
 *
 * 3. 灵活：以后如果需要给前端返回额外的计算字段，直接在 DTO 里加就行，
 *    不需要改数据库表。
 *
 * ============ record 关键字说明 ============
 *
 * Java 16+ 的 record 是一种特殊类：
 * - 自动生成构造方法、getter（用字段名直接访问）、equals、hashCode、toString。
 * - 字段默认是 final 的，不可变。
 * - 适合做 DTO 这种"纯数据载体"。
 *
 * 例如 PendingActionResponse resp = new PendingActionResponse(...);
 * resp.status() 就是获取 status 字段（不是 getStatus()）。
 */
public record PendingActionResponse(

        /** 待确认动作 ID，用户确认/取消时需要这个值 */
        Long id,

        /** 关联的会话 ID */
        String conversationId,

        /** 模型返回的 tool_call ID */
        String toolCallId,

        /** 工具名称，例如 sendNotification */
        String toolName,

        /** 模型生成的工具参数原始 JSON */
        String argumentsJson,

        /** 当前状态：PENDING / CONFIRMED / CANCELLED / EXECUTED / FAILED */
        String status,

        /** 返回给用户的确认提示内容 */
        String confirmMessage,

        /** 工具执行结果 JSON（仅 status=EXECUTED 时有值） */
        String resultJson,

        /** 执行失败时的错误信息（仅 status=FAILED 时有值） */
        String errorMessage,

        /** 用户确认时间 */
        LocalDateTime confirmedAt,

        /** 用户取消时间 */
        LocalDateTime cancelledAt,

        /** 后端真正执行工具的时间 */
        LocalDateTime executedAt,

        /** 记录创建时间 */
        LocalDateTime createdAt,

        /** 关联的 agent_run id（步骤 2 新增，confirm 后用它恢复循环；步骤 1 永远为 null） */
        Long agentRunId
) {
}
