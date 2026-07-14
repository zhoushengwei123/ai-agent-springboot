package com.example.aiagent.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 产品化客户实体，映射 {@code cs_customer}。
 *
 * <p>这个类负责表示某个租户下的终端客户主档，包括客户编号、脱敏联系方式、客户等级和状态。
 * 它不负责保存明文手机号、身份证、地址等敏感信息；当前数据库设计只允许保存脱敏字段和 metadata。
 * 它和 {@code CsCustomerMapper} 协作，为客户分页查询、会话创建、工单关联提供客户基础数据。</p>
 *
 * <p>所有查询都必须带 {@code tenantId}，因为同一个 {@code customerNo} 只保证租户内唯一。
 * 这个约定不是 Controller 的可选参数，而是产品化多租户隔离的硬边界。</p>
 */
@TableName("cs_customer")
public class CsCustomerEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String customerNo;

    private String customerName;

    private String customerLevel;

    private String customerStatus;

    private String phoneMasked;

    private String emailMasked;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTenantId() {
        return tenantId;
    }

    public void setTenantId(Long tenantId) {
        this.tenantId = tenantId;
    }

    public String getCustomerNo() {
        return customerNo;
    }

    public void setCustomerNo(String customerNo) {
        this.customerNo = customerNo;
    }

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public String getCustomerLevel() {
        return customerLevel;
    }

    public void setCustomerLevel(String customerLevel) {
        this.customerLevel = customerLevel;
    }

    public String getCustomerStatus() {
        return customerStatus;
    }

    public void setCustomerStatus(String customerStatus) {
        this.customerStatus = customerStatus;
    }

    public String getPhoneMasked() {
        return phoneMasked;
    }

    public void setPhoneMasked(String phoneMasked) {
        this.phoneMasked = phoneMasked;
    }

    public String getEmailMasked() {
        return emailMasked;
    }

    public void setEmailMasked(String emailMasked) {
        this.emailMasked = emailMasked;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
