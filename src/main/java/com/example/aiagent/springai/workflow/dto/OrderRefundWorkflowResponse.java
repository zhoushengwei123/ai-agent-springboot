package com.example.aiagent.springai.workflow.dto;

import java.util.List;

/**
 * 第七阶段工作流接口响应体。
 *
 * @param conversationId 会话 ID
 * @param runId 关联的 `agent_run.id`
 * @param answer 当前给用户看的回答。可能是最终结论，也可能是审批确认提示
 * @param status 工作流当前状态：`DONE / BLOCKED_ON_CONFIRM / FAILED`
 * @param finished 是否已经到终态
 * @param requiresConfirmation 是否等待人工确认
 * @param pendingActionId 待确认动作 ID；没有则为 null
 * @param steps 全量节点状态快照
 */
public record OrderRefundWorkflowResponse(
        /** 当前这次工作流归属的会话 ID。 */
        String conversationId,

        /** 当前工作流运行主键，对应 `agent_run.id`。 */
        Long runId,

        /** 当前展示给用户的主回复文本。 */
        String answer,

        /** 工作流状态，例如 `DONE`、`BLOCKED_ON_CONFIRM`、`FAILED`。 */
        String status,

        /** 是否已经进入终态。 */
        boolean finished,

        /** 当前是否需要人工确认才能继续。 */
        boolean requiresConfirmation,

        /** 待确认动作 ID；只有 `requiresConfirmation=true` 时通常才有值。 */
        Long pendingActionId,

        /** 整条 Workflow 的节点执行快照，供前端展示进度与结果。 */
        List<WorkflowStepTrace> steps
) {
}
