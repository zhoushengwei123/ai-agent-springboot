package com.example.aiagent.customer.agent.tool;

import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.rag.CustomerKnowledgeRagService;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;
import com.example.aiagent.customer.retail.dto.RetailLogisticsResponse;
import com.example.aiagent.customer.retail.dto.RetailOrderDetailResponse;
import com.example.aiagent.customer.retail.dto.ReturnEligibilityResponse;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import com.example.aiagent.customer.ticket.dto.TicketRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketRouteResponse;
import com.example.aiagent.customer.ticket.service.TicketRoutingService;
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
 * 阶段 5.5 客服 Agent 产品化工具集合。
 *
 * <p>这个类把阶段 3 RAG、阶段 4 电商售后、阶段 5 工单分流封装成 Spring AI {@code @Tool}。
 * ChatClient 调用时会把这些工具的 schema 发给模型，模型可以自主决定是否调用工具以及调用顺序，
 * ToolCallingAdvisor 负责执行工具并把结果喂回模型。</p>
 *
 * <p>职责边界：
 * 本类只提供低风险、可自动执行的工具：知识库查询、订单详情、物流、退款资格、工单分流。
 * 本类不提供直接退款、发券、开票、取消预约等有副作用工具；这些动作必须进入阶段 5.6 pending_action。</p>
 *
 * <p>安全边界：
 * 工具方法不接收 tenantId/customerId/conversationId。
 * 这些值全部来自 {@link CustomerAgentToolContext}，由后端在调用 ChatClient 前写入，防止模型伪造租户。</p>
 */
@Component
public class CustomerAgentTools {

    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("^RO-\\d{6}$", Pattern.CASE_INSENSITIVE);
    /**
     * 本轮工具执行摘要收集器。
     *
     * <p>CustomerAgentTools 是 Spring 单例 Bean，不能用普通成员变量 List 保存请求级状态。
     * 否则两个用户并发调用 agent/chat-tool-calling 时，A 用户的工具结果可能被 B 用户看到。
     * ThreadLocal 让同一个 HTTP 工作线程内的 @Tool 方法共享本轮工具结果，同时不同线程彼此隔离。</p>
     */
    private static final ThreadLocal<List<CustomerAgentChatResponse.ToolResult>> TOOL_RESULTS_HOLDER =
            ThreadLocal.withInitial(ArrayList::new);

    private final CustomerKnowledgeRagService ragService;
    private final RetailAfterSalesService retailAfterSalesService;
    private final TicketRoutingService ticketRoutingService;
    private final ObjectMapper objectMapper;

    public CustomerAgentTools(CustomerKnowledgeRagService ragService,
                              RetailAfterSalesService retailAfterSalesService,
                              TicketRoutingService ticketRoutingService,
                              ObjectMapper objectMapper) {
        this.ragService = ragService;
        this.retailAfterSalesService = retailAfterSalesService;
        this.ticketRoutingService = ticketRoutingService;
        this.objectMapper = objectMapper;
    }

    /**
     * 清理当前请求工具执行结果。
     *
     * <p>调用时机：CustomerAgentToolCallingService 调 ChatClient 前。
     * 副作用：清空当前线程的本轮工具摘要。
     * 这里不能使用普通成员变量 List，因为 Spring Bean 默认是单例，并发请求会共享同一个对象；
     * 使用 ThreadLocal 后，每个 HTTP 请求线程只看到自己的工具调用结果。</p>
     */
    public void clearToolResults() {
        TOOL_RESULTS_HOLDER.get().clear();
    }

    /**
     * 读取当前请求工具执行结果。
     *
     * <p>调用时机：ChatClient 返回最终回答后。
     * 返回值是本轮工具调用摘要副本，避免外部修改内部列表。</p>
     */
    public List<CustomerAgentChatResponse.ToolResult> snapshotToolResults() {
        return List.copyOf(TOOL_RESULTS_HOLDER.get());
    }

    /**
     * 移除当前线程工具执行结果容器。
     *
     * <p>调用时机：Service 已经把 snapshot 写入响应或消息 metadata 后。
     * 副作用：释放 ThreadLocal，避免 Tomcat 线程池长期持有上一轮 List。</p>
     */
    public void removeToolResults() {
        TOOL_RESULTS_HOLDER.remove();
    }

