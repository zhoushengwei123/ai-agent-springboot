package com.example.aiagent.customer.agent.orchestration;

import com.example.aiagent.customer.agent.tool.CustomerAgentActionTools;
import com.example.aiagent.customer.agent.tool.CustomerAgentTools;
import com.example.aiagent.customer.approval.mapper.CsBusinessActionMapper;
import com.example.aiagent.customer.approval.mapper.CsPendingActionMapper;
import com.example.aiagent.customer.approval.service.BusinessActionService;
import com.example.aiagent.customer.rag.CustomerKnowledgeRagService;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import com.example.aiagent.customer.ticket.service.TicketRoutingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Dispatcher 权限边界测试：不同角色拿到的必须是真实 ToolCallback 白名单，而不只是展示字符串。 */
class CustomerTaskDispatcherTest {

    @Test
    void shouldGiveInvoiceActionOnlyInvoiceCapabilities() {
        CustomerTaskDispatcher dispatcher = createDispatcher();
        CustomerTaskSpec invoice = task(CustomerTaskType.INVOICE_ACTION);

        CustomerTaskPlan dispatched = dispatcher.dispatch(new CustomerTaskPlan(
                "v1", "帮我开票", false, "TEST", 1.0, true, List.of(), List.of(invoice)));
        CustomerTaskSpec result = dispatched.subTasks().get(0);

        assertThat(result.agentRole()).isEqualTo(CustomerAgentRole.INVOICE_AGENT);
        assertThat(result.toolNames()).containsExactly("searchCustomerKnowledge", "proposeCreateInvoice");
        assertThat(dispatcher.callbacksFor(result))
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("searchCustomerKnowledge", "proposeCreateInvoice")
                .doesNotContain("proposeCreateAfterSales", "proposeIssueCoupon");
    }

    @Test
    void shouldNotGiveAnyBusinessToolToUnknownTask() {
        CustomerTaskDispatcher dispatcher = createDispatcher();
        CustomerTaskSpec unknown = task(CustomerTaskType.UNKNOWN);

        CustomerTaskPlan dispatched = dispatcher.dispatch(new CustomerTaskPlan(
                "v1", "不明确", false, "TEST", 0.2, true, List.of(), List.of(unknown)));

        assertThat(dispatched.subTasks().get(0).agentRole()).isEqualTo(CustomerAgentRole.GENERAL_AGENT);
        assertThat(dispatcher.callbacksFor(dispatched.subTasks().get(0))).isEmpty();
    }

    private CustomerTaskDispatcher createDispatcher() {
        ObjectMapper objectMapper = new ObjectMapper();
        CustomerAgentTools readOnly = new CustomerAgentTools(
                mock(CustomerKnowledgeRagService.class),
                mock(RetailAfterSalesService.class),
                mock(TicketRoutingService.class),
                objectMapper
        );
        CustomerAgentActionTools actions = new CustomerAgentActionTools(
                mock(BusinessActionService.class),
                mock(CsBusinessActionMapper.class),
                mock(CsPendingActionMapper.class),
                objectMapper
        );
        return new CustomerTaskDispatcher(readOnly, actions);
    }

    private CustomerTaskSpec task(CustomerTaskType type) {
        return new CustomerTaskSpec(
                "task-1", 1, type.name(), type, CustomerAgentRole.UNASSIGNED, type.name(),
                List.of(), Map.of(), type == CustomerTaskType.INVOICE_ACTION,
                0.9, CustomerTaskStatus.PENDING, List.of(), "test"
        );
    }
}
