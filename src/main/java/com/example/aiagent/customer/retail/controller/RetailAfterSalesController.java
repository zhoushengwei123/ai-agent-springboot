package com.example.aiagent.customer.retail.controller;

import com.example.aiagent.customer.retail.dto.AfterSalesCaseResponse;
import com.example.aiagent.customer.retail.dto.CouponCompensationRequest;
import com.example.aiagent.customer.retail.dto.CouponCompensationResponse;
import com.example.aiagent.customer.retail.dto.CreateAfterSalesRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestCreateRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestResponse;
import com.example.aiagent.customer.retail.dto.RetailLogisticsResponse;
import com.example.aiagent.customer.retail.dto.RetailOrderDetailResponse;
import com.example.aiagent.customer.retail.dto.ReturnEligibilityResponse;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 第四阶段“电商售后 Agent”的 HTTP 调试入口。
 *
 * <p>这个 Controller 负责把外部 HTTP 请求转换成清晰的业务方法调用：
 * 订单查询、物流查询、退货/退款资格判断、售后单创建、售后进度查询、发票补开、优惠券补偿。
 * 它不负责写业务规则，不直接操作 Mapper，不直接拼 SQL；这些都由 {@link RetailAfterSalesService} 完成。</p>
 *
 * <p>为什么接口统一放在 {@code /api/v1/cs/retail}：
 * 阶段 1 已有客服基础域，阶段 2 已有意图识别，阶段 3 已有 RAG。
 * 阶段 4 是第一个行业业务闭环，因此使用独立 retail 前缀，后续可以由意图路由把 REFUND / LOGISTICS
 * 等意图转发到这些接口对应的 Service 方法。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/retail", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class RetailAfterSalesController {

    private final RetailAfterSalesService retailAfterSalesService;

    /**
     * 查询订单详情。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500?tenantId=1</p>
     *
     * <p>body：无</p>
     *
     * <p>这个接口适合作为售后链路第一步：先确认订单状态、支付状态、履约状态、商品明细和物流记录。</p>
     */
    @GetMapping("/orders/{orderNo}")
    public RetailOrderDetailResponse getOrderDetail(
            @RequestParam Long tenantId,
            @PathVariable String orderNo
    ) {
        // 第 1 步：读取 query 参数 tenantId。
        // tenantId 来自 URL query：?tenantId=1，是本接口最重要的多租户隔离条件；
        // 后续 Service 会把它放进订单、明细、物流查询条件，避免跨租户读取订单数据。
        Long currentTenantId = tenantId;

        // 第 2 步：读取 path 参数 orderNo。
        // orderNo 来自 URL 路径 /orders/{orderNo}，例如 RO-000500；
        // 外部用户通常知道业务订单号，而不知道数据库自增 ID，所以接口使用 orderNo 作为定位条件。
        String currentOrderNo = orderNo;

        // 第 3 步：调用电商售后 Service 查询订单详情。
        // getOrderDetail 会先按 tenantId + orderNo 查询订单，再查商品明细和物流记录；
        // Controller 不直接查 Mapper，是为了把 HTTP 协议层和业务规则层分开。
        RetailOrderDetailResponse response = retailAfterSalesService.getOrderDetail(currentTenantId, currentOrderNo);

        // 第 4 步：返回订单详情响应。
        // response 包含 orderStatus、paymentStatus、fulfillmentStatus、items、logistics；
        // 这些字段是后续“是否能退货退款”的关键上下文。
        return response;
    }

    /**
     * 查询订单物流。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/logistics?tenantId=1</p>
     *
     * <p>body：无</p>
     *
     * <p>这个接口适合用户只问物流进度时调用，不需要返回完整订单商品明细。</p>
     */
    @GetMapping("/orders/{orderNo}/logistics")
    public List<RetailLogisticsResponse> getLogistics(
            @RequestParam Long tenantId,
            @PathVariable String orderNo
    ) {
        // 第 1 步：读取 query 参数 tenantId。
        // tenantId 是物流查询的租户边界；同一个物流单号或订单号在不同租户下都可能重复。
        Long currentTenantId = tenantId;

        // 第 2 步：读取 path 参数 orderNo。
        // Service 会先用 orderNo 找到订单 ID，再用订单 ID 查询物流表；
        // 这样调用方不需要知道 cs_retail_order.id。
        String currentOrderNo = orderNo;

        // 第 3 步：调用 Service 查询物流记录。
        // getLogistics 只读数据库，不修改订单、售后或工单状态，适合作为轻量查询接口。
        List<RetailLogisticsResponse> response = retailAfterSalesService.getLogistics(currentTenantId, currentOrderNo);

        // 第 4 步：返回物流列表。
        // response 中的 logisticsStatus、latestNode、delayMinutes 能直接支撑客服回答“包裹到哪了、是否延迟”。
        return response;
    }

    /**
     * 判断订单退货/退款资格。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/orders/RO-000500/return-eligibility?tenantId=1</p>
     *
     * <p>body：无</p>
     *
     * <p>这个接口应该在创建售后单前调用，用于确认订单是否满足支付、签收、售后窗口、可退数量等规则。</p>
     */
    @GetMapping("/orders/{orderNo}/return-eligibility")
    public ReturnEligibilityResponse evaluateReturnEligibility(
            @RequestParam Long tenantId,
            @PathVariable String orderNo
    ) {
        // 第 1 步：读取 query 参数 tenantId。
        // tenantId 会贯穿订单主表和订单明细查询，保证资格判断只基于当前租户的数据。
        Long currentTenantId = tenantId;

        // 第 2 步：读取 path 参数 orderNo。
        // 资格判断针对的是某一笔订单，所以 orderNo 是必需路径变量。
        String currentOrderNo = orderNo;

        // 第 3 步：调用 Service 执行售后资格判断。
        // evaluateReturnEligibility 不落库，只返回是否允许创建售后、阻断原因、最大可退金额和可退数量。
        ReturnEligibilityResponse response = retailAfterSalesService.evaluateReturnEligibility(currentTenantId, currentOrderNo);

        // 第 4 步：返回资格判断结果。
        // eligible 给程序判断；reasons 给客服解释；maxRefundAmount 用于创建售后时校验申请金额上限。
        return response;
    }

    /**
     * 创建退货/退款/换货售后单。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/after-sales</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "orderNo": "RO-000500",
     *   "caseType": "RETURN_REFUND",
     *   "reasonCode": "QUALITY_ISSUE",
     *   "reasonText": "收到商品有明显质量问题，需要退货退款",
     *   "requestedAmount": 69.00
     * }
     * }</pre>
     *
     * <p>这个接口会真实写入售后单；退款类售后还会创建 PENDING 退款记录，并把订单状态改为 AFTER_SALES。</p>
     */
    @PostMapping(value = "/after-sales", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AfterSalesCaseResponse createAfterSales(@Valid @RequestBody CreateAfterSalesRequest request) {
        // 第 1 步：接收并校验 HTTP body。
        // request 是 Spring 根据 JSON body 反序列化出来的对象；
        // @Valid 会检查 tenantId、orderNo、caseType、reasonCode、reasonText 是否为空。
        CreateAfterSalesRequest currentRequest = request;

        // 第 2 步：调用 Service 创建售后单。
        // createAfterSales 会重新查询订单、执行资格判断、写 cs_retail_after_sales_case；
        // 如果 caseType 包含 REFUND，还会写 cs_retail_refund，并更新订单状态为 AFTER_SALES。
        AfterSalesCaseResponse response = retailAfterSalesService.createAfterSales(currentRequest);

        // 第 3 步：返回售后单响应。
        // response 中的 afterSalesNo 是客服后续查询进度的业务编号；
        // caseStatus 初始为 REQUESTED，表示申请已受理但还未进入审批和退款支付。
        return response;
    }

    /**
     * 查询售后进度。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/after-sales/AS-API-1-20260702120000000?tenantId=1</p>
     *
     * <p>body：无</p>
     *
     * <p>这个接口用于用户询问“退款到哪了、售后单状态是什么”。</p>
     */
    @GetMapping("/after-sales/{afterSalesNo}")
    public AfterSalesCaseResponse getAfterSalesProgress(
            @RequestParam Long tenantId,
            @PathVariable String afterSalesNo
    ) {
        // 第 1 步：读取 query 参数 tenantId。
        // 售后单号只保证租户内唯一，所以查询进度时必须带 tenantId。
        Long currentTenantId = tenantId;

        // 第 2 步：读取 path 参数 afterSalesNo。
        // afterSalesNo 是创建售后接口返回给客服和用户的业务编号，不是数据库自增 ID。
        String currentAfterSalesNo = afterSalesNo;

        // 第 3 步：调用 Service 查询售后进度。
        // getAfterSalesProgress 会按 tenantId + afterSalesNo 查询售后主表；
        // 如果查不到，会返回 404，避免把不存在的售后单误判为处理中。
        AfterSalesCaseResponse response = retailAfterSalesService.getAfterSalesProgress(currentTenantId, currentAfterSalesNo);

        // 第 4 步：返回售后进度响应。
        // caseStatus 表示当前售后状态；requestedAmount/approvedAmount 用于解释申请金额和审批金额。
        return response;
    }

    /**
     * 创建发票补开申请。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/invoices</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "orderNo": "RO-000500",
     *   "invoiceType": "COMPANY",
     *   "titleMasked": "上海某某科技有限公司",
     *   "taxNoMasked": "9131************9X"
     * }
     * }</pre>
     *
     * <p>这个接口只记录补开申请，不调用真实税控系统。</p>
     */
    @PostMapping(value = "/invoices", consumes = MediaType.APPLICATION_JSON_VALUE)
    public InvoiceRequestResponse createInvoiceRequest(@Valid @RequestBody InvoiceRequestCreateRequest request) {
        // 第 1 步：接收并校验发票申请 body。
        // request 中的 titleMasked 和 taxNoMasked 必须是脱敏值；
        // 本项目不保存完整税号或完整敏感抬头信息。
        InvoiceRequestCreateRequest currentRequest = request;

        // 第 2 步：调用 Service 创建发票补开申请。
        // createInvoiceRequest 会读取订单实付金额作为开票金额，写入 cs_retail_invoice_request；
        // 这样金额来源以订单为准，而不是以前端传入金额为准。
        InvoiceRequestResponse response = retailAfterSalesService.createInvoiceRequest(currentRequest);

        // 第 3 步：返回发票申请响应。
        // invoiceNo 是后续查询和客服沟通使用的业务编号；
        // invoiceStatus 初始为 REQUESTED，表示已受理但未真实开票。
        return response;
    }

    /**
     * 发放优惠券补偿。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/retail/coupons</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "reasonCode": "LOGISTICS_DELAY",
     *   "couponAmount": 20.00
     * }
     * }</pre>
     *
     * <p>这个接口用于客服安抚用户；阶段 4 写入内部 ISSUED 记录，不接真实营销券系统。</p>
     */
    @PostMapping(value = "/coupons", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CouponCompensationResponse issueCouponCompensation(@Valid @RequestBody CouponCompensationRequest request) {
        // 第 1 步：接收并校验优惠券补偿 body。
        // tenantId 和 customerId 用于校验客户归属；reasonCode 说明为什么发放补偿券。
        CouponCompensationRequest currentRequest = request;

        // 第 2 步：调用 Service 发放补偿券。
        // issueCouponCompensation 会先校验 customerId 是否属于 tenantId；
        // 校验通过后写 cs_retail_coupon_compensation，并生成 couponCode、issuedAt、expiresAt。
        CouponCompensationResponse response = retailAfterSalesService.issueCouponCompensation(currentRequest);

        // 第 3 步：返回优惠券补偿响应。
        // couponCode、couponAmount、expiresAt 是客服可以直接告知用户的核心字段。
        return response;
    }
}
