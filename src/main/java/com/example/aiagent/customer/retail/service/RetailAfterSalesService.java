package com.example.aiagent.customer.retail.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.entity.CsCustomerEntity;
import com.example.aiagent.customer.mapper.CsCustomerMapper;
import com.example.aiagent.customer.retail.dto.AfterSalesCaseResponse;
import com.example.aiagent.customer.retail.dto.CouponCompensationRequest;
import com.example.aiagent.customer.retail.dto.CouponCompensationResponse;
import com.example.aiagent.customer.retail.dto.CreateAfterSalesRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestCreateRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestResponse;
import com.example.aiagent.customer.retail.dto.RetailLogisticsResponse;
import com.example.aiagent.customer.retail.dto.RetailOrderDetailResponse;
import com.example.aiagent.customer.retail.dto.RetailOrderItemResponse;
import com.example.aiagent.customer.retail.dto.ReturnEligibilityResponse;
import com.example.aiagent.customer.retail.entity.CsRetailAfterSalesCaseEntity;
import com.example.aiagent.customer.retail.entity.CsRetailCouponCompensationEntity;
import com.example.aiagent.customer.retail.entity.CsRetailInvoiceRequestEntity;
import com.example.aiagent.customer.retail.entity.CsRetailLogisticsEntity;
import com.example.aiagent.customer.retail.entity.CsRetailOrderEntity;
import com.example.aiagent.customer.retail.entity.CsRetailOrderItemEntity;
import com.example.aiagent.customer.retail.entity.CsRetailRefundEntity;
import com.example.aiagent.customer.retail.mapper.CsRetailAfterSalesCaseMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailCouponCompensationMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailInvoiceRequestMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailLogisticsMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailOrderItemMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailOrderMapper;
import com.example.aiagent.customer.retail.mapper.CsRetailRefundMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * 第四阶段“电商售后 Agent”的业务服务。
 *
 * <p>这个类负责把电商售后场景中的数据库表串成真实业务闭环：
 * 查询订单、查询物流、判断售后资格、创建售后单、创建退款待处理记录、补开发票、发放优惠券补偿。
 * 它不负责 HTTP 协议解析；HTTP 入参拆解由 {@code RetailAfterSalesController} 完成。
 * 它也不负责调用真实支付网关、税控系统、营销券系统；阶段 4 只把内部可审计状态落库，
 * 后续如果接入外部系统，应通过业务动作表、审批流或 Workflow 节点继续扩展。</p>
 *
 * <p>这个类协作的对象主要有三类：
 * 订单侧 Mapper 负责读取 {@code cs_retail_order / cs_retail_order_item / cs_retail_logistics}；
 * 售后侧 Mapper 负责写入 {@code cs_retail_after_sales_case / cs_retail_refund / cs_retail_invoice_request / cs_retail_coupon_compensation}；
 * {@link CsCustomerMapper} 用于校验优惠券补偿的客户是否属于当前租户，避免跨租户发券。</p>
 *
 * <p>为什么把阶段 4 先设计成一个 Service：
 * 电商售后是第一个行业闭环，业务规则还在快速成型。
 * 先集中在一个服务里可以让学习者按执行顺序读完整链路；
 * 等后续引入审批 Workflow、业务动作审计、主动通知后，再拆成 OrderQueryService、RefundWorkflowService 等更细组件。</p>
 */
@Service
@RequiredArgsConstructor
public class RetailAfterSalesService {

    private static final DateTimeFormatter BUSINESS_NO_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final int RETURN_WINDOW_DAYS = 7;
    private static final BigDecimal DEFAULT_COUPON_AMOUNT = new BigDecimal("20.00");

    private final CsRetailOrderMapper orderMapper;
    private final CsRetailOrderItemMapper orderItemMapper;
    private final CsRetailLogisticsMapper logisticsMapper;
    private final CsRetailAfterSalesCaseMapper afterSalesCaseMapper;
    private final CsRetailRefundMapper refundMapper;
    private final CsRetailInvoiceRequestMapper invoiceRequestMapper;
    private final CsRetailCouponCompensationMapper couponCompensationMapper;
    private final CsCustomerMapper customerMapper;

