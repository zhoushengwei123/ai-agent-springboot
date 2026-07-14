package com.example.aiagent.customer.agent.orchestration;

/**
 * `/chat-graph` 中的受控领域 Agent 角色。
 *
 * <p>这里的 Agent 是“能力边界”，不要求每个角色使用不同底层模型。
 * 真正的专业化来自独立工具白名单、数据范围、输入输出协议和评测指标；
 * 仅仅换一段 Prompt 但仍然能调用全部工具，不属于本项目认可的领域 Agent。</p>
 */
public enum CustomerAgentRole {
    /** 只允许访问客服知识库和 citation。 */
    KNOWLEDGE_AGENT,
    /** 只允许进行订单、物流等只读查询。 */
    ORDER_AGENT,
    /** 允许退货资格查询和售后动作提议，不能直接执行退款。 */
    AFTER_SALES_AGENT,
    /** 允许发票知识查询和开票动作提议，不能执行售后动作。 */
    INVOICE_AGENT,
    /** 只允许提出优惠券补偿，不能直接发券。 */
    COMPENSATION_AGENT,
    /** 负责人工作单/人工接管，不允许修改订单。 */
    TICKET_AGENT,
    /** 无业务工具，只处理普通交流或追问。 */
    GENERAL_AGENT,
    /** 尚未经过后端 Dispatcher 分配。 */
    UNASSIGNED
}
