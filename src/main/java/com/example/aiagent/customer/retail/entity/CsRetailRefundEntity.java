package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商退款实体，映射 {@code cs_retail_refund}。
 *
 * <p>这个类负责记录退款审批和支付状态。
 * 阶段 4 只创建 PENDING 退款记录，不接真实支付网关；真实支付执行应在后续业务动作/审批阶段接入。</p>
 */
@TableName("cs_retail_refund")
public class CsRetailRefundEntity {

    /** 退款主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 租户内退款单号。 */
    private String refundNo;

    /** 关联售后单 ID。 */
    private Long afterSalesId;

    /** 关联订单 ID。 */
    private Long orderId;

    /** 退款状态：PENDING、APPROVED、PAYING、PAID、FAILED、CANCELLED。 */
    private String refundStatus;

    /** 退款金额。 */
    private BigDecimal refundAmount;

    /** 退款渠道，例如 ORIGINAL_ROUTE。 */
    private String refundChannel;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getRefundNo() { return refundNo; }
    public void setRefundNo(String refundNo) { this.refundNo = refundNo; }
    public Long getAfterSalesId() { return afterSalesId; }
    public void setAfterSalesId(Long afterSalesId) { this.afterSalesId = afterSalesId; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getRefundStatus() { return refundStatus; }
    public void setRefundStatus(String refundStatus) { this.refundStatus = refundStatus; }
    public BigDecimal getRefundAmount() { return refundAmount; }
    public void setRefundAmount(BigDecimal refundAmount) { this.refundAmount = refundAmount; }
    public String getRefundChannel() { return refundChannel; }
    public void setRefundChannel(String refundChannel) { this.refundChannel = refundChannel; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
