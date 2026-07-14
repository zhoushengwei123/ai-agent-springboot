package com.example.aiagent.customer.agent.orchestration;

/**
 * 客服核心链路允许出现的结构化子任务类型。
 *
 * <p>Planner 只能从这个受控枚举中选择任务类型，不能直接输出 Spring Bean 名称或 Tool 名称。
 * 后端再通过 {@link CustomerTaskDispatcher} 把任务类型映射到 Agent 角色和工具白名单。
 * 这种“两段式路由”避免模型通过构造字符串越过能力边界，也让路由规则可以独立单测。</p>
 */
public enum CustomerTaskType {
    /** 查询售后、退款、发票、优惠券等知识库政策。 */
    KNOWLEDGE_QUERY,
    /** 查询退款到账时间、退款规则等政策知识。 */
    REFUND_POLICY,
    /** 查询订单详情、支付或履约状态。 */
    ORDER_DETAIL,
    /** 查询物流轨迹或物流异常。 */
    LOGISTICS_QUERY,
    /** 判断指定订单是否符合退货、退款或换货条件。 */
    RETURN_ELIGIBILITY,
    /** 提议创建售后申请；只能生成 pending action，不能直接执行。 */
    AFTER_SALES_ACTION,
    /** 查询开票、红冲、抬头等发票政策。 */
    INVOICE_QUERY,
    /** 提议创建开票申请；只能生成 pending action，不能直接开票。 */
    INVOICE_ACTION,
    /** 提议发放优惠券补偿；只能生成 pending action。 */
    COUPON_ACTION,
    /** 用户明确要求人工介入，或该子任务无法安全自动处理。 */
    HUMAN_HANDOFF,
    /** 不需要业务工具的普通客服交流。 */
    GENERAL_SERVICE,
    /** Planner 无法可靠归类；必须追问或转人工，禁止猜测执行。 */
    UNKNOWN
}