    /**
     * 查询客服知识库。
     *
     * <p>模型在遇到政策、售后规则、材料要求、物流异常处理规则等问题时应调用本工具。
     * 本工具复用阶段 3 的混合检索、RRF、rerank、grounded answer 和 citation 能力。</p>
     *
     * @param question 用户要查询的政策问题，不能为空。
     * @return JSON 字符串，包含 answer、hitStatus、queryId、citations。
     */
    @Tool(name = "searchCustomerKnowledge",
            description = "查询客服知识库并返回带引用的政策答案。适合售后政策、质量问题退货、物流异常、发票、优惠券、材料要求等问题。")
    public String searchCustomerKnowledge(
            @ToolParam(description = "用户要查询的政策问题，例如：签收超过七天但商品有质量问题还能退吗？")
            String question) {
        LocalDateTime startedAt = LocalDateTime.now();
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        String normalizedQuestion = requireText(question, "question", 500);

        CustomerRagChatResponse response = ragService.chat(new CustomerRagChatRequest(
                context.tenantId(),
                context.knowledgeSpaceId(),
                null,
                normalizedQuestion,
                context.topK(),
                context.minSimilarity(),
                List.of("policy_clause")
        ));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", response.answer());
        payload.put("hitStatus", response.hitStatus());
        payload.put("queryId", response.queryId());
        payload.put("citationCount", response.citations().size());
        payload.put("citations", response.citations());
        recordToolResult("searchCustomerKnowledge", "SUCCESS",
                "RAG hitStatus=" + response.hitStatus() + "，citations=" + response.citations().size(),
                payload,
                startedAt);
        return toJson(payload);
    }

    /**
     * 查询订单详情。
     *
     * <p>模型在用户提供订单号并询问订单状态、支付状态、履约状态、商品明细时应调用本工具。
     * 本工具是只读工具，不会修改订单或售后状态。</p>
     *
     * @param orderNo 订单号，例如 RO-000001。
     * @return JSON 字符串，包含订单详情。
     */
    @Tool(name = "getRetailOrderDetail",
            description = "根据订单号查询电商订单详情、支付状态、履约状态、商品明细和物流摘要。只读工具。")
    public String getRetailOrderDetail(
            @ToolParam(description = "订单号，例如 RO-000001。")
            String orderNo) {
        LocalDateTime startedAt = LocalDateTime.now();
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        OrderNoCheck orderNoCheck = checkOrderNo(orderNo);
        if (!orderNoCheck.allowed()) {
            recordToolResult("getRetailOrderDetail", "SKIPPED",
                    orderNoCheck.message(),
                    orderNoCheck.payload(),
                    startedAt);
            return toJson(orderNoCheck.payload());
        }

        RetailOrderDetailResponse response = retailAfterSalesService.getOrderDetail(context.tenantId(), orderNoCheck.orderNo());
        recordToolResult("getRetailOrderDetail", "SUCCESS",
                "已查询订单 " + orderNoCheck.orderNo(),
                response,
                startedAt);
        return toJson(response);
    }

    /**
     * 查询订单物流。
     *
     * <p>模型在用户询问“订单到哪里了”“物流是否异常”“快递三天没更新”等问题时应调用本工具。
     * 本工具是只读工具，不修改任何业务状态。</p>
     *
     * @param orderNo 订单号，例如 RO-000001。
     * @return JSON 字符串，包含物流记录列表。
     */
    @Tool(name = "getRetailLogistics",
            description = "根据订单号查询物流轨迹、承运商、运单号、最新物流节点和延迟信息。只读工具。")
    public String getRetailLogistics(
            @ToolParam(description = "订单号，例如 RO-000001。")
            String orderNo) {
        LocalDateTime startedAt = LocalDateTime.now();
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        OrderNoCheck orderNoCheck = checkOrderNo(orderNo);
        if (!orderNoCheck.allowed()) {
            recordToolResult("getRetailLogistics", "SKIPPED",
                    orderNoCheck.message(),
                    orderNoCheck.payload(),
                    startedAt);
            return toJson(orderNoCheck.payload());
        }

        List<RetailLogisticsResponse> response = retailAfterSalesService.getLogistics(context.tenantId(), orderNoCheck.orderNo());
        recordToolResult("getRetailLogistics", "SUCCESS",
                "查询到 " + response.size() + " 条物流记录",
                response,
                startedAt);
        return toJson(response);
    }