    /**
     * 查询订单详情，返回订单主信息、商品明细和物流记录。
     *
     * <p>调用时机：客服或 Agent 已经识别出“查订单 / 退款 / 退货 / 发票”等意图后，
     * 需要先拿到订单上下文，再决定是否继续执行后续动作。</p>
     *
     * @param tenantId 当前租户 ID，来自 HTTP query/body，是所有查询的多租户隔离条件。
     * @param orderNo  用户提供的租户内订单号，例如 {@code RO-000500}。
     * @return 订单详情响应，包含订单主表字段、商品明细列表和物流列表。
     * @throws ResponseStatusException 当订单不存在或不属于当前租户时抛出 404。
     */
    public RetailOrderDetailResponse getOrderDetail(Long tenantId, String orderNo) {
        // 第 1 步：通过 tenantId + orderNo 定位订单。
        // 订单号只保证“租户内唯一”，不能只按 orderNo 查，否则不同租户相同订单号会互相串数据。
        CsRetailOrderEntity order = findOrderOrThrow(tenantId, orderNo);

        // 第 2 步：查询订单商品明细。
        // 售后资格判断需要 refundableQty；客服展示也需要 SKU、数量、金额这些明细信息。
        List<CsRetailOrderItemEntity> items = listOrderItems(tenantId, order.getId());

        // 第 3 步：查询订单物流记录。
        // 物流查询和售后判断都依赖履约状态，但物流表保存更具体的承运商、节点和延迟信息。
        List<CsRetailLogisticsEntity> logistics = listLogisticsByOrderId(tenantId, order.getId());

        // 第 4 步：把数据库实体转换成对外响应 DTO。
        // Controller 不直接返回 Entity，是为了避免把 metadata、内部审计字段等实现细节暴露给调用方。
        return toOrderDetailResponse(order, items, logistics);
    }

    /**
     * 单独查询订单物流记录。
     *
     * <p>调用时机：用户只问“物流到哪了 / 怎么三天没更新”，不需要返回完整订单和商品明细时调用。
     * 这个方法只读数据库，不修改任何业务状态。</p>
     *
     * @param tenantId 当前租户 ID，必须参与订单和物流两层查询。
     * @param orderNo  租户内订单号，用于先定位订单 ID。
     * @return 物流响应列表，可能包含多个包裹或多个物流单。
     */
    public List<RetailLogisticsResponse> getLogistics(Long tenantId, String orderNo) {
        // 第 1 步：先查订单，再查物流。
        // 物流表虽然有 order_id，但外部用户通常只知道 orderNo；先查订单可以同时完成租户隔离校验。
        CsRetailOrderEntity order = findOrderOrThrow(tenantId, orderNo);

        // 第 2 步：按 tenantId + orderId 查询物流。
        // 这里依然带 tenantId，是为了防止只靠 order_id 形成隐式跨租户依赖。
        List<CsRetailLogisticsEntity> logistics = listLogisticsByOrderId(tenantId, order.getId());

        // 第 3 步：转换成物流响应 DTO。
        // 响应只暴露客服需要看的字段，metadata 中的轨迹原始 JSON 暂时不直接返回。
        return logistics.stream().map(this::toLogisticsResponse).toList();
    }

