package com.example.aiagent.customer.agent.orchestration;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则 Planner 边界测试。
 *
 * <p>这些用例不验证“规则比 LLM 更聪明”，而是验证模型不可用时系统仍能覆盖最常见多意图，
 * 并把超量/缺参显式变成 NEED_CLARIFICATION。</p>
 */
class RuleBasedCustomerTaskPlannerTest {

    private final RuleBasedCustomerTaskPlanner planner = new RuleBasedCustomerTaskPlanner();

    @Test
    void shouldSplitThreeExplicitIntentsEvenWhenQueryContainsOrderNo() {
        CustomerTaskPlan plan = planner.plan(
                "RO-000001 能退吗？退款多久到账？另外帮我开张发票",
                "RO-000001 能否退货；退款到账时效；为 RO-000001 开票",
                "REFUND",
                List.of("RO-000001"),
                3
        );

        assertThat(plan.multiIntent()).isTrue();
        assertThat(plan.subTasks()).extracting(CustomerTaskSpec::taskType)
                .containsExactly(
                        CustomerTaskType.RETURN_ELIGIBILITY,
                        CustomerTaskType.REFUND_POLICY,
                        CustomerTaskType.INVOICE_ACTION
                );
        assertThat(plan.subTasks()).allSatisfy(task ->
                assertThat(task.businessKeys()).containsEntry("orderNo", "RO-000001"));
    }

    @Test
    void shouldOnlyBlockOrderTaskWhenOrderNumberIsMissing() {
        CustomerTaskPlan plan = planner.plan(
                "退款多久到账？另外帮我开张发票",
                "退款到账时效；申请开票",
                "INVOICE",
                List.of(),
                3
        );

        assertThat(plan.subTasks()).hasSize(2);
        assertThat(plan.subTasks().get(0).taskType()).isEqualTo(CustomerTaskType.REFUND_POLICY);
        assertThat(plan.subTasks().get(0).status()).isEqualTo(CustomerTaskStatus.PENDING);
        assertThat(plan.subTasks().get(1).taskType()).isEqualTo(CustomerTaskType.INVOICE_ACTION);
        assertThat(plan.subTasks().get(1).status()).isEqualTo(CustomerTaskStatus.NEED_CLARIFICATION);
    }

    @Test
    void shouldRepresentExcessIntentsAsClarificationInsteadOfDroppingThem() {
        CustomerTaskPlan plan = planner.plan(
                "查订单？查物流？退款多久到账？另外帮我开票",
                "查订单；查物流；退款时效；申请开票",
                "UNKNOWN",
                List.of("RO-000001"),
                3
        );

        assertThat(plan.subTasks()).hasSize(3);
        assertThat(plan.subTasks().get(2).taskType()).isEqualTo(CustomerTaskType.UNKNOWN);
        assertThat(plan.subTasks().get(2).status()).isEqualTo(CustomerTaskStatus.NEED_CLARIFICATION);
        assertThat(plan.subTasks().get(2).sourceSpan()).contains("退款").contains("开票");
    }
}