    /**
     * 判断订单退货/退款资格。
     *
     * <p>模型在用户提供订单号并询问“能不能退”“还能不能退款”“是否满足售后条件”时应调用本工具。
     * 本工具只做资格判断，不创建售后单，不退款。</p>
     *
     * @param orderNo 订单号，例如 RO-000010。
     * @return JSON 字符串，包含 eligible、reasons、maxRefundAmount、totalRefundableQty。
     */
    @Tool(name = "evaluateReturnEligibility",
            description = "根据订单号判断是否满足退货/退款申请条件。只读工具，不会创建售后单或执行退款。")
    public String evaluateReturnEligibility(
            @ToolParam(description = "订单号，例如 RO-000010。")
            String orderNo) {
        LocalDateTime startedAt = LocalDateTime.now();
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        OrderNoCheck orderNoCheck = checkOrderNo(orderNo);
        if (!orderNoCheck.allowed()) {
            recordToolResult("evaluateReturnEligibility", "SKIPPED",
                    orderNoCheck.message(),
                    orderNoCheck.payload(),
                    startedAt);
            return toJson(orderNoCheck.payload());
        }

        ReturnEligibilityResponse response = retailAfterSalesService.evaluateReturnEligibility(context.tenantId(), orderNoCheck.orderNo());
        recordToolResult("evaluateReturnEligibility", "SUCCESS",
                response.eligible() ? "订单满足售后申请条件" : "订单不满足售后申请条件",
                response,
                startedAt);
        return toJson(response);
    }

    /**
     * 自动分流工单。
     *
     * <p>模型在判断问题需要人工接管、投诉升级、资料不足或无法自动处理时应调用本工具。
     * 本工具不会新建工单，只会对已有工单执行阶段 5 自动分流；阶段 5.5 的 Service 会先保证工单存在。</p>
     *
     * @param ticketId 已存在的工单 ID。
     * @param forceReroute 是否强制重分流。
     * @return JSON 字符串，包含分流结果、队列、客服和 SLA。
     */
    @Tool(name = "routeCustomerTicket",
            description = "把已有客服工单自动分流到合适队列和客服，并生成 SLA、事件流、分配历史。适合需要人工接管的场景。")
    public String routeCustomerTicket(
            @ToolParam(description = "要分流的工单 ID。")
            Long ticketId,
            @ToolParam(required = false, description = "是否强制重新分流已分配工单，默认 false。")
            Boolean forceReroute) {
        LocalDateTime startedAt = LocalDateTime.now();
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        if (ticketId == null || ticketId <= 0) {
            throw new IllegalArgumentException("ticketId 必须是正整数");
        }

        TicketRouteResponse response = ticketRoutingService.routeTicket(new TicketRouteRequest(
                context.tenantId(),
                ticketId,
                Boolean.TRUE.equals(forceReroute),
                null
        ));
        recordToolResult("routeCustomerTicket", response.routingStatus(),
                "工单分流结果：" + response.routingStatus() + "，queue=" + response.queueCode(),
                response,
                startedAt);
        return toJson(response);
    }

    private void recordToolResult(String toolName,
                                  String status,
                                  String summary,
                                  Object payload,
                                  LocalDateTime startedAt) {
        // 第 1 步：把原始工具返回值包一层 payload。
        // 原因是接口响应不只要看到业务结果，还要看到工具开始/结束时间，方便定位慢工具。
        Map<String, Object> enrichedPayload = new LinkedHashMap<>();
        enrichedPayload.put("payload", payload);
        enrichedPayload.put("startedAt", startedAt.toString());
        enrichedPayload.put("finishedAt", LocalDateTime.now().toString());

        // 第 2 步：写入当前线程的工具结果列表。
        // 这里不落库，是因为阶段 5.5 先让接口能展示工具链路；后续可升级为独立 tool_call_log 表。
        TOOL_RESULTS_HOLDER.get().add(new CustomerAgentChatResponse.ToolResult(toolName, status, summary, enrichedPayload));
    }

