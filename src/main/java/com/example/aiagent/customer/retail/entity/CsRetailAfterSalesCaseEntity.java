package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电商售后单实体，映射 {@code cs_retail_after_sales_case}。
 *
 * <p>这个类负责退货、换货、退款等售后申请的主状态。
 * 它不负责真实退款支付，退款支付记录由 {@link CsRetailRefundEntity} 承担。</p>
 */
@TableName(value = "cs_retail_after_sales_case", autoResultMap = true)
public class CsRetailAfterSalesCaseEntity {

    /** 售后单主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 租户内售后单号。 */
    private String afterSalesNo;

    /** 关联订单 ID。 */
    private Long orderId;

    /** 客户 ID。 */
    private Long customerId;

    /** 关联工单 ID，可为空。 */
    private Long ticketId;

    /** 售后类型：RETURN_REFUND、REFUND_ONLY、EXCHANGE 等。 */
    private String caseType;

    /** 售后状态：REQUESTED、REVIEWING、APPROVED、REJECTED、PROCESSING、COMPLETED。 */
    private String caseStatus;

    /** 售后原因编码。 */
    private String reasonCode;

    /** 售后原因描述。 */
    private String reasonText;

    /** 用户申请金额。 */
    private BigDecimal requestedAmount;

    /** 审批通过金额。 */
    private BigDecimal approvedAmount;

    /** 申请时间。 */
    private LocalDateTime requestedAt;

    /** 审核时间。 */
    private LocalDateTime reviewedAt;

    /** 完成时间。 */
    private LocalDateTime completedAt;

    /** JSONB 扩展信息，例如规则判断结果。 */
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
    public String getAfterSalesNo() { return afterSalesNo; }
    public void setAfterSalesNo(String afterSalesNo) { this.afterSalesNo = afterSalesNo; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getCaseType() { return caseType; }
    public void setCaseType(String caseType) { this.caseType = caseType; }
    public String getCaseStatus() { return caseStatus; }
    public void setCaseStatus(String caseStatus) { this.caseStatus = caseStatus; }
    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    public String getReasonText() { return reasonText; }
    public void setReasonText(String reasonText) { this.reasonText = reasonText; }
    public BigDecimal getRequestedAmount() { return requestedAmount; }
    public void setRequestedAmount(BigDecimal requestedAmount) { this.requestedAmount = requestedAmount; }
    public BigDecimal getApprovedAmount() { return approvedAmount; }
    public void setApprovedAmount(BigDecimal approvedAmount) { this.approvedAmount = approvedAmount; }
    public LocalDateTime getRequestedAt() { return requestedAt; }
    public void setRequestedAt(LocalDateTime requestedAt) { this.requestedAt = requestedAt; }
    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(LocalDateTime reviewedAt) { this.reviewedAt = reviewedAt; }
    public LocalDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(LocalDateTime completedAt) { this.completedAt = completedAt; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
