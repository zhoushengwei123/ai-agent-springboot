package com.example.aiagent.customer.approval.dto;

import java.util.Map;

/**
 * 创建待审批业务动作的内部命令对象。
 *
 * <p>这个对象由「动作请求工具」（{@code CustomerAgentActionTools} 中的 {@code @Tool} 方法）
 * 在确认模型入参后构造，传给 {@code BusinessActionService.createPendingAction(...)}。
 * 它不是 HTTP DTO，因此不加 jakarta 校验注解；模型入参的校验责任在工具层。</p>
 *
 * <p>设计原因：把「工具层校验后的安全上下文」和「模型传入的业务参数」合并成一个不可变 record，
 * 让 Service 一次性写入 business_action + pending_action + audit，避免参数列表过长。</p>
 *
 * @param tenantId 当前租户 ID，由后端 ToolContext 注入，不接受模型传入。
 * @param customerId 当前客户 ID，由后端 ToolContext 注入。
 * @param conversationId 当前会话 ID，由后端 ToolContext 注入。
 * @param actionType 动作类型，例如 CREATE_AFTER_SALES、ISSUE_COUPON、CREATE_INVOICE。
 * @param requestPayload 动作请求快照，由工具层把模型入参组装成 JSON 兼容 Map；落库为 JSONB。
 * @param approvalReason 需要审批的中文原因，给审批人看。
 */
public record CreateActionCommand(
        Long tenantId,
        Long customerId,
        Long conversationId,
        String actionType,
        Map<String, Object> requestPayload,
        String approvalReason
) {
}
