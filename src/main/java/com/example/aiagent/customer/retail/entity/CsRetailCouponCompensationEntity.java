package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商优惠券补偿实体，映射 {@code cs_retail_coupon_compensation}。
 *
 * <p>这个类负责记录客服为了售后体验补偿用户而发放的优惠券。
 * 阶段 4 只模拟内部发券记录，不接真实营销券系统。</p>
 */
@TableName("cs_retail_coupon_compensation")
public class CsRetailCouponCompensationEntity {

    /** 补偿主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 租户内补偿单号。 */
    private String compensationNo;

    /** 客户 ID。 */
    private Long customerId;

    /** 优惠券编码。 */
    private String couponCode;

    /** 优惠券名称。 */
    private String couponName;

    /** 优惠券面额。 */
    private BigDecimal couponAmount;

    /** 补偿状态：ISSUED、PENDING、FAILED 等。 */
    private String compensationStatus;

    /** 补偿原因编码。 */
    private String reasonCode;

    /** 发放时间。 */
    private LocalDateTime issuedAt;

    /** 过期时间。 */
    private LocalDateTime expiresAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getCompensationNo() { return compensationNo; }
    public void setCompensationNo(String compensationNo) { this.compensationNo = compensationNo; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getCouponCode() { return couponCode; }
    public void setCouponCode(String couponCode) { this.couponCode = couponCode; }
    public String getCouponName() { return couponName; }
    public void setCouponName(String couponName) { this.couponName = couponName; }
    public BigDecimal getCouponAmount() { return couponAmount; }
    public void setCouponAmount(BigDecimal couponAmount) { this.couponAmount = couponAmount; }
    public String getCompensationStatus() { return compensationStatus; }
    public void setCompensationStatus(String compensationStatus) { this.compensationStatus = compensationStatus; }
    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    public LocalDateTime getIssuedAt() { return issuedAt; }
    public void setIssuedAt(LocalDateTime issuedAt) { this.issuedAt = issuedAt; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
