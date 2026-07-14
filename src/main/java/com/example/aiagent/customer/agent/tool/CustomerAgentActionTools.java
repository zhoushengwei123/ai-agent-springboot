package com.example.aiagent.customer.agent.tool;

import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.approval.dto.CreateActionCommand;
import com.example.aiagent.customer.approval.dto.CreateActionResult;
import com.example.aiagent.customer.approval.dto.PendingActionSummary;
import com.example.aiagent.customer.approval.entity.CsBusinessActionEntity;
import com.example.aiagent.customer.approval.entity.CsPendingActionEntity;
import com.example.aiagent.customer.approval.mapper.CsBusinessActionMapper;
import com.example.aiagent.customer.approval.mapper.CsPendingActionMapper;
import com.example.aiagent.customer.approval.service.BusinessActionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 阶段 5.6 客服 Agent 的「动作请求工具集合」。
 *
 * <p>这个类把退款、发券、开票、创建售后单等有副作用动作封装成 Spring AI {@code @Tool}，
 * 但和 {@link CustomerAgentTools}（只读工具）有本质区别：
 * 这里的工具方法名都以 {@code propose} 开头，含义是「提议执行」而不是「立即执行」。</p>
 *
 * <p>核心安全契约（这是阶段 5.6 的灵魂）：
 * <ul>
 *   <li>工具方法只调用 {@link BusinessActionService#createPendingAction}，生成 cs_business_action + cs_pending_action，绝不直接调用 {@code RetailAfterSalesService} 等业务 Service。</li>
 *   <li>tenantId/customerId/conversationId 由 {@link CustomerAgentToolContext} 注入，模型无法伪造。</li>
 *   <li>orderNo 必须在 {@code allowedOrderNos} 白名单内，防止模型幻觉订单号去申请退款。</li>
 *   <li>工具返回给模型的 JSON 明确说明「动作已生成待确认，需要用户确认/主管审批后才执行」，让模型不会假装已经执行。</li>
 * </ul>
 * </p>
 *
 * <p>为什么把动作工具和只读工具分两个类：
 * <ol>
 *   <li>职责清晰：只读工具失败可以重试，动作工具失败必须落审计；两套错误处理逻辑分开更清楚。</li>
 *   <li>风险隔离：未来如果要做更细粒度的工具权限（例如某些租户只允许 AI 查询、不允许 AI 提议动作），按类拆分更容易加门禁。</li>
 *   <li>对应阶段 5.5/5.6 的对照学习：5.5 的 {@code CustomerAgentTools} 是「自主查询」，5.6 的本类是「自主提议」，对比阅读能看清 Human-in-the-loop 的演进。</li>
 * </ol>
 * </p>
 *
 * <p>本类持有 {@link CsBusinessActionMapper}/{@link CsPendingActionMapper} 的原因：
 * 工具执行后需要立即把刚创建的 business_action + pending_action 转成 {@link PendingActionSummary}，
 * 放进 {@link #ACTION_RESULTS_HOLDER} 给 Service 收集到响应里。这两个 Mapper 只做读，不写。</p>
 */
@Component
public class CustomerAgentActionTools {

    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("^RO-\\d{6}$", Pattern.CASE_INSENSITIVE);

    /**
     * 本轮「动作请求」工具执行摘要收集器。
     *
     * <p>和 {@link CustomerAgentTools#TOOL_RESULTS_HOLDER} 平行但独立。
     * 两个 ThreadLocal 不共享是因为：只读工具的摘要和动作工具的摘要在响应里要分开展示，
     * 动作摘要还要单独出现在响应的 pendingActions 字段里供前端高亮。</p>
     */
    private static final ThreadLocal<List<PendingActionSummary>> ACTION_RESULTS_HOLDER =
            ThreadLocal.withInitial(ArrayList::new);

    private final BusinessActionService businessActionService;
    private final CsBusinessActionMapper businessActionMapper;
    private final CsPendingActionMapper pendingActionMapper;
    private final ObjectMapper objectMapper;

    public CustomerAgentActionTools(BusinessActionService businessActionService,
                                    CsBusinessActionMapper businessActionMapper,
                                    CsPendingActionMapper pendingActionMapper,
                                    ObjectMapper objectMapper) {
        this.businessActionService = businessActionService;
        this.businessActionMapper = businessActionMapper;
        this.pendingActionMapper = pendingActionMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 清空本轮动作请求摘要。
     *
     * <p>调用时机：{@code CustomerAgentActionChatService} 调 ChatClient 前。
     * 副作用：清空当前线程的动作摘要列表。</p>
     */
    public void clearActionResults() {
        ACTION_RESULTS_HOLDER.get().clear();
    }

    /**
     * 读取本轮动作请求摘要快照。
     *
     * <p>调用时机：ChatClient 返回最终回答后。
     * 返回值是本轮生成的 pending_action 列表副本。</p>
     */
    public List<PendingActionSummary> snapshotActionResults() {
        return List.copyOf(ACTION_RESULTS_HOLDER.get());
    }

    /**
     * 释放当前线程动作摘要容器。
     *
     * <p>调用时机：Service 已经把 snapshot 写入响应后。
     * 副作用：释放 ThreadLocal，避免 Tomcat 线程池长期持有上一轮 List。</p>
     */
    public void removeActionResults() {
        ACTION_RESULTS_HOLDER.remove();
    }

    /**
     * 提议创建售后单（含退款）。
     *
     * <p>模型在用户明确表达「我要退货」「我要退款」「能不能换货」且有可用订单号时应调用本工具。
     * 本工具不会真的创建售后单，只会生成一个 CREATE_AFTER_SALES 类型的待确认动作。</p>
     *
     * <p>安全契约：
     * orderNo 必须在 {@code allowedOrderNos} 白名单内；
     * 工具层校验失败时返回拒绝 JSON（不抛异常），让模型基于拒绝结果追问订单号或解释原因。</p>
     *
     * @param orderNo 订单号，必须来自上下文 allowedOrderNos。
     * @param caseType 售后类型：RETURN_REFUND、REFUND_ONLY、EXCHANGE。
     * @param reasonCode 售后原因编码，例如 QUALITY_ISSUE、UNWANTED、LOGISTICS_DAMAGE。
     * @param reasonText 用户原文或归纳后的售后原因描述。
     * @param requestedAmount 申请金额；不传时由业务 Service 按订单可退上限兜底。
     * @return JSON 字符串，含 pendingActionId、actionNo、riskLevel、requiresHumanApproval、confirmToken、nextStep。
     */
    @Tool(name = "proposeCreateAfterSales",
            description = "提议创建售后单（退货退款/仅退款/换货）。该工具只生成待确认动作，不会真的创建售后单或退款。" +
                    "调用后必须告知用户动作编号和确认方式，用户确认或主管审批通过后才会真正执行。")
    public String proposeCreateAfterSales(
            @ToolParam(description = "订单号，例如 RO-000010。必须来自上下文 allowedOrderNos。")
            String orderNo,
            @ToolParam(description = "售后类型：RETURN_REFUND（退货退款）、REFUND_ONLY（仅退款）、EXCHANGE（换货）。")
            String caseType,
            @ToolParam(description = "售后原因编码，例如 QUALITY_ISSUE、UNWANTED、LOGISTICS_DAMAGE。")
            String reasonCode,
            @ToolParam(description = "售后原因描述，用户原文或客服归纳后的中文说明。")
            String reasonText,
            @ToolParam(required = false, description = "申请金额；不传时按订单可退上限兜底。")
            Double requestedAmount
    ) {
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();

        // 第 1 步：校验订单号白名单。
        // 这里复用和只读工具一致的白名单逻辑，防止模型幻觉订单号去申请退款。
        OrderNoCheck check = checkOrderNo(orderNo, context);
        if (!check.allowed()) {
            return check.payload();
        }

        // 第 2 步：校验模型入参必填字段。
        // 校验放在工具层而不是 Service，是因为工具层能返回结构化拒绝 JSON，模型可以基于 JSON 追问或换路径。
        if (!StringUtils.hasText(caseType)) {
            return denialJson("MISSING_CASE_TYPE", "caseType 不能为空，售后类型必须是 RETURN_REFUND/REFUND_ONLY/EXCHANGE 之一");
        }
        if (!StringUtils.hasText(reasonCode)) {
            return denialJson("MISSING_REASON_CODE", "reasonCode 不能为空，请提供售后原因编码");
        }
        if (!StringUtils.hasText(reasonText)) {
            return denialJson("MISSING_REASON_TEXT", "reasonText 不能为空，请提供售后原因描述");
        }

        // 第 3 步：构造动作请求快照。
        // customerId 由上下文注入，避免模型伪造客户身份去给他人的订单申请退款。
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", check.orderNo());
        payload.put("caseType", caseType.trim().toUpperCase(Locale.ROOT));
        payload.put("reasonCode", reasonCode.trim().toUpperCase(Locale.ROOT));
        payload.put("reasonText", reasonText.trim());
        payload.put("customerId", context.customerId());
        if (requestedAmount != null) {
            payload.put("requestedAmount", requestedAmount);
        }
        // 风险覆盖：如果上下文标记了高风险（例如投诉场景），写入 payload 让 Service 直接采用。
        if (StringUtils.hasText(context.riskLevel())) {
            payload.put("riskLevel", context.riskLevel());
        }
        // 阶段 5.7：写入 agentRunId，让 BusinessActionService 创建动作时把它写入 cs_business_action.agent_run_id，
        // 这样审批通过后 BusinessActionExecutor 能回调 AgentGraphService 恢复图执行。
        // 非 AgentGraph 场景（5.6 /chat-with-actions）下为 null，不影响 5.6 行为。
        if (context.agentRunId() != null) {
            payload.put("_agentRunId", context.agentRunId());
        }

        // 第 4 步：调用 BusinessActionService 创建待审批动作。
        // 注意这里绝对不会调用 RetailAfterSalesService.createAfterSales —— 那是审批通过后才做的事。
        CreateActionResult result = businessActionService.createPendingAction(new CreateActionCommand(
                context.tenantId(),
                context.customerId(),
                context.conversationId(),
                BusinessActionService.ACTION_CREATE_AFTER_SALES,
                payload,
                "为订单 " + check.orderNo() + " 申请 " + caseType + " 售后：" + reasonText
        ));

        // 第 5 步：把生成的动作摘要收集到本轮响应。
        recordActionSummary(result, "为订单 " + check.orderNo() + " 申请 " + caseType);

        // 第 6 步：返回给模型的 JSON。
        return toJson(toModelPayload(result, "已生成待确认售后申请，请告知用户动作编号并等待确认"));
    }

    /**
     * 提议发放优惠券补偿。
     *
     * <p>模型在物流延迟、售后体验差、客服安抚等场景应调用本工具。
     * 本工具不会真的发券，只会生成一个 ISSUE_COUPON 类型的待确认动作。</p>
     *
     * @param reasonCode 补偿原因编码，例如 LOGISTICS_DELAY、SERVICE_COMPLAINT。
     * @param couponAmount 券面额；不传时由业务 Service 按默认 20 元兜底。
     * @return JSON 字符串，含 pendingActionId、actionNo、riskLevel、confirmToken、nextStep。
     */
    @Tool(name = "proposeIssueCoupon",
            description = "提议发放优惠券补偿。该工具只生成待确认动作，不会真的发券。" +
                    "调用后必须告知用户动作编号和确认方式，用户确认或主管审批通过后才会真正发券。")
    public String proposeIssueCoupon(
            @ToolParam(description = "补偿原因编码，例如 LOGISTICS_DELAY、SERVICE_COMPLAINT。")
            String reasonCode,
            @ToolParam(required = false, description = "券面额；不传时按默认 20 元兜底。")
            Double couponAmount
    ) {
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();

        if (!StringUtils.hasText(reasonCode)) {
            return denialJson("MISSING_REASON_CODE", "reasonCode 不能为空，请提供补偿原因编码");
        }

        // 发券不需要订单号，但 customerId 必须来自上下文，避免模型给错误客户发券。
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", context.customerId());
        payload.put("reasonCode", reasonCode.trim().toUpperCase(Locale.ROOT));
        if (couponAmount != null) {
            payload.put("couponAmount", couponAmount);
        }
        if (StringUtils.hasText(context.riskLevel())) {
            payload.put("riskLevel", context.riskLevel());
        }

        CreateActionResult result = businessActionService.createPendingAction(new CreateActionCommand(
                context.tenantId(),
                context.customerId(),
                context.conversationId(),
                BusinessActionService.ACTION_ISSUE_COUPON,
                payload,
                "为 customerId=" + context.customerId() + " 提议发放优惠券补偿：" + reasonCode
        ));

        recordActionSummary(result, "为客户提议发放优惠券补偿");
        return toJson(toModelPayload(result, "已生成待确认优惠券发放动作，请告知用户动作编号并等待确认"));
    }

    /**
     * 提议创建发票补开申请。
     *
     * <p>模型在用户要求补开发票且有可用订单号时应调用本工具。
     * 本工具不会真的开票，只会生成一个 CREATE_INVOICE 类型的待确认动作。</p>
     *
     * @param orderNo 订单号，必须来自上下文 allowedOrderNos。
     * @param invoiceType 发票类型，例如 NORMAL（普票）、SPECIAL（专票）、ELECTRONIC（电子发票）。
     * @param titleMasked 发票抬头（脱敏值）。
     * @param taxNoMasked 税号（脱敏值），可空。
     * @return JSON 字符串，含 pendingActionId、actionNo、riskLevel、confirmToken、nextStep。
     */
    @Tool(name = "proposeCreateInvoice",
            description = "提议创建发票补开申请。该工具只生成待确认动作，不会真的开票。" +
                    "调用后必须告知用户动作编号和确认方式，用户确认或主管审批通过后才会真正提交开票申请。")
    public String proposeCreateInvoice(
            @ToolParam(description = "订单号，例如 RO-000010。必须来自上下文 allowedOrderNos。")
            String orderNo,
            @ToolParam(description = "发票类型，例如 NORMAL（普票）、SPECIAL（专票）、ELECTRONIC（电子发票）。")
            String invoiceType,
            @ToolParam(description = "发票抬头（脱敏值），不保存完整敏感抬头。")
            String titleMasked,
            @ToolParam(required = false, description = "税号（脱敏值），可空。")
            String taxNoMasked
    ) {
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();

        OrderNoCheck check = checkOrderNo(orderNo, context);
        if (!check.allowed()) {
            return check.payload();
        }
        if (!StringUtils.hasText(invoiceType)) {
            return denialJson("MISSING_INVOICE_TYPE", "invoiceType 不能为空，请提供发票类型");
        }
        if (!StringUtils.hasText(titleMasked)) {
            return denialJson("MISSING_TITLE_MASKED", "titleMasked 不能为空，请提供发票抬头（脱敏值）");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", check.orderNo());
        payload.put("invoiceType", invoiceType.trim().toUpperCase(Locale.ROOT));
        payload.put("titleMasked", titleMasked.trim());
        if (StringUtils.hasText(taxNoMasked)) {
            payload.put("taxNoMasked", taxNoMasked.trim());
        }
        payload.put("customerId", context.customerId());
        if (StringUtils.hasText(context.riskLevel())) {
            payload.put("riskLevel", context.riskLevel());
        }

        CreateActionResult result = businessActionService.createPendingAction(new CreateActionCommand(
                context.tenantId(),
                context.customerId(),
                context.conversationId(),
                BusinessActionService.ACTION_CREATE_INVOICE,
                payload,
                "为订单 " + check.orderNo() + " 提议补开发票：" + titleMasked
        ));

        recordActionSummary(result, "为订单 " + check.orderNo() + " 提议补开发票");
        return toJson(toModelPayload(result, "已生成待确认发票补开申请，请告知用户动作编号并等待确认"));
    }

    // ============================================================
    // 内部工具方法
    // ============================================================

    /**
     * 把 {@link CreateActionResult} 转成喂回模型的 JSON payload。
     *
     * <p>关键：明确写 success=true，让模型知道动作已成功「提议」（虽然没执行）；
     * 同时强调 nextStep，引导模型向用户解释确认流程，而不是声称已退款/已发券。</p>
     */
    private Map<String, Object> toModelPayload(CreateActionResult result, String defaultNextStep) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("success", true);
        payload.put("message", "动作已生成待确认记录，尚未执行");
        payload.put("pendingActionId", result.pendingActionId());
        payload.put("businessActionId", result.businessActionId());
        payload.put("actionNo", result.actionNo());
        payload.put("actionType", result.actionType());
        payload.put("riskLevel", result.riskLevel());
        payload.put("requiresHumanApproval", result.requiresHumanApproval());
        payload.put("canAutoConfirm", result.canAutoConfirm());
        payload.put("confirmToken", result.confirmToken());
        payload.put("expiresAt", result.expiresAt());
        // 给模型一个明确的回复指引，避免模型在最终回复里说成「已经退款」。
        payload.put("replyHint", result.requiresHumanApproval()
                ? "请告知用户：该动作需要人工审批，主管审批通过后才会执行。"
                : "请告知用户动作编号 " + result.actionNo() + "，并说明用户确认后才会执行。");
        payload.put("nextStep", StringUtils.hasText(result.nextStep()) ? result.nextStep() : defaultNextStep);
        return payload;
    }

    /**
     * 把刚创建的动作转成 {@link PendingActionSummary} 收集到本轮响应。
     *
     * <p>调用时机：每个 propose 工具成功创建 pending_action 后。
     * 通过 businessActionId + pendingActionId 反查实体，把完整状态字段填进 summary。</p>
     */
    private void recordActionSummary(CreateActionResult result, String summaryPrefix) {
        CsBusinessActionEntity action = businessActionMapper.selectById(result.businessActionId());
        CsPendingActionEntity pending = pendingActionMapper.selectById(result.pendingActionId());
        if (action == null || pending == null) {
            return;
        }
        PendingActionSummary summary = businessActionService.toSummary(pending, action, summaryPrefix);
        ACTION_RESULTS_HOLDER.get().add(summary);
    }

    /**
     * 校验订单号是否在白名单内。
     *
     * <p>这段逻辑和 {@link CustomerAgentTools#checkOrderNo} 一致；
     * 这里复制而不是抽公共方法，是为了不改动阶段 5.5 已验收的类结构（双轨并存，只增不删原则）。
     * 校验规则完全相同：格式 RO-\d{6} 且必须在 context.allowedOrderNos 内。</p>
     */
    private OrderNoCheck checkOrderNo(String orderNo, CustomerAgentToolContext.Context context) {
        if (!StringUtils.hasText(orderNo)) {
            return new OrderNoCheck(false, null,
                    denialJson("MISSING_ORDER_NO", "当前用户没有提供订单号，售后/开票动作不能执行"));
        }
        String normalized = orderNo.trim().toUpperCase(Locale.ROOT);
        if (normalized.length() > 32) {
            return new OrderNoCheck(false, null,
                    denialJson("ORDER_NO_TOO_LONG", "orderNo 长度不能超过 32"));
        }
        if (!ORDER_NO_PATTERN.matcher(normalized).matches()) {
            return new OrderNoCheck(false, null,
                    denialJson("INVALID_ORDER_NO_FORMAT", "orderNo 格式必须类似 RO-000010"));
        }
        List<String> allowedOrderNos = context.allowedOrderNos() == null ? List.of() : context.allowedOrderNos();
        if (allowedOrderNos.isEmpty()) {
            return new OrderNoCheck(false, null,
                    denialJson("ORDER_NO_NOT_PROVIDED_BY_USER",
                            "当前请求没有显式提供订单号，禁止模型猜测订单号后申请售后或开票"));
        }
        if (!allowedOrderNos.contains(normalized)) {
            return new OrderNoCheck(false, null,
                    denialJson("ORDER_NO_NOT_IN_REQUEST",
                            "订单号 " + normalized + " 不在当前请求授权范围内，禁止申请售后或开票"));
        }
        return new OrderNoCheck(true, normalized, null);
    }

    /**
     * 构造工具拒绝 JSON 字符串。
     *
     * <p>返回 {@code String}（已 JSON 序列化），这样调用点可以直接 {@code return denialJson(...)}，
     * 和工具方法的 String 返回类型一致，避免在每个 return 处再包一层 toJson。</p>
     */
    private String denialJson(String code, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("success", false);
        payload.put("code", code);
        payload.put("message", message);
        payload.put("nextAction", "请用户提供当前要操作的订单号，不能由模型自行猜测订单号");
        return toJson(payload);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("客服 Agent 动作工具结果 JSON 序列化失败", exception);
        }
    }

    /**
     * 订单号授权校验结果。
     *
     * @param allowed 是否允许继续。
     * @param orderNo 通过授权后的标准化订单号；未通过时为空。
     * @param payload 失败时返回给模型的拒绝 JSON 字符串（已序列化）；成功时为 null。
     */
    private record OrderNoCheck(boolean allowed, String orderNo, String payload) {
    }

    /**
     * 暴露 {@link CustomerAgentChatResponse.ToolResult} 适配，供 Service 把动作摘要和只读工具结果合并展示。
     *
     * <p>阶段 5.6 的响应 DTO 复用 5.5 的 {@code CustomerAgentToolCallingResponse}，
     * 因此动作摘要也要能转成 ToolResult 形式追加到 toolResults 里，方便前端统一展示工具调用链。</p>
     */
    public List<CustomerAgentChatResponse.ToolResult> snapshotAsToolResults() {
        List<CustomerAgentChatResponse.ToolResult> results = new ArrayList<>();
        for (PendingActionSummary summary : ACTION_RESULTS_HOLDER.get()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("pendingActionId", summary.pendingActionId());
            payload.put("businessActionId", summary.businessActionId());
            payload.put("actionNo", summary.actionNo());
            payload.put("actionType", summary.actionType());
            payload.put("riskLevel", summary.riskLevel());
            payload.put("requiresHumanApproval", summary.requiresHumanApproval());
            payload.put("approvalStatus", summary.approvalStatus());
            results.add(new CustomerAgentChatResponse.ToolResult(
                    "propose:" + summary.actionType(),
                    summary.actionStatus(),
                    summary.summary(),
                    Map.of("payload", payload, "stage", "stage-5.6-action-propose")
            ));
        }
        return results;
    }

    /** 保留一个不直接使用但便于将来扩展的当前时间辅助方法。 */
    @SuppressWarnings("unused")
    private LocalDateTime now() {
        return LocalDateTime.now();
    }
}
