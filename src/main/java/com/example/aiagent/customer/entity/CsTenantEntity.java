package com.example.aiagent.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 产品化租户实体，映射 {@code cs_tenant}。
 *
 * <p>这个类负责承接智能客服 SaaS 平台的租户主档数据，例如租户编码、名称、行业类型和状态。
 * 它不负责做权限判断、租户上下文解析或跨租户数据过滤；这些规则由 Service 层和后续认证鉴权模块完成。
 * 当前阶段它主要和 {@code CsTenantMapper}、{@code CustomerFoundationService} 协作，为接口提供可查询的租户列表。</p>
 *
 * <p>设计成独立 {@code customer.entity} 包，是为了把产品化 {@code cs_*} 表和历史学习表隔离开。
 * 这样后续继续保留旧学习代码时，不会把生产级客服平台模型和 demo/学习模型混在一起。</p>
 */
@TableName("cs_tenant")
public class CsTenantEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantCode;

    private String tenantName;

    private String tenantStatus;

    private String industryType;

    private String contactName;

    private String contactEmail;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTenantCode() {
        return tenantCode;
    }

    public void setTenantCode(String tenantCode) {
        this.tenantCode = tenantCode;
    }

    public String getTenantName() {
        return tenantName;
    }

    public void setTenantName(String tenantName) {
        this.tenantName = tenantName;
    }

    public String getTenantStatus() {
        return tenantStatus;
    }

    public void setTenantStatus(String tenantStatus) {
        this.tenantStatus = tenantStatus;
    }

    public String getIndustryType() {
        return industryType;
    }

    public void setIndustryType(String industryType) {
        this.industryType = industryType;
    }

    public String getContactName() {
        return contactName;
    }

    public void setContactName(String contactName) {
        this.contactName = contactName;
    }

    public String getContactEmail() {
        return contactEmail;
    }

    public void setContactEmail(String contactEmail) {
        this.contactEmail = contactEmail;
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
