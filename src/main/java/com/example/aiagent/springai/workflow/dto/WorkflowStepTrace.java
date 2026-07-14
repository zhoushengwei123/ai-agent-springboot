package com.example.aiagent.springai.workflow.dto;

/**
 * Workflow 单步状态快照。
 *
 * <p>和第 5/6 阶段的 `AgentStep` 不同，这里记录的是“图节点状态”，不是 ReAct 的
 * Thought / Action / Observation。第七阶段要强调的是：
 * 主流程由后端状态机控制，Agent 只在局部判断节点出现。</p>
 *
 * @param stepCode 稳定的节点编码，例如 `query_order`
 * @param stepName 给人看的中文名称
 * @param status `PENDING / COMPLETED / SKIPPED / BLOCKED / FAILED`
 * @param summary 该步骤当前的简短说明
 */
public record WorkflowStepTrace(
        /** 稳定节点编码，供程序判断和前端渲染使用。 */
        String stepCode,

        /** 面向人类阅读的中文步骤名。 */
        String stepName,

        /** 当前节点状态，如 `PENDING / COMPLETED / SKIPPED / BLOCKED / FAILED`。 */
        String status,

        /** 对当前节点状态的简短解释。 */
        String summary
) {
}
