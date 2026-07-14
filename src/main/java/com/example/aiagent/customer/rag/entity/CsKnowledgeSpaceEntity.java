package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * 客服知识库空间实体，映射 {@code cs_knowledge_space}。
 *
 * <p>这个类负责表示一个租户下的知识库空间，例如售后政策库、政务政策库、产品文档库。
 * 它不负责保存具体文档内容；具体文档由 {@link CsKnowledgeDocumentEntity} 承担。
 * 它也不负责向量检索；向量检索由 chunk 和 embedding 表完成。</p>
 *
 * <p>为什么要有知识空间：
 * 生产客服不会把所有知识混在一个库里。不同业务、权限、语言、行业通常需要独立空间，
 * 检索时先限定 {@code tenant_id + knowledge_space_id}，再做向量召回，避免跨业务误召回。</p>
 */
@TableName(value = "cs_knowledge_space", autoResultMap = true)
public class CsKnowledgeSpaceEntity {

    /** 空间主键，只做内部关联，不作为业务编码暴露。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID，所有客服知识库查询都必须带这个字段做隔离。 */
    private Long tenantId;

    /** 租户内唯一的空间编码，例如 RETAIL_POLICY、GOV_POLICY。 */
    private String spaceCode;

    /** 空间名称，用于客服后台和 Apifox 调试展示。 */
    private String spaceName;

    /** 空间类型：FAQ、POLICY、PRODUCT_DOC、API_DOC、TROUBLESHOOTING。 */
    private String spaceType;

    /** 空间状态：ACTIVE 表示可检索，DISABLED 表示停用。 */
    private String spaceStatus;

    /** 默认语言，例如 zh-CN。 */
    private String defaultLocale;

    /** JSONB 扩展配置，例如默认召回阈值、标签、权限策略。 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最后更新时间。 */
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

    public String getSpaceCode() {
        return spaceCode;
    }

    public void setSpaceCode(String spaceCode) {
        this.spaceCode = spaceCode;
    }

    public String getSpaceName() {
        return spaceName;
    }

    public void setSpaceName(String spaceName) {
        this.spaceName = spaceName;
    }

    public String getSpaceType() {
        return spaceType;
    }

    public void setSpaceType(String spaceType) {
        this.spaceType = spaceType;
    }

    public String getSpaceStatus() {
        return spaceStatus;
    }

    public void setSpaceStatus(String spaceStatus) {
        this.spaceStatus = spaceStatus;
    }

    public String getDefaultLocale() {
        return defaultLocale;
    }

    public void setDefaultLocale(String defaultLocale) {
        this.defaultLocale = defaultLocale;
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