    /**
     * 判断订单是否允许创建退货/退款售后单。
     *
     * <p>调用时机：创建售后单前、客服 Copilot 给人工客服建议前、Agent 自动办理退款前。
     * 这个方法只做规则判断，不落库；真正落库由 {@link #createAfterSales(CreateAfterSalesRequest)} 完成。</p>
     *
     * @param tenantId 当前租户 ID，保证资格判断只基于当前租户订单。
     * @param orderNo  租户内订单号。
     * @return 资格判断结果；即使不符合规则，也会返回阻断原因，便于客服解释。
     */
    public ReturnEligibilityResponse evaluateReturnEligibility(Long tenantId, String orderNo) {
        // 第 1 步：读取订单和明细。
        // 订单提供支付、履约、签收时间；明细提供可退数量，两者缺一不可。
        CsRetailOrderEntity order = findOrderOrThrow(tenantId, orderNo);
        List<CsRetailOrderItemEntity> items = listOrderItems(tenantId, order.getId());

        // 第 2 步：按业务规则累计阻断原因。
        // 不直接遇到第一个失败就返回，是因为客服需要一次性看到完整原因，例如“未签收 + 无可退商品”。
        List<String> reasons = new ArrayList<>();

        // 第 3 步：支付状态必须是 PAID 或 PARTIAL_REFUNDED。
        // 未支付订单不能走退款，已全额退款订单也不能重复创建退款申请。
        if (!"PAID".equals(order.getPaymentStatus()) && !"PARTIAL_REFUNDED".equals(order.getPaymentStatus())) {
            reasons.add("订单支付状态不是 PAID/PARTIAL_REFUNDED，不能创建退款售后");
        }

        // 第 4 步：订单不能是 CANCELLED。
        // 已取消订单通常走取消单退款链路，不应该再进入售后退货链路。
        if ("CANCELLED".equals(order.getOrderStatus())) {
            reasons.add("订单已取消，不能创建售后单");
        }

        // 第 5 步：履约状态必须是 DELIVERED。
        // 退货退款需要用户已签收商品；未签收或运输中应先走物流异常/拦截流程。
        if (!"DELIVERED".equals(order.getFulfillmentStatus())) {
            reasons.add("订单尚未签收，当前应先走物流异常处理");
        }

        // 第 6 步：签收时间必须存在且在 7 天无理由窗口内。
        // 这里是阶段 4 的演示规则，后续可以按品类、会员等级、商家策略做配置化。
        LocalDateTime deliveredAt = order.getDeliveredAt();
        if (deliveredAt == null) {
            reasons.add("订单缺少签收时间，无法计算售后窗口");
        } else {
            long deliveredDays = ChronoUnit.DAYS.between(deliveredAt, LocalDateTime.now());
            if (deliveredDays > RETURN_WINDOW_DAYS) {
                reasons.add("订单已超过 " + RETURN_WINDOW_DAYS + " 天售后窗口");
            }
        }

        // 第 7 步：统计当前仍可退的商品数量。
        // refundableQty 是防止重复退货的关键字段，不能只看订单金额。
        int totalRefundableQty = items.stream()
                .map(CsRetailOrderItemEntity::getRefundableQty)
                .filter(qty -> qty != null && qty > 0)
                .mapToInt(Integer::intValue)
                .sum();
        if (totalRefundableQty <= 0) {
            reasons.add("订单明细没有剩余可退数量");
        }

        // 第 8 步：计算本次申请的金额上限。
        // 阶段 4 先用订单实付金额作为保守上限；后续可精确到 SKU、优惠分摊、运费、积分抵扣。
        BigDecimal maxRefundAmount = order.getPaidAmount() == null ? BigDecimal.ZERO : order.getPaidAmount();

        // 第 9 步：根据阻断原因生成最终决策。
        // eligible 用于程序判断；decision 用于客服或前端展示更直观的结果。
        boolean eligible = reasons.isEmpty();
        String decision = eligible ? "ALLOW_CREATE_AFTER_SALES" : "BLOCK_CREATE_AFTER_SALES";

        // 第 10 步：返回完整资格判断结果。
        // 这个响应既可被创建售后接口复用，也可被 Copilot 用来生成客服话术。
        return new ReturnEligibilityResponse(eligible, decision, reasons, maxRefundAmount, totalRefundableQty);
    }

