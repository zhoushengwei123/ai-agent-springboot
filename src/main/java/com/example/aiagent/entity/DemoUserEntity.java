package com.example.aiagent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 演示用户表。
 *
 * 这个表专门用于第三阶段 queryUserById 工具学习。
 *
 * 为什么叫 demo_user：
 * 1. 避免和真实业务里的 user/account/sys_user 表混在一起。
 * 2. 明确这是学习项目里的演示业务表。
 * 3. 后续你做真实项目时，可以把它替换成自己的用户表。
 */
@TableName("demo_user")
public class DemoUserEntity {

    /**
     * 用户 ID。
     *
     * 数据库自增主键。
     * queryUserById 工具会根据这个字段查询用户。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 用户姓名。
     */
    private String name;

    /**
     * 手机号。
     *
     * 注意：
     * 工具返回给模型时会脱敏，不直接暴露完整手机号。
     */
    private String phone;

    /**
     * 邮箱。
     *
     * 注意：
     * 工具返回给模型时会脱敏，不直接暴露完整邮箱。
     */
    private String email;

    /**
     * 所属部门。
     */
    private String department;

    /**
     * 用户状态。
     *
     * 示例：
     * ACTIVE：正常
     * DISABLED：禁用
     */
    private String status;

    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getDepartment() {
        return department;
    }

    public void setDepartment(String department) {
        this.department = department;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
