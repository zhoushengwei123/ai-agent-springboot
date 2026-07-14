package com.example.aiagent.springai.workflow;

import org.bsc.langgraph4j.state.AgentState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 第七阶段订单退款 Workflow 的状态对象。
 *
 * <p>为什么这里要单独建一个 `State` 类，而不是在 Service 里到处写字符串常量：
 * LangGraph4j 的核心概念就是“显式状态机”。把状态字段集中定义后，
 * 阅读代码时能一眼看出：哪些数据属于图状态、哪些数据只是临时局部变量。</p>
 *
 * <p>这里仍然继承 LangGraph4j 的 `AgentState`，而不是自定义完全独立的对象，
 * 原因是框架的 Checkpoint / Resume / updateState 都围绕 `Map<String,Object>` 运作。
 * 我们做的是“在 Map 之上加可读性”，而不是绕开框架约定。</p>
 */
public class OrderRefundWorkflowState extends AgentState {

    /**
     * conversationService 里的会话主键。
     *
     * 作用：
     * - 让 Workflow 和聊天记录建立关联
     * - 结束时把最终回答追加回对应会话
     */
    public static final String CONVERSATION_ID = "conversationId";

    /**
     * 当前 Workflow 对应的 agent_run 主键。
     *
     * 这是图状态和数据库总账互相定位的核心字段。
     */
    public static final String RUN_ID = "runId";

    /**
     * 用户原始诉求文本。
     *
     * 它不是为了“展示给前端”，而是给 LLM 节点保留原始业务语境，
     * 例如判断退款资格、总结最终回复时都要参考这段话。
     */
    public static final String USER_MESSAGE = "userMessage";

    /** 归一化后的订单号。 */
    public static final String ORDER_NO = "orderNo";

    /** `query_order` 节点产出的订单信息。 */
    public static final String ORDER_INFO = "orderInfo";

    /** `query_refund_policy` 节点产出的退款规则知识。 */
    public static final String REFUND_POLICY = "refundPolicy";

    /** `evaluate_eligibility` 节点产出的退款资格判断结果。 */
    public static final String REFUND_DECISION = "refundDecision";

    /** `query_customer` 节点产出的客户资料。 */
    public static final String CUSTOMER_INFO = "customerInfo";

    /** `query_notification_template` 节点产出的通知模板知识。 */
    public static final String NOTIFICATION_TEMPLATE = "notificationTemplate";

    /** `prepare_notification` 节点产出的待发送通知方案。 */
    public static final String NOTIFICATION_PLAN = "notificationPlan";

    /** `send_notification` 动作真正执行后的返回结果。 */
    public static final String NOTIFICATION_RESULT = "notificationResult";

    /** `summarize_result` 节点生成的最终用户回复。 */
    public static final String FINAL_REPLY = "finalReply";

    /** 当前阻塞点关联的 pending_action 主键。 */
    public static final String PENDING_ACTION_ID = "pendingActionId";

    /** 对外展示用的全量步骤轨迹。 */
    public static final String STEPS = "steps";

    /**
     * 用已有状态 Map 构造一个 WorkflowState 视图。
     *
     * LangGraph4j 底层仍然传递 `Map<String,Object>`，
     * 这个类只是给上层代码提供更可读的访问方式。
     */
    public OrderRefundWorkflowState(Map<String, Object> initData) {
        super(initData);
    }

    /** 读取当前会话 ID；没有则返回 null。 */
    public String conversationId() {
        return value(CONVERSATION_ID).map(Object::toString).orElse(null);
    }

    /** 读取当前 runId；没有则返回 null。 */
    public Long runId() {
        return value(RUN_ID).map(value -> ((Number) value).longValue()).orElse(null);
    }

    /** 读取用户原始消息；缺省返回空字符串，避免上层频繁判空。 */
    public String userMessage() {
        return value(USER_MESSAGE).map(Object::toString).orElse("");
    }

    /** 读取归一化后的订单号；缺省返回空字符串。 */
    public String orderNo() {
        return value(ORDER_NO).map(Object::toString).orElse("");
    }

    /** 读取最终用户回复；只有图进入总结节点后通常才会有值。 */
    public String finalReply() {
        return value(FINAL_REPLY).map(Object::toString).orElse("");
    }

    /**
     * 读取某个节点产出的 Map 状态。
     *
     * 例如订单信息、退款决策、通知方案都以 Map 形式保存在图状态里。
     * 这里统一兜底成 `Map.of()`，让节点代码可以少写空判断。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> map(String key) {
        return value(key)
                .map(Map.class::cast)
                .map(map -> (Map<String, Object>) map)
                .orElseGet(Map::of);
    }

    /**
     * 读取当前步骤轨迹列表。
     *
     * steps 本质上也是图状态的一部分，因为：
     * - 它要随 checkpoint 一起保存
     * - 恢复执行后还要继续在原基础上追加 / 改状态
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> steps() {
        return value(STEPS)
                .map(List.class::cast)
                .map(list -> (List<Map<String, Object>>) list)
                .orElseGet(ArrayList::new);
    }
}
