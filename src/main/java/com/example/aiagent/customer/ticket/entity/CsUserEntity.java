package com.example.aiagent.customer.ticket.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 平台客服用户实体，映射 {@code cs_user}。
 *
 * <p>这个类在阶段 5 中只承担“自动分配给哪个客服”的读取模型。
 * 它不负责登录认证、权限校验或密码管理；本项目当前只需要用户 ID、用户类型、状态和技能 metadata
 * 来完成最小负载分配。</p>
 *
 * <p>自动分流时，Service 会优先选择同租户下 {@code userStatus=ACTIVE} 且
 * {@code userType=AGENT/MANAGER/SUPERVISOR} 的用户，并按未关闭工单数量做最小负载选择。
 * 这不是最终排班系统，但比随机分配更接近生产场景。</p>
 */
@TableName(value = "cs_user", autoResultMap = true)
public class CsUserEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String userNo;

    private String username;

    private String displayName;

    private String userType;

    private String userStatus;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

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

    public String getUserNo() {
        return userNo;
    }

    public void setUserNo(String userNo) {
        this.userNo = userNo;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getUserType() {
        return userType;
    }

    public void setUserType(String userType) {
        this.userType = userType;
    }

    public String getUserStatus() {
        return userStatus;
    }

    public void setUserStatus(String userStatus) {
        this.userStatus = userStatus;
    }

    public String getMetadata() {
        return metadata;
    }

    public void setMetadata(String metadata) {
        this.metadata = metadata;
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
