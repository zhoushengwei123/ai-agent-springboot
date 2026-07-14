package com.example.aiagent.customer.agent.orchestration;

import com.example.aiagent.customer.agent.tool.CustomerAgentActionTools;
import com.example.aiagent.customer.agent.tool.CustomerAgentTools;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构化客服任务的确定性 Agent/Tool 路由器。
 *
 * <p>Planner 只能输出 {@link CustomerTaskType}，本类用 Java switch 决定 Agent 角色和真实
 * {@link ToolCallback} 白名单。模型既不能构造 Bean 名，也不能让 KnowledgeAgent 获得开票/退款权限。
 * 这是领域 Multi-Agent 的第一层硬隔离，不能只靠 Prompt 中一句“不要调用其它工具”。</p>
 *
 * <p>当前阶段多个角色可以复用同一个 ChatModel，但每次调用只注入本任务允许的 ToolCallback。
 * 下一阶段可以继续把 Prompt、RAG 域、超时和评测拆成独立 SpecialistAgent，而无需改变 task 协议。</p>
 */
@Component
public class CustomerTaskDispatcher {

    private final Map<String, ToolCallback> callbacksByName;

    /**
     * 从现有客服工具 Bean 构建一次 Callback 注册表。
     *
     * @param readOnlyTools 已有客服只读工具，保留 tenant/allowedOrderNos 安全上下文。
     * @param actionTools 已有动作提议工具，只创建 pending action，不直接执行业务。
     */
    public CustomerTaskDispatcher(CustomerAgentTools readOnlyTools,
                                  CustomerAgentActionTools actionTools) {
        ToolCallback[] callbacks = MethodToolCallbackProvider.builder()
                .toolObjects(readOnlyTools, actionTools)
                .build()
                .getToolCallbacks();
        Map<String, ToolCallback> indexed = new LinkedHashMap<>();
        Arrays.stream(callbacks).forEach(callback ->
                indexed.put(callback.getToolDefinition().name(), callback));
        this.callbacksByName = Map.copyOf(indexed);
    }

    /**
     * 给计划中的每个任务分配 Agent 和工具白名单。
     *
     * @param plan 已通过完整性门禁的计划。
     * @return 可直接执行的计划；不会修改传入对象。
     */
    public CustomerTaskPlan dispatch(CustomerTaskPlan plan) {
        List<CustomerTaskSpec> dispatched = new ArrayList<>();
        for (CustomerTaskSpec task : plan.subTasks()) {
            DispatchPolicy policy = policyFor(task.taskType());
            dispatched.add(new CustomerTaskSpec(
                    task.taskId(),
                    task.originalIndex(),
                    task.sourceSpan(),
                    task.taskType(),
                    policy.agentRole(),
                    task.normalizedQuery(),
                    task.requiredSlots(),
                    task.businessKeys(),
                    task.requiresApproval(),
                    task.confidence(),
                    task.status(),
                    policy.toolNames(),
                    task.planningReason()
            ));
        }
        return new CustomerTaskPlan(
                plan.planVersion(),
                plan.originalQuery(),
                plan.multiIntent(),
                plan.source(),
                plan.plannerConfidence(),
                plan.coverageComplete(),
                plan.coverageFindings(),
                List.copyOf(dispatched)
        );
    }

    /**
     * 返回某个任务真正可见的 ToolCallback。
     *
     * <p>State 中的 toolNames 只是可观测快照，执行时再次从后端策略计算，避免 checkpoint 被手工修改后
     * 获得越权工具。</p>
     */
    public List<ToolCallback> callbacksFor(CustomerTaskSpec task) {
        List<ToolCallback> result = new ArrayList<>();
        for (String name : policyFor(task.taskType()).toolNames()) {
            ToolCallback callback = callbacksByName.get(name);
            if (callback == null) {
                throw new IllegalStateException("任务工具未注册，taskType=" + task.taskType() + ", toolName=" + name);
            }
            result.add(callback);
        }
        return List.copyOf(result);
    }

    /** 每类任务的受控能力映射；新增 taskType 时编译器会提示补齐 switch。 */
    private DispatchPolicy policyFor(CustomerTaskType type) {
        CustomerTaskType safeType = type == null ? CustomerTaskType.UNKNOWN : type;
        return switch (safeType) {
            case KNOWLEDGE_QUERY, REFUND_POLICY -> new DispatchPolicy(
                    CustomerAgentRole.KNOWLEDGE_AGENT,
                    List.of("searchCustomerKnowledge"));
            case INVOICE_QUERY -> new DispatchPolicy(
                    CustomerAgentRole.INVOICE_AGENT,
                    List.of("searchCustomerKnowledge"));
            case ORDER_DETAIL -> new DispatchPolicy(
                    CustomerAgentRole.ORDER_AGENT,
                    List.of("getRetailOrderDetail"));
            case LOGISTICS_QUERY -> new DispatchPolicy(
                    CustomerAgentRole.ORDER_AGENT,
                    List.of("getRetailLogistics"));
            case RETURN_ELIGIBILITY -> new DispatchPolicy(
                    CustomerAgentRole.AFTER_SALES_AGENT,
                    List.of("evaluateReturnEligibility"));
            case AFTER_SALES_ACTION -> new DispatchPolicy(
                    CustomerAgentRole.AFTER_SALES_AGENT,
                    List.of("evaluateReturnEligibility", "proposeCreateAfterSales"));
            case INVOICE_ACTION -> new DispatchPolicy(
                    CustomerAgentRole.INVOICE_AGENT,
                    List.of("searchCustomerKnowledge", "proposeCreateInvoice"));
            case COUPON_ACTION -> new DispatchPolicy(
                    CustomerAgentRole.COMPENSATION_AGENT,
                    List.of("proposeIssueCoupon"));
            case HUMAN_HANDOFF -> new DispatchPolicy(CustomerAgentRole.TICKET_AGENT, List.of());
            case GENERAL_SERVICE, UNKNOWN -> new DispatchPolicy(CustomerAgentRole.GENERAL_AGENT, List.of());
        };
    }

    /** 内部不可变路由策略，不写入 Graph State。 */
    private record DispatchPolicy(CustomerAgentRole agentRole, List<String> toolNames) {
    }
}
