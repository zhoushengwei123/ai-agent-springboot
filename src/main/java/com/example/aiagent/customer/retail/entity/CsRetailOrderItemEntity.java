package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;

/**
 * 电商订单商品明细实体，映射 {@code cs_retail_order_item}。
 *
 * <p>这个类负责表示订单中的 SKU、数量、金额和当前可退数量。
 * 它不负责判断售后资格；资格判断由 Service 根据订单状态、签收时间和 refundableQty 综合决定。</p>
 */
@TableName("cs_retail_order_item")
public class CsRetailOrderItemEntity {

    /** 明细主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 订单 ID。 */
    private Long orderId;

    /** 冗余订单号，便于排查。 */
    private String orderNo;

    /** SKU 编码。 */
    private String skuCode;

    /** SKU 名称。 */
    private String skuName;

    /** 类目编码。 */
    private String categoryCode;

    /** 类目名称。 */
    private String categoryName;

    /** 购买数量。 */
    private Integer quantity;

    /** 单价。 */
    private BigDecimal unitPrice;

    /** 行金额。 */
    private BigDecimal itemAmount;

    /** 当前可退数量。 */
    private Integer refundableQty;

    /** 明细状态：DELIVERED、RETURNING、RETURNED、CANCELLED 等。 */
    private String itemStatus;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getSkuCode() { return skuCode; }
    public void setSkuCode(String skuCode) { this.skuCode = skuCode; }
    public String getSkuName() { return skuName; }
    public void setSkuName(String skuName) { this.skuName = skuName; }
    public String getCategoryCode() { return categoryCode; }
    public void setCategoryCode(String categoryCode) { this.categoryCode = categoryCode; }
    public String getCategoryName() { return categoryName; }
    public void setCategoryName(String categoryName) { this.categoryName = categoryName; }
    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public BigDecimal getItemAmount() { return itemAmount; }
    public void setItemAmount(BigDecimal itemAmount) { this.itemAmount = itemAmount; }
    public Integer getRefundableQty() { return refundableQty; }
    public void setRefundableQty(Integer refundableQty) { this.refundableQty = refundableQty; }
    public String getItemStatus() { return itemStatus; }
    public void setItemStatus(String itemStatus) { this.itemStatus = itemStatus; }
}
