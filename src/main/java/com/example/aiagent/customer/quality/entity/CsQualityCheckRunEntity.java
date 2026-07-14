package com.example.aiagent.customer.quality.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 质检任务主表实体，映射 cs_quality_check_run。run_type: DAILY/MANUAL/SAMPLE/FULL。run_status: RUNNING/DONE/FAILED。 */
@TableName(value = "cs_quality_check_run")
public class CsQualityCheckRunEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String runNo;
    private String runType;
    private String runStatus;
    private LocalDateTime targetStartAt;
    private LocalDateTime targetEndAt;
    private Integer checkedCount;
    private Integer issueCount;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String traceId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getRunNo() { return runNo; }
    public void setRunNo(String runNo) { this.runNo = runNo; }
    public String getRunType() { return runType; }
    public void setRunType(String runType) { this.runType = runType; }
    public String getRunStatus() { return runStatus; }
    public void setRunStatus(String runStatus) { this.runStatus = runStatus; }
    public LocalDateTime getTargetStartAt() { return targetStartAt; }
    public void setTargetStartAt(LocalDateTime targetStartAt) { this.targetStartAt = targetStartAt; }
    public LocalDateTime getTargetEndAt() { return targetEndAt; }
    public void setTargetEndAt(LocalDateTime targetEndAt) { this.targetEndAt = targetEndAt; }
    public Integer getCheckedCount() { return checkedCount; }
    public void setCheckedCount(Integer checkedCount) { this.checkedCount = checkedCount; }
    public Integer getIssueCount() { return issueCount; }
    public void setIssueCount(Integer issueCount) { this.issueCount = issueCount; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
