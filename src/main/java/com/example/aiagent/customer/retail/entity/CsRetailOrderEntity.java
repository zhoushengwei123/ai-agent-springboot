package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商订单实体，映射 {@code cs_retail_order}。
 *
 * <p>这个类负责承接电商订单主状态，例如订单号、支付状态、履约状态、金额和签收时间。
 * 它不负责保存商品明细、物流轨迹或售后单；这些分别由 {@link CsRetailOrderItemEntity}、
 * {@link CsRetailLogisticsEntity} 和 {@link CsRetailAfterSalesCaseEntity} 承担。</p>
 *
 * <p>为什么订单实体是阶段 4 的入口：
 * 电商售后所有动作都必须先定位订单。退货、退款、发票、补偿都不能脱离订单和租户边界单独执行。</p>
 */
@TableName(value = "cs_retail_order", autoResultMap = true)
public class CsRetailOrderEntity {

    /** 订单主键，只做内部关联。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID，所有订单查询和售后动作都必须带这个边界。 */
    private Long tenantId;

    /** 下单客户 ID，用于校验订单是否属于当前客户。 */
    private Long customerId;

    /** 租户内订单号，例如 RO-000001。 */
    private String orderNo;

    /** 订单状态：COMPLETED、AFTER_SALES、REFUNDING、CANCELLED 等。 */
    private String orderStatus;

    /** 支付状态：PAID、UNPAID、PARTIAL_REFUNDED、REFUNDED 等。 */
    private String paymentStatus;

    /** 履约状态：DELIVERED、DELAYED、SHIPPED 等。 */
    private String fulfillmentStatus;

    /** 订单应付金额。 */
    private BigDecimal orderAmount;

    /** 订单实付金额，退款上限通常不能超过这个值。 */
    private BigDecimal paidAmount;

    /** 币种，例如 CNY。 */
    private String currency;

    /** 支付时间。 */
    private LocalDateTime paidAt;

    /** 发货时间。 */
    private LocalDateTime shippedAt;

    /** 签收时间，退货资格判断会用到它。 */
    private LocalDateTime deliveredAt;

    /** 取消时间。 */
    private LocalDateTime cancelledAt;

    /** 脱敏收货区域，不保存详细地址。 */
    private String receiverRegion;

    /** JSONB 扩展信息，例如活动、渠道、品类统计。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getOrderStatus() { return orderStatus; }
    public void setOrderStatus(String orderStatus) { this.orderStatus = orderStatus; }
    public String getPaymentStatus() { return paymentStatus; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }
    public String getFulfillmentStatus() { return fulfillmentStatus; }
    public void setFulfillmentStatus(String fulfillmentStatus) { this.fulfillmentStatus = fulfillmentStatus; }
    public BigDecimal getOrderAmount() { return orderAmount; }
    public void setOrderAmount(BigDecimal orderAmount) { this.orderAmount = orderAmount; }
    public BigDecimal getPaidAmount() { return paidAmount; }
    public void setPaidAmount(BigDecimal paidAmount) { this.paidAmount = paidAmount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
    public LocalDateTime getShippedAt() { return shippedAt; }
    public void setShippedAt(LocalDateTime shippedAt) { this.shippedAt = shippedAt; }
    public LocalDateTime getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(LocalDateTime deliveredAt) { this.deliveredAt = deliveredAt; }
    public LocalDateTime getCancelledAt() { return cancelledAt; }
    public void setCancelledAt(LocalDateTime cancelledAt) { this.cancelledAt = cancelledAt; }
    public String getReceiverRegion() { return receiverRegion; }
    public void setReceiverRegion(String receiverRegion) { this.receiverRegion = receiverRegion; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
