package com.example.aiagent.customer.proactive.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 通知发送日志实体，映射 {@code cs_notification_log}。
 *
 * <p>追加只写，不可修改。记录通知任务每次实际发送的请求、响应和错误。
 * send_status：SENT、FAILED、RETRYING。</p>
 */
@TableName(value = "cs_notification_log", autoResultMap = true)
public class CsNotificationLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 关联通知任务 ID（外键，级联删除）。 */
    private Long notificationTaskId;

    /** 发送状态：SENT、FAILED、RETRYING。 */
    private String sendStatus;

    /** 发送渠道提供商标识。 */
    private String provider;

    /** 渠道返回的消息 ID。 */
    private String providerMessageId;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String requestJson;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String responseJson;

    /** 失败原因。 */
    private String errorMessage;

    private LocalDateTime createdAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getNotificationTaskId() { return notificationTaskId; }
    public void setNotificationTaskId(Long notificationTaskId) { this.notificationTaskId = notificationTaskId; }
    public String getSendStatus() { return sendStatus; }
    public void setSendStatus(String sendStatus) { this.sendStatus = sendStatus; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getProviderMessageId() { return providerMessageId; }
    public void setProviderMessageId(String providerMessageId) { this.providerMessageId = providerMessageId; }
    public String getRequestJson() { return requestJson; }
    public void setRequestJson(String requestJson) { this.requestJson = requestJson; }
    public String getResponseJson() { return responseJson; }
    public void setResponseJson(String responseJson) { this.responseJson = responseJson; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
