package com.example.aiagent.customer.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 电商物流实体，映射 {@code cs_retail_logistics}。
 *
 * <p>这个类负责订单物流状态和最新节点展示。
 * 它不负责主动提醒任务生成；物流延迟后续会由主动服务阶段扫描并触达用户。</p>
 */
@TableName(value = "cs_retail_logistics", autoResultMap = true)
public class CsRetailLogisticsEntity {

    /** 物流记录主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** 关联订单 ID。 */
    private Long orderId;

    /** 租户内物流单号。 */
    private String logisticsNo;

    /** 承运商编码。 */
    private String carrierCode;

    /** 承运商名称。 */
    private String carrierName;

    /** 物流状态：DELIVERED、DELAYED、IN_TRANSIT 等。 */
    private String logisticsStatus;

    /** 最新物流节点摘要。 */
    private String latestNode;

    /** 最新物流事件时间。 */
    private LocalDateTime latestEventAt;

    /** 预计送达时间。 */
    private LocalDateTime estimatedArrivalAt;

    /** 延迟分钟数。 */
    private Integer delayMinutes;

    /** JSONB 扩展轨迹。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getLogisticsNo() { return logisticsNo; }
    public void setLogisticsNo(String logisticsNo) { this.logisticsNo = logisticsNo; }
    public String getCarrierCode() { return carrierCode; }
    public void setCarrierCode(String carrierCode) { this.carrierCode = carrierCode; }
    public String getCarrierName() { return carrierName; }
    public void setCarrierName(String carrierName) { this.carrierName = carrierName; }
    public String getLogisticsStatus() { return logisticsStatus; }
    public void setLogisticsStatus(String logisticsStatus) { this.logisticsStatus = logisticsStatus; }
    public String getLatestNode() { return latestNode; }
    public void setLatestNode(String latestNode) { this.latestNode = latestNode; }
    public LocalDateTime getLatestEventAt() { return latestEventAt; }
    public void setLatestEventAt(LocalDateTime latestEventAt) { this.latestEventAt = latestEventAt; }
    public LocalDateTime getEstimatedArrivalAt() { return estimatedArrivalAt; }
    public void setEstimatedArrivalAt(LocalDateTime estimatedArrivalAt) { this.estimatedArrivalAt = estimatedArrivalAt; }
    public Integer getDelayMinutes() { return delayMinutes; }
    public void setDelayMinutes(Integer delayMinutes) { this.delayMinutes = delayMinutes; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
}
