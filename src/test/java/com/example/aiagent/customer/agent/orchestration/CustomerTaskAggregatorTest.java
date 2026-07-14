package com.example.aiagent.customer.agent.orchestration;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** TaskAggregator 测试：最终出口必须逐项覆盖、表达部分成功，并阻止缺失结果伪装完成。 */
class CustomerTaskAggregatorTest {

    private final CustomerTaskAggregator aggregator = new CustomerTaskAggregator();

    @Test
    void shouldConvertMissingTaskResultToExplicitPartialFailure() {
        CustomerTaskSpec first = task("task-1", 1, CustomerTaskType.REFUND_POLICY);
        CustomerTaskSpec second = task("task-2", 2, CustomerTaskType.INVOICE_ACTION);
        CustomerTaskPlan plan = plan(first, second);
        CustomerTaskResult onlyFirstResult = new CustomerTaskResult(
                "task-1", CustomerTaskType.REFUND_POLICY, CustomerAgentRole.KNOWLEDGE_AGENT,
                CustomerTaskStatus.SUCCESS, "退款一般在 3～7 个工作日到账。",
                List.of(), List.of(), null, null, 1, 20
        );

        CustomerTaskAggregation result = aggregator.aggregate(plan, List.of(onlyFirstResult));

        assertThat(result.outcome()).isEqualTo("PARTIAL_SUCCESS");
        assertThat(result.normalizedResults()).hasSize(2);
        assertThat(result.normalizedResults().get(1).status()).isEqualTo(CustomerTaskStatus.FAILED_FINAL);
        assertThat(result.normalizedResults().get(1).errorCode()).isEqualTo("TASK_RESULT_MISSING");
        assertThat(result.answerSkeleton()).contains("1. 退款时效/政策").contains("2. 开票申请");
        assertThat(result.terminalComplete()).isTrue();
    }

    @Test
    void shouldExposePendingApprovalAsBusinessOutcome() {
        CustomerTaskSpec actionTask = task("task-1", 1, CustomerTaskType.INVOICE_ACTION);
        CustomerTaskResult pending = new CustomerTaskResult(
                "task-1", CustomerTaskType.INVOICE_ACTION, CustomerAgentRole.INVOICE_AGENT,
                CustomerTaskStatus.PENDING_APPROVAL, "已生成待确认开票申请。",
                List.of(), List.of(Map.of("pendingActionId", 100L)), null, null, 1, 30
        );

        CustomerTaskAggregation result = aggregator.aggregate(plan(actionTask), List.of(pending));

        assertThat(result.outcome()).isEqualTo("PENDING_APPROVAL");
        assertThat(result.summary()).containsEntry("pendingApproval", 1L);
        assertThat(result.answerSkeleton()).contains("确认");
    }

    private CustomerTaskSpec task(String taskId, int index, CustomerTaskType type) {
        return new CustomerTaskSpec(
                taskId, index, type.name(), type, CustomerAgentRole.UNASSIGNED, type.name(),
                List.of(), Map.of(), type == CustomerTaskType.INVOICE_ACTION,
                0.9, CustomerTaskStatus.PENDING, List.of(), "test"
        );
    }

    private CustomerTaskPlan plan(CustomerTaskSpec... tasks) {
        return new CustomerTaskPlan(
                "v1", "test", tasks.length > 1, "TEST", 1.0,
                true, List.of(), List.of(tasks)
        );
    }
}
