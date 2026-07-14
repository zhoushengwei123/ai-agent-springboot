package com.example.aiagent.customer.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AI 回复引用来源实体，映射 {@code cs_message_citation}。
 *
 * <p>这个类负责记录某条 AI 消息引用了哪个知识空间、哪个文档版本、哪个 chunk、哪一页以及得分。
 * 它不负责生成回答，也不负责执行检索；它只保存“回答依据”。</p>
 *
 * <p>为什么 citation 必须入库：
 * 客服系统的知识库回答需要可追溯。用户、客服、主管或质检人员要能回看：
 * AI 为什么这么答，引用的是哪份文档，召回分数是多少。</p>
 */
@TableName("cs_message_citation")
public class CsMessageCitationEntity {

    /** 引用主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属租户 ID。 */
    private Long tenantId;

    /** AI 消息 ID。 */
    private Long messageId;

    /** 知识空间 ID。 */
    private Long knowledgeSpaceId;

    /** 文档 ID。 */
    private Long documentId;

    /** 文档版本 ID。 */
    private Long documentVersionId;

    /** chunk ID。 */
    private Long chunkId;

    /** 引用来源起始页。 */
    private Integer pageStart;

    /** 引用来源结束页。 */
    private Integer pageEnd;

    /** 召回相似度或综合得分。 */
    private Double score;

    /** 引用片段。 */
    private String citationText;

    /** 关联检索日志 queryId。 */
    private String retrievalQueryId;

    /** 创建时间。 */
    private LocalDateTime createdAt;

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

    public Long getMessageId() {
        return messageId;
    }

    public void setMessageId(Long messageId) {
        this.messageId = messageId;
    }

    public Long getKnowledgeSpaceId() {
        return knowledgeSpaceId;
    }

    public void setKnowledgeSpaceId(Long knowledgeSpaceId) {
        this.knowledgeSpaceId = knowledgeSpaceId;
    }

    public Long getDocumentId() {
        return documentId;
    }

    public void setDocumentId(Long documentId) {
        this.documentId = documentId;
    }

    public Long getDocumentVersionId() {
        return documentVersionId;
    }

    public void setDocumentVersionId(Long documentVersionId) {
        this.documentVersionId = documentVersionId;
    }

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
    }

    public Integer getPageStart() {
        return pageStart;
    }

    public void setPageStart(Integer pageStart) {
        this.pageStart = pageStart;
    }

    public Integer getPageEnd() {
        return pageEnd;
    }

    public void setPageEnd(Integer pageEnd) {
        this.pageEnd = pageEnd;
    }

    public Double getScore() {
        return score;
    }

    public void setScore(Double score) {
        this.score = score;
    }

    public String getCitationText() {
        return citationText;
    }

    public void setCitationText(String citationText) {
        this.citationText = citationText;
    }

    public String getRetrievalQueryId() {
        return retrievalQueryId;
    }

    public void setRetrievalQueryId(String retrievalQueryId) {
        this.retrievalQueryId = retrievalQueryId;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
