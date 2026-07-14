package com.example.aiagent.customer.appointment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 预约变更日志实体，映射 {@code cs_appointment_change_log}。
 *
 * <p>记录改约、取消、爽约、完成等变更历史，是预约业务的不可篡改审计流水。
 * 每次预约状态变更都追加一条，不修改已有记录。</p>
 *
 * <p>changeType：RESCHEDULE（改约）、CANCEL（取消）、NO_SHOW（爽约）、COMPLETE（完成）。
 * changedByType：CUSTOMER、AGENT、AI、SYSTEM。</p>
 */
@TableName(value = "cs_appointment_change_log")
public class CsAppointmentChangeLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 预约单 ID（外键，级联删除）。 */
    private Long bookingId;

    /** 变更类型：RESCHEDULE、CANCEL、NO_SHOW、COMPLETE。 */
    private String changeType;

    /** 变更前时段 ID（改约时有值）。 */
    private Long fromSlotId;

    /** 变更后时段 ID（改约时有值）。 */
    private Long toSlotId;

    /** 变更原因。 */
    private String changeReason;

    /** 变更发起方：CUSTOMER、AGENT、AI、SYSTEM。 */
    private String changedByType;

    /** 变更操作人 ID。 */
    private Long changedBy;

    /** 变更时间。 */
    private LocalDateTime changedAt;

    /** 变更链路追踪 ID。 */
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getBookingId() { return bookingId; }
    public void setBookingId(Long bookingId) { this.bookingId = bookingId; }
    public String getChangeType() { return changeType; }
    public void setChangeType(String changeType) { this.changeType = changeType; }
    public Long getFromSlotId() { return fromSlotId; }
    public void setFromSlotId(Long fromSlotId) { this.fromSlotId = fromSlotId; }
    public Long getToSlotId() { return toSlotId; }
    public void setToSlotId(Long toSlotId) { this.toSlotId = toSlotId; }
    public String getChangeReason() { return changeReason; }
    public void setChangeReason(String changeReason) { this.changeReason = changeReason; }
    public String getChangedByType() { return changedByType; }
    public void setChangedByType(String changedByType) { this.changedByType = changedByType; }
    public Long getChangedBy() { return changedBy; }
    public void setChangedBy(Long changedBy) { this.changedBy = changedBy; }
    public LocalDateTime getChangedAt() { return changedAt; }
    public void setChangedAt(LocalDateTime changedAt) { this.changedAt = changedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
