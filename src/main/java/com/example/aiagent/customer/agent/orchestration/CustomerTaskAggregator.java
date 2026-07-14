package com.example.aiagent.customer.agent.orchestration;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 多任务结果的确定性聚合器和结束门禁。
 *
 * <p>本类不调用 LLM，也不创造业务事实。它只按 TaskSpec 原始顺序寻找对应结果，补出缺失结果，
 * 检查终态并生成回答骨架。这样即使 Specialist Agent 忘记返回某项，最终出口也会明确显示“该项未完成”，
 * 而不是由一个语言模型把缺口润色掉。</p>
 */
@Component
public class CustomerTaskAggregator {

    /**
     * 聚合任务结果。
     *
     * @param plan 已分派的结构化任务计划。
     * @param rawResults 执行节点收集的结果，允许部分缺失或乱序。
     * @return 可安全用于最终回答和响应的聚合结果。
     */
    public CustomerTaskAggregation aggregate(CustomerTaskPlan plan, List<CustomerTaskResult> rawResults) {
        Map<String, CustomerTaskResult> byTaskId = (rawResults == null ? List.<CustomerTaskResult>of() : rawResults)
                .stream()
                .filter(result -> result != null && StringUtils.hasText(result.taskId()))
                .collect(Collectors.toMap(CustomerTaskResult::taskId, Function.identity(),
                        (first, ignored) -> first, LinkedHashMap::new));

        // 第 1 步：按计划逐项取结果。缺一项就补 FAILED_FINAL，保证任务清单和结果清单一一对应。
        List<CustomerTaskResult> normalized = new ArrayList<>();
        for (CustomerTaskSpec task : plan.subTasks().stream()
                .sorted(Comparator.comparingInt(CustomerTaskSpec::originalIndex)).toList()) {
            CustomerTaskResult result = byTaskId.get(task.taskId());
            if (result == null) {
                result = new CustomerTaskResult(
                        task.taskId(), task.taskType(), task.agentRole(), CustomerTaskStatus.FAILED_FINAL,
                        "该项任务未获得执行结果，系统没有将其标记为已完成。",
                        List.of(), List.of(), "TASK_RESULT_MISSING",
                        "TaskDispatcher 未返回对应 taskId 的结果", 0, 0
                );
            } else if (!result.status().isTerminal()) {
                // 非终态不得穿过最终出口。当前阶段没有重试调度器时，转为诚实失败；后续阶段会在这里触发重试。
                result = new CustomerTaskResult(
                        result.taskId(), result.taskType(), result.agentRole(), CustomerTaskStatus.FAILED_FINAL,
                        "该项任务没有在本轮内完成，已停止继续执行，建议重试或转人工。",
                        result.toolResults(), result.pendingActions(), "TASK_NOT_TERMINAL",
                        "最终聚合时仍为 " + result.status(), result.attempts(), result.latencyMs()
                );
            }
            normalized.add(result);
        }

        // 第 2 步：根据终态组合推导整轮 outcome。它和 HTTP status/Graph status 分离，支持部分成功语义。
        long success = count(normalized, CustomerTaskStatus.SUCCESS);
        long pendingApproval = count(normalized, CustomerTaskStatus.PENDING_APPROVAL);
        long clarification = count(normalized, CustomerTaskStatus.NEED_CLARIFICATION);
        long failed = count(normalized, CustomerTaskStatus.FAILED_FINAL);
        long escalated = count(normalized, CustomerTaskStatus.ESCALATED);
        String outcome;
        if (pendingApproval > 0) {
            outcome = "PENDING_APPROVAL";
        } else if (clarification > 0 && success == 0) {
            outcome = "NEED_CLARIFICATION";
        } else if ((failed > 0 || clarification > 0 || escalated > 0) && success > 0) {
            outcome = "PARTIAL_SUCCESS";
        } else if (success == normalized.size() && !normalized.isEmpty()) {
            outcome = "SUCCESS";
        } else {
            outcome = "FAILED";
        }

        // 第 3 步：生成确定性回答骨架。编号严格按 originalIndex，不能按并发完成先后排序。
        StringBuilder answer = new StringBuilder();
        for (int i = 0; i < normalized.size(); i++) {
            CustomerTaskResult result = normalized.get(i);
            if (i > 0) {
                answer.append("\n\n");
            }
            answer.append(i + 1).append(". ")
                    .append(displayName(result.taskType())).append("：")
                    .append(StringUtils.hasText(result.answer()) ? result.answer() : fallbackMessage(result.status()));
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("outcome", outcome);
        summary.put("total", normalized.size());
        summary.put("success", success);
        summary.put("pendingApproval", pendingApproval);
        summary.put("needClarification", clarification);
        summary.put("failed", failed);
        summary.put("escalated", escalated);
        summary.put("terminalComplete", normalized.stream().allMatch(item -> item.status().isTerminal()));

        return new CustomerTaskAggregation(
                outcome,
                answer.toString(),
                Boolean.TRUE.equals(summary.get("terminalComplete")),
                Map.copyOf(summary),
                List.copyOf(normalized)
        );
    }

    private long count(List<CustomerTaskResult> results, CustomerTaskStatus status) {
        return results.stream().filter(result -> result.status() == status).count();
    }

    private String displayName(CustomerTaskType type) {
        return switch (type) {
            case KNOWLEDGE_QUERY -> "政策咨询";
            case REFUND_POLICY -> "退款时效/政策";
            case ORDER_DETAIL -> "订单查询";
            case LOGISTICS_QUERY -> "物流查询";
            case RETURN_ELIGIBILITY -> "退货退款资格";
            case AFTER_SALES_ACTION -> "售后申请";
            case INVOICE_QUERY -> "发票政策";
            case INVOICE_ACTION -> "开票申请";
            case COUPON_ACTION -> "优惠券补偿";
            case HUMAN_HANDOFF -> "人工处理";
            case GENERAL_SERVICE -> "客服回复";
            case UNKNOWN -> "待确认事项";
        };
    }

    private String fallbackMessage(CustomerTaskStatus status) {
        return switch (status) {
            case SUCCESS -> "已完成。";
            case NEED_CLARIFICATION -> "还需要补充信息后才能继续。";
            case PENDING_APPROVAL -> "已生成待确认动作，确认后才会执行。";
            case FAILED_FINAL -> "本项处理失败，可重试或转人工。";
            case ESCALATED -> "已转交人工处理。";
            case PENDING, RUNNING, FAILED_RETRYABLE -> "本项尚未完成。";
        };
    }
}