    /**
     * 创建售后单，并在退款类售后中同步创建 PENDING 退款记录。
     *
     * <p>调用时机：用户明确申请退货退款、仅退款或换货，且资格判断通过后调用。
     * 这个方法会写入 {@code cs_retail_after_sales_case}，退款类售后还会写入 {@code cs_retail_refund}，
     * 并把订单状态更新为 {@code AFTER_SALES}，因此必须运行在事务中。</p>
     *
     * @param request HTTP body 反序列化后的售后申请请求，包含租户、订单、类型、原因和申请金额。
     * @return 新创建的售后单响应。
     */
    @Transactional
    public AfterSalesCaseResponse createAfterSales(CreateAfterSalesRequest request) {
        // 第 1 步：根据租户和订单号读取订单。
        // 后续所有写入都要引用这个订单 ID 和客户 ID，不能相信前端直接传入的内部 ID。
        CsRetailOrderEntity order = findOrderOrThrow(request.tenantId(), request.orderNo());

        // 第 2 步：复用资格判断。
        // 即使调用方先调过资格接口，创建时也必须重新判断一次，避免两个请求之间订单状态已经变化。
        ReturnEligibilityResponse eligibility = evaluateReturnEligibility(request.tenantId(), request.orderNo());
        if (!eligibility.eligible()) {
            throw new ResponseStatusException(BAD_REQUEST, "当前订单不满足售后申请条件：" + String.join("；", eligibility.reasons()));
        }

        // 第 3 步：计算申请金额。
        // 如果调用方没有传 requestedAmount，默认按当前可退上限申请；如果传入金额超过上限则阻断。
        BigDecimal requestedAmount = request.requestedAmount() == null ? eligibility.maxRefundAmount() : request.requestedAmount();
        if (requestedAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(BAD_REQUEST, "售后申请金额必须大于 0");
        }
        if (requestedAmount.compareTo(eligibility.maxRefundAmount()) > 0) {
            throw new ResponseStatusException(BAD_REQUEST, "售后申请金额不能超过订单可退上限");
        }

        // 第 4 步：生成售后单号并填充售后主表。
        // 业务编号使用租户内唯一编号，方便客服、日志、Apifox 调试时直接定位业务单据。
        LocalDateTime now = LocalDateTime.now();
        String afterSalesNo = buildBusinessNo("AS-API", request.tenantId(), now);
        CsRetailAfterSalesCaseEntity afterSalesCase = new CsRetailAfterSalesCaseEntity();
        afterSalesCase.setTenantId(request.tenantId());
        afterSalesCase.setAfterSalesNo(afterSalesNo);
        afterSalesCase.setOrderId(order.getId());
        afterSalesCase.setCustomerId(order.getCustomerId());
        afterSalesCase.setCaseType(normalizeCode(request.caseType()));
        afterSalesCase.setCaseStatus("REQUESTED");
        afterSalesCase.setReasonCode(normalizeCode(request.reasonCode()));
        afterSalesCase.setReasonText(request.reasonText());
        afterSalesCase.setRequestedAmount(requestedAmount);
        afterSalesCase.setRequestedAt(now);
        afterSalesCase.setMetadata("{\"source\":\"stage-4-api\",\"eligibilityDecision\":\"" + eligibility.decision() + "\"}");
        afterSalesCase.setCreatedAt(now);
        afterSalesCase.setUpdatedAt(now);

        // 第 5 步：写入售后单。
        // insert 成功后 MyBatis-Plus 会回填自增 ID，退款表需要用这个 ID 建立外键关系。
        afterSalesCaseMapper.insert(afterSalesCase);

        // 第 6 步：如果是退款类售后，同步创建退款待处理记录。
        // 阶段 4 不调用支付网关，只把 refund_status 设置为 PENDING，后续审批/支付阶段再推进状态。
        if (afterSalesCase.getCaseType().contains("REFUND")) {
            CsRetailRefundEntity refund = new CsRetailRefundEntity();
            refund.setTenantId(request.tenantId());
            refund.setRefundNo("RF-" + afterSalesNo);
            refund.setAfterSalesId(afterSalesCase.getId());
            refund.setOrderId(order.getId());
            refund.setRefundStatus("PENDING");
            refund.setRefundAmount(requestedAmount);
            refund.setRefundChannel("ORIGINAL_ROUTE");
            refund.setCreatedAt(now);
            refund.setUpdatedAt(now);
            refundMapper.insert(refund);
        }

        // 第 7 步：更新订单状态为 AFTER_SALES。
        // 这不是最终退款状态，只表示订单已经进入售后处理中，便于后续订单查询和客服识别。
        order.setOrderStatus("AFTER_SALES");
        order.setUpdatedAt(now);
        orderMapper.updateById(order);

        // 第 8 步：返回售后单响应。
        // 响应里的 afterSalesNo 是给客服和用户沟通的业务编号，不是数据库自增 ID。
        return toAfterSalesResponse(afterSalesCase);
    }

    /**
     * 查询售后单进度。
     *
     * <p>调用时机：用户询问“退货申请到哪一步了 / 退款什么时候到账”时调用。
     * 阶段 4 先返回售后主表状态；后续可以扩展退款状态、审批节点、物流寄回节点。</p>
     *
     * @param tenantId     当前租户 ID。
     * @param afterSalesNo 租户内售后单号。
     * @return 售后单当前状态响应。
     */
    public AfterSalesCaseResponse getAfterSalesProgress(Long tenantId, String afterSalesNo) {
        // 第 1 步：按 tenantId + afterSalesNo 查询售后单。
        // 售后单号同样只保证租户内唯一，不能脱离 tenantId 查询。
        CsRetailAfterSalesCaseEntity afterSalesCase = afterSalesCaseMapper.selectOne(new LambdaQueryWrapper<CsRetailAfterSalesCaseEntity>()
                .eq(CsRetailAfterSalesCaseEntity::getTenantId, tenantId)
                .eq(CsRetailAfterSalesCaseEntity::getAfterSalesNo, afterSalesNo));

        // 第 2 步：不存在时返回 404。
        // 这里不返回空对象，避免调用方误以为“还在处理中”。
        if (afterSalesCase == null) {
            throw new ResponseStatusException(NOT_FOUND, "售后单不存在或不属于当前租户");
        }

        // 第 3 步：转换成对外响应。
        // 当前响应只暴露售后主状态，退款支付明细后续可单独补充。
        return toAfterSalesResponse(afterSalesCase);
    }

