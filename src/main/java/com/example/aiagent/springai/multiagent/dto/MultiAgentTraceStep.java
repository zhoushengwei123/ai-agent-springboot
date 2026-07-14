package com.example.aiagent.springai.multiagent.dto;

/**
 * 第九阶段多 Agent 单步 trace。
 *
 * <p>和第七阶段 `WorkflowStepTrace` 的区别：
 * - `WorkflowStepTrace` 记录的是“固定节点状态”
 * - `MultiAgentTraceStep` 记录的是“某一轮 supervisor 决定让哪个 agent 干了什么”
 *
 * 第九阶段的教学重点不是一条固定线性流程，而是：
 * supervisor 如何在成本、轮数、上下文约束下做受控路由。
 *
 * @param round 第几轮协作，从 1 开始
 * @param actor 当前执行者，例如 `SUPERVISOR` / `PLANNER` / `RETRIEVER`
 * @param action 当前动作概述，例如 `route-to-retriever`
 * @param summary 这一轮做了什么、产出了什么
 */
public record MultiAgentTraceStep(
        int round,
        String actor,
        String action,
        String summary
) {
}
