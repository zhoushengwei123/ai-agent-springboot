package com.example.aiagent.customer.agent.graph.dto;

import java.util.List;
import java.util.Map;

/**
 * 阶段 5.7 AgentGraph 执行响应。
 *
 * <p>这个 DTO 是 {@code POST /api/v1/cs/agent/chat-graph} 和 {@code /chat-graph/resume} 的统一响应。
 * 它的设计目标是让调用方一次看明白：本次图执行是<b>已完成</b>还是<b>阻塞在审批</b>，
 * 以及如果阻塞，需要确认哪个 pendingAction。</p>
 *
 * <p>{@link #status} 是核心字段，取值：
 * <ul>
 *   <li>{@code DONE} —— 图走到 END，{@link #answer} 是最终回答。</li>
 *   <li>{@code BLOCKED_ON_CONFIRM} —— 图卡在 ApprovalGate，{@link #pendingActions} 非空，
 *       调用方需要用 {@code /api/v1/cs/pending-actions/{id}/confirm} 确认后再调 resume。</li>
 *   <li>{@code FAILED} —— 图执行异常，{@link #errorMessage} 有值。</li>
 * </ul>
 * </p>
 *
 * @param answer 最终回答；BLOCKED 时为空或占位提示。
 * @param conversationId 本次会话 ID。
 * @param runId 本次 agent_run ID（用于审计和 resume 定位）。
 * @param status 图执行状态（DONE/BLOCKED_ON_CONFIRM/FAILED）。
 * @param intent 意图识别结果。
 * @param toolResults 工具调用结果摘要列表。
 * @param pendingActions 待确认动作列表（BLOCKED 时非空）。
 * @param ragAnswer RAG 答案摘要；未走 RAG 时为空 Map。
 * @param ticketInfo 工单信息；未建工单时为空 Map。
 * @param trace 节点执行轨迹列表。
 * @param observability 机器可读观测指标。trace 给人看，observability 给评估系统和看板做自动统计。
 * @param taskPlan 第 9.5 阶段结构化任务计划；旧/失败链路为空 Map。
 * @param taskResults 每个子任务的独立结果，必须和 taskPlan.subTasks 按 taskId 对应。
 * @param taskSummary 任务成功、待确认、需追问、失败计数及 terminalComplete。
 * @param outcome 业务结果：SUCCESS/PARTIAL_SUCCESS/NEED_CLARIFICATION/PENDING_APPROVAL/FAILED。
 * @param blockedAtNode 阻塞节点名；非阻塞时为 null。
 * @param errorMessage 失败原因；非失败时为 null。
 */
public record AgentGraphResponse(
        String answer,
        Long conversationId,
        Long runId,
        String status,
        Map<String, Object> intent,
        List<Map<String, Object>> toolResults,
        List<Map<String, Object>> pendingActions,
        Map<String, Object> ragAnswer,
        Map<String, Object> ticketInfo,
        List<Map<String, Object>> trace,
        Map<String, Object> observability,
        Map<String, Object> taskPlan,
        List<Map<String, Object>> taskResults,
        Map<String, Object> taskSummary,
        String outcome,
        String blockedAtNode,
        String errorMessage
) {
    /** 图已完成。 */
    public static final String STATUS_DONE = "DONE";
    /** 图阻塞在审批节点，等待用户/主管确认。 */
    public static final String STATUS_BLOCKED = "BLOCKED_ON_CONFIRM";
    /** 图执行失败。 */
    public static final String STATUS_FAILED = "FAILED";
}