    /**
     * 校验订单类工具是否允许使用模型传入的订单号。
     *
     * <p>调用时机：订单详情、物流、退款资格三个工具真正查库前。
     * orderNo 是模型生成的工具参数，因此它不能天然可信。
     * 返回值表示是否通过校验；如果不通过，工具方法会返回拒绝 JSON 并记录 SKIPPED，而不是继续查库。</p>
     *
     * <p>关键副作用：无直接数据库副作用；它只读取 {@link CustomerAgentToolContext} 中的 allowedOrderNos。
     * 设计原因是：订单号格式正确不代表用户授权，模型可能在没有订单号时幻觉出 RO-000001。</p>
     */
    private OrderNoCheck checkOrderNo(String orderNo) {
        // 第 1 步：读取后端写入的工具安全上下文。
        // allowedOrderNos 是 CustomerAgentToolCallingService 从 request.orderNo 和 messageText 抽取的白名单。
        CustomerAgentToolContext.Context context = CustomerAgentToolContext.require();
        String normalized;

        // 第 2 步：先拦截空订单号。
        // 不能让空值进入业务 Service，否则错误信息会变成底层数据库/业务异常，不利于模型生成可理解的追问。
        if (!StringUtils.hasText(orderNo)) {
            return deniedOrderNo("MISSING_ORDER_NO", "当前用户没有提供订单号，订单类工具不能执行");
        }

        // 第 3 步：标准化订单号。
        // 统一转大写是为了让 ro-000001 和 RO-000001 在授权白名单中按同一种形式比较。
        normalized = orderNo.trim().toUpperCase(Locale.ROOT);
        if (normalized.length() > 32) {
            return deniedOrderNo("ORDER_NO_TOO_LONG", "orderNo 长度不能超过 32");
        }

        // 第 4 步：校验订单号格式。
        // 格式校验只解决“像不像订单号”，不能解决“用户有没有授权查询这个订单号”。
        if (!ORDER_NO_PATTERN.matcher(normalized).matches()) {
            return deniedOrderNo("INVALID_ORDER_NO_FORMAT", "orderNo 格式必须类似 RO-000001");
        }

        // 第 5 步：读取当前请求授权订单号列表。
        // 为空表示用户本轮没有提供订单号，此时模型不能自己猜一个订单号去查私域数据。
        List<String> allowedOrderNos = context.allowedOrderNos() == null ? List.of() : context.allowedOrderNos();
        if (allowedOrderNos.isEmpty()) {
            return deniedOrderNo("ORDER_NO_NOT_PROVIDED_BY_USER",
                    "当前请求没有显式提供订单号，禁止模型猜测订单号后查询订单私域数据");
        }

        // 第 6 步：做白名单匹配。
        // 即使模型传入了合法格式的订单号，只要不是本轮请求显式出现过的订单号，也必须拒绝。
        if (!allowedOrderNos.contains(normalized)) {
            return deniedOrderNo("ORDER_NO_NOT_IN_REQUEST",
                    "订单号 " + normalized + " 不在当前请求授权范围内，禁止查询");
        }

        // 第 7 步：返回通过校验的订单号。
        // 后续工具方法只能使用这里返回的 normalized 值调用业务 Service，避免绕过白名单校验。
        return new OrderNoCheck(true, normalized, "订单号已通过当前请求授权校验", Map.of(
                "success", true,
                "orderNo", normalized
        ));
    }

    /**
     * 构造订单号授权失败结果。
     *
     * <p>调用时机：{@link #checkOrderNo(String)} 的任一校验失败分支。
     * code 是机器可读错误码；message 是给模型和前端看的中文原因。
     * 返回值会被工具方法序列化成 JSON，并作为 tool result 喂回模型。</p>
     *
     * <p>为什么不直接抛异常：工具参数拒绝属于可恢复业务分支，模型应该基于拒绝结果追问订单号；
     * 如果抛异常导致整个 HTTP 500，用户体验和排查成本都更差。</p>
     */
    private OrderNoCheck deniedOrderNo(String code, String message) {
        // 第 1 步：用统一字段表达失败。
        // success=false 方便前端或后续 AgentGraph 判断这是工具拒绝，而不是正常业务数据。
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("success", false);
        payload.put("code", code);
        payload.put("message", message);

        // 第 2 步：给模型一个明确下一步。
        // 这样最终回答更容易变成“请提供订单号”，而不是继续编造物流状态。
        payload.put("nextAction", "请用户提供当前要查询的订单号，不能由模型自行猜测订单号");
        return new OrderNoCheck(false, null, message, payload);
    }

    private String requireText(String value, String fieldName, int maxLength) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " 长度不能超过 " + maxLength);
        }
        return normalized;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("客服 Agent 工具结果 JSON 序列化失败", exception);
        }
    }

    /**
     * 订单号授权校验结果。
     *
     * @param allowed 是否允许继续调用订单/物流/退款资格业务 Service。
     * @param orderNo 通过授权后的标准化订单号；未通过时为空。
     * @param message 给 toolResults.summary 和模型读取的校验说明。
     * @param payload 返回给模型的结构化 JSON 内容，成功和失败都会带上可读字段。
     */
    private record OrderNoCheck(
            boolean allowed,
            String orderNo,
            String message,
            Map<String, Object> payload
    ) {
    }
}
