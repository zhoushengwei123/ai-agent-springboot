package com.example.aiagent.customer.agent.orchestration;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 完整性门禁测试：证明 Planner 漏掉显式诉求时，后端会恢复或显式追问。 */
class CustomerTaskCompletenessGateTest {

    @Test
    void shouldRecoverTaskMissedByLlmDraft() {
        CustomerMultiIntentProperties properties = new CustomerMultiIntentProperties();
        properties.setMaxTasks(3);
        CustomerTaskCompletenessGate gate = new CustomerTaskCompletenessGate(properties);
        RuleBasedCustomerTaskPlanner rulePlanner = new RuleBasedCustomerTaskPlanner();

        CustomerTaskPlan reference = rulePlanner.plan(
                "RO-000001 能退吗？退款多久到账？另外帮我开发票",
                "退货资格；退款时效；申请开票",
                "REFUND",
                List.of("RO-000001"),
                3
        );
        CustomerTaskPlan incompleteLlmDraft = new CustomerTaskPlan(
                "v1", reference.originalQuery(), true, "LLM", 0.92, false, List.of(),
                List.of(reference.subTasks().get(0), reference.subTasks().get(1))
        );

        CustomerTaskPlan recovered = gate.validateAndRecover(
                incompleteLlmDraft, reference, List.of("RO-000001"));

        assertThat(recovered.subTasks()).hasSize(3);
        assertThat(recovered.subTasks()).extracting(CustomerTaskSpec::taskType)
                .contains(CustomerTaskType.INVOICE_ACTION);
        assertThat(recovered.source()).isEqualTo("HYBRID_RECOVERED");
        assertThat(recovered.coverageFindings()).anyMatch(item -> item.contains("恢复 1 个"));
        assertThat(recovered.subTasks()).extracting(CustomerTaskSpec::taskId)
                .containsExactly("task-1", "task-2", "task-3");
    }

    @Test
    void shouldRemoveOrderNumberNotInBackendAllowList() {
        CustomerMultiIntentProperties properties = new CustomerMultiIntentProperties();
        CustomerTaskCompletenessGate gate = new CustomerTaskCompletenessGate(properties);
        CustomerTaskSpec forged = new CustomerTaskSpec(
                "model-task", 1, "查询 RO-999999", CustomerTaskType.ORDER_DETAIL,
                CustomerAgentRole.UNASSIGNED, "查询 RO-999999", List.of("orderNo"),
                Map.of("orderNo", "RO-999999"), false, 0.99,
                CustomerTaskStatus.PENDING, List.of(), "模型输出"
        );
        CustomerTaskPlan draft = new CustomerTaskPlan(
                "v1", "查询订单", false, "LLM", 0.99, false, List.of(), List.of(forged));

        CustomerTaskPlan validated = gate.validateAndRecover(draft, draft, List.of("RO-000001"));

        CustomerTaskSpec task = validated.subTasks().get(0);
        assertThat(task.businessKeys()).doesNotContainKeys("orderNo");
        assertThat(task.status()).isEqualTo(CustomerTaskStatus.NEED_CLARIFICATION);
    }
}
