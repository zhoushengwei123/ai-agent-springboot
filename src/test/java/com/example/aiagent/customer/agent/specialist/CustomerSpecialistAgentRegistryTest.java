package com.example.aiagent.customer.agent.specialist;

import com.example.aiagent.customer.agent.orchestration.CustomerAgentRole;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskSpec;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskStatus;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** SpecialistAgent 协议测试：角色专业化首先是后端可验证的权限协议，而非 Prompt 约定。 */
class CustomerSpecialistAgentRegistryTest {

    private final CustomerSpecialistAgentRegistry registry = new CustomerSpecialistAgentRegistry();

    @Test
    void shouldKeepInvoiceAgentAwayFromAfterSalesCapability() {
        CustomerSpecialistAgentProfile invoice = registry.profileOf(CustomerAgentRole.INVOICE_AGENT);

        assertThat(invoice.supportedTaskTypes()).contains(CustomerTaskType.INVOICE_ACTION)
                .doesNotContain(CustomerTaskType.AFTER_SALES_ACTION);
        assertThat(invoice.requiredToolNames()).contains("proposeCreateInvoice")
                .doesNotContain("proposeCreateAfterSales");
    }

    @Test
    void shouldRejectTaskTypeAndRoleMismatchBeforeModelCall() {
        CustomerTaskSpec invalid = task(CustomerTaskType.AFTER_SALES_ACTION, CustomerAgentRole.INVOICE_AGENT);

        assertThatThrownBy(() -> registry.requireProfile(invalid))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("任务类型与 SpecialistAgent 不匹配");
    }

    private CustomerTaskSpec task(CustomerTaskType type, CustomerAgentRole role) {
        return new CustomerTaskSpec("task-1", 1, "办理", type, role, "办理", List.of(), Map.of(),
                true, 0.9, CustomerTaskStatus.PENDING, List.of(), "test");
    }
}
