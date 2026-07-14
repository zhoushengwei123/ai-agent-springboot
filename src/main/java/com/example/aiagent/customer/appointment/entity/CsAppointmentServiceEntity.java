package com.example.aiagent.customer.appointment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;
import java.time.LocalDateTime;

/**
 * 可预约服务实体，映射 {@code cs_appointment_service}。
 *
 * <p>定义医疗、本地生活、教育、政务窗口、维修上门等可预约服务。
 * 阶段 8 预约业务的主数据表，{@code cs_appointment_slot} 和 {@code cs_appointment_booking} 都引用它。</p>
 */
@TableName(value = "cs_appointment_service", autoResultMap = true)
public class CsAppointmentServiceEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String serviceCode;
    private String serviceName;
    /** 服务类型：MEDICAL、LOCAL_SERVICE、EDUCATION、GOV_WINDOW、REPAIR。 */
    private String serviceType;
    /** 服务状态：ACTIVE、DISABLED。 */
    private String serviceStatus;
    private Integer durationMinutes;
    private String locationName;
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getServiceCode() { return serviceCode; }
    public void setServiceCode(String serviceCode) { this.serviceCode = serviceCode; }
    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public String getServiceType() { return serviceType; }
    public void setServiceType(String serviceType) { this.serviceType = serviceType; }
    public String getServiceStatus() { return serviceStatus; }
    public void setServiceStatus(String serviceStatus) { this.serviceStatus = serviceStatus; }
    public Integer getDurationMinutes() { return durationMinutes; }
    public void setDurationMinutes(Integer durationMinutes) { this.durationMinutes = durationMinutes; }
    public String getLocationName() { return locationName; }
    public void setLocationName(String locationName) { this.locationName = locationName; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
