package com.example.aiagent.dto;

import java.time.LocalDateTime;

/**
 * agent_run 查询响应 DTO（第六阶段步骤 2 新增）。
 *
 * 对应接口：
 *   GET /api/agent/runs/{id}          查询 run 详情
 *   POST /api/agent/runs/{id}/resume  手动恢复 run
 *
 * 不直接返回 messages_snapshot / steps_snapshot（太长，且是内部格式），
 * 前端用专门的接口拿 trace（如果需要）。
 *
 * @param id              agent_run id
 * @param conversationId  关联会话 ID
 * @param status          当前状态（RUNNING/BLOCKED_ON_CONFIRM/DONE/TRUNCATED/FAILED）
 * @param iterationOffset 恢复时从第几轮开始
 * @param finalAnswer     最终回答（DONE/TRUNCATED 时有值）
 * @param errorMessage    失败原因（FAILED 时有值）
 * @param createdAt       创建时间
 * @param updatedAt       最后更新时间
 */
public record AgentRunResponse(
        Long id,
        String conversationId,
        String status,
        Integer iterationOffset,
        String finalAnswer,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