    /**
     * 创建发票补开申请。
     *
     * <p>调用时机：用户要求补开发票，且订单已存在并有实付金额时调用。
     * 这个方法会写入 {@code cs_retail_invoice_request}，但不调用真实税控系统。</p>
     *
     * @param request HTTP body 反序列化后的发票申请请求。
     * @return 发票申请响应，包含发票申请号、状态和金额。
     */
    @Transactional
    public InvoiceRequestResponse createInvoiceRequest(InvoiceRequestCreateRequest request) {
        // 第 1 步：根据租户和订单号读取订单。
        // 发票金额来自订单实付金额，不能让前端随意传金额，避免和订单支付数据不一致。
        CsRetailOrderEntity order = findOrderOrThrow(request.tenantId(), request.orderNo());

        // 第 2 步：校验订单是否存在可开票金额。
        // 未支付或 0 元订单不应该创建发票申请。
        if (order.getPaidAmount() == null || order.getPaidAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(BAD_REQUEST, "订单没有可开票金额");
        }

        // 第 3 步：构造发票申请实体。
        // titleMasked 和 taxNoMasked 要求调用方传脱敏值，本项目不保存完整敏感税务信息。
        LocalDateTime now = LocalDateTime.now();
        CsRetailInvoiceRequestEntity invoice = new CsRetailInvoiceRequestEntity();
        invoice.setTenantId(request.tenantId());
        invoice.setInvoiceNo(buildBusinessNo("INV-API", request.tenantId(), now));
        invoice.setOrderId(order.getId());
        invoice.setCustomerId(order.getCustomerId());
        invoice.setInvoiceType(normalizeCode(request.invoiceType()));
        invoice.setInvoiceStatus("REQUESTED");
        invoice.setTitleMasked(request.titleMasked());
        invoice.setTaxNoMasked(request.taxNoMasked());
        invoice.setAmount(order.getPaidAmount());
        invoice.setRequestedAt(now);
        invoice.setCreatedAt(now);

        // 第 4 步：写入发票申请表。
        // 阶段 4 只记录 REQUESTED；后续对接税控系统时再把状态推进到 ISSUING/ISSUED/FAILED。
        invoiceRequestMapper.insert(invoice);

        // 第 5 步：返回可展示给客服和用户的响应。
        // invoiceNo 是后续查询和沟通使用的业务编号。
        return toInvoiceResponse(invoice);
    }

