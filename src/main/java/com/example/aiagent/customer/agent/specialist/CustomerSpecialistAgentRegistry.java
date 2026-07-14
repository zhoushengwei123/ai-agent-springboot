package com.example.aiagent.customer.agent.specialist;

import com.example.aiagent.customer.agent.orchestration.CustomerAgentRole;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskSpec;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskType;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 客服领域 SpecialistAgent 注册表。
 *
 * <p>职责边界：本类统一维护领域角色的“能做什么、不能做什么、如何向模型说明边界”。它不执行
 * ToolCallback、不读取订单、更不执行动作；这些职责分别由 Dispatcher、工具层和审批层承担。
 * 这样角色定义与工具执行解耦，新增角色时可以先补协议和测试，再安全接入实际能力。</p>
 *
 * <p>为什么不让 Planner 返回 profile 或工具名：二者都属于权限配置。Planner 只产生
 * {@code CustomerTaskType}；Dispatcher 决定 role/工具；本注册表再验证 taskType 与 role 一致，
 * 从而形成“模型输出枚举 -> 后端路由 -> 后端角色校验”的三层防线。</p>
 */
@Component
public class CustomerSpecialistAgentRegistry {

    private final Map<CustomerAgentRole, CustomerSpecialistAgentProfile> profiles;

    /**
     * 创建固定角色注册表。
     *
     * <p>使用 EnumMap 是因为 key 是枚举，既避免字符串拼写错误，也能让新增角色时在启动期暴露遗漏。
     * 每个 instruction 都强调事实来源和动作审批，防止模型仅凭语言流畅度把“提议”说成“已执行”。</p>
     */
    public CustomerSpecialistAgentRegistry() {
        Map<CustomerAgentRole, CustomerSpecialistAgentProfile> mutable = new EnumMap<>(CustomerAgentRole.class);
        register(mutable, CustomerAgentRole.KNOWLEDGE_AGENT,
                Set.of(CustomerTaskType.KNOWLEDGE_QUERY, CustomerTaskType.REFUND_POLICY),
                List.of("searchCustomerKnowledge"),
                "你是 KnowledgeAgent。只回答版本化客服知识库能够支持的政策事实；必须基于检索引用，资料不足时明确说不知道。");
        register(mutable, CustomerAgentRole.ORDER_AGENT,
                Set.of(CustomerTaskType.ORDER_DETAIL, CustomerTaskType.LOGISTICS_QUERY),
                List.of("getRetailOrderDetail", "getRetailLogistics"),
                "你是 OrderAgent。只查询当前客户已授权订单的实时订单或物流事实，不提供政策猜测，也不创建动作。");
        register(mutable, CustomerAgentRole.AFTER_SALES_AGENT,
                Set.of(CustomerTaskType.RETURN_ELIGIBILITY, CustomerTaskType.AFTER_SALES_ACTION),
                List.of("evaluateReturnEligibility", "proposeCreateAfterSales"),
                "你是 AfterSalesAgent。先核验退货资格；如用户要求办理，只能创建待确认申请，绝不能声称已经退款或完成售后。");
        register(mutable, CustomerAgentRole.INVOICE_AGENT,
                Set.of(CustomerTaskType.INVOICE_QUERY, CustomerTaskType.INVOICE_ACTION),
                List.of("searchCustomerKnowledge", "proposeCreateInvoice"),
                "你是 InvoiceAgent。只处理发票规则与开票申请；开票只能生成待确认动作，不可触碰订单或售后动作。");
        register(mutable, CustomerAgentRole.COMPENSATION_AGENT,
                Set.of(CustomerTaskType.COUPON_ACTION),
                List.of("proposeIssueCoupon"),
                "你是 CompensationAgent。只可生成优惠券补偿提议，必须如实说明仍等待人工确认。");
        register(mutable, CustomerAgentRole.TICKET_AGENT,
                Set.of(CustomerTaskType.HUMAN_HANDOFF),
                List.of(),
                "你是 TicketAgent。当前任务应转人工处理；不要查询或修改其它业务领域数据。");
        register(mutable, CustomerAgentRole.GENERAL_AGENT,
                Set.of(CustomerTaskType.GENERAL_SERVICE, CustomerTaskType.UNKNOWN),
                List.of(),
                "你是 GeneralAgent。当前没有可安全执行的业务能力；应明确追问或说明转人工原因，不得虚构系统查询结果。");
        this.profiles = Map.copyOf(mutable);
    }

    /**
     * 返回已分发任务的领域协议，并校验 Dispatcher 没有产生角色错配。
     *
     * @param task 已经过 TaskDispatcher 的任务。
     * @return 对应角色的不可变协议。
     * @throws IllegalStateException role 未注册、尚未分发或 taskType 不属于该角色时抛出；此时必须阻断执行。
     */
    public CustomerSpecialistAgentProfile requireProfile(CustomerTaskSpec task) {
        CustomerSpecialistAgentProfile profile = profiles.get(task.agentRole());
        if (profile == null || task.agentRole() == CustomerAgentRole.UNASSIGNED) {
            throw new IllegalStateException("任务没有已注册的 SpecialistAgent，taskId=" + task.taskId());
        }
        if (!profile.supportedTaskTypes().contains(task.taskType())) {
            throw new IllegalStateException("任务类型与 SpecialistAgent 不匹配，taskType=" + task.taskType()
                    + ", agentRole=" + task.agentRole());
        }
        return profile;
    }

    /** 供单元测试和运行期诊断读取指定角色的协议快照。 */
    public CustomerSpecialistAgentProfile profileOf(CustomerAgentRole role) {
        CustomerSpecialistAgentProfile profile = profiles.get(role);
        if (profile == null) {
            throw new IllegalArgumentException("未注册的 SpecialistAgent role=" + role);
        }
        return profile;
    }

    /** 把注册动作收口，避免构造函数中重复写 Map put 细节。 */
    private void register(Map<CustomerAgentRole, CustomerSpecialistAgentProfile> target,
                          CustomerAgentRole role,
                          Set<CustomerTaskType> taskTypes,
                          List<String> toolNames,
                          String instruction) {
        target.put(role, new CustomerSpecialistAgentProfile(role, Set.copyOf(taskTypes), List.copyOf(toolNames), instruction));
    }
}
