package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商发票补开申请实体，映射 {@code cs_retail_invoice_request}。
 *
 * <p>这个类负责记录用户补开发票请求。
 * 阶段 4 只创建 REQUESTED 状态，不接真实税控开票系统。</p>
 */
@TableName("cs_retail_invoice_request")
public class CsRetailInvoiceRequestEntity {

    /** 发票申请主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 租户内发票申请号。 */
    private String invoiceNo;

    /** 关联订单 ID。 */
    private Long orderId;

    /** 客户 ID。 */
    private Long customerId;

    /** 发票类型：PERSONAL、COMPANY、VAT_SPECIAL。 */
    private String invoiceType;

    /** 发票状态：REQUESTED、ISSUING、ISSUED、FAILED。 */
    private String invoiceStatus;

    /** 脱敏发票抬头。 */
    private String titleMasked;

    /** 脱敏税号。 */
    private String taxNoMasked;

    /** 开票金额。 */
    private BigDecimal amount;

    /** 申请时间。 */
    private LocalDateTime requestedAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getInvoiceNo() { return invoiceNo; }
    public void setInvoiceNo(String invoiceNo) { this.invoiceNo = invoiceNo; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getInvoiceType() { return invoiceType; }
    public void setInvoiceType(String invoiceType) { this.invoiceType = invoiceType; }
    public String getInvoiceStatus() { return invoiceStatus; }
    public void setInvoiceStatus(String invoiceStatus) { this.invoiceStatus = invoiceStatus; }
    public String getTitleMasked() { return titleMasked; }
    public void setTitleMasked(String titleMasked) { this.titleMasked = titleMasked; }
    public String getTaxNoMasked() { return taxNoMasked; }
    public void setTaxNoMasked(String taxNoMasked) { this.taxNoMasked = taxNoMasked; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public LocalDateTime getRequestedAt() { return requestedAt; }
    public void setRequestedAt(LocalDateTime requestedAt) { this.requestedAt = requestedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