    /**
     * 创建优惠券补偿记录。
     *
     * <p>调用时机：物流延迟、售后体验差、客服安抚用户等场景。
     * 这个方法会校验客户租户归属，然后写入 {@code cs_retail_coupon_compensation}，
     * 阶段 4 直接生成 ISSUED 记录，表示内部模拟发券成功。</p>
     *
     * @param request HTTP body 反序列化后的优惠券补偿请求。
     * @return 优惠券补偿响应，包含补偿单号、券码、金额和有效期。
     */
    @Transactional
    public CouponCompensationResponse issueCouponCompensation(CouponCompensationRequest request) {
        // 第 1 步：校验客户是否属于当前租户。
        // 发券是有资金成本的动作，不能只按 customerId 更新，否则会出现跨租户误发。
        CsCustomerEntity customer = customerMapper.selectOne(new LambdaQueryWrapper<CsCustomerEntity>()
                .eq(CsCustomerEntity::getTenantId, request.tenantId())
                .eq(CsCustomerEntity::getId, request.customerId()));
        if (customer == null) {
            throw new ResponseStatusException(NOT_FOUND, "客户不存在或不属于当前租户");
        }

        // 第 2 步：计算补偿金额。
        // 调用方不传金额时使用阶段 4 默认 20 元；真实系统应按客服权限、投诉级别、订单金额做上限控制。
        BigDecimal couponAmount = request.couponAmount() == null ? DEFAULT_COUPON_AMOUNT : request.couponAmount();
        if (couponAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(BAD_REQUEST, "优惠券补偿金额必须大于 0");
        }

        // 第 3 步：构造优惠券补偿实体。
        // couponCode 是内部模拟券码；真实营销系统应返回外部券码并写入这个字段。
        LocalDateTime now = LocalDateTime.now();
        String compensationNo = buildBusinessNo("CP-API", request.tenantId(), now);
        CsRetailCouponCompensationEntity compensation = new CsRetailCouponCompensationEntity();
        compensation.setTenantId(request.tenantId());
        compensation.setCompensationNo(compensationNo);
        compensation.setCustomerId(request.customerId());
        compensation.setCouponCode("COUPON-" + compensationNo);
        compensation.setCouponName("客服体验补偿券");
        compensation.setCouponAmount(couponAmount);
        compensation.setCompensationStatus("ISSUED");
        compensation.setReasonCode(normalizeCode(request.reasonCode()));
        compensation.setIssuedAt(now);
        compensation.setExpiresAt(now.plusDays(30));
        compensation.setCreatedAt(now);

        // 第 4 步：写入优惠券补偿表。
        // 当前阶段写入成功即视为发放成功；后续接营销系统时可以先 PENDING，再异步推进状态。
        couponCompensationMapper.insert(compensation);

        // 第 5 步：返回补偿结果。
        // 客服可以直接把 couponCode、couponAmount、expiresAt 告知用户。
        return toCouponResponse(compensation);
    }

    /**
     * 根据租户和订单号读取订单，不存在则抛出 404。
     *
     * @param tenantId 当前租户 ID。
     * @param orderNo  租户内订单号。
     * @return 当前租户下的订单实体。
     */
    private CsRetailOrderEntity findOrderOrThrow(Long tenantId, String orderNo) {
        CsRetailOrderEntity order = orderMapper.selectOne(new LambdaQueryWrapper<CsRetailOrderEntity>()
                .eq(CsRetailOrderEntity::getTenantId, tenantId)
                .eq(CsRetailOrderEntity::getOrderNo, orderNo));
        if (order == null) {
            throw new ResponseStatusException(NOT_FOUND, "订单不存在或不属于当前租户");
        }
        return order;
    }

    /**
     * 查询订单商品明细。
     *
     * @param tenantId 当前租户 ID，用于防止跨租户读取明细。
     * @param orderId  订单主键，来自已校验过租户的订单实体。
     * @return 商品明细实体列表。
     */
    private List<CsRetailOrderItemEntity> listOrderItems(Long tenantId, Long orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<CsRetailOrderItemEntity>()
                .eq(CsRetailOrderItemEntity::getTenantId, tenantId)
                .eq(CsRetailOrderItemEntity::getOrderId, orderId)
                .orderByAsc(CsRetailOrderItemEntity::getId));
    }

    /**
     * 查询订单物流记录。
     *
     * @param tenantId 当前租户 ID，用于防止跨租户读取物流。
     * @param orderId  订单主键，来自已校验过租户的订单实体。
     * @return 物流实体列表。
     */
    private List<CsRetailLogisticsEntity> listLogisticsByOrderId(Long tenantId, Long orderId) {
        return logisticsMapper.selectList(new LambdaQueryWrapper<CsRetailLogisticsEntity>()
                .eq(CsRetailLogisticsEntity::getTenantId, tenantId)
                .eq(CsRetailLogisticsEntity::getOrderId, orderId)
                .orderByDesc(CsRetailLogisticsEntity::getLatestEventAt));
    }

    /**
     * 生成业务编号。
     *
     * @param prefix   业务前缀，例如 AS-API、INV-API、CP-API。
     * @param tenantId 当前租户 ID，放入编号中便于本地调试时直接看出租户。
     * @param now      当前时间，提供毫秒级唯一性。
     * @return 可用于租户内唯一约束的业务编号。
     */
    private String buildBusinessNo(String prefix, Long tenantId, LocalDateTime now) {
        return prefix + "-" + tenantId + "-" + BUSINESS_NO_TIME_FORMATTER.format(now);
    }

    /**
     * 规范化请求中的枚举编码。
     *
     * @param code 调用方传入的业务编码，可能包含小写或前后空格。
     * @return 大写后的业务编码。
     */
    private String normalizeCode(String code) {
        return StringUtils.hasText(code) ? code.trim().toUpperCase(Locale.ROOT) : code;
    }

    /**
     * 把订单实体、明细实体、物流实体合并成订单详情响应。
     *
     * @param order     订单主表实体。
     * @param items     订单商品明细实体列表。
     * @param logistics 订单物流实体列表。
     * @return 对外订单详情 DTO。
     */
    private RetailOrderDetailResponse toOrderDetailResponse(
            CsRetailOrderEntity order,
            List<CsRetailOrderItemEntity> items,
            List<CsRetailLogisticsEntity> logistics
    ) {
        return new RetailOrderDetailResponse(
                order.getId(),
                order.getTenantId(),
                order.getCustomerId(),
                order.getOrderNo(),
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                order.getOrderAmount(),
                order.getPaidAmount(),
                order.getCurrency(),
                order.getPaidAt(),
                order.getDeliveredAt(),
                order.getReceiverRegion(),
                items.stream().map(this::toOrderItemResponse).toList(),
                logistics.stream().map(this::toLogisticsResponse).toList()
        );
    }

    /**
     * 把商品明细实体转换成响应 DTO。
     *
     * @param item 订单商品明细实体。
     * @return 商品明细响应。
     */
    private RetailOrderItemResponse toOrderItemResponse(CsRetailOrderItemEntity item) {
        return new RetailOrderItemResponse(
                item.getId(),
                item.getSkuCode(),
                item.getSkuName(),
                item.getCategoryCode(),
                item.getCategoryName(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getItemAmount(),
                item.getRefundableQty(),
                item.getItemStatus()
        );
    }

    /**
     * 把物流实体转换成响应 DTO。
     *
     * @param logistics 物流实体。
     * @return 物流响应。
     */
    private RetailLogisticsResponse toLogisticsResponse(CsRetailLogisticsEntity logistics) {
        return new RetailLogisticsResponse(
                logistics.getId(),
                logistics.getLogisticsNo(),
                logistics.getCarrierCode(),
                logistics.getCarrierName(),
                logistics.getLogisticsStatus(),
                logistics.getLatestNode(),
                logistics.getLatestEventAt(),
                logistics.getEstimatedArrivalAt(),
                logistics.getDelayMinutes()
        );
    }

    /**
     * 把售后单实体转换成响应 DTO。
     *
     * @param afterSalesCase 售后单实体。
     * @return 售后单响应。
     */
    private AfterSalesCaseResponse toAfterSalesResponse(CsRetailAfterSalesCaseEntity afterSalesCase) {
        return new AfterSalesCaseResponse(
                afterSalesCase.getId(),
                afterSalesCase.getTenantId(),
                afterSalesCase.getAfterSalesNo(),
                afterSalesCase.getOrderId(),
                afterSalesCase.getCustomerId(),
                afterSalesCase.getCaseType(),
                afterSalesCase.getCaseStatus(),
                afterSalesCase.getReasonCode(),
                afterSalesCase.getReasonText(),
                afterSalesCase.getRequestedAmount(),
                afterSalesCase.getApprovedAmount(),
                afterSalesCase.getRequestedAt()
        );
    }

    /**
     * 把发票申请实体转换成响应 DTO。
     *
     * @param invoice 发票申请实体。
     * @return 发票申请响应。
     */
    private InvoiceRequestResponse toInvoiceResponse(CsRetailInvoiceRequestEntity invoice) {
        return new InvoiceRequestResponse(
                invoice.getId(),
                invoice.getInvoiceNo(),
                invoice.getInvoiceType(),
                invoice.getInvoiceStatus(),
                invoice.getTitleMasked(),
                invoice.getTaxNoMasked(),
                invoice.getAmount(),
                invoice.getRequestedAt()
        );
    }

    /**
     * 把优惠券补偿实体转换成响应 DTO。
     *
     * @param compensation 优惠券补偿实体。
     * @return 优惠券补偿响应。
     */
    private CouponCompensationResponse toCouponResponse(CsRetailCouponCompensationEntity compensation) {
        return new CouponCompensationResponse(
                compensation.getId(),
                compensation.getCompensationNo(),
                compensation.getCouponCode(),
                compensation.getCouponName(),
                compensation.getCouponAmount(),
                compensation.getCompensationStatus(),
                compensation.getReasonCode(),
                compensation.getIssuedAt(),
                compensation.getExpiresAt()
        );
    }
}
